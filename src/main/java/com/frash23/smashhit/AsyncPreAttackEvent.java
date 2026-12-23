package com.frash23.smashhit;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Cancellable;

import java.util.UUID;

/**
 * Fired on the network thread when SmashHit receives a player attack packet,
 * before the attack is handed to Paper's normal packet handler.
 *
 * <p>This is an asynchronous event. Its payload deliberately contains only
 * immutable identifiers: listeners must not access Bukkit world, entity,
 * inventory, or player state from this callback. Cancel the event to discard
 * the attack packet. Use the normal synchronous damage events for game-state
 * decisions that require Bukkit entities.</p>
 */
public final class AsyncPreAttackEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID damagerId;
    private final int targetEntityId;
    private boolean cancelled;

    public AsyncPreAttackEvent(UUID damagerId, int targetEntityId) {
        super(true);
        this.damagerId = damagerId;
        this.targetEntityId = targetEntityId;
    }

    public UUID getDamagerId() {
        return damagerId;
    }

    public int getTargetEntityId() {
        return targetEntityId;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
