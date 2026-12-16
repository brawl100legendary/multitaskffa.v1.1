package net.multitask.ffa;

import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** MultiTaskFFA - rotating-kit FFA for MultiTaskServer. */
public final class MultiTaskFFA extends JavaPlugin {

    private ItemFactory itemFactory;
    private CoinManager coinManager;
    private StatsManager statsManager;
    private LayoutManager layoutManager;
    private VipKitManager vipKitManager;
    private KitManager kitManager;
    private KitEditor kitEditor;
    private HudManager hud;
    private ArenaManager arenaManager;
    private MahoragaManager mahoragaManager;
    private RotationManager rotationManager;
    private ShopManager shopManager;
    private NpcManager npcManager;
    private SkinApplier skinApplier;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        itemFactory = new ItemFactory(this);
        coinManager = new CoinManager(this);
        coinManager.load();
        statsManager = new StatsManager(this);
        statsManager.load();
        layoutManager = new LayoutManager(this);
        layoutManager.load();
        vipKitManager = new VipKitManager(this, itemFactory);
        vipKitManager.load();
        kitManager = new KitManager(this, itemFactory);
        kitManager.load();
        kitEditor = new KitEditor(this);
        hud = new HudManager(this);
        arenaManager = new ArenaManager(this);
        mahoragaManager = new MahoragaManager(this, itemFactory);
        skinApplier = new SkinApplier(this);
        npcManager = new NpcManager(this, skinApplier);
        shopManager = new ShopManager(this, itemFactory, coinManager, kitManager);
        shopManager.load();
        rotationManager = new RotationManager(this, kitManager);

        Bukkit.getPluginManager().registerEvents(new GameListener(this), this);
        Bukkit.getPluginManager().registerEvents(new NpcListener(npcManager, shopManager), this);
        Bukkit.getPluginManager().registerEvents(shopManager, this);
        Bukkit.getPluginManager().registerEvents(kitEditor, this);
        Bukkit.getPluginManager().registerEvents(hud, this);
        Bukkit.getPluginManager().registerEvents(arenaManager, this);
        Bukkit.getPluginManager().registerEvents(mahoragaManager, this);

        FfaCommand executor = new FfaCommand(this);
        for (String name : List.of("ffa", "shop", "balance", "leaderboard", "kit")) {
            bind(name, executor);
        }

        // players already online after a /reload
        for (Player player : Bukkit.getOnlinePlayers()) {
            statsManager.onJoin(player);
        }
        hud.start();

        // NPCs and the rotation start one tick later so every world is certainly loaded.
        Bukkit.getScheduler().runTask(this, () -> {
            npcManager.load();
            rotationManager.start();
        });

        // coins.yml / stats.yml / layouts.yml autosave (only write when something changed)
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            coinManager.save();
            statsManager.save();
            layoutManager.save();
        }, 1200L, 1200L);

        for (String dependency : List.of("LuckPerms", "LegendaryTnt", "DemoraLegendaryWeapons",
                "RedhornStonethresher")) {
            if (Bukkit.getPluginManager().isPluginEnabled(dependency)) {
                getLogger().info("Detected optional plugin: " + dependency
                        + " (items it creates are never touched by kit rotation).");
            }
        }
    }

    @Override
    public void onDisable() {
        if (rotationManager != null) {
            rotationManager.stop();
        }
        if (mahoragaManager != null) {
            mahoragaManager.removeAll("shutdown");
        }
        if (hud != null) {
            hud.shutdown();
        }
        if (npcManager != null) {
            npcManager.shutdown();
        }
        if (coinManager != null) {
            coinManager.save();
        }
        if (statsManager != null) {
            statsManager.save();
        }
        if (layoutManager != null) {
            layoutManager.save();
        }
    }

    private void bind(String name, FfaCommand executor) {
        PluginCommand command = getCommand(name);
        if (command == null) {
            getLogger().severe("Command '" + name + "' missing from plugin.yml");
            return;
        }
        command.setExecutor(executor);
        command.setTabCompleter(executor);
    }

    /** Reloads config, kits, VIP kits, shop and NPCs. */
    public void reloadAll() {
        reloadConfig();
        vipKitManager.load();
        kitManager.load();
        shopManager.load();
        npcManager.reload();
        rotationManager.reloadSettings();
        hud.update(rotationManager.getSecondsLeft(), rotationManager.getInterval(), kitManager.getCurrent());
    }

    // ------------------------------------------------------------------ spawn

    public Location getSpawn() {
        ConfigurationSection section = getConfig().getConfigurationSection("spawn");
        World world = section == null ? null : Bukkit.getWorld(section.getString("world", "world"));
        if (world == null) {
            world = Bukkit.getWorlds().get(0);
        }
        if (section == null) {
            return world.getSpawnLocation();
        }
        Location fallback = world.getSpawnLocation();
        return new Location(world,
                section.getDouble("x", fallback.getX()),
                section.getDouble("y", fallback.getY()),
                section.getDouble("z", fallback.getZ()),
                (float) section.getDouble("yaw", 0.0),
                (float) section.getDouble("pitch", 0.0));
    }

    public void setSpawn(Location location) {
        World world = location.getWorld();
        getConfig().set("spawn.world", world == null ? "world" : world.getName());
        getConfig().set("spawn.x", location.getX());
        getConfig().set("spawn.y", location.getY());
        getConfig().set("spawn.z", location.getZ());
        getConfig().set("spawn.yaw", (double) location.getYaw());
        getConfig().set("spawn.pitch", (double) location.getPitch());
        saveConfig();
    }

    // ------------------------------------------------------------------ messaging

    /** Prefixed message from config.yml 'messages.<key>'. Pairs are placeholder, value, ... */
    public Component msg(String key, String... pairs) {
        String raw = getConfig().getString("messages." + key, key);
        String prefix = getConfig().getString("messages.prefix", "");
        return Text.parse(prefix + Text.replace(raw, pairs));
    }

    public void send(CommandSender to, String key, String... pairs) {
        to.sendMessage(msg(key, pairs));
    }

    /** Sends 'messages.<key>' to the player through /tellraw (used for the ender-chest overflow notice). */
    public void tellraw(Player player, String key) {
        String raw = getConfig().getString("messages." + key, "");
        if (raw.isEmpty()) {
            return;
        }
        String json = Text.json(Text.parse(raw));
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "tellraw " + player.getName() + " " + json);
    }

    // ------------------------------------------------------------------ accessors

    public ItemFactory getItemFactory() {
        return itemFactory;
    }

    public CoinManager getCoinManager() {
        return coinManager;
    }

    public StatsManager getStatsManager() {
        return statsManager;
    }

    public LayoutManager getLayoutManager() {
        return layoutManager;
    }

    public VipKitManager getVipKitManager() {
        return vipKitManager;
    }

    public KitManager getKitManager() {
        return kitManager;
    }

    public KitEditor getKitEditor() {
        return kitEditor;
    }

    public HudManager getHud() {
        return hud;
    }

    public ArenaManager getArenaManager() {
        return arenaManager;
    }

    public MahoragaManager getMahoragaManager() {
        return mahoragaManager;
    }

    public RotationManager getRotationManager() {
        return rotationManager;
    }

    public ShopManager getShopManager() {
        return shopManager;
    }

    public NpcManager getNpcManager() {
        return npcManager;
    }

    public SkinApplier getSkinApplier() {
        return skinApplier;
    }
}
