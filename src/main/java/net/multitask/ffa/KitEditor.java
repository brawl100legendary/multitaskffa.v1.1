package net.multitask.ffa;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * /kit edit - personal layout editor. The top GUI mirrors the player's inventory (rows 1-3 = storage, row 4 =
 * hotbar). Items are display copies, so nothing can be duplicated or lost; on close the positions are stored
 * per player UUID and kit.
 */
public final class KitEditor implements Listener {

    private static final int RESET_SLOT = 45;
    private static final int SAVE_SLOT = 49;
    private static final int INFO_SLOT = 53;

    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private KitManager.Resolved resolved;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final MultiTaskFFA plugin;

    public KitEditor(MultiTaskFFA plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ slot mapping

    /** Player inventory slot (0-35) -> GUI slot. Storage 9-35 -> 0-26, hotbar 0-8 -> 27-35. */
    private static int toGui(int invSlot) {
        return invSlot >= 9 ? invSlot - 9 : invSlot + 27;
    }

    /** GUI slot (0-35) -> player inventory slot. */
    private static int toInv(int guiSlot) {
        return guiSlot < 27 ? guiSlot + 9 : guiSlot - 27;
    }

    // ------------------------------------------------------------------ opening

    public void open(Player player, Kit kit) {
        KitManager.Resolved resolved = plugin.getKitManager().resolve(player, kit);
        Holder holder = new Holder();
        holder.resolved = resolved;
        Inventory inventory = Bukkit.createInventory(holder, 54,
                Text.parse(plugin.getConfig().getString("kit-edit.title", "&8Kit: {kit}")
                        .replace("{kit}", resolved.displayName())));
        holder.inventory = inventory;
        fill(player, holder, false);
        player.openInventory(inventory);
    }

    private void fill(Player player, Holder holder, boolean ignoreSaved) {
        Inventory inventory = holder.inventory;
        inventory.clear();

        ItemStack pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        pane.editMeta(meta -> meta.displayName(Component.space()));
        for (int i = 36; i < 54; i++) {
            inventory.setItem(i, pane);
        }

        List<Kit.Entry> entries = holder.resolved.entries();
        Map<Integer, Integer> layout = ignoreSaved ? Map.of()
                : plugin.getLayoutManager().get(player.getUniqueId(), holder.resolved.layoutKey());
        int[] slots = KitManager.plan(entries, layout, null);

        int equipGui = 37;
        for (int i = 0; i < entries.size(); i++) {
            ItemStack display = entries.get(i).item().clone();
            ItemFactory.tagInt(display, Keys.KIT_ENTRY, i);
            if (KitManager.isEquipSlot(entries.get(i).slot())) {
                // armor/offhand are fixed - shown for information only
                if (equipGui < 45) {
                    inventory.setItem(equipGui++, display);
                }
            } else if (slots[i] >= 0) {
                inventory.setItem(toGui(slots[i]), display);
            }
        }

        inventory.setItem(RESET_SLOT, button(Material.BARRIER, "kit-edit.reset-name", "&cСбросить раскладку"));
        inventory.setItem(SAVE_SLOT, button(Material.LIME_DYE, "kit-edit.save-name", "&aСохранить и закрыть"));
        inventory.setItem(INFO_SLOT, button(Material.PAPER, "kit-edit.info-name",
                "&eПеретаскивайте предметы (ЛКМ). Раскладка применится при следующей выдаче кита."));
    }

    private ItemStack button(Material material, String configKey, String fallback) {
        ItemStack item = new ItemStack(material);
        String name = plugin.getConfig().getString(configKey, fallback);
        item.editMeta(meta -> meta.displayName(Text.item(name)));
        return item;
    }

    // ------------------------------------------------------------------ interaction

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory clicked = event.getClickedInventory();
        if (clicked == null || !clicked.equals(event.getView().getTopInventory())) {
            return;
        }
        int slot = event.getSlot();
        if (event.getClick() != ClickType.LEFT) {
            return;
        }
        if (slot == SAVE_SLOT) {
            player.closeInventory();
            return;
        }
        if (slot == RESET_SLOT) {
            plugin.getLayoutManager().reset(player.getUniqueId(), holder.resolved.layoutKey());
            player.setItemOnCursor(null);
            fill(player, holder, true);
            plugin.send(player, "kit-edit-reset");
            return;
        }
        if (slot >= 0 && slot < 36) {
            // plain pick-up / place / swap inside the storage area
            event.setCancelled(false);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        Inventory top = event.getInventory();

        // The cursor only ever holds a display copy: put it back into a free GUI slot, never into the player.
        ItemStack cursor = player.getItemOnCursor();
        if (ItemFactory.entryIndex(cursor) >= 0) {
            for (int i = 0; i < 36; i++) {
                ItemStack at = top.getItem(i);
                if (at == null || at.getType().isAir()) {
                    top.setItem(i, cursor.clone());
                    break;
                }
            }
        }
        player.setItemOnCursor(null);

        Map<Integer, Integer> layout = new HashMap<>();
        for (int gui = 0; gui < 36; gui++) {
            int index = ItemFactory.entryIndex(top.getItem(gui));
            if (index >= 0) {
                layout.put(index, toInv(gui));
            }
        }
        // entries that were not placed (e.g. lost cursor) keep their planned default
        List<Kit.Entry> entries = holder.resolved.entries();
        List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            if (!KitManager.isEquipSlot(entries.get(i).slot()) && !layout.containsKey(i)) {
                missing.add(i);
            }
        }
        if (!missing.isEmpty()) {
            boolean[] taken = new boolean[36];
            layout.values().forEach(v -> taken[v] = true);
            for (int index : missing) {
                for (int s = 0; s < 36; s++) {
                    if (!taken[s]) {
                        taken[s] = true;
                        layout.put(index, s);
                        break;
                    }
                }
            }
        }
        plugin.getLayoutManager().set(player.getUniqueId(), holder.resolved.layoutKey(), layout);
        plugin.send(player, "kit-edit-saved", "kit", holder.resolved.displayName());
    }
}
