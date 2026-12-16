package net.multitask.ffa;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Loads kits, applies/strips them (personal layouts, VIP variants) and handles ender-chest overflow. */
public final class KitManager {

    private static final List<PotionEffectType> BUFFS = List.of(
            PotionEffectType.STRENGTH, PotionEffectType.SPEED, PotionEffectType.FIRE_RESISTANCE);

    /** The concrete item list a player receives for a kit (base kit + VIP variant). */
    public record Resolved(Kit kit, String layoutKey, String roleId, String displayName,
                           List<Kit.Entry> entries, boolean infiniteBuffs) {
    }

    private final MultiTaskFFA plugin;
    private final ItemFactory items;
    private final Map<String, Kit> kits = new LinkedHashMap<>();
    private Kit current;

    public KitManager(MultiTaskFFA plugin, ItemFactory items) {
        this.plugin = plugin;
        this.items = items;
    }

    // ------------------------------------------------------------------ loading

    public void load() {
        String currentId = current == null ? null : current.getId();
        kits.clear();
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("kits");
        if (section == null) {
            plugin.getLogger().warning("config.yml has no 'kits' section.");
            current = null;
            return;
        }
        for (String id : section.getKeys(false)) {
            ConfigurationSection ks = section.getConfigurationSection(id);
            if (ks == null) {
                continue;
            }
            List<Kit.Entry> entries = new ArrayList<>();
            for (Map<?, ?> map : ks.getMapList("items")) {
                Object slotValue = map.get("slot");
                String slot = slotValue == null ? null : String.valueOf(slotValue);
                for (ItemStack stack : items.build(map, id)) {
                    entries.add(new Kit.Entry(slot, stack));
                }
            }
            kits.put(id, new Kit(
                    id,
                    ks.getString("name", id),
                    ks.getString("title-prefix", ""),
                    ks.getString("title-suffix", ""),
                    ks.getBoolean("enabled", true),
                    ks.getBoolean("infinite-buffs", true),
                    ks.getBoolean("replace-helmet-if-pumpkin", true),
                    entries));
        }
        current = currentId == null ? null : kits.get(currentId);
        plugin.getLogger().info("Loaded " + kits.size() + " kit(s).");
    }

    public List<Kit> enabled() {
        List<Kit> out = new ArrayList<>();
        for (Kit kit : kits.values()) {
            if (kit.isEnabled()) {
                out.add(kit);
            }
        }
        return out;
    }

    public Kit get(String id) {
        return id == null ? null : kits.get(id);
    }

    /** Case-insensitive lookup by id or display name. */
    public Kit find(String input) {
        if (input == null) {
            return null;
        }
        String wanted = input.toLowerCase(Locale.ROOT).trim();
        for (Kit kit : kits.values()) {
            if (kit.getId().equalsIgnoreCase(wanted)
                    || Text.plain(Text.parse(kit.getName())).equalsIgnoreCase(wanted)) {
                return kit;
            }
        }
        return null;
    }

    public Kit getCurrent() {
        return current;
    }

    public void setCurrent(Kit kit) {
        this.current = kit;
    }

    // ------------------------------------------------------------------ resolving

    /** Base kit entries plus the VIP variant of the player's role (if any). */
    public Resolved resolve(Player player, Kit kit) {
        VipKitManager.Variant variant = plugin.getVipKitManager().variantFor(player, kit);
        if (variant == null) {
            return new Resolved(kit, kit.getId() + "@base", null, kit.getName(), kit.getEntries(),
                    kit.isInfiniteBuffs());
        }
        List<Kit.Entry> entries = new ArrayList<>();
        if (!variant.replace()) {
            entries.addAll(kit.getEntries());
        }
        entries.addAll(variant.items());
        boolean buffs = variant.infiniteBuffs() == null ? kit.isInfiniteBuffs() : variant.infiniteBuffs();
        return new Resolved(kit, kit.getId() + "@" + variant.roleId(), variant.roleId(),
                kit.getName() + variant.nameSuffix(), entries, buffs);
    }

    static boolean isEquipSlot(String slot) {
        if (slot == null) {
            return false;
        }
        return switch (slot.toLowerCase(Locale.ROOT).trim()) {
            case "head", "helmet", "chest", "chestplate", "legs", "leggings", "feet", "boots", "offhand" -> true;
            default -> false;
        };
    }

    /**
     * Assigns an inventory slot (0-35) to every non-equipment entry. Order of priority: the player's personal
     * layout, the slot written in the config, then the first free slot (preferring slots not occupied by foreign
     * items). Returns -1 for entries that found no slot.
     *
     * @param occupied slots currently holding non-kit items (may be null)
     */
    public static int[] plan(List<Kit.Entry> entries, Map<Integer, Integer> layout, boolean[] occupied) {
        int[] result = new int[entries.size()];
        java.util.Arrays.fill(result, -1);
        boolean[] used = new boolean[36];

        for (int i = 0; i < entries.size(); i++) {
            Kit.Entry entry = entries.get(i);
            if (isEquipSlot(entry.slot())) {
                continue;
            }
            int wanted = layout.getOrDefault(i, -1);
            if (wanted < 0 && entry.slot() != null && !entry.slot().isBlank()) {
                wanted = ItemFactory.toInt(entry.slot(), -1);
            }
            if (wanted >= 0 && wanted < 36 && !used[wanted]) {
                result[i] = wanted;
                used[wanted] = true;
            }
        }
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < entries.size(); i++) {
                if (result[i] != -1 || isEquipSlot(entries.get(i).slot())) {
                    continue;
                }
                for (int s = 0; s < 36; s++) {
                    boolean foreign = pass == 0 && occupied != null && occupied[s];
                    if (!used[s] && !foreign) {
                        result[i] = s;
                        used[s] = true;
                        break;
                    }
                }
            }
        }
        return result;
    }

    // ------------------------------------------------------------------ applying

    /**
     * Strips old kit items, applies the kit (armor, offhand, personal layout) and the matching buffs.
     * A foreign/custom item standing in a slot the layout needs is moved to a free slot, otherwise it is
     * put into the player's ender chest (with a notice).
     */
    public void applyKit(Player player, Kit kit) {
        strip(player);
        clearInfiniteBuffs(player);

        Resolved resolved = resolve(player, kit);
        PlayerInventory inv = player.getInventory();
        List<ItemStack> displaced = new ArrayList<>();

        boolean[] occupied = new boolean[36];
        for (int i = 0; i < 36; i++) {
            occupied[i] = present(inv.getItem(i));
        }
        Map<Integer, Integer> layout = plugin.getLayoutManager().get(player.getUniqueId(), resolved.layoutKey());
        int[] slots = plan(resolved.entries(), layout, occupied);

        for (int i = 0; i < resolved.entries().size(); i++) {
            Kit.Entry entry = resolved.entries().get(i);
            ItemStack item = entry.item().clone();
            ItemFactory.tag(item, Keys.KIT_ITEM);
            String slot = entry.slot() == null ? "" : entry.slot().toLowerCase(Locale.ROOT).trim();

            switch (slot) {
                case "head", "helmet" -> {
                    ItemStack existing = inv.getHelmet();
                    if (present(existing)) {
                        // Crown rule: a carved pumpkin on the head is never replaced.
                        if (kit.isReplaceHelmetIfPumpkin() && existing.getType() == Material.CARVED_PUMPKIN) {
                            continue;
                        }
                        displaced.add(existing);
                    }
                    inv.setHelmet(item);
                }
                case "chest", "chestplate" -> {
                    ItemStack existing = inv.getChestplate();
                    if (present(existing)) {
                        displaced.add(existing);
                    }
                    inv.setChestplate(item);
                }
                case "legs", "leggings" -> {
                    ItemStack existing = inv.getLeggings();
                    if (present(existing)) {
                        displaced.add(existing);
                    }
                    inv.setLeggings(item);
                }
                case "feet", "boots" -> {
                    ItemStack existing = inv.getBoots();
                    if (present(existing)) {
                        displaced.add(existing);
                    }
                    inv.setBoots(item);
                }
                case "offhand" -> {
                    ItemStack existing = inv.getItemInOffHand();
                    if (present(existing)) {
                        displaced.add(existing);
                    }
                    inv.setItemInOffHand(item);
                }
                default -> {
                    int target = slots[i];
                    if (target < 0) {
                        displaced.add(item); // no slot left at all
                        continue;
                    }
                    ItemStack existing = inv.getItem(target);
                    if (present(existing)) {
                        displaced.add(existing);
                    }
                    inv.setItem(target, item);
                }
            }
        }

        for (ItemStack item : displaced) {
            giveOrStow(player, item);
        }

        if (resolved.infiniteBuffs()) {
            for (PotionEffectType type : BUFFS) {
                player.addPotionEffect(new PotionEffect(type, PotionEffect.INFINITE_DURATION, 0, false, false, true));
            }
        }
    }

    /** Applies whatever kit is currently active (join / respawn). */
    public void applyCurrent(Player player) {
        if (current != null) {
            applyKit(player, current);
        }
    }

    public void heal(Player player) {
        AttributeInstance max = player.getAttribute(Attribute.MAX_HEALTH);
        player.setHealth(max == null ? 20.0 : max.getValue());
        player.setFoodLevel(20);
        player.setSaturation(20f);
        player.setFireTicks(0);
    }

    // ------------------------------------------------------------------ stripping

    /** Removes every kit_item from inventory, armor, offhand, cursor and ender chest. */
    public void strip(Player player) {
        PlayerInventory inv = player.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            if (ItemFactory.isKit(inv.getItem(i))) {
                inv.setItem(i, null);
            }
        }
        if (ItemFactory.isKit(player.getItemOnCursor())) {
            player.setItemOnCursor(null);
        }
        Inventory ender = player.getEnderChest();
        for (int i = 0; i < ender.getSize(); i++) {
            if (ItemFactory.isKit(ender.getItem(i))) {
                ender.setItem(i, null);
            }
        }
    }

    public void clearInfiniteBuffs(Player player) {
        for (PotionEffectType type : BUFFS) {
            PotionEffect effect = player.getPotionEffect(type);
            if (effect != null && effect.getDuration() == PotionEffect.INFINITE_DURATION) {
                player.removePotionEffect(type);
            }
        }
    }

    // ------------------------------------------------------------------ overflow / ender chest

    /** Gives an item; whatever does not fit goes to the ender chest (then to the floor if that is full too). */
    public void giveOrStow(Player player, ItemStack item) {
        boolean stored = false;
        for (ItemStack rest : player.getInventory().addItem(item).values()) {
            stored |= stow(player, rest);
        }
        if (stored) {
            plugin.tellraw(player, "stowed");
        }
    }

    /** @return true when at least part of the stack ended up in the ender chest. */
    private boolean stow(Player player, ItemStack stack) {
        int before = stack.getAmount();
        int remaining = 0;
        List<ItemStack> leftovers = new ArrayList<>(player.getEnderChest().addItem(stack.clone()).values());
        for (ItemStack rest : leftovers) {
            remaining += rest.getAmount();
            player.getWorld().dropItemNaturally(player.getLocation(), rest);
        }
        return remaining < before;
    }

    public int freeSlots(Player player) {
        int free = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (!present(stack)) {
                free++;
            }
        }
        return free;
    }

    private static boolean present(ItemStack stack) {
        return stack != null && !stack.getType().isAir();
    }
}
