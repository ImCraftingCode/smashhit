package com.frash23.smashhit;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Level;

/**
 * Runs packet-level policy on the Netty event loop before forwarding accepted
 * attack packets to Paper's native packet handler.
 *
 * <p>The Netty path only reads immutable packet data and a player UUID captured
 * on the server thread. It never resolves entities or mutates game state.</p>
 *
 * <p>Accepted packets are passed straight to Paper's packet processor. SmashHit
 * does not add a second scheduler hop, reorder attack/punch packets, or emit
 * speculative damage feedback.</p>
 */
final class HitInterceptor implements Listener {
    private static final String PIPELINE_HANDLER_NAME = "smashhit_attack_preprocessor";

    private final SmashHit plugin;
    private final Set<Channel> attachedChannels = ConcurrentHashMap.newKeySet();

    private volatile HitRateLimiter rateLimiter = new HitRateLimiter(0);
    private volatile boolean running;
    private volatile boolean accepting;

    HitInterceptor(SmashHit plugin) {
        this.plugin = plugin;
    }

    void start(int maximumCps) {
        this.rateLimiter = new HitRateLimiter(maximumCps);
        this.running = true;
        this.accepting = true;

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

    void updateLimits(int maximumCps) {
        rateLimiter = new HitRateLimiter(maximumCps);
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
            if (!(packetHandler instanceof Connection)) {
                return;
            }

            pipeline.addBefore(
                "packet_handler",
                PIPELINE_HANDLER_NAME,
                new AttackPacketHandler(playerId)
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
            // A listener failure must not terminate the Netty event loop.
        }
        return !event.isCancelled();
    }

    private void handleChannelClosed(Channel channel, UUID playerId) {
        attachedChannels.remove(channel);
        rateLimiter.remove(playerId);
    }

    private final class AttackPacketHandler extends ChannelInboundHandlerAdapter {
        private final UUID playerId;

        private AttackPacketHandler(UUID playerId) {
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

            if (!fireAsyncPreAttack(playerId, packet.entityId())) {
                return;
            }

            // Preserve the original connection and packet-processor ordering.
            // Paper then performs entity lookup, world-border/reach validation,
            // native combat, Bukkit damage events and real damage feedback.
            context.fireChannelRead(message);
        }

        @Override
        public void channelInactive(ChannelHandlerContext context) throws Exception {
            handleChannelClosed(context.channel(), playerId);
            context.fireChannelInactive();
        }

        @Override
        public void handlerRemoved(ChannelHandlerContext context) {
            handleChannelClosed(context.channel(), playerId);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
            plugin.getLogger().log(Level.WARNING, "SmashHit's packet interceptor encountered a channel error.", cause);
            context.fireExceptionCaught(cause);
        }
    }
}
