package net.multitask.ffa;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * Top-of-screen HUD made of two BossBars: the upper one carries notices (roulette, kit change, summons) and
 * otherwise the rotation timer, the lower one always shows the active kit. The ActionBar is never used here,
 * it belongs to the legendary weapon cooldown display.
 */
public final class HudManager implements Listener {

    private final MultiTaskFFA plugin;
    private final BossBar statusBar = BossBar.bossBar(Component.empty(), 1f,
            BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);
    private final BossBar kitBar = BossBar.bossBar(Component.empty(), 1f,
            BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);

    private BukkitTask noticeTask;
    private boolean noticeActive;

    public HudManager(MultiTaskFFA plugin) {
        this.plugin = plugin;
    }

    public void start() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            show(player);
        }
    }

    public void shutdown() {
        if (noticeTask != null) {
            noticeTask.cancel();
            noticeTask = null;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            hide(player);
        }
    }

    private void show(Player player) {
        player.showBossBar(statusBar); // added first -> rendered on top
        player.showBossBar(kitBar);
    }

    private void hide(Player player) {
        player.hideBossBar(statusBar);
        player.hideBossBar(kitBar);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        show(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        hide(event.getPlayer());
    }

    // ------------------------------------------------------------------ content

    /** Updates the rotation timer (upper bar, unless a notice is showing) and the kit name (lower bar). */
    public void update(int secondsLeft, int interval, Kit kit) {
        String kitName = kit == null ? "-" : kit.getName();
        kitBar.name(Text.parse(Text.replace(plugin.getConfig().getString("hud.kit-format",
                "&eТекущий кит: &f{kit}"), "kit", kitName)));
        kitBar.progress(1f);
        if (!noticeActive) {
            statusBar.name(Text.parse(Text.replace(plugin.getConfig().getString("hud.timer-format",
                    "&7Следующая смена кита через &e{time}"), "time", Text.mmss(secondsLeft))));
            statusBar.color(BossBar.Color.YELLOW);
            statusBar.progress(interval <= 0 ? 1f : Math.max(0f, Math.min(1f, secondsLeft / (float) interval)));
        }
    }

    public void setKit(Kit kit) {
        String kitName = kit == null ? "-" : kit.getName();
        kitBar.name(Text.parse(Text.replace(plugin.getConfig().getString("hud.kit-format",
                "&eТекущий кит: &f{kit}"), "kit", kitName)));
    }

    /** Shows a notice in the upper bar for {@code ticks}, afterwards the bar falls back to the timer. */
    public void notice(Component text, int ticks, BossBar.Color color) {
        if (noticeTask != null) {
            noticeTask.cancel();
        }
        noticeActive = true;
        statusBar.name(text);
        statusBar.color(color);
        statusBar.progress(1f);
        noticeTask = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            noticeActive = false;
            noticeTask = null;
            RotationManager rotation = plugin.getRotationManager();
            if (rotation != null) {
                update(rotation.getSecondsLeft(), rotation.getInterval(), plugin.getKitManager().getCurrent());
            }
        }, Math.max(1, ticks));
    }
}
