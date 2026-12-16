package net.multitask.ffa;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * Handles /ffa (admin), /shop, /balance, /leaderboard and /kit.
 * Admin: /ffa setspawn|start|reload|npc|coins|clear|mahoraga. Everyone: /shop, /balance, /leaderboard, /kit edit,
 * /ffa balance.
 */
public final class FfaCommand implements CommandExecutor, TabCompleter {

    private static final String ADMIN = "multitaskffa.admin";
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final String USAGE =
            "/ffa setspawn | start [random|<kit>] | clear | reload | npc <spawn|setskin|move|remove|list> <id> [skinUrl]"
                    + " | coins <give|set|take|get> <player> [amount] | mahoraga <give|kill> [player] | balance";

    private final MultiTaskFFA plugin;

    public FfaCommand(MultiTaskFFA plugin) {
        this.plugin = plugin;
    }

    private static boolean isAdmin(CommandSender sender) {
        return sender.isOp() || sender.hasPermission(ADMIN);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "shop" -> {
                if (!(sender instanceof Player player)) {
                    plugin.send(sender, "player-only");
                    return true;
                }
                plugin.getShopManager().open(player);
                return true;
            }
            case "balance" -> {
                balance(sender, args.length > 0 ? args[0] : null);
                return true;
            }
            case "leaderboard" -> {
                leaderboard(sender, args);
                return true;
            }
            case "kit" -> {
                kit(sender, args);
                return true;
            }
            default -> {
                // /ffa below
            }
        }

        if (args.length == 0) {
            if (isAdmin(sender)) {
                plugin.send(sender, "usage", "usage", USAGE);
            } else {
                balance(sender, null);
            }
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("balance") || sub.equals("bal") || (sub.equals("coins") && !isAdmin(sender))) {
            balance(sender, args.length > 1 ? args[1] : null);
            return true;
        }
        if (!isAdmin(sender)) {
            plugin.send(sender, "no-permission");
            return true;
        }

        switch (sub) {
            case "setspawn" -> setSpawn(sender);
            case "start" -> start(sender, args);
            case "clear" -> {
                plugin.getMahoragaManager().removeAll("clear");
                plugin.getArenaManager().cleanup();
                plugin.send(sender, "arena-cleared");
            }
            case "reload" -> {
                plugin.reloadAll();
                plugin.send(sender, "reloaded");
            }
            case "npc" -> npc(sender, args);
            case "coins" -> coins(sender, args);
            case "mahoraga" -> mahoraga(sender, args);
            default -> plugin.send(sender, "usage", "usage", USAGE);
        }
        return true;
    }

    // ------------------------------------------------------------------ /balance

    private void balance(CommandSender sender, String targetName) {
        if (targetName != null && isAdmin(sender)) {
            OfflinePlayer target = Bukkit.getPlayerExact(targetName);
            if (target == null) {
                target = Bukkit.getOfflinePlayerIfCached(targetName);
            }
            if (target == null) {
                plugin.send(sender, "player-not-found");
                return;
            }
            plugin.send(sender, "coins-balance", "player", target.getName() == null ? targetName : target.getName(),
                    "balance", Text.number(plugin.getCoinManager().get(target.getUniqueId())));
            return;
        }
        if (!(sender instanceof Player player)) {
            plugin.send(sender, "player-only");
            return;
        }
        plugin.send(sender, "balance-self", "balance", Text.number(plugin.getCoinManager().get(player.getUniqueId())));
    }

    // ------------------------------------------------------------------ /leaderboard

    private void leaderboard(CommandSender sender, String[] args) {
        StatsManager.Type type = args.length == 0 ? null : StatsManager.Type.parse(args[0]);
        if (type == null) {
            plugin.send(sender, "usage", "usage", "/leaderboard <kill|coin|playtime|death>");
            return;
        }
        int size = Math.max(3, Math.min(25, plugin.getConfig().getInt("leaderboard.size", 10)));
        List<StatsManager.Row> rows = plugin.getStatsManager().top(type, size);
        sender.sendMessage(Text.parse(plugin.getConfig().getString("messages.leaderboard-header." + type.id(),
                "&6&lТоп: " + type.id())));
        if (rows.isEmpty()) {
            plugin.send(sender, "leaderboard-empty");
            return;
        }
        String line = plugin.getConfig().getString("messages.leaderboard-line",
                "&e#{rank} &f{player} &8- &6{value}");
        int rank = 1;
        for (StatsManager.Row row : rows) {
            sender.sendMessage(Text.parse(Text.replace(line, "rank", String.valueOf(rank++),
                    "player", row.name(), "value", StatsManager.format(type, row.value()))));
        }
        if (sender instanceof Player player) {
            sender.sendMessage(Text.parse(Text.replace(plugin.getConfig().getString("messages.leaderboard-you",
                    "&7Ваш результат: &e{value}"), "value",
                    StatsManager.format(type, plugin.getStatsManager().value(player.getUniqueId(), type)))));
        }
    }

    // ------------------------------------------------------------------ /kit

    private void kit(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.send(sender, "player-only");
            return;
        }
        if (!plugin.getConfig().getBoolean("kit-edit.enabled", true)) {
            plugin.send(sender, "no-permission");
            return;
        }
        String sub = args.length == 0 ? "edit" : args[0].toLowerCase(Locale.ROOT);
        if (!sub.equals("edit") && !sub.equals("reset")) {
            plugin.send(sender, "usage", "usage", "/kit edit [kit] | /kit reset [kit]");
            return;
        }
        Kit kit;
        if (args.length >= 2) {
            kit = plugin.getKitManager().find(args[1]);
            if (kit == null) {
                plugin.send(sender, "kit-not-found", "kit", args[1]);
                return;
            }
        } else {
            kit = plugin.getKitManager().getCurrent();
            if (kit == null) {
                plugin.send(sender, "kit-not-found", "kit", "-");
                return;
            }
        }
        if (sub.equals("reset")) {
            KitManager.Resolved resolved = plugin.getKitManager().resolve(player, kit);
            plugin.getLayoutManager().reset(player.getUniqueId(), resolved.layoutKey());
            plugin.send(sender, "kit-edit-reset");
            return;
        }
        plugin.getKitEditor().open(player, kit);
    }

    // ------------------------------------------------------------------ /ffa start

    private void start(CommandSender sender, String[] args) {
        if (args.length < 2 || args[1].equalsIgnoreCase("random")) {
            plugin.getRotationManager().rotateNow(null);
            plugin.send(sender, "rotation-started");
            return;
        }
        Kit kit = plugin.getKitManager().find(args[1]);
        if (kit == null || !kit.isEnabled()) {
            plugin.send(sender, "kit-not-found", "kit", args[1]);
            return;
        }
        plugin.getRotationManager().rotateNow(kit);
        plugin.send(sender, "rotation-started-kit", "kit", kit.getName());
    }

    // ------------------------------------------------------------------ /ffa setspawn

    private void setSpawn(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            plugin.send(sender, "player-only");
            return;
        }
        plugin.setSpawn(player.getLocation());
        plugin.send(sender, "spawn-set");
    }

    // ------------------------------------------------------------------ /ffa mahoraga

    private void mahoraga(CommandSender sender, String[] args) {
        String usage = "/ffa mahoraga <give|kill> [player]";
        if (args.length < 2) {
            plugin.send(sender, "usage", "usage", usage);
            return;
        }
        if (args[1].equalsIgnoreCase("kill")) {
            plugin.getMahoragaManager().removeAll("admin");
            return;
        }
        if (!args[1].equalsIgnoreCase("give")) {
            plugin.send(sender, "usage", "usage", usage);
            return;
        }
        Player target = args.length >= 3 ? Bukkit.getPlayerExact(args[2])
                : sender instanceof Player p ? p : null;
        if (target == null) {
            plugin.send(sender, "player-not-found");
            return;
        }
        plugin.getKitManager().giveOrStow(target, plugin.getMahoragaManager().createSummonItem());
    }

    // ------------------------------------------------------------------ /ffa npc

    private void npc(CommandSender sender, String[] args) {
        String usage = "/ffa npc <spawn|setskin|move|remove|list> <id> [skinUrl]";
        if (args.length < 2) {
            plugin.send(sender, "usage", "usage", usage);
            return;
        }
        NpcManager npcs = plugin.getNpcManager();
        String sub = args[1].toLowerCase(Locale.ROOT);

        if (sub.equals("list")) {
            sender.sendMessage(plugin.msg("usage", "usage", "NPC: " + String.join(", ", npcs.ids())));
            return;
        }
        if (args.length < 3) {
            plugin.send(sender, "usage", "usage", usage);
            return;
        }
        String id = args[2].toLowerCase(Locale.ROOT);
        if (!ID_PATTERN.matcher(id).matches()) {
            plugin.send(sender, "npc-invalid-id");
            return;
        }

        switch (sub) {
            case "spawn" -> {
                if (!(sender instanceof Player player)) {
                    plugin.send(sender, "player-only");
                    return;
                }
                String skin = args.length >= 4 ? args[3] : null;
                if (!npcs.spawn(id, player.getLocation(), skin)) {
                    plugin.send(sender, "npc-exists", "id", id);
                    return;
                }
                plugin.send(sender, "npc-spawned", "id", id);
                if (skin != null) {
                    plugin.send(sender, "npc-skin-pending", "id", id);
                }
            }
            case "setskin" -> {
                if (args.length < 4) {
                    plugin.send(sender, "usage", "usage", "/ffa npc setskin <id> <skinUrl>");
                    return;
                }
                boolean found = npcs.setSkin(id, args[3], ok -> {
                    if (ok) {
                        plugin.send(sender, "npc-skin-ok", "id", id);
                    } else {
                        plugin.send(sender, "npc-skin-fail", "id", id);
                    }
                });
                if (!found) {
                    plugin.send(sender, "npc-missing", "id", id);
                } else {
                    plugin.send(sender, "npc-skin-pending", "id", id);
                }
            }
            case "move" -> {
                if (!(sender instanceof Player player)) {
                    plugin.send(sender, "player-only");
                    return;
                }
                if (npcs.move(id, player.getLocation())) {
                    plugin.send(sender, "npc-moved", "id", id);
                } else {
                    plugin.send(sender, "npc-missing", "id", id);
                }
            }
            case "remove" -> {
                if (npcs.remove(id)) {
                    plugin.send(sender, "npc-removed", "id", id);
                } else {
                    plugin.send(sender, "npc-missing", "id", id);
                }
            }
            default -> plugin.send(sender, "usage", "usage", usage);
        }
    }

    // ------------------------------------------------------------------ /ffa coins

    private void coins(CommandSender sender, String[] args) {
        String usage = "/ffa coins <give|set|take|get> <player> [amount]";
        if (args.length < 3) {
            plugin.send(sender, "usage", "usage", usage);
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        OfflinePlayer target = Bukkit.getPlayerExact(args[2]);
        if (target == null) {
            target = Bukkit.getOfflinePlayerIfCached(args[2]);
        }
        if (target == null) {
            plugin.send(sender, "player-not-found");
            return;
        }
        UUID uuid = target.getUniqueId();
        String name = target.getName() == null ? args[2] : target.getName();
        CoinManager coins = plugin.getCoinManager();

        if (action.equals("get")) {
            plugin.send(sender, "coins-balance", "player", name, "balance", Text.number(coins.get(uuid)));
            return;
        }
        if (args.length < 4) {
            plugin.send(sender, "usage", "usage", usage);
            return;
        }
        int amount;
        try {
            amount = Integer.parseInt(args[3]);
        } catch (NumberFormatException ex) {
            plugin.send(sender, "invalid-amount");
            return;
        }
        if (amount < 0) {
            plugin.send(sender, "invalid-amount");
            return;
        }

        switch (action) {
            case "give" -> coins.add(uuid, amount);
            case "set" -> coins.set(uuid, amount);
            case "take" -> coins.set(uuid, Math.max(0, coins.get(uuid) - amount));
            default -> {
                plugin.send(sender, "usage", "usage", usage);
                return;
            }
        }
        plugin.send(sender, "coins-updated", "player", name, "balance", Text.number(coins.get(uuid)));
    }

    // ------------------------------------------------------------------ tab completion

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("leaderboard")) {
            return args.length == 1 ? filter(List.of("kill", "coin", "playtime", "death"), args[0]) : List.of();
        }
        if (name.equals("kit")) {
            if (args.length == 1) {
                return filter(List.of("edit", "reset"), args[0]);
            }
            return args.length == 2 ? filter(kitIds(), args[1]) : List.of();
        }
        if (name.equals("shop") || name.equals("balance")) {
            return List.of();
        }
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of("balance"));
            if (isAdmin(sender)) {
                subs.addAll(List.of("setspawn", "start", "clear", "reload", "npc", "coins", "mahoraga"));
            }
            return filter(subs, args[0]);
        }
        if (!isAdmin(sender)) {
            return List.of();
        }
        String first = args[0].toLowerCase(Locale.ROOT);
        if (first.equals("start") && args.length == 2) {
            List<String> options = new ArrayList<>(kitIds());
            options.add("random");
            return filter(options, args[1]);
        }
        if (first.equals("mahoraga")) {
            if (args.length == 2) {
                return filter(List.of("give", "kill"), args[1]);
            }
            if (args.length == 3 && args[1].equalsIgnoreCase("give")) {
                return filter(onlineNames(), args[2]);
            }
        }
        if (first.equals("npc")) {
            if (args.length == 2) {
                return filter(List.of("spawn", "setskin", "move", "remove", "list"), args[1]);
            }
            if (args.length == 3) {
                String sub = args[1].toLowerCase(Locale.ROOT);
                if (sub.equals("setskin") || sub.equals("move") || sub.equals("remove")) {
                    return filter(new ArrayList<>(plugin.getNpcManager().ids()), args[2]);
                }
            }
        } else if (first.equals("coins")) {
            if (args.length == 2) {
                return filter(List.of("give", "set", "take", "get"), args[1]);
            }
            if (args.length == 3) {
                return filter(onlineNames(), args[2]);
            }
        }
        return List.of();
    }

    private List<String> kitIds() {
        List<String> ids = new ArrayList<>();
        for (Kit kit : plugin.getKitManager().enabled()) {
            ids.add(kit.getId());
        }
        return ids;
    }

    private static List<String> onlineNames() {
        List<String> names = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            names.add(player.getName());
        }
        return names;
    }

    private static List<String> filter(List<String> options, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(option);
            }
        }
        return out;
    }
}
