package net.multitask.ffa;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mannequin;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/**
 * Persistent shop NPCs (Mannequin entities). Stored in npcs.yml, respawned on startup/reload.
 * Entities are non-persistent (never saved to the world) and their chunks are kept loaded by a plugin ticket,
 * so a restart can never leave duplicates behind.
 */
public final class NpcManager {

    private static final class Npc {
        final String id;
        Location location;
        String skin;
        UUID entityId;

        Npc(String id, Location location, String skin) {
            this.id = id;
            this.location = location;
            this.skin = skin == null ? "" : skin;
        }
    }

    private final MultiTaskFFA plugin;
    private final SkinApplier skins;
    private final Map<String, Npc> npcs = new LinkedHashMap<>();
    private File file;
    private BukkitTask guard;

    public NpcManager(MultiTaskFFA plugin, SkinApplier skins) {
        this.plugin = plugin;
        this.skins = skins;
    }

    // ------------------------------------------------------------------ load / save

    public void load() {
        shutdown();
        npcs.clear();
        file = new File(plugin.getDataFolder(), "npcs.yml");
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection section = yaml.getConfigurationSection("npcs");
        if (section != null) {
            for (String id : section.getKeys(false)) {
                ConfigurationSection s = section.getConfigurationSection(id);
                if (s == null) {
                    continue;
                }
                World world = Bukkit.getWorld(s.getString("world", "world"));
                if (world == null) {
                    plugin.getLogger().warning("NPC '" + id + "' skipped: world '" + s.getString("world") + "' not loaded.");
                    continue;
                }
                Location location = new Location(world, s.getDouble("x"), s.getDouble("y"), s.getDouble("z"),
                        (float) s.getDouble("yaw"), (float) s.getDouble("pitch"));
                npcs.put(id, new Npc(id, location, s.getString("skin", "")));
            }
        }
        for (Npc npc : npcs.values()) {
            spawnEntity(npc);
        }
        startGuard();
        plugin.getLogger().info("Loaded " + npcs.size() + " NPC(s).");
    }

    public void reload() {
        load();
    }

    private void save() {
        if (file == null) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (Npc npc : npcs.values()) {
            String base = "npcs." + npc.id + ".";
            Location l = npc.location;
            yaml.set(base + "world", l.getWorld() == null ? "world" : l.getWorld().getName());
            yaml.set(base + "x", l.getX());
            yaml.set(base + "y", l.getY());
            yaml.set(base + "z", l.getZ());
            yaml.set(base + "yaw", (double) l.getYaw());
            yaml.set(base + "pitch", (double) l.getPitch());
            yaml.set(base + "skin", npc.skin);
        }
        try {
            plugin.getDataFolder().mkdirs();
            yaml.save(file);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save npcs.yml: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ public API

    public boolean exists(String id) {
        return npcs.containsKey(id);
    }

    public Set<String> ids() {
        return npcs.keySet();
    }

    public boolean spawn(String id, Location location, String skinUrl) {
        if (npcs.containsKey(id)) {
            return false;
        }
        Npc npc = new Npc(id, location.clone(), "");
        npcs.put(id, npc);
        spawnEntity(npc);
        save();
        if (skinUrl != null && !skinUrl.isBlank()) {
            applySkin(npc, skinUrl, null);
        }
        return true;
    }

    /** @return false when the NPC does not exist; {@code done} receives the result on the main thread. */
    public boolean setSkin(String id, String url, Consumer<Boolean> done) {
        Npc npc = npcs.get(id);
        if (npc == null) {
            return false;
        }
        applySkin(npc, url, done);
        return true;
    }

    public boolean move(String id, Location location) {
        Npc npc = npcs.get(id);
        if (npc == null) {
            return false;
        }
        releaseTicket(npc);
        npc.location = location.clone();
        spawnEntity(npc);
        save();
        return true;
    }

    public boolean remove(String id) {
        Npc npc = npcs.remove(id);
        if (npc == null) {
            return false;
        }
        removeEntity(npc);
        releaseTicket(npc);
        save();
        return true;
    }

    public boolean isNpc(Entity entity) {
        return entity != null
                && entity.getPersistentDataContainer().has(Keys.NPC_ID, PersistentDataType.STRING);
    }

    public void shutdown() {
        if (guard != null) {
            guard.cancel();
            guard = null;
        }
        for (Npc npc : new ArrayList<>(npcs.values())) {
            removeEntity(npc);
            releaseTicket(npc);
        }
    }

    // ------------------------------------------------------------------ internals

    private Entity entity(Npc npc) {
        return npc.entityId == null ? null : Bukkit.getEntity(npc.entityId);
    }

    private void removeEntity(Npc npc) {
        Entity existing = entity(npc);
        if (existing != null) {
            existing.remove();
        }
        npc.entityId = null;
    }

    private void releaseTicket(Npc npc) {
        World world = npc.location.getWorld();
        if (world != null) {
            world.removePluginChunkTicket(npc.location.getBlockX() >> 4, npc.location.getBlockZ() >> 4, plugin);
        }
    }

    private void spawnEntity(Npc npc) {
        removeEntity(npc);
        World world = npc.location.getWorld();
        if (world == null) {
            return;
        }
        world.addPluginChunkTicket(npc.location.getBlockX() >> 4, npc.location.getBlockZ() >> 4, plugin);

        final String id = npc.id;
        final String displayName = plugin.getConfig().getString("npc.name", "&6&lSHOP");
        Mannequin mannequin = world.spawn(npc.location.clone(), Mannequin.class, spawned -> {
            spawned.setPersistent(false);
            spawned.setInvulnerable(true);
            spawned.setGravity(false);
            spawned.setSilent(true);
            spawned.setCollidable(false);
            spawned.setAI(false);
            spawned.setRemoveWhenFarAway(false);
            spawned.customName(Text.parse(displayName));
            spawned.setCustomNameVisible(true);
            spawned.getPersistentDataContainer().set(Keys.NPC_ID, PersistentDataType.STRING, id);
        });
        npc.entityId = mannequin.getUniqueId();

        if (!npc.skin.isBlank()) {
            applySkin(npc, npc.skin, null);
        }
    }

    private void applySkin(Npc npc, String url, Consumer<Boolean> done) {
        skins.resolveAsync(url, profile -> {
            boolean ok = false;
            if (profile != null && npcs.get(npc.id) == npc) {
                Entity entity = entity(npc);
                if (entity instanceof Mannequin mannequin) {
                    mannequin.setProfile(profile);
                    npc.skin = url;
                    save();
                    ok = true;
                }
            }
            if (done != null) {
                done.accept(ok);
            }
        });
    }

    /** Keeps NPCs in place and respawns any that vanished. */
    private void startGuard() {
        guard = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            List<Npc> snapshot = new ArrayList<>(npcs.values());
            for (Npc npc : snapshot) {
                Entity entity = entity(npc);
                if (entity == null || !entity.isValid()) {
                    if (npc.location.getWorld() != null && npc.location.isChunkLoaded()) {
                        spawnEntity(npc);
                    }
                    continue;
                }
                if (!entity.getWorld().equals(npc.location.getWorld())
                        || entity.getLocation().distanceSquared(npc.location) > 0.0025) {
                    entity.teleport(npc.location);
                }
                entity.setVelocity(new Vector(0, 0, 0));
            }
        }, 40L, 40L);
    }
}
