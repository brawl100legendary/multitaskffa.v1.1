package net.multitask.ffa;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Personal kit layouts (layouts.yml): player UUID + kit key -> (entry index -> inventory slot). */
public final class LayoutManager {

    private final MultiTaskFFA plugin;
    private final Map<UUID, Map<String, Map<Integer, Integer>>> layouts = new HashMap<>();
    private File file;
    private boolean dirty;

    public LayoutManager(MultiTaskFFA plugin) {
        this.plugin = plugin;
    }

    public void load() {
        file = new File(plugin.getDataFolder(), "layouts.yml");
        layouts.clear();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection players = yaml.getConfigurationSection("players");
        if (players == null) {
            return;
        }
        for (String uuidKey : players.getKeys(false)) {
            ConfigurationSection kits = players.getConfigurationSection(uuidKey);
            if (kits == null) {
                continue;
            }
            UUID uuid;
            try {
                uuid = UUID.fromString(uuidKey);
            } catch (IllegalArgumentException ex) {
                continue;
            }
            Map<String, Map<Integer, Integer>> perKit = new HashMap<>();
            for (String kitKey : kits.getKeys(false)) {
                ConfigurationSection slots = kits.getConfigurationSection(kitKey);
                if (slots == null) {
                    continue;
                }
                Map<Integer, Integer> map = new HashMap<>();
                for (String index : slots.getKeys(false)) {
                    try {
                        map.put(Integer.parseInt(index), slots.getInt(index));
                    } catch (NumberFormatException ignored) {
                        // skip broken entry
                    }
                }
                perKit.put(kitKey.replace('#', '.'), map);
            }
            layouts.put(uuid, perKit);
        }
    }

    public void save() {
        if (!dirty || file == null) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, Map<String, Map<Integer, Integer>>> player : layouts.entrySet()) {
            for (Map.Entry<String, Map<Integer, Integer>> kit : player.getValue().entrySet()) {
                // '.' is the YAML path separator, kit keys use '@' but we escape '.' defensively
                String kitKey = kit.getKey().replace('.', '#');
                for (Map.Entry<Integer, Integer> slot : kit.getValue().entrySet()) {
                    yaml.set("players." + player.getKey() + "." + kitKey + "." + slot.getKey(), slot.getValue());
                }
            }
        }
        try {
            plugin.getDataFolder().mkdirs();
            yaml.save(file);
            dirty = false;
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save layouts.yml: " + ex.getMessage());
        }
    }

    public Map<Integer, Integer> get(UUID uuid, String kitKey) {
        Map<String, Map<Integer, Integer>> perKit = layouts.get(uuid);
        if (perKit == null) {
            return Map.of();
        }
        Map<Integer, Integer> map = perKit.get(kitKey);
        return map == null ? Map.of() : map;
    }

    public void set(UUID uuid, String kitKey, Map<Integer, Integer> layout) {
        layouts.computeIfAbsent(uuid, k -> new HashMap<>()).put(kitKey, new HashMap<>(layout));
        dirty = true;
    }

    public void reset(UUID uuid, String kitKey) {
        Map<String, Map<Integer, Integer>> perKit = layouts.get(uuid);
        if (perKit != null && perKit.remove(kitKey) != null) {
            dirty = true;
        }
    }
}
