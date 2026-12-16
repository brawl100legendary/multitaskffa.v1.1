package net.multitask.ffa;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * /shop GUI: loads entries from config.yml and handles purchases.
 *
 * <p>Entry types: a plain item (built by {@link ItemFactory}), an external item given by a console
 * {@code command} (LegendaryTnt, DemoraLegendaryWeapons, ... - anything the command puts into the inventory is
 * tagged persistent automatically) and {@code special: mahoraga} (the Mahoraga summon item).
 */
public final class ShopManager implements Listener {

    /** Marker holder so we can recognise our own inventory. */
    public static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private record Entry(String id, int slot, int price, List<ItemStack> items, ItemStack icon, String command,
                         int cooldownSeconds) {
    }

    private final MultiTaskFFA plugin;
    private final ItemFactory itemFactory;
    private final CoinManager coins;
    private final KitManager kits;
    private final Map<Integer, Entry> bySlot = new LinkedHashMap<>();
    /** entry id -> (player -> time of the last purchase). */
    private final Map<String, Map<UUID, Long>> purchaseTimes = new HashMap<>();

    private String title = "&6Shop";
    private int rows = 6;
    private boolean filler = true;
    private String balanceName = "&6{balance}";

    public ShopManager(MultiTaskFFA plugin, ItemFactory itemFactory, CoinManager coins, KitManager kits) {
        this.plugin = plugin;
        this.itemFactory = itemFactory;
        this.coins = coins;
        this.kits = kits;
    }

    // ------------------------------------------------------------------ loading

    public void load() {
        bySlot.clear();
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("shop");
        if (section == null) {
            plugin.getLogger().warning("config.yml has no 'shop' section.");
            return;
        }
        title = section.getString("title", "&6Shop");
        rows = Math.max(2, Math.min(6, section.getInt("rows", 6)));
        filler = section.getBoolean("filler", true);
        balanceName = section.getString("balance-name", "&6{balance}");
        List<String> priceLore = section.getStringList("price-lore");
        int lastItemSlot = (rows - 1) * 9; // the bottom row is reserved for the balance item

        int auto = 10;
        for (Map<?, ?> map : section.getMapList("items")) {
            String id = String.valueOf(map.get("id"));
            if (!ItemFactory.toBool(map.get("enabled"), true)) {
                continue;
            }
            String required = ItemFactory.str(map, "requires-plugin");
            if (required != null && !required.isBlank() && !Bukkit.getPluginManager().isPluginEnabled(required)) {
                plugin.getLogger().info("Shop item '" + id + "' hidden: plugin " + required + " is not enabled.");
                continue;
            }
            int price = Math.max(0, ItemFactory.toInt(map.get("price"), 0));

            int slot;
            if (map.get("slot") == null) {
                while (auto % 9 == 0 || auto % 9 == 8) {
                    auto++;
                }
                slot = auto++;
            } else {
                slot = ItemFactory.toInt(map.get("slot"), 0);
            }
            if (slot < 0 || slot >= lastItemSlot) {
                plugin.getLogger().warning("Shop item '" + id + "' has no free slot (" + slot
                        + ") - raise shop.rows or set 'slot'. Skipped.");
                continue;
            }

            List<ItemStack> built;
            String special = ItemFactory.str(map, "special");
            if ("mahoraga".equalsIgnoreCase(special)) {
                built = new ArrayList<>();
                ItemStack summon = plugin.getMahoragaManager().createSummonItem();
                built.add(summon);
            } else {
                built = itemFactory.build(map, id);
            }
            if (built.isEmpty()) {
                plugin.getLogger().warning("Shop item '" + id + "' produced no item, skipped.");
                continue;
            }
            String command = ItemFactory.str(map, "command");

            ItemStack icon = built.get(0).clone();
            ItemMeta meta = icon.getItemMeta();
            List<Component> lore = new ArrayList<>();
            List<Component> existing = meta.lore();
            if (existing != null) {
                lore.addAll(existing);
            }
            for (String line : priceLore) {
                lore.add(Text.item(Text.replace(line, "price", Text.number(price))));
            }
            meta.lore(lore);
            icon.setItemMeta(meta);

            bySlot.put(slot, new Entry(id, slot, price, built, icon, command,
                    Math.max(0, ItemFactory.toInt(map.get("cooldown-seconds"), 0))));
        }
        plugin.getLogger().info("Loaded " + bySlot.size() + " shop item(s).");
    }

    // ------------------------------------------------------------------ GUI

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inventory = Bukkit.createInventory(holder, rows * 9, Text.parse(title));
        holder.inventory = inventory;

        if (filler) {
            ItemStack pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
            pane.editMeta(meta -> meta.displayName(Component.space()));
            for (int i = 0; i < inventory.getSize(); i++) {
                inventory.setItem(i, pane);
            }
        }
        for (Entry entry : bySlot.values()) {
            inventory.setItem(entry.slot(), entry.icon().clone());
        }
        inventory.setItem(balanceSlot(), balanceItem(player));
        player.openInventory(inventory);
    }

    private int balanceSlot() {
        return (rows - 1) * 9 + 4;
    }

    private ItemStack balanceItem(Player player) {
        ItemStack item = new ItemStack(Material.GOLD_INGOT);
        String name = Text.replace(balanceName, "balance", Text.number(coins.get(player.getUniqueId())));
        item.editMeta(meta -> meta.displayName(Text.item(name)));
        return item;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }
        Entry entry = bySlot.get(event.getSlot());
        if (entry != null) {
            buy(player, entry);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------ purchase

    private void buy(Player player, Entry entry) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();

        if (entry.cooldownSeconds() > 0) {
            Long last = purchaseTimes.getOrDefault(entry.id(), Map.of()).get(id);
            if (last != null && now - last < entry.cooldownSeconds() * 1000L) {
                long left = (entry.cooldownSeconds() * 1000L - (now - last) + 999) / 1000;
                player.sendMessage(plugin.msg("shop-cooldown", "seconds", String.valueOf(left)));
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
                return;
            }
        }
        boolean byCommand = entry.command() != null && !entry.command().isBlank();
        if (byCommand && kits.freeSlots(player) < 1) {
            player.sendMessage(plugin.msg("inventory-full"));
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
            return;
        }
        if (!coins.take(id, entry.price())) {
            player.sendMessage(plugin.msg("not-enough-coins",
                    "price", Text.number(entry.price()),
                    "balance", Text.number(coins.get(id))));
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
            return;
        }

        if (byCommand) {
            giveByCommand(player, entry.command().replace("{player}", player.getName()));
        } else {
            for (ItemStack proto : entry.items()) {
                ItemStack give = proto.clone();
                ItemFactory.tag(give, Keys.PERSISTENT_ITEM);
                kits.giveOrStow(player, give);
            }
        }
        if (entry.cooldownSeconds() > 0) {
            purchaseTimes.computeIfAbsent(entry.id(), k -> new HashMap<>()).put(id, now);
        }

        ItemMeta meta = entry.items().get(0).getItemMeta();
        Component displayName = meta.displayName();
        String itemName = displayName != null
                ? Text.plain(displayName)
                : entry.items().get(0).getType().name().toLowerCase().replace('_', ' ');
        player.sendMessage(plugin.msg("purchased", "item", itemName, "price", Text.number(entry.price())));
        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1f);

        Inventory top = player.getOpenInventory().getTopInventory();
        if (top.getHolder() instanceof Holder) {
            top.setItem(balanceSlot(), balanceItem(player));
        }
    }

    /**
     * Runs a console command that puts an item into the buyer's inventory and tags everything that appeared
     * as persistent, so it survives kit rotations like any other shop item.
     */
    private void giveByCommand(Player player, String command) {
        PlayerInventory inv = player.getInventory();
        ItemStack[] before = new ItemStack[inv.getSize()];
        for (int i = 0; i < before.length; i++) {
            ItemStack stack = inv.getItem(i);
            before[i] = stack == null ? null : stack.clone();
        }

        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);

        for (int i = 0; i < before.length; i++) {
            ItemStack now = inv.getItem(i);
            if (now == null || now.getType().isAir() || ItemFactory.isKit(now)) {
                continue;
            }
            ItemStack old = before[i];
            boolean changed = old == null || !old.isSimilar(now) || now.getAmount() > old.getAmount();
            if (changed) {
                ItemStack tagged = now.clone();
                ItemFactory.tag(tagged, Keys.PERSISTENT_ITEM);
                inv.setItem(i, tagged);
            }
        }
    }
}
