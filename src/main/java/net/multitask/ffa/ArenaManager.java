package net.multitask.ffa;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.scheduler.BukkitRunnable;

/**
 * Tracks every block placed by players during a round (with the block it replaced) and restores them on
 * cleanup, together with loose drops and projectiles. The hand-built arena itself is never touched: static
 * blocks are protected from breaking, burning and explosions (configurable).
 */
public final class ArenaManager implements Listener {

    private record BlockKey(UUID world, int x, int y, int z) {
        static BlockKey of(Block block) {
            return new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        }
    }

    private final MultiTaskFFA plugin;
    private final Map<BlockKey, BlockData> placed = new LinkedHashMap<>();

    public ArenaManager(MultiTaskFFA plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ config helpers

    private boolean protectStatic() {
        return plugin.getConfig().getBoolean("arena.protect-static-blocks", true);
    }

    private boolean noDrops() {
        return plugin.getConfig().getBoolean("arena.no-drops-from-placed-blocks", true);
    }

    private boolean bypass(Player player) {
        return player.getGameMode() == GameMode.CREATIVE && player.hasPermission("multitaskffa.admin");
    }

    public int trackedCount() {
        return placed.size();
    }

    // ------------------------------------------------------------------ tracking

    private void track(Block block, BlockData original) {
        int max = Math.max(1000, plugin.getConfig().getInt("arena.max-tracked-blocks", 250000));
        if (placed.size() >= max) {
            return;
        }
        placed.putIfAbsent(BlockKey.of(block), original.clone());
    }

    private boolean isTracked(Block block) {
        return placed.containsKey(BlockKey.of(block));
    }

    // ------------------------------------------------------------------ listeners

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlaceCheck(BlockPlaceEvent event) {
        List<String> allowed = plugin.getConfig().getStringList("arena.placeable");
        if (allowed.isEmpty() || bypass(event.getPlayer())) {
            return;
        }
        String name = event.getBlockPlaced().getType().name();
        for (String entry : allowed) {
            if (entry.equalsIgnoreCase(name)) {
                return;
            }
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (event instanceof BlockMultiPlaceEvent multi) {
            for (BlockState state : multi.getReplacedBlockStates()) {
                track(state.getBlock(), state.getBlockData());
            }
            return;
        }
        BlockState replaced = event.getBlockReplacedState();
        track(replaced.getBlock(), replaced.getBlockData());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucket(PlayerBucketEmptyEvent event) {
        Block block = event.getBlock();
        track(block, block.getBlockData());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent event) {
        Block ignitingBlock = event.getIgnitingBlock();
        if (event.getPlayer() != null || (ignitingBlock != null && isTracked(ignitingBlock))) {
            Block block = event.getBlock();
            track(block, block.getBlockData());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent event) {
        if (isTracked(event.getSource())) {
            Block block = event.getBlock();
            track(block, block.getBlockData());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent event) {
        if (isTracked(event.getBlock())) {
            Block to = event.getToBlock();
            track(to, to.getBlockData());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (bypass(event.getPlayer())) {
            return;
        }
        boolean tracked = isTracked(event.getBlock());
        if (!tracked) {
            if (protectStatic()) {
                event.setCancelled(true);
            }
            return;
        }
        if (noDrops()) {
            event.setDropItems(false);
            event.setExpToDrop(0);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreakDone(BlockBreakEvent event) {
        BlockKey key = BlockKey.of(event.getBlock());
        BlockData original = placed.get(key);
        if (original != null && original.getMaterial().isAir()) {
            placed.remove(key); // nothing to restore any more
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        if (protectStatic() && !isTracked(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (protectStatic()) {
            event.blockList().removeIf(block -> !isTracked(block));
        }
        if (noDrops()) {
            event.setYield(0f);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (protectStatic()) {
            event.blockList().removeIf(block -> !isTracked(block));
        }
        if (noDrops()) {
            event.setYield(0f);
        }
    }

    // ------------------------------------------------------------------ cleanup

    private List<World> arenaWorlds() {
        List<World> worlds = new ArrayList<>();
        for (String name : plugin.getConfig().getStringList("arena.worlds")) {
            World world = Bukkit.getWorld(name);
            if (world != null) {
                worlds.add(world);
            }
        }
        if (worlds.isEmpty()) {
            World spawnWorld = plugin.getSpawn().getWorld();
            if (spawnWorld != null) {
                worlds.add(spawnWorld);
            }
        }
        return worlds;
    }

    /**
     * Restores the blocks players placed (the block they replaced, normally AIR) and removes loose drops,
     * projectiles, primed TNT and TNT minecarts. Static arena blocks are not touched.
     */
    public void cleanup() {
        if (!plugin.getConfig().getBoolean("arena.clean-on-rotation", true)) {
            return;
        }
        removeEntities();

        if (placed.isEmpty()) {
            return;
        }
        final List<Map.Entry<BlockKey, BlockData>> work = new ArrayList<>(placed.entrySet());
        placed.clear();
        final int perTick = Math.max(100, plugin.getConfig().getInt("arena.blocks-per-tick", 3000));

        new BukkitRunnable() {
            private int index = 0;

            @Override
            public void run() {
                int end = Math.min(work.size(), index + perTick);
                for (; index < end; index++) {
                    Map.Entry<BlockKey, BlockData> entry = work.get(index);
                    BlockKey key = entry.getKey();
                    World world = Bukkit.getWorld(key.world());
                    if (world == null || !world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) {
                        continue;
                    }
                    Block block = world.getBlockAt(key.x(), key.y(), key.z());
                    if (!block.getBlockData().equals(entry.getValue())) {
                        block.setBlockData(entry.getValue(), false);
                    }
                }
                if (index >= work.size()) {
                    cancel();
                }
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private void removeEntities() {
        if (!plugin.getConfig().getBoolean("arena.clean-drops", true)) {
            return;
        }
        for (World world : arenaWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(Item.class, TNTPrimed.class, ExplosiveMinecart.class,
                    Projectile.class, AreaEffectCloud.class, ExperienceOrb.class, FallingBlock.class)) {
                if (entity instanceof Player) {
                    continue;
                }
                entity.remove();
            }
        }
    }

    /** Forgets everything without touching the world (used on shutdown). */
    public void clearTracking() {
        placed.clear();
    }

    /** Material check used by other classes. */
    public static boolean isAir(Material material) {
        return material == null || material.isAir();
    }
}
