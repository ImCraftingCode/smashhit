package com.frash23.smashhit;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BlocksAttacks;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction;
import io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction;
import io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation;
import io.papermc.paper.event.entity.EntityKnockbackEvent;
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.keys.tags.DamageTypeTagKeys;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Applies the server-side parts of the 1.8.9-style combat profile while
 * retaining modern item attack attributes, armour, toughness and damage
 * calculations.
 */
final class LegacyPvPController implements Listener {
    private static final double ATTACK_SPEED_BONUS = 1_024.0D;
    private static final int LEGACY_MAX_NO_DAMAGE_TICKS = 20;
    // 1.8-style blocking must never complete an item-consumption cycle.
    // This duration is approximately 2.85 years and remains within the
    // signed integer tick duration used by the vanilla item-use timer.
    private static final float SWORD_BLOCK_USE_SECONDS = 90_000_000.0F;

    private final JavaPlugin plugin;
    private final AttributeModifier attackSpeedModifier;
    private final NamespacedKey swordBlockMarker;
    private final BlocksAttacks swordBlockingComponent;
    private final Consumable swordUseComponent;
    private final Map<UUID, Integer> originalMaximumNoDamageTicks = new HashMap<>();

    private volatile boolean enabled;

    LegacyPvPController(JavaPlugin plugin) {
        this.plugin = plugin;
        this.attackSpeedModifier = new AttributeModifier(
            new NamespacedKey(plugin, "legacy_attack_speed"),
            ATTACK_SPEED_BONUS,
            AttributeModifier.Operation.ADD_NUMBER
        );
        this.swordBlockMarker = new NamespacedKey(plugin, "legacy_sword_block");

        var bypassesShield = Objects.requireNonNull(
            RegistryAccess.registryAccess()
                .getRegistry(RegistryKey.DAMAGE_TYPE)
                .getTag(DamageTypeTagKeys.BYPASSES_SHIELD),
            "Minecraft's bypasses_shield damage-type tag is unavailable"
        );

        this.swordBlockingComponent = BlocksAttacks.blocksAttacks()
            .blockDelaySeconds(0.0F)
            .disableCooldownScale(0.0F)
            .itemDamage(
                ItemDamageFunction.itemDamageFunction()
                    .threshold(Float.MAX_VALUE)
                    .base(0.0F)
                    .factor(0.0F)
                    .build()
            )
            .bypassedBy(bypassesShield)
            .addDamageReduction(
                DamageReduction.damageReduction()
                    // Paper's base/factor define damage blocked. 1.8 leaves
                    // (1 + incomingDamage) / 2, so blockedDamage is
                    // (incomingDamage - 1) / 2.
                    .base(-0.5F)
                    .factor(0.5F)
                    .horizontalBlockingAngle(180.0F)
                    .build()
            )
            .build();

        this.swordUseComponent = Consumable.consumable()
            .consumeSeconds(SWORD_BLOCK_USE_SECONDS)
            .animation(ItemUseAnimation.BLOCK)
            .hasConsumeParticles(false)
            .sound(null)
            .build();
    }

    void start(boolean enabled) {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        setEnabled(enabled);
    }

    boolean isEnabled() {
        return enabled;
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (enabled) {
                apply(player);
            } else {
                remove(player);
            }
            syncSwordInventory(player);
        }
    }

    void stop() {
        enabled = false;
        HandlerList.unregisterAll(this);

        for (Player player : Bukkit.getOnlinePlayers()) {
            remove(player);
            syncSwordInventory(player);
        }
        originalMaximumNoDamageTicks.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (enabled) {
            apply(player);
        }
        syncSwordInventory(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (enabled) {
                apply(player);
            }
            syncSwordInventory(player);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        remove(player);
        stripSwordBlocking(player);
    }

    /**
     * Sweeping attacks are an additional damage operation in modern Minecraft.
     * Cancel only that secondary damage, never the primary sword hit.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onSweepDamage(EntityDamageByEntityEvent event) {
        if (enabled
            && event.getCause() == EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK
            && event.getDamager() instanceof Player) {
            event.setCancelled(true);
        }
    }

    /**
     * 1.8 allowed a sprinting player to land a critical hit. Modern combat
     * explicitly excludes sprinting from the native critical-hit predicate.
     *
     * We restore the missing sprint-jump critical bonus on the base damage
     * event. The bonus is half of the modern effective attack-damage attribute,
     * leaving enchantment bonuses and other item damage bonuses additive. Armour,
     * toughness and downstream damage processing remain native.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLegacySprintCritical(EntityDamageByEntityEvent event) {
        if (!enabled
            || event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK
            || !(event.getDamager() instanceof Player attacker)
            || !(event.getEntity() instanceof LivingEntity)
            || !attacker.isSprinting()
            || attacker.getFallDistance() <= 0.0F
            || attacker.isOnGround()
            || attacker.isClimbing()
            || attacker.isInWater()
            || attacker.hasPotionEffect(PotionEffectType.BLINDNESS)
            || attacker.isInsideVehicle()) {
            return;
        }

        AttributeInstance attackDamage = attacker.getAttribute(Attribute.ATTACK_DAMAGE);
        if (attackDamage == null) {
            return;
        }

        // 1.8 multiplies the weapon's base attack damage by 1.5, then adds
        // enchantment damage. Add only half of the modern effective attack
        // damage attribute so enchantment bonuses and custom weapon damage
        // bonuses are not incorrectly multiplied.
        event.setDamage(event.getDamage() + attackDamage.getValue() * 0.5D);
    }

    /**
     * The current attack path already applies the old attacker-side effects:
     * sprint is stopped and the attacker's horizontal momentum is multiplied
     * by 0.6. Its target-side knockback instead halves existing horizontal
     * velocity. 1.8 added the impulse to existing velocity.
     *
     * Reconstruct the resistance-adjusted native impulse from Paper's proposed
     * knockback vector, then replace only the vector application. This keeps
     * modern knockback attributes/resistance as the source of impulse strength.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLegacyAttackKnockback(EntityPushedByEntityAttackEvent event) {
        if (!enabled
            || event.getCause() != EntityKnockbackEvent.Cause.ENTITY_ATTACK
            || !(event.getPushedBy() instanceof Player attacker)
            || !(event.getEntity() instanceof LivingEntity target)) {
            return;
        }

        float yaw = attacker.getLocation().getYaw();
        double radians = Math.toRadians(yaw);
        double sin = Math.sin(radians);
        double negativeCos = -Math.cos(radians);

        Vector currentVelocity = target.getVelocity();
        Vector proposedDelta = event.getKnockback();

        double effectiveStrength = -(
            (proposedDelta.getX() + currentVelocity.getX() / 2.0D) * sin
            + (proposedDelta.getZ() + currentVelocity.getZ() / 2.0D) * negativeCos
        );

        if (!Double.isFinite(effectiveStrength) || effectiveStrength <= 0.0D) {
            return;
        }

        event.setKnockback(new Vector(
            -sin * effectiveStrength,
            0.1D,
            Math.cos(radians) * effectiveStrength
        ));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.getItem() == null) {
            return;
        }
        syncSword(event.getPlayer(), event.getItem());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onSwordConsume(PlayerItemConsumeEvent event) {
        if (enabled
            && event.getItem().getPersistentDataContainer()
                .get(swordBlockMarker, PersistentDataType.BYTE) != null) {
            // The consumable component exists only to request the BLOCK hand
            // animation. The sword must never actually be eaten.
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerItemHeld(PlayerItemHeldEvent event) {
        scheduleInventorySync(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerSwapHands(PlayerSwapHandItemsEvent event) {
        scheduleInventorySync(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            scheduleInventorySync(player);
            scheduleMarkedItemCleanup(event.getView().getTopInventory());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            scheduleInventorySync(player);
            scheduleMarkedItemCleanup(event.getView().getTopInventory());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) {
            scheduleInventorySync(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemDrop(PlayerDropItemEvent event) {
        // A dropped weapon is no longer held, so it must not carry temporary
        // shield/blocking components into the world.
        ItemStack dropped = event.getItemDrop().getItemStack();
        if (removeSwordBlocking(dropped)) {
            event.getItemDrop().setItemStack(dropped);
        }
        scheduleInventorySync(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        // Death drops are detached from the player's inventory and therefore
        // need the same cleanup as an ordinary dropped item.
        for (ItemStack drop : event.getDrops()) {
            removeSwordBlocking(drop);
        }
    }

    private void scheduleMarkedItemCleanup(Inventory inventory) {
        Bukkit.getScheduler().runTask(plugin, () -> stripSwordBlocking(inventory));
    }

    private void stripSwordBlocking(Inventory inventory) {
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item != null && !item.isEmpty() && removeSwordBlocking(item)) {
                inventory.setItem(slot, item);
            }
        }
    }

    private void scheduleInventorySync(Player player) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                syncSwordInventory(player);
            }
        });
    }

    private void apply(Player player) {
        originalMaximumNoDamageTicks.putIfAbsent(
            player.getUniqueId(),
            player.getMaximumNoDamageTicks()
        );

        if (player.getMaximumNoDamageTicks() != LEGACY_MAX_NO_DAMAGE_TICKS) {
            player.setMaximumNoDamageTicks(LEGACY_MAX_NO_DAMAGE_TICKS);
        }

        AttributeInstance attackSpeed = player.getAttribute(Attribute.ATTACK_SPEED);
        if (attackSpeed == null) {
            plugin.getLogger().warning(
                "Could not enable legacy PvP attack speed for " + player.getName()
                + ": the player has no ATTACK_SPEED attribute."
            );
            return;
        }

        if (attackSpeed.getModifier(attackSpeedModifier.getKey()) == null) {
            attackSpeed.addTransientModifier(attackSpeedModifier);
        }
    }

    private void remove(Player player) {
        AttributeInstance attackSpeed = player.getAttribute(Attribute.ATTACK_SPEED);
        if (attackSpeed != null && attackSpeed.getModifier(attackSpeedModifier.getKey()) != null) {
            attackSpeed.removeModifier(attackSpeedModifier.getKey());
        }

        Integer originalMaximum = originalMaximumNoDamageTicks.remove(player.getUniqueId());
        if (originalMaximum != null) {
            player.setMaximumNoDamageTicks(originalMaximum);
            if (player.getNoDamageTicks() > originalMaximum) {
                player.setNoDamageTicks(originalMaximum);
            }
        }
    }

    private void stripSwordBlocking(Player player) {
        PlayerInventory inventory = player.getInventory();
        boolean changed = false;

        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item != null && !item.isEmpty() && removeSwordBlocking(item)) {
                inventory.setItem(slot, item);
                changed = true;
            }
        }

        if (changed) {
            player.updateInventory();
        }
    }

    private void syncSwordInventory(Player player) {
        PlayerInventory inventory = player.getInventory();
        boolean changed = false;

        int heldSlot = inventory.getHeldItemSlot();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item == null || item.isEmpty()) {
                continue;
            }

            // 1.8 had one held hand. Do not turn an offhand sword or a sword
            // stored elsewhere in the inventory into a blocking item.
            boolean itemChanged = enabled && slot == heldSlot
                ? addSwordBlocking(item)
                : removeSwordBlocking(item);

            if (itemChanged) {
                inventory.setItem(slot, item);
                changed = true;
            }
        }

        if (changed) {
            player.updateInventory();
        }
    }

    private void syncSword(Player player, ItemStack item) {
        boolean changed = enabled
            ? addSwordBlocking(item)
            : removeSwordBlocking(item);
        if (changed) {
            player.updateInventory();
        }
    }

    private boolean addSwordBlocking(ItemStack item) {
        if (item.isEmpty()
            || !Tag.ITEMS_SWORDS.isTagged(item.getType())
            || item.hasData(DataComponentTypes.BLOCKS_ATTACKS)
            || item.hasData(DataComponentTypes.CONSUMABLE)) {
            return false;
        }

        boolean marked = item.editPersistentDataContainer(container ->
            container.set(swordBlockMarker, PersistentDataType.BYTE, (byte) 1)
        );
        if (!marked) {
            return false;
        }

        item.setData(DataComponentTypes.BLOCKS_ATTACKS, swordBlockingComponent);
        item.setData(DataComponentTypes.CONSUMABLE, swordUseComponent);
        return true;
    }

    private boolean removeSwordBlocking(ItemStack item) {
        if (item.isEmpty()
            || item.getPersistentDataContainer().get(swordBlockMarker, PersistentDataType.BYTE) == null) {
            return false;
        }

        // Only remove components that still equal the values SmashHit added.
        // If another plugin replaced either component while Legacy mode was
        // active, preserve that plugin's newer item definition.
        if (Objects.equals(item.getData(DataComponentTypes.BLOCKS_ATTACKS), swordBlockingComponent)) {
            item.unsetData(DataComponentTypes.BLOCKS_ATTACKS);
        }
        if (Objects.equals(item.getData(DataComponentTypes.CONSUMABLE), swordUseComponent)) {
            item.unsetData(DataComponentTypes.CONSUMABLE);
        }

        item.editPersistentDataContainer(container -> container.remove(swordBlockMarker));
        return true;
    }
}
