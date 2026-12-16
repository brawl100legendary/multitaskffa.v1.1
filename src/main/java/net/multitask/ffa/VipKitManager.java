package net.multitask.ffa;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/**
 * Role specific kit variants from vip-kits.yml. Roles come from LuckPerms groups through the standard
 * {@code group.<name>} permission nodes (no LuckPerms API dependency needed); the permission node is configurable.
 */
public final class VipKitManager {

    /** A resolved variant of one base kit for one role. */
    public record Variant(String roleId, String nameSuffix, boolean replace, List<Kit.Entry> items,
                          Boolean infiniteBuffs) {
    }

    private record Role(String id, String permission, int priority, Map<String, Variant> variants) {
    }

    private final MultiTaskFFA plugin;
    private final ItemFactory items;
    private final List<Role> roles = new ArrayList<>();

    public VipKitManager(MultiTaskFFA plugin, ItemFactory items) {
        this.plugin = plugin;
        this.items = items;
    }

    public void load() {
        roles.clear();
        File file = new File(plugin.getDataFolder(), "vip-kits.yml");
        if (!file.exists()) {
            plugin.saveResource("vip-kits.yml", false);
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection section = yaml.getConfigurationSection("roles");
        if (section == null) {
            plugin.getLogger().info("vip-kits.yml has no 'roles' section - VIP kits disabled.");
            return;
        }
        for (String id : section.getKeys(false)) {
            ConfigurationSection rs = section.getConfigurationSection(id);
            if (rs == null || !rs.getBoolean("enabled", true)) {
                continue;
            }
            String permission = rs.getString("permission", "group." + id);
            int priority = rs.getInt("priority", 0);
            Map<String, Variant> variants = new HashMap<>();
            ConfigurationSection ks = rs.getConfigurationSection("kits");
            if (ks != null) {
                for (String kitId : ks.getKeys(false)) {
                    ConfigurationSection vs = ks.getConfigurationSection(kitId);
                    if (vs == null) {
                        continue;
                    }
                    boolean replace = vs.isList("items");
                    List<Kit.Entry> entries = new ArrayList<>();
                    for (Map<?, ?> map : vs.getMapList(replace ? "items" : "extra-items")) {
                        Object slotValue = map.get("slot");
                        String slot = slotValue == null ? null : String.valueOf(slotValue);
                        for (var stack : items.build(map, kitId + ":" + id)) {
                            entries.add(new Kit.Entry(slot, stack));
                        }
                    }
                    Boolean buffs = vs.isSet("infinite-buffs") ? vs.getBoolean("infinite-buffs") : null;
                    variants.put(kitId, new Variant(id, vs.getString("name-suffix", ""), replace, entries, buffs));
                }
            }
            roles.add(new Role(id, permission, priority, variants));
        }
        roles.sort(Comparator.comparingInt(Role::priority).reversed());
        plugin.getLogger().info("Loaded " + roles.size() + " VIP role(s).");
    }

    /** Id of the highest-priority role the player has, or null. */
    public String roleOf(Player player) {
        for (Role role : roles) {
            if (player.hasPermission(role.permission())) {
                return role.id();
            }
        }
        return null;
    }

    /** Variant of {@code kit} for the player's highest role (own entry, else the role's "default"), or null. */
    public Variant variantFor(Player player, Kit kit) {
        for (Role role : roles) {
            if (!player.hasPermission(role.permission())) {
                continue;
            }
            Variant variant = role.variants().get(kit.getId());
            if (variant == null) {
                variant = role.variants().get("default");
            }
            if (variant != null) {
                return variant;
            }
        }
        return null;
    }
}
