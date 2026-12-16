package net.multitask.ffa;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/**
 * Coin balances (persisted in coins.yml), the killer -> victim reward cooldown, self-kill protection
 * and the "N different targets" bonus.
 */
public final class CoinManager {

    /** Result of a kill reward attempt. */
    public record Reward(int coins, int bonus) {
        public static final Reward NONE = new Reward(0, 0);

        public int total() {
            return coins + bonus;
        }
    }

    private record Rewarded(UUID victim, long time) {
    }

    private final MultiTaskFFA plugin;
    private final Map<UUID, Integer> balances = new HashMap<>();
    /** killer -> (victim -> last reward time in millis). */
    private final Map<UUID, Map<UUID, Long>> killCooldowns = new HashMap<>();
    /** killer -> recent rewarded kills (for the distinct-target bonus). */
    private final Map<UUID, Deque<Rewarded>> recentTargets = new HashMap<>();
    private File file;
    private boolean dirty;

    public CoinManager(MultiTaskFFA plugin) {
        this.plugin = plugin;
    }

    public void load() {
        file = new File(plugin.getDataFolder(), "coins.yml");
        balances.clear();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection section = yaml.getConfigurationSection("balances");
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            try {
                balances.put(UUID.fromString(key), Math.max(0, section.getInt(key)));
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("Ignoring invalid UUID in coins.yml: " + key);
            }
        }
    }

    public void save() {
        if (!dirty || file == null) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, Integer> entry : balances.entrySet()) {
            yaml.set("balances." + entry.getKey(), entry.getValue());
        }
        try {
            plugin.getDataFolder().mkdirs();
            yaml.save(file);
            dirty = false;
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save coins.yml: " + ex.getMessage());
        }
        cleanupCooldowns();
    }

    public int get(UUID uuid) {
        return balances.getOrDefault(uuid, 0);
    }

    /** Copy of every known balance (used by the leaderboard). */
    public Map<UUID, Integer> snapshot() {
        return new HashMap<>(balances);
    }

    public void set(UUID uuid, int amount) {
        balances.put(uuid, Math.max(0, amount));
        dirty = true;
    }

    public void add(UUID uuid, int amount) {
        set(uuid, (int) Math.min(Integer.MAX_VALUE, (long) get(uuid) + amount));
    }

    /** Takes coins if the balance is high enough; returns false (and changes nothing) otherwise. */
    public boolean take(UUID uuid, int amount) {
        int balance = get(uuid);
        if (balance < amount) {
            return false;
        }
        set(uuid, balance - amount);
        return true;
    }

    /**
     * Awards the kill reward. Nothing is paid for: killing yourself, a repeated kill of the same victim inside
     * the cooldown window (per killer -> victim pair) and, optionally, kills between players on the same IP.
     * Other victims are rewarded independently of any running cooldown.
     */
    public Reward rewardKill(Player killer, Player victim) {
        if (killer == null || victim == null) {
            return Reward.NONE;
        }
        UUID killerId = killer.getUniqueId();
        UUID victimId = victim.getUniqueId();
        if (killerId.equals(victimId)) {
            return Reward.NONE; // self kill / own explosion
        }
        if (plugin.getConfig().getBoolean("coins.same-ip-no-reward", false) && sameIp(killer, victim)) {
            return Reward.NONE;
        }

        int reward = Math.max(0, plugin.getConfig().getInt("coins.kill-reward", 10));
        long cooldownMillis = plugin.getConfig().getLong("coins.kill-cooldown-seconds", 180L) * 1000L;
        long now = System.currentTimeMillis();

        Map<UUID, Long> perVictim = killCooldowns.computeIfAbsent(killerId, k -> new HashMap<>());
        Long last = perVictim.get(victimId);
        if (last != null && now - last < cooldownMillis) {
            return Reward.NONE;
        }
        perVictim.put(victimId, now);
        if (reward > 0) {
            add(killerId, reward);
        }
        int bonus = distinctTargetBonus(killerId, victimId, now);
        if (bonus > 0) {
            add(killerId, bonus);
        }
        return new Reward(reward, bonus);
    }

    /** Pays a bonus once a killer rewarded-killed N different players within the configured window. */
    private int distinctTargetBonus(UUID killer, UUID victim, long now) {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("coins.distinct-target-bonus");
        if (section == null || !section.getBoolean("enabled", true)) {
            return 0;
        }
        int needed = Math.max(2, section.getInt("targets", 5));
        int bonus = Math.max(0, section.getInt("bonus", 25));
        long windowMillis = Math.max(1L, section.getLong("window-seconds", 900L)) * 1000L;

        Deque<Rewarded> deque = recentTargets.computeIfAbsent(killer, k -> new ArrayDeque<>());
        deque.removeIf(entry -> now - entry.time() >= windowMillis);
        deque.add(new Rewarded(victim, now));
        Set<UUID> distinct = new HashSet<>();
        for (Rewarded entry : deque) {
            distinct.add(entry.victim());
        }
        if (distinct.size() >= needed) {
            deque.clear();
            return bonus;
        }
        return 0;
    }

    private static boolean sameIp(Player a, Player b) {
        if (a.getAddress() == null || b.getAddress() == null) {
            return false;
        }
        return a.getAddress().getAddress().equals(b.getAddress().getAddress());
    }

    /** Drops kill-cooldown data of a player who left. */
    public void forget(UUID uuid) {
        killCooldowns.remove(uuid);
        recentTargets.remove(uuid);
    }

    private void cleanupCooldowns() {
        long cooldownMillis = plugin.getConfig().getLong("coins.kill-cooldown-seconds", 180L) * 1000L;
        long now = System.currentTimeMillis();
        killCooldowns.values().forEach(map -> map.values().removeIf(time -> now - time >= cooldownMillis));
        killCooldowns.values().removeIf(Map::isEmpty);
        long windowMillis = plugin.getConfig().getLong("coins.distinct-target-bonus.window-seconds", 900L) * 1000L;
        recentTargets.values().forEach(deque -> deque.removeIf(entry -> now - entry.time() >= windowMillis));
        recentTargets.values().removeIf(Deque::isEmpty);
    }
}
