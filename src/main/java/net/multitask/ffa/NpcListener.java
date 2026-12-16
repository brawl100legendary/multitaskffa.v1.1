package net.multitask.ffa;

import io.papermc.paper.event.entity.EntityMoveEvent;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.vehicle.VehicleEntityCollisionEvent;
import org.bukkit.inventory.EquipmentSlot;

/** Keeps shop NPCs invulnerable, immovable and clickable. */
public final class NpcListener implements Listener {

    private static final long DEBOUNCE_MILLIS = 300L;

    private final NpcManager npcs;
    private final ShopManager shop;
    private final Map<UUID, Long> lastOpen = new HashMap<>();

    public NpcListener(NpcManager npcs, ShopManager shop) {
        this.npcs = npcs;
        this.shop = shop;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamage(EntityDamageEvent event) {
        if (npcs.isNpc(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        if (npcs.isNpc(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onVehicleCollision(VehicleEntityCollisionEvent event) {
        if (npcs.isNpc(event.getEntity())) {
            event.setCancelled(true);
            event.setCollisionCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMove(EntityMoveEvent event) {
        if (npcs.isNpc(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEntityEvent event) {
        handleInteract(event.getPlayer(), event.getRightClicked(), event.getHand(), event);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteractAt(PlayerInteractAtEntityEvent event) {
        handleInteract(event.getPlayer(), event.getRightClicked(), event.getHand(), event);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastOpen.remove(event.getPlayer().getUniqueId());
    }

    private void handleInteract(Player player, Entity clicked, EquipmentSlot hand, PlayerInteractEntityEvent event) {
        if (!npcs.isNpc(clicked)) {
            return;
        }
        event.setCancelled(true);
        if (hand != EquipmentSlot.HAND) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastOpen.get(player.getUniqueId());
        if (last != null && now - last < DEBOUNCE_MILLIS) {
            return;
        }
        lastOpen.put(player.getUniqueId(), now);
        shop.open(player);
    }
}
