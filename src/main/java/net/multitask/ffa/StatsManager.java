package net.multitask.ffa;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/** Kills, deaths and play time (stats.yml) plus the data behind /leaderboard. */
public final class StatsManager {

    public enum Type {
        KILL, COIN, PLAYTIME, DEATH;

        public static Type parse(String input) {
            if (input == null) {
                return null;
            }
            return switch (input.toLowerCase(Locale.ROOT)) {
                case "kill", "kills" -> KILL;
                case "coin", "coins" -> COIN;
                case "playtime", "time" -> PLAYTIME;
                case "death", "deaths" -> DEATH;
                default -> null;
            };
        }

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public record Row(UUID uuid, String name, long value) {
    }

    private static final class Data {
        String name = "?";
        int kills;
        int deaths;
        long playtimeSeconds;
    }

    private final MultiTaskFFA plugin;
    private final Map<UUID, Data> data = new HashMap<>();
    private final Map<UUID, Long> sessionStart = new HashMap<>();
    private File file;
    private boolean dirty;

    public StatsManager(MultiTaskFFA plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ persistence

    public void load() {
        file = new File(plugin.getDataFolder(), "stats.yml");
        data.clear();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection players = yaml.getConfigurationSection("players");
        if (players == null) {
            return;
        }
        for (String key : players.getKeys(false)) {
            ConfigurationSection s = players.getConfigurationSection(key);
            if (s == null) {
                continue;
            }
            try {
                UUID uuid = UUID.fromString(key);
                Data d = new Data();
                d.name = s.getString("name", "?");
                d.kills = Math.max(0, s.getInt("kills"));
                d.deaths = Math.max(0, s.getInt("deaths"));
                d.playtimeSeconds = Math.max(0L, s.getLong("playtime"));
                data.put(uuid, d);
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("Ignoring invalid UUID in stats.yml: " + key);
            }
        }
    }

    public void save() {
        commitSessions();
        if (!dirty || file == null) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, Data> entry : data.entrySet()) {
            String base = "players." + entry.getKey();
            Data d = entry.getValue();
            yaml.set(base + ".name", d.name);
            yaml.set(base + ".kills", d.kills);
            yaml.set(base + ".deaths", d.deaths);
            yaml.set(base + ".playtime", d.playtimeSeconds);
        }
        try {
            plugin.getDataFolder().mkdirs();
            yaml.save(file);
            dirty = false;
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save stats.yml: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ sessions

    public void onJoin(Player player) {
        Data d = data.computeIfAbsent(player.getUniqueId(), k -> new Data());
        d.name = player.getName();
        sessionStart.put(player.getUniqueId(), System.currentTimeMillis());
        dirty = true;
    }

    public void onQuit(Player player) {
        commit(player.getUniqueId());
        sessionStart.remove(player.getUniqueId());
    }

    /** Moves the running session time into the stored play time (keeps the session open). */
    private void commit(UUID uuid) {
        Long start = sessionStart.get(uuid);
        if (start == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Data d = data.computeIfAbsent(uuid, k -> new Data());
        d.playtimeSeconds += Math.max(0L, (now - start) / 1000L);
        sessionStart.put(uuid, now);
        dirty = true;
    }

    private void commitSessions() {
        for (UUID uuid : new ArrayList<>(sessionStart.keySet())) {
            commit(uuid);
        }
    }

    // ------------------------------------------------------------------ counters

    public void addKill(Player player) {
        Data d = data.computeIfAbsent(player.getUniqueId(), k -> new Data());
        d.name = player.getName();
        d.kills++;
        dirty = true;
    }

    public void addDeath(Player player) {
        Data d = data.computeIfAbsent(player.getUniqueId(), k -> new Data());
        d.name = player.getName();
        d.deaths++;
        dirty = true;
    }

    public long value(UUID uuid, Type type) {
        Data d = data.get(uuid);
        return switch (type) {
            case KILL -> d == null ? 0 : d.kills;
            case DEATH -> d == null ? 0 : d.deaths;
            case COIN -> plugin.getCoinManager().get(uuid);
            case PLAYTIME -> {
                long base = d == null ? 0 : d.playtimeSeconds;
                Long start = sessionStart.get(uuid);
                yield base + (start == null ? 0 : Math.max(0L, (System.currentTimeMillis() - start) / 1000L));
            }
        };
    }

    // ------------------------------------------------------------------ leaderboard

    public List<Row> top(Type type, int limit) {
        Map<UUID, Boolean> ids = new HashMap<>();
        data.keySet().forEach(id -> ids.put(id, true));
        if (type == Type.COIN) {
            plugin.getCoinManager().snapshot().keySet().forEach(id -> ids.put(id, true));
        }
        List<Row> rows = new ArrayList<>();
        for (UUID id : ids.keySet()) {
            long v = value(id, type);
            if (v > 0) {
                rows.add(new Row(id, nameOf(id), v));
            }
        }
        rows.sort(Comparator.comparingLong(Row::value).reversed());
        return rows.size() > limit ? new ArrayList<>(rows.subList(0, limit)) : rows;
    }

    public String nameOf(UUID uuid) {
        Data d = data.get(uuid);
        if (d != null && d.name != null && !d.name.equals("?")) {
            return d.name;
        }
        OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
        return offline.getName() == null ? uuid.toString().substring(0, 8) : offline.getName();
    }

    /** Formats a leaderboard value for display. */
    public static String format(Type type, long value) {
        return type == Type.PLAYTIME ? Text.duration(value) : Text.number(value);
    }
}
