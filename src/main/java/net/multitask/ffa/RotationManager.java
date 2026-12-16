package net.multitask.ffa;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/**
 * Timed kit rotation: arena cleanup, teleport, protection, BossBar roulette, kit swap.
 * Keeps a cycle queue of kit ids: the kit that was just played (random OR chosen by /ffa start &lt;kit&gt;)
 * always moves to the END of the queue, and random picks skip the kits at the tail.
 */
public final class RotationManager {

    private final MultiTaskFFA plugin;
    private final KitManager kits;
    private final Random random = new Random();
    private final LinkedList<String> queue = new LinkedList<>();

    private BukkitTask timer;
    private BukkitTask roulette;
    private int secondsLeft;
    private long protectedUntil;
    private boolean running;

    public RotationManager(MultiTaskFFA plugin, KitManager kits) {
        this.plugin = plugin;
        this.kits = kits;
    }

    // ------------------------------------------------------------------ lifecycle

    public void start() {
        stop();
        secondsLeft = interval();
        syncQueue();

        List<Kit> pool = kits.enabled();
        if (kits.getCurrent() == null && !pool.isEmpty()) {
            Kit initial = pickRandom();
            kits.setCurrent(initial);
            moveToEnd(initial);
            for (Player player : Bukkit.getOnlinePlayers()) {
                kits.applyKit(player, initial);
            }
        }
        plugin.getHud().update(secondsLeft, interval(), kits.getCurrent());
        timer = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    public void stop() {
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
        if (roulette != null) {
            roulette.cancel();
            roulette = null;
        }
        running = false;
    }

    /** Called after /ffa reload so a shortened interval takes effect and the queue matches the kit list. */
    public void reloadSettings() {
        secondsLeft = Math.min(secondsLeft, interval());
        syncQueue();
    }

    public boolean isProtected() {
        return System.currentTimeMillis() < protectedUntil;
    }

    public int getSecondsLeft() {
        return secondsLeft;
    }

    public int getInterval() {
        return interval();
    }

    public List<String> getQueue() {
        return List.copyOf(queue);
    }

    private int interval() {
        return Math.max(10, plugin.getConfig().getInt("rotation-seconds", 900));
    }

    // ------------------------------------------------------------------ queue

    private void syncQueue() {
        List<String> enabled = new ArrayList<>();
        for (Kit kit : kits.enabled()) {
            enabled.add(kit.getId());
        }
        queue.removeIf(id -> !enabled.contains(id));
        for (String id : enabled) {
            if (!queue.contains(id)) {
                queue.addFirst(id);
            }
        }
    }

    private void moveToEnd(Kit kit) {
        queue.remove(kit.getId());
        queue.addLast(kit.getId());
    }

    /** Random kit that is not among the most recently played ones (config roulette.avoid-recent). */
    private Kit pickRandom() {
        syncQueue();
        int size = queue.size();
        if (size == 0) {
            return null;
        }
        int avoid = Math.max(0, Math.min(size - 1, plugin.getConfig().getInt("roulette.avoid-recent", 1)));
        List<String> candidates = new ArrayList<>(queue.subList(0, size - avoid));
        Kit kit = kits.get(candidates.get(random.nextInt(candidates.size())));
        return kit != null ? kit : kits.enabled().get(0);
    }

    // ------------------------------------------------------------------ timer

    private void tick() {
        if (running) {
            return;
        }
        secondsLeft--;
        if (secondsLeft <= 0) {
            rotateNow(null);
            return;
        }
        plugin.getHud().update(secondsLeft, interval(), kits.getCurrent());
    }

    // ------------------------------------------------------------------ rotation

    /** Random kit. */
    public void rotateNow() {
        rotateNow(null);
    }

    /**
     * Starts a rotation.
     *
     * @param forced the kit to land on, or null for a random pick
     */
    public void rotateNow(Kit forced) {
        if (running) {
            return;
        }
        final List<Kit> pool = kits.enabled();
        if (pool.isEmpty()) {
            plugin.getLogger().warning("Rotation skipped: no enabled kits in config.yml.");
            return;
        }
        running = true;

        final Kit target = forced != null ? forced : pickRandom();

        FileConfiguration cfg = plugin.getConfig();
        final int steps = Math.max(3, cfg.getInt("roulette.steps", 12));
        final int stepTicks = Math.max(1, cfg.getInt("roulette.step-ticks", 3));
        long rouletteMillis = (long) steps * stepTicks * 50L;
        long protectMillis = cfg.getInt("protection-seconds", 4) * 1000L;
        protectedUntil = System.currentTimeMillis() + Math.max(protectMillis, rouletteMillis + 1000L);

        // the round is over: summons vanish, player-placed blocks and drops are cleaned, then everyone is moved
        plugin.getMahoragaManager().removeAll("round-end");
        plugin.getArenaManager().cleanup();
        teleportAll();

        roulette = new BukkitRunnable() {
            private int step = 0;

            @Override
            public void run() {
                if (step >= steps) {
                    cancel();
                    finish(target);
                    return;
                }
                Kit shown = pool.get(random.nextInt(pool.size()));
                showFrame(shown, stepTicks);
                step++;
            }
        }.runTaskTimer(plugin, 0L, stepTicks);
    }

    private void teleportAll() {
        Location spawn = plugin.getSpawn();
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.leaveVehicle();
            player.teleport(spawn);
            player.setFallDistance(0f);
            player.setVelocity(new Vector(0, 0, 0));
        }
    }

    private void finish(Kit target) {
        kits.setCurrent(target);
        moveToEnd(target);
        boolean heal = plugin.getConfig().getBoolean("heal-on-rotate", true);
        for (Player player : Bukkit.getOnlinePlayers()) {
            kits.applyKit(player, target);
            if (heal) {
                kits.heal(player);
            }
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
        }
        secondsLeft = interval();
        roulette = null;
        running = false;

        Component text = Text.parse(Text.replace(plugin.getConfig().getString("hud.chosen-format",
                "&aНовый кит: &f{kit}"), "kit", target.getName()));
        plugin.getHud().setKit(target);
        plugin.getHud().notice(text, plugin.getConfig().getInt("hud.chosen-notice-ticks", 100), BossBar.Color.GREEN);
        Bukkit.broadcast(plugin.msg("kit-chosen", "kit", target.getName()));
    }

    private void showFrame(Kit kit, int stepTicks) {
        Component text = Text.parse(Text.replace(plugin.getConfig().getString("hud.roulette-format",
                "&6Рулетка: &f{kit}"), "kit", kit.getName()));
        plugin.getHud().notice(text, stepTicks + 6, BossBar.Color.PURPLE);
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.4f);
        }
    }
}
