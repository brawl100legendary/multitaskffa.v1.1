package net.multitask.ffa;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionType;

/** Builds ItemStacks from config maps and handles PDC tagging / custom_model_data. */
public final class ItemFactory {

    private final MultiTaskFFA plugin;

    public ItemFactory(MultiTaskFFA plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ building

    public List<ItemStack> build(Map<?, ?> spec) {
        return build(spec, null);
    }

    /**
     * Builds the (possibly multiple, when split by max stack size) stacks described by a config map.
     *
     * @param defaultMarker PDC marker written when the entry has no own {@code marker} key (kit id / shop id)
     */
    public List<ItemStack> build(Map<?, ?> spec, String defaultMarker) {
        List<ItemStack> out = new ArrayList<>();
        Material material = resolveMaterial(spec);
        if (material == null) {
            return out;
        }
        ItemStack proto = new ItemStack(material);

        Object enchants = spec.get("enchants");
        if (enchants instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> en : map.entrySet()) {
                Enchantment enchantment = enchant(String.valueOf(en.getKey()));
                if (enchantment == null) {
                    plugin.getLogger().warning("Unknown enchantment '" + en.getKey() + "' on " + material);
                    continue;
                }
                proto.addUnsafeEnchantment(enchantment, Math.max(1, toInt(en.getValue(), 1)));
            }
        }

        final String name = str(spec, "name");
        final List<String> lore = strList(spec.get("lore"));
        final boolean unbreakable = toBool(spec.get("unbreakable"), false);
        final int durability = toInt(spec.get("durability"), -1);
        final int maxDurability = material.getMaxDurability();
        final String legendary = str(spec, "legendary");
        final boolean flaming = toBool(spec.get("flaming"), false);
        final int regen = toInt(spec.get("regen-seconds"), 0);
        final String potion = str(spec, "potion");
        final int fireworkPower = toInt(spec.get("firework-power"), 0);
        final boolean noDrop = toBool(spec.get("no-drop"), false);
        final String itemModel = str(spec, "item-model");
        final String markerValue = str(spec, "marker") != null ? str(spec, "marker") : defaultMarker;
        final int cmd = spec.get("custom-model-data") != null
                ? toInt(spec.get("custom-model-data"), 0)
                : defaultModelData(material);

        proto.editMeta(meta -> {
            if (name != null) {
                meta.displayName(Text.item(name));
            }
            if (!lore.isEmpty()) {
                List<Component> lines = new ArrayList<>();
                for (String line : lore) {
                    lines.add(Text.item(line));
                }
                meta.lore(lines);
            }
            if (unbreakable) {
                meta.setUnbreakable(true);
            }
            if (durability > 0 && maxDurability > 0 && meta instanceof Damageable damageable) {
                damageable.setDamage(Math.max(0, maxDurability - durability));
            }
            if (potion != null && meta instanceof PotionMeta potionMeta) {
                PotionType type = potionType(potion);
                if (type == null) {
                    plugin.getLogger().warning("Unknown potion type '" + potion + "' on " + material);
                } else {
                    potionMeta.setBasePotionType(type);
                }
            }
            if (fireworkPower > 0 && meta instanceof FireworkMeta fireworkMeta) {
                fireworkMeta.setPower(Math.min(127, fireworkPower));
            }
            applyModel(meta, cmd, itemModel);
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (legendary != null) {
                pdc.set(Keys.LEGENDARY, PersistentDataType.STRING, legendary);
            }
            if (flaming) {
                pdc.set(Keys.FLAMING, PersistentDataType.BYTE, (byte) 1);
            }
            if (regen > 0) {
                pdc.set(Keys.REGEN_SECONDS, PersistentDataType.INTEGER, regen);
            }
            if (noDrop) {
                pdc.set(Keys.NO_DROP, PersistentDataType.BYTE, (byte) 1);
            }
            if (markerValue != null && !markerValue.isBlank()) {
                pdc.set(Keys.MARKER, PersistentDataType.STRING, markerValue);
            }
        });

        int max = Math.max(1, proto.getMaxStackSize());
        int total;
        Object stacks = spec.get("stacks");
        if (stacks != null) {
            total = Math.max(1, toInt(stacks, 1)) * max;
        } else {
            Object amount = spec.get("amount");
            if (amount == null) {
                total = 1;
            } else if ("max".equalsIgnoreCase(String.valueOf(amount))) {
                total = max;
            } else {
                total = Math.max(1, toInt(amount, 1));
            }
        }
        while (total > 0) {
            ItemStack copy = proto.clone();
            copy.setAmount(Math.min(total, max));
            out.add(copy);
            total -= copy.getAmount();
        }
        return out;
    }

    private Material resolveMaterial(Map<?, ?> spec) {
        String name = str(spec, "material");
        Material material = name == null ? null : Material.matchMaterial(name);
        if (material == null) {
            String fallback = str(spec, "fallback-material");
            if (fallback != null) {
                material = Material.matchMaterial(fallback);
                if (material != null) {
                    plugin.getLogger().warning("Material '" + name + "' not available, using fallback " + material);
                }
            }
        }
        if (material == null || material.isAir() || !material.isItem()) {
            plugin.getLogger().warning("Invalid item material '" + name + "' in config, entry skipped.");
            return null;
        }
        return material;
    }

    /** Value of config 'custom-model-data.<MATERIAL>' (0 = none). */
    private int defaultModelData(Material material) {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("custom-model-data");
        return section == null ? 0 : section.getInt(material.name(), 0);
    }

    /** Applies custom_model_data (float #0) and the optional item_model to the meta. */
    public static void applyModel(ItemMeta meta, int customModelData, String itemModel) {
        if (customModelData > 0) {
            CustomModelDataComponent component = meta.getCustomModelDataComponent();
            component.setFloats(List.of((float) customModelData));
            meta.setCustomModelDataComponent(component);
        }
        if (itemModel != null && !itemModel.isBlank()) {
            NamespacedKey key = NamespacedKey.fromString(itemModel.trim().toLowerCase(Locale.ROOT));
            if (key != null) {
                meta.setItemModel(key);
            }
        }
    }

    /** Safe registry lookup for an enchantment ("sharpness" or "minecraft:sharpness"). */
    public static Enchantment enchant(String name) {
        if (name == null) {
            return null;
        }
        String key = name.toLowerCase(Locale.ROOT).trim();
        if (key.startsWith("minecraft:")) {
            key = key.substring("minecraft:".length());
        }
        try {
            return Registry.ENCHANTMENT.get(NamespacedKey.minecraft(key));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** Safe registry lookup for a potion type ("strong_healing" or "minecraft:strong_healing"). */
    public static PotionType potionType(String name) {
        if (name == null) {
            return null;
        }
        String key = name.toLowerCase(Locale.ROOT).trim();
        if (key.startsWith("minecraft:")) {
            key = key.substring("minecraft:".length());
        }
        try {
            return Registry.POTION.get(NamespacedKey.minecraft(key));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    // ------------------------------------------------------------------ tagging

    public static void tag(ItemStack item, NamespacedKey key) {
        if (item == null || item.getType().isAir()) {
            return;
        }
        item.editMeta(meta -> meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1));
    }

    public static void tagInt(ItemStack item, NamespacedKey key, int value) {
        if (item == null || item.getType().isAir()) {
            return;
        }
        item.editMeta(meta -> meta.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, value));
    }

    public static boolean has(ItemStack item, NamespacedKey key) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return false;
        }
        return item.getItemMeta().getPersistentDataContainer().has(key, PersistentDataType.BYTE);
    }

    public static boolean isKit(ItemStack item) {
        return has(item, Keys.KIT_ITEM);
    }

    public static boolean isPersistent(ItemStack item) {
        return has(item, Keys.PERSISTENT_ITEM);
    }

    public static boolean isNoDrop(ItemStack item) {
        return has(item, Keys.NO_DROP);
    }

    public static boolean isFlaming(ItemStack item) {
        return has(item, Keys.FLAMING);
    }

    public static boolean isMahoragaSummon(ItemStack item) {
        return has(item, Keys.MAHORAGA_SUMMON);
    }

    /** Index stored by {@link #tagInt} under KIT_ENTRY, or -1. */
    public static int entryIndex(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return -1;
        }
        Integer value = item.getItemMeta().getPersistentDataContainer()
                .get(Keys.KIT_ENTRY, PersistentDataType.INTEGER);
        return value == null ? -1 : value;
    }

    /** Seconds until a placed copy of this item is handed back, or 0 when it does not regenerate. */
    public static int regenSeconds(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return 0;
        }
        Integer value = item.getItemMeta().getPersistentDataContainer()
                .get(Keys.REGEN_SECONDS, PersistentDataType.INTEGER);
        return value == null ? 0 : value;
    }

    // ------------------------------------------------------------------ small parsing helpers

    public static String str(Map<?, ?> map, String key) {
        Object value = map.get(key);
        return value == null ? null : String.valueOf(value);
    }

    public static List<String> strList(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof Collection<?> collection) {
            for (Object o : collection) {
                out.add(String.valueOf(o));
            }
        }
        return out;
    }

    public static int toInt(Object value, int def) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                // fall through to default
            }
        }
        return def;
    }

    public static boolean toBool(Object value, boolean def) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value != null) {
            return Boolean.parseBoolean(String.valueOf(value).trim());
        }
        return def;
    }
}
