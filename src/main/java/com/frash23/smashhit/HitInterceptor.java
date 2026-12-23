package com.frash23.smashhit;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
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
 * them onto the server thread. The Netty path uses only immutable identifiers
 * and packet data; live entity access and combat remain on the server thread.
 */
final class HitInterceptor implements Listener {
    private static final String PIPELINE_HANDLER_NAME = "smashhit_attack_preprocessor";
    private static final int DEFAULT_MAX_QUEUED_ATTACKS = 64;

    private final SmashHit plugin;
    private final Set<Channel> attachedChannels = ConcurrentHashMap.newKeySet();

    private volatile HitRateLimiter rateLimiter = new HitRateLimiter(12);
    private volatile boolean running;
    private volatile boolean accepting;
    private volatile int maxQueuedAttacks = DEFAULT_MAX_QUEUED_ATTACKS;
    private volatile double maxReachSquared = 3.85D * 3.85D;

    HitInterceptor(SmashHit plugin) {
        this.plugin = plugin;
    }

    void start(int maximumCps, int maxQueuedAttacks, double maxReach) {
        this.rateLimiter = new HitRateLimiter(maximumCps);
        this.maxQueuedAttacks = clampQueueLimit(maxQueuedAttacks);
        this.maxReachSquared = toReachSquared(maxReach);
        this.running = true;
        this.accepting = true;

        // Attacks are only sent after a player enters the PLAY state, so joining
        // players are the only new channels that need this handler.
        Bukkit.getPluginManager().registerEvents(this, plugin);

        // A plugin can be enabled after players have already connected.
        for (Player player : Bukkit.getOnlinePlayers()) {
            attachPlayer(player);
        }
    }

    void stop() {
        accepting = false;
        running = false;
        HandlerList.unregisterAll(this);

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

    void updateLimits(int maximumCps, int maxQueuedAttacks, double maxReach) {
        rateLimiter = new HitRateLimiter(maximumCps);
        this.maxQueuedAttacks = clampQueueLimit(maxQueuedAttacks);
        this.maxReachSquared = toReachSquared(maxReach);
    }

    private static double toReachSquared(double maxReach) {
        if (!Double.isFinite(maxReach) || maxReach <= 0.0D) {
            maxReach = 3.85D;
        }
        return maxReach * maxReach;
    }

    private static int clampQueueLimit(int value) {
        return Math.max(1, Math.min(1_024, value));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (running) {
            attachPlayer(event.getPlayer());
        }
    }

    private void attachPlayer(Player player) {
        if (player instanceof CraftPlayer craftPlayer) {
            ServerPlayer handle = craftPlayer.getHandle();
            if (handle.connection != null && handle.connection.connection != null) {
                attach(handle.connection.connection.channel, handle.getUUID());
            }
        }
    }

    private void attach(Channel channel, UUID playerId) {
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
                new AttackPacketHandler(connection, playerId)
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

    private void processAttack(ServerPlayer attacker, ServerboundAttackPacket packet) {
        if (attacker.isSpectator() || attacker.isRemoved()) {
            return;
        }

        ServerLevel level = attacker.level();
        Entity target = level.getEntityOrPart(packet.entityId());
        if (target == attacker) {
            return;
        }

        attacker.resetLastActionTime();
        if (target == null
            || !level.getWorldBorder().isWithinBounds(target.blockPosition())
            || attacker.distanceToSqr(target) > maxReachSquared) {
            return;
        }

        ItemStack weapon = attacker.getMainHandItem();
        if (!weapon.isItemEnabled(level.enabledFeatures())) {
            return;
        }

        // Match the vanilla packet handler's non-piercing exclusions. Player.attack
        // still performs its own attackability, team, damage and Bukkit event logic.
        if (!weapon.has(DataComponents.PIERCING_WEAPON)
            && (target instanceof ItemEntity
                || target instanceof ExperienceOrb
                || target instanceof AbstractArrow arrow && !arrow.isAttackable())) {
            return;
        }

        // Deliberately bypass only the packet-level cannotAttackWithItem cooldown
        // gate. Player.attack remains the authoritative native combat implementation.
        attacker.attack(target);
    }

    private void handleChannelClosed(Channel channel, UUID playerId) {
        attachedChannels.remove(channel);
        rateLimiter.remove(playerId);
    }

    private final class AttackPacketHandler extends ChannelInboundHandlerAdapter {
        private final Connection connection;
        private final UUID playerId;
        private final ConcurrentLinkedQueue<ServerboundAttackPacket> pendingAttacks = new ConcurrentLinkedQueue<>();
        private final AtomicInteger pendingCount = new AtomicInteger();
        private final AtomicBoolean drainScheduled = new AtomicBoolean();
        private final AtomicBoolean cleanedUp = new AtomicBoolean();

        private AttackPacketHandler(Connection connection, UUID playerId) {
            this.connection = connection;
            this.playerId = playerId;
        }

        @Override
        public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
            if (!(message instanceof ServerboundAttackPacket packet) || !running || !accepting) {
                context.fireChannelRead(message);
                return;
            }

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

            // Optimistic, attacker-only feedback. Server-side range and entity
            // validation still occurs when the queued attack is processed.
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
                    || !attacker.getUUID().equals(playerId)
                    || attacker.connection == null
                    || attacker.connection.connection != connection) {
                    discardPending();
                    return;
                }

                ServerboundAttackPacket packet;
                while ((packet = pendingAttacks.poll()) != null) {
                    pendingCount.decrementAndGet();
                    try {
                        processAttack(attacker, packet);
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

        private void cleanup(Channel channel) {
            if (cleanedUp.compareAndSet(false, true)) {
                discardPending();
                handleChannelClosed(channel, playerId);
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext context) throws Exception {
            cleanup(context.channel());
            context.fireChannelInactive();
        }

        @Override
        public void handlerRemoved(ChannelHandlerContext context) {
            cleanup(context.channel());
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
            plugin.getLogger().log(Level.WARNING, "SmashHit's packet interceptor encountered a channel error.", cause);
            context.fireExceptionCaught(cause);
        }
    }
}
