package net.multitask.ffa;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.projectiles.ProjectileSource;

/** Core FFA rules: protection, kit lifecycle, death drops, coins/stats, ender-chest restriction, special items. */
public final class GameListener implements Listener {

    private final MultiTaskFFA plugin;

    public GameListener(MultiTaskFFA plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ join / quit / respawn

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        plugin.getStatsManager().onJoin(player);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (plugin.getConfig().getBoolean("teleport-on-join", true)) {
                player.teleport(plugin.getSpawn());
            }
            plugin.getKitManager().applyCurrent(player);
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        plugin.getStatsManager().onQuit(event.getPlayer());
        plugin.getCoinManager().forget(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        event.setRespawnLocation(plugin.getSpawn());
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                plugin.getKitManager().applyCurrent(player);
            }
        });
    }

    // ------------------------------------------------------------------ death / coins / stats

    @EventHandler(priority = EventPriority.HIGH)
    public void onDeath(PlayerDeathEvent event) {
        // kit gear never floods the arena, never-drop items never leave their owner
        boolean dropPersistent = plugin.getConfig().getBoolean("anti-abuse.drop-persistent-on-death", true);
        event.getDrops().removeIf(item -> ItemFactory.isKit(item) || ItemFactory.isNoDrop(item)
                || (!dropPersistent && ItemFactory.isPersistent(item)));

        Player victim = event.getEntity();
        plugin.getStatsManager().addDeath(victim);

        Player killer = victim.getKiller();
        if (killer == null && plugin.getConfig().getBoolean("coins.mahoraga-kill-credit", true)) {
            killer = plugin.getMahoragaManager().creditedOwner(victim);
        }
        // suicide, own TNT / own explosions: no kill, no coins
        if (killer == null || killer.getUniqueId().equals(victim.getUniqueId())) {
            return;
        }
        CoinManager.Reward reward = plugin.getCoinManager().rewardKill(killer, victim);
        plugin.getStatsManager().addKill(killer); // counts for the leaderboard even when no coins are paid
        if (reward.coins() > 0) {
            killer.sendMessage(plugin.msg("kill-reward",
                    "coins", String.valueOf(reward.coins()),
                    "balance", Text.number(plugin.getCoinManager().get(killer.getUniqueId()))));
        }
        if (reward.bonus() > 0) {
            killer.sendMessage(plugin.msg("kill-bonus", "bonus", String.valueOf(reward.bonus()),
                    "targets", String.valueOf(plugin.getConfig().getInt("coins.distinct-target-bonus.targets", 5))));
        }
    }

    // ------------------------------------------------------------------ drop protection

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        ItemStack item = event.getItemDrop().getItemStack();
        boolean cancel = ItemFactory.isNoDrop(item)
                || (plugin.getConfig().getBoolean("anti-abuse.cancel-kit-item-drop", true) && ItemFactory.isKit(item))
                || (plugin.getConfig().getBoolean("anti-abuse.cancel-persistent-item-drop", true)
                && ItemFactory.isPersistent(item));
        if (cancel) {
            event.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------ spawn / rotation protection

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAnyDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player && plugin.getRotationManager().isProtected()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onOutgoingDamage(EntityDamageByEntityEvent event) {
        if (!plugin.getRotationManager().isProtected()) {
            return;
        }
        Entity damager = event.getDamager();
        if (damager instanceof Projectile projectile) {
            ProjectileSource source = projectile.getShooter();
            if (source instanceof Player) {
                event.setCancelled(true);
            }
            return;
        }
        if (damager instanceof Player) {
            event.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------ ender chest restriction

    @EventHandler(ignoreCancelled = true)
    public void onEnderClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getType() != InventoryType.ENDER_CHEST) {
            return;
        }
        Inventory clicked = event.getClickedInventory();
        boolean clickedTop = clicked != null && clicked.equals(top);
        ClickType click = event.getClick();

        // placing from the cursor (place all / one / some / swap)
        if (clickedTop && ItemFactory.isKit(event.getCursor())) {
            event.setCancelled(true);
            return;
        }
        // shift-click from the player inventory into the chest
        if (!clickedTop && event.isShiftClick() && ItemFactory.isKit(event.getCurrentItem())) {
            event.setCancelled(true);
            return;
        }
        // hotbar number key swap into the chest
        if (clickedTop && click == ClickType.NUMBER_KEY) {
            int button = event.getHotbarButton();
            if (button >= 0 && ItemFactory.isKit(event.getWhoClicked().getInventory().getItem(button))) {
                event.setCancelled(true);
                return;
            }
        }
        // offhand swap key into the chest
        if (clickedTop && click == ClickType.SWAP_OFFHAND
                && ItemFactory.isKit(event.getWhoClicked().getInventory().getItemInOffHand())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEnderDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getType() != InventoryType.ENDER_CHEST) {
            return;
        }
        if (!ItemFactory.isKit(event.getOldCursor())) {
            return;
        }
        int topSize = top.getSize();
        for (int rawSlot : event.getRawSlots()) {
            if (rawSlot < topSize) {
                event.setCancelled(true);
                return;
            }
        }
    }

    // ------------------------------------------------------------------ special items

    /** Flaming crossbow/bow: projectiles are ignited. */
    @EventHandler(ignoreCancelled = true)
    public void onShoot(EntityShootBowEvent event) {
        ItemStack bow = event.getBow();
        if (bow != null && ItemFactory.isFlaming(bow)) {
            event.getProjectile().setFireTicks(200);
        }
    }

    /** Self-regenerating minecart: handed back a while after it was placed. */
    @EventHandler(ignoreCancelled = true)
    public void onPlace(EntityPlaceEvent event) {
        Player player = event.getPlayer();
        if (player == null || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        ItemStack main = player.getInventory().getItemInMainHand();
        ItemStack off = player.getInventory().getItemInOffHand();
        ItemStack source = ItemFactory.regenSeconds(main) > 0 ? main
                : ItemFactory.regenSeconds(off) > 0 ? off : null;
        if (source == null) {
            return;
        }
        final int seconds = ItemFactory.regenSeconds(source);
        final ItemStack copy = source.clone();
        copy.setAmount(1);

        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!player.isOnline() || hasRegenItem(player)) {
                return;
            }
            plugin.getKitManager().giveOrStow(player, copy);
        }, seconds * 20L);
    }

    private boolean hasRegenItem(Player player) {
        for (ItemStack stack : player.getInventory().getContents()) {
            if (ItemFactory.regenSeconds(stack) > 0) {
                return true;
            }
        }
        for (ItemStack stack : player.getEnderChest().getContents()) {
            if (ItemFactory.regenSeconds(stack) > 0) {
                return true;
            }
        }
        return false;
    }
}
