package com.frash23.smashhit;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import net.kyori.adventure.key.Key;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

/**
 * Intercepts decoded attack packets before Minecraft's packet handler queues
 * them onto the server thread. Only immutable packet data is inspected on
 * Netty's event loop. Actual attack processing is delegated to Paper.
 */
final class HitInterceptor {
    private static final Key LISTENER_KEY = Key.key("smashhit", "packet-preprocessor");
    private static final String PIPELINE_HANDLER_NAME = "smashhit_attack_preprocessor";
    private static final int DEFAULT_MAX_QUEUED_ATTACKS = 64;

    private final SmashHit plugin;
    private final Set<Channel> attachedChannels = ConcurrentHashMap.newKeySet();
    private final ChannelInitializeListener channelInitializeListener = this::onChannelInitialized;

    private volatile HitRateLimiter rateLimiter = new HitRateLimiter(12);
    private volatile boolean running;
    private volatile boolean accepting;
    private volatile int maxQueuedAttacks = DEFAULT_MAX_QUEUED_ATTACKS;
    private boolean listenerRegistered;

    HitInterceptor(SmashHit plugin) {
        this.plugin = plugin;
    }

    void start(int maximumCps, int maxQueuedAttacks) {
        this.rateLimiter = new HitRateLimiter(maximumCps);
        this.maxQueuedAttacks = clampQueueLimit(maxQueuedAttacks);
        this.running = true;
        this.accepting = true;

        if (!listenerRegistered) {
            if (ChannelInitializeListenerHolder.hasListener(LISTENER_KEY)) {
                throw new IllegalStateException("A Paper channel initializer is already registered for SmashHit.");
            }
            ChannelInitializeListenerHolder.addListener(LISTENER_KEY, channelInitializeListener);
            listenerRegistered = true;
        }

        // A plugin can be enabled after players have already connected.
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player instanceof CraftPlayer craftPlayer) {
                ServerPlayer handle = craftPlayer.getHandle();
                if (handle.connection != null && handle.connection.connection != null) {
                    attach(handle.connection.connection.channel);
                }
            }
        }
    }

    void stop() {
        accepting = false;
        running = false;

        if (listenerRegistered) {
            ChannelInitializeListenerHolder.removeListener(LISTENER_KEY);
            listenerRegistered = false;
        }

        for (Channel channel : attachedChannels) {
            try {
                channel.eventLoop().execute(() -> {
                    ChannelHandler handler = channel.pipeline().get(PIPELINE_HANDLER_NAME);
                    if (handler != null) {
                        channel.pipeline().remove(handler);
                    }
                });
            } catch (RejectedExecutionException ignored) {
                // The channel's event loop is already shutting down.
            }
        }

        attachedChannels.clear();
        rateLimiter.clear();
    }

    boolean toggle() {
        accepting = !accepting;
        return accepting;
    }

    boolean isAccepting() {
        return accepting;
    }

    void updateLimits(int maximumCps, int maxQueuedAttacks) {
        rateLimiter = new HitRateLimiter(maximumCps);
        this.maxQueuedAttacks = clampQueueLimit(maxQueuedAttacks);
    }

    private static int clampQueueLimit(int value) {
        return Math.max(1, Math.min(1_024, value));
    }

    private void onChannelInitialized(Channel channel) {
        attach(channel);
    }

    private void attach(Channel channel) {
        if (channel == null || !channel.isOpen()) {
            return;
        }

        Runnable attachTask = () -> {
            if (!running || !channel.isActive()) {
                return;
            }

            ChannelPipeline pipeline = channel.pipeline();
            if (pipeline.get(PIPELINE_HANDLER_NAME) != null) {
                return;
            }

            ChannelHandler packetHandler = pipeline.get("packet_handler");
            if (!(packetHandler instanceof Connection connection)) {
                return;
            }

            pipeline.addBefore(
                "packet_handler",
                PIPELINE_HANDLER_NAME,
                new AttackPacketHandler(connection)
            );
            attachedChannels.add(channel);
        };

        try {
            if (channel.eventLoop().inEventLoop()) {
                attachTask.run();
            } else {
                channel.eventLoop().execute(attachTask);
            }
        } catch (RejectedExecutionException ignored) {
            // The connection closed before the handler could be installed.
        }
    }

    private boolean fireAsyncPreAttack(UUID attackerId, int targetEntityId) {
        AsyncPreAttackEvent event = new AsyncPreAttackEvent(attackerId, targetEntityId);
        try {
            Bukkit.getPluginManager().callEvent(event);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "An AsyncPreAttackEvent listener failed.", exception);
            // Event dispatch failures must not take down the Netty event loop.
        }
        return !event.isCancelled();
    }

    private void handleChannelClosed(Channel channel, UUID attackerId) {
        attachedChannels.remove(channel);
        rateLimiter.remove(attackerId);
    }

    private final class AttackPacketHandler extends ChannelInboundHandlerAdapter {
        private final Connection connection;
        private final ConcurrentLinkedQueue<ServerboundAttackPacket> pendingAttacks = new ConcurrentLinkedQueue<>();
        private final AtomicInteger pendingCount = new AtomicInteger();
        private final AtomicBoolean drainScheduled = new AtomicBoolean();
        private final AtomicBoolean cleanedUp = new AtomicBoolean();

        private volatile UUID attackerId;

        private AttackPacketHandler(Connection connection) {
            this.connection = connection;
        }

        @Override
        public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
            if (!(message instanceof ServerboundAttackPacket packet) || !running || !accepting) {
                context.fireChannelRead(message);
                return;
            }

            ServerPlayer attacker = connection.getPlayer();
            if (attacker == null) {
                context.fireChannelRead(message);
                return;
            }

            UUID playerId = attacker.getUUID();
            attackerId = playerId;

            if (!rateLimiter.tryAcquire(playerId)) {
                return;
            }

            int queued = pendingCount.incrementAndGet();
            if (queued > maxQueuedAttacks) {
                pendingCount.decrementAndGet();
                return;
            }

            if (!fireAsyncPreAttack(playerId, packet.entityId())) {
                pendingCount.decrementAndGet();
                return;
            }

            pendingAttacks.add(packet);

            // This is intentionally an optimistic, attacker-only visual. Paper
            // still validates the target and performs the real hit on its thread.
            connection.send(new ClientboundHurtAnimationPacket(packet.entityId(), 0.0F));
            scheduleDrain();
        }

        private void scheduleDrain() {
            if (!drainScheduled.compareAndSet(false, true)) {
                return;
            }

            try {
                Bukkit.getScheduler().runTask(plugin, this::drainPending);
            } catch (IllegalPluginAccessException exception) {
                drainScheduled.set(false);
                discardPending();
            }
        }

        private void drainPending() {
            try {
                if (!running) {
                    discardPending();
                    return;
                }

                ServerPlayer attacker = connection.getPlayer();
                if (attacker == null
                    || attacker.connection == null
                    || attacker.connection.connection != connection) {
                    discardPending();
                    return;
                }

                ServerboundAttackPacket packet;
                while ((packet = pendingAttacks.poll()) != null) {
                    pendingCount.decrementAndGet();
                    try {
                        // Called on the server thread. Paper's own validation,
                        // cooldown, combat rules and Bukkit damage events remain authoritative.
                        attacker.connection.handleAttack(packet);
                    } catch (RuntimeException exception) {
                        plugin.getLogger().log(Level.WARNING, "Failed to process a queued attack packet.", exception);
                    }
                }
            } finally {
                drainScheduled.set(false);
                if (!pendingAttacks.isEmpty() && running) {
                    scheduleDrain();
                }
            }
        }

        private void discardPending() {
            while (pendingAttacks.poll() != null) {
                pendingCount.decrementAndGet();
            }
        }

        private void cleanup() {
            if (cleanedUp.compareAndSet(false, true)) {
                discardPending();
                handleChannelClosed(connection.channel, attackerId);
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext context) throws Exception {
            cleanup();
            context.fireChannelInactive();
        }

        @Override
        public void handlerRemoved(ChannelHandlerContext context) {
            cleanup();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
            plugin.getLogger().log(Level.WARNING, "SmashHit's packet interceptor encountered a channel error.", cause);
            context.fireExceptionCaught(cause);
        }
    }
}
