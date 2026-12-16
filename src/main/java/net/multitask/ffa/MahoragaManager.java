package net.multitask.ffa;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.block.Action;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Mahoraga shikigami: summon item, scene (players are frozen and turned towards the summon point, game mode is
 * never changed), configurable IronGolem, adaptation wheel (ItemDisplay) on the golem and on the summoner's
 * head, shared per-attack-type adaptation and the death rules.
 */
public final class MahoragaManager implements Listener {

    public static final List<String> TYPES = List.of(
            "sword", "axe", "tnt_minecart", "tnt", "mace", "spear", "crossbow", "bow");

    private static final class Instance {
        UUID owner;
        String ownerName;
        IronGolem golem;
        ItemDisplay golemWheel;
        ItemDisplay ownerWheel;
        final Map<String, Integer> hits = new HashMap<>();
        final Map<String, Integer> levels = new HashMap<>();
        float spin;
        boolean ready;
        boolean removed;
        BukkitTask ai;
        BukkitTask follow;
        BukkitTask scene;
        final List<UUID> audience = new ArrayList<>();
    }

    private final MultiTaskFFA plugin;
    private final ItemFactory itemFactory;
    private final Map<UUID, Instance> byOwner = new HashMap<>();
    private final Map<UUID, Instance> byGolem = new HashMap<>();
    private final Map<UUID, Long> cooldownUntil = new HashMap<>();
    private final Set<UUID> frozen = new HashSet<>();

    public MahoragaManager(MultiTaskFFA plugin, ItemFactory itemFactory) {
        this.plugin = plugin;
        this.itemFactory = itemFactory;
    }

    // ------------------------------------------------------------------ config

    private ConfigurationSection cfg() {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("mahoraga");
        return section != null ? section : plugin.getConfig().createSection("mahoraga");
    }

    public boolean isEnabled() {
        return cfg().getBoolean("enabled", true);
    }

    public int activeCount() {
        return byOwner.size();
    }

    // ------------------------------------------------------------------ summon item

    /** The tradable summon item (never droppable, survives kit rotations). */
    public ItemStack createSummonItem() {
        ConfigurationSection section = cfg().getConfigurationSection("summon-item");
        Map<String, Object> spec = new HashMap<>();
        if (section != null) {
            spec.putAll(section.getValues(false));
        }
        spec.putIfAbsent("material", "ECHO_SHARD");
        spec.putIfAbsent("name", "&4&lПризыв Махорагу");
        spec.put("no-drop", true);
        List<ItemStack> built = itemFactory.build(spec, "mahoraga_summon");
        ItemStack item = built.isEmpty() ? new ItemStack(Material.ECHO_SHARD) : built.get(0);
        item.setAmount(1);
        ItemFactory.tag(item, Keys.MAHORAGA_SUMMON);
        ItemFactory.tag(item, Keys.NO_DROP);
        ItemFactory.tag(item, Keys.PERSISTENT_ITEM);
        return item;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUseItem(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack stack = player.getInventory().getItemInMainHand();
        if (!ItemFactory.isMahoragaSummon(stack)) {
            return;
        }
        event.setCancelled(true);
        if (frozen.contains(player.getUniqueId())) {
            return;
        }
        if (!summon(player)) {
            return;
        }
        if (player.getGameMode() != GameMode.CREATIVE) {
            int left = stack.getAmount() - 1;
            if (left <= 0) {
                player.getInventory().setItemInMainHand(null);
            } else {
                stack.setAmount(left);
                player.getInventory().setItemInMainHand(stack);
            }
        }
    }

    // ------------------------------------------------------------------ summon

    /** Starts the summon scene. Returns false (and tells the player why) when it is not allowed right now. */
    public boolean summon(Player owner) {
        ConfigurationSection c = cfg();
        if (!isEnabled()) {
            plugin.send(owner, "mahoraga-disabled");
            return false;
        }
        if (byOwner.containsKey(owner.getUniqueId())) {
            plugin.send(owner, "mahoraga-already");
            return false;
        }
        if (byOwner.size() >= Math.max(1, c.getInt("max-active", 1))) {
            plugin.send(owner, "mahoraga-limit");
            return false;
        }
        long now = System.currentTimeMillis();
        Long until = cooldownUntil.get(owner.getUniqueId());
        if (until != null && until > now) {
            plugin.send(owner, "mahoraga-cooldown", "seconds", String.valueOf((until - now + 999) / 1000));
            return false;
        }
        long cooldown = Math.max(0L, c.getLong("cooldown-seconds", 600L));
        if (cooldown > 0) {
            cooldownUntil.put(owner.getUniqueId(), now + cooldown * 1000L);
        }

        Location point = spawnPoint(owner);
        World world = point.getWorld();
        if (world == null) {
            return false;
        }

        Instance inst = new Instance();
        inst.owner = owner.getUniqueId();
        inst.ownerName = owner.getName();
        inst.golem = spawnGolem(point, owner);
        inst.golemWheel = spawnWheel(point.clone().add(0, c.getDouble("wheel.golem-offset-y", 3.3), 0));
        inst.ownerWheel = spawnWheel(owner.getLocation().add(0, c.getDouble("wheel.owner-offset-y", 2.5), 0));
        if (!c.getBoolean("wheel.owner-sees-own-wheel", false)) {
            owner.hideEntity(plugin, inst.ownerWheel);
        }
        byOwner.put(inst.owner, inst);
        byGolem.put(inst.golem.getUniqueId(), inst);

        inst.follow = Bukkit.getScheduler().runTaskTimer(plugin, () -> follow(inst), 2L, 2L);
        startScene(inst, point, owner);
        return true;
    }

    private Location spawnPoint(Player owner) {
        Location base = owner.getLocation();
        Vector dir = base.getDirection().setY(0);
        if (dir.lengthSquared() < 1.0E-4) {
            dir = new Vector(0, 0, 1);
        }
        dir.normalize().multiply(Math.max(2.0, cfg().getDouble("spawn-distance", 6.0)));
        Location t = base.clone().add(dir);
        t.setPitch(0f);
        for (int i = 0; i < 3 && (!t.getBlock().isPassable() || !t.clone().add(0, 1, 0).getBlock().isPassable()); i++) {
            t.add(0, 1, 0);
        }
        for (int i = 0; i < 8 && t.clone().add(0, -1, 0).getBlock().isPassable()
                && t.getY() > t.getWorld().getMinHeight() + 1; i++) {
            t.add(0, -1, 0);
        }
        if (!t.getBlock().isPassable()) {
            t = base.clone();
        }
        Vector toOwner = base.toVector().subtract(t.toVector()).setY(0);
        if (toOwner.lengthSquared() > 1.0E-4) {
            t.setDirection(toOwner);
        }
        return t;
    }

    private IronGolem spawnGolem(Location point, Player owner) {
        ConfigurationSection g = cfg().getConfigurationSection("golem");
        final String name = g == null ? "&4&lМахорага" : g.getString("name", "&4&lМахорага");
        final double health = g == null ? 400 : g.getDouble("health", 400);
        final double speed = g == null ? 0.45 : g.getDouble("speed", 0.45);
        final double damage = g == null ? 18 : g.getDouble("attack-damage", 18);
        final double knockback = g == null ? 1.0 : g.getDouble("knockback-resistance", 1.0);
        final double follow = g == null ? 64 : g.getDouble("follow-range", 64);
        final double armor = g == null ? 0 : g.getDouble("armor", 0);
        final String ownerId = owner.getUniqueId().toString();

        return point.getWorld().spawn(point, IronGolem.class, golem -> {
            golem.setPlayerCreated(false);
            golem.setPersistent(false);
            golem.setRemoveWhenFarAway(false);
            golem.customName(Text.parse(name));
            golem.setCustomNameVisible(true);
            setAttribute(golem, Attribute.MAX_HEALTH, health);
            setAttribute(golem, Attribute.MOVEMENT_SPEED, speed);
            setAttribute(golem, Attribute.ATTACK_DAMAGE, damage);
            setAttribute(golem, Attribute.KNOCKBACK_RESISTANCE, knockback);
            setAttribute(golem, Attribute.FOLLOW_RANGE, follow);
            setAttribute(golem, Attribute.ARMOR, armor);
            golem.setHealth(health);
            golem.setAI(false);          // frozen until the scene is over
            golem.setInvulnerable(true);
            golem.getPersistentDataContainer().set(Keys.MAHORAGA_ENTITY, PersistentDataType.STRING, ownerId);
        });
    }

    private static void setAttribute(LivingEntity entity, Attribute attribute, double value) {
        AttributeInstance instance = entity.getAttribute(attribute);
        if (instance != null) {
            instance.setBaseValue(value);
        }
    }

    // ------------------------------------------------------------------ scene

    private void startScene(Instance inst, Location point, Player owner) {
        ConfigurationSection scene = cfg().getConfigurationSection("scene");
        final int duration = Math.max(1, scene == null ? 40 : scene.getInt("duration-ticks", 40));
        final boolean freeze = scene == null || scene.getBoolean("freeze", true);
        final double radius = scene == null ? 0 : scene.getDouble("radius", 0);
        final float smooth = (float) Math.max(0.05, Math.min(1.0, scene == null ? 0.35 : scene.getDouble("turn-smoothing", 0.35)));
        World world = point.getWorld();

        for (Player p : world.getPlayers()) {
            if (radius > 0 && p.getLocation().distanceSquared(point) > radius * radius) {
                continue;
            }
            inst.audience.add(p.getUniqueId());
            if (freeze) {
                frozen.add(p.getUniqueId());
            }
        }

        // effects: sound, lightning, soul fire
        world.strikeLightningEffect(point);
        world.spawnParticle(Particle.SOUL_FIRE_FLAME, point.clone().add(0, 1.2, 0), 80, 0.8, 1.2, 0.8, 0.02);
        for (UUID id : inst.audience) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                p.playSound(p.getLocation(), Sound.ENTITY_WITHER_SPAWN, 0.7f, 0.6f);
                p.playSound(p.getLocation(), Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 1f, 0.8f);
            }
        }
        plugin.getHud().notice(Text.parse(Text.replace(plugin.getConfig().getString("hud.mahoraga-format",
                        "&4Призван Махорага! &7Призыватель: &f{player}"), "player", inst.ownerName)),
                duration + 60, net.kyori.adventure.bossbar.BossBar.Color.RED);

        final Location target = point.clone().add(0, 1.5, 0);
        inst.scene = new BukkitRunnable() {
            private int tick = 0;

            @Override
            public void run() {
                tick++;
                for (UUID id : inst.audience) {
                    Player p = Bukkit.getPlayer(id);
                    if (p != null && p.isOnline() && p.getWorld().equals(world)) {
                        turnTowards(p, target, smooth);
                    }
                }
                if (tick >= duration) {
                    cancel();
                    inst.scene = null;
                    endScene(inst);
                }
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private static void turnTowards(Player player, Location target, float smooth) {
        Location eye = player.getEyeLocation();
        Vector to = target.toVector().subtract(eye.toVector());
        if (to.lengthSquared() < 1.0E-6) {
            return;
        }
        Location look = eye.clone().setDirection(to);
        float dyaw = wrap(look.getYaw() - eye.getYaw());
        float yaw = eye.getYaw() + dyaw * smooth;
        float pitch = eye.getPitch() + (look.getPitch() - eye.getPitch()) * smooth;
        player.setRotation(yaw, pitch);
    }

    private static float wrap(float degrees) {
        float d = (degrees + 540f) % 360f - 180f;
        return d;
    }

    private void endScene(Instance inst) {
        for (UUID id : inst.audience) {
            frozen.remove(id);
        }
        inst.audience.clear();
        if (inst.removed || inst.golem == null || !inst.golem.isValid()) {
            return;
        }
        inst.golem.setInvulnerable(false);
        inst.golem.setAI(true);
        inst.ready = true;
        inst.ai = Bukkit.getScheduler().runTaskTimer(plugin, () -> think(inst), 10L, 10L);
    }

    // ------------------------------------------------------------------ AI / following

    private void think(Instance inst) {
        if (inst.removed) {
            return;
        }
        if (inst.golem == null || !inst.golem.isValid()) {
            remove(inst, "golem-lost");
            return;
        }
        double range = cfg().getDouble("golem.target-range", 48.0);
        Player best = null;
        double bestDist = range * range;
        for (Player p : inst.golem.getWorld().getPlayers()) {
            if (p.getUniqueId().equals(inst.owner) || p.isDead()) {
                continue;
            }
            GameMode mode = p.getGameMode();
            if (mode != GameMode.SURVIVAL && mode != GameMode.ADVENTURE) {
                continue;
            }
            double dist = p.getLocation().distanceSquared(inst.golem.getLocation());
            if (dist < bestDist) {
                bestDist = dist;
                best = p;
            }
        }
        if (best == null) {
            inst.golem.setTarget(null);
            return;
        }
        if (!best.equals(inst.golem.getTarget())) {
            inst.golem.setTarget(best);
        }
        inst.golem.getPathfinder().moveTo(best.getLocation(), 1.0);
    }

    private void follow(Instance inst) {
        if (inst.removed) {
            return;
        }
        if (inst.golem == null || !inst.golem.isValid()) {
            remove(inst, "golem-lost");
            return;
        }
        ConfigurationSection c = cfg();
        if (inst.golemWheel != null && inst.golemWheel.isValid()) {
            inst.golemWheel.teleport(inst.golem.getLocation().add(0, c.getDouble("wheel.golem-offset-y", 3.3), 0));
        }
        Player owner = Bukkit.getPlayer(inst.owner);
        if (owner != null && owner.isOnline() && inst.ownerWheel != null && inst.ownerWheel.isValid()) {
            double offset = c.getDouble("wheel.owner-offset-y", 2.5) - (owner.isSneaking() ? 0.3 : 0.0);
            inst.ownerWheel.teleport(owner.getLocation().add(0, offset, 0));
        }
    }

    // ------------------------------------------------------------------ wheel

    private ItemDisplay spawnWheel(Location location) {
        final ItemStack item = wheelItem(0);
        return location.getWorld().spawn(location, ItemDisplay.class, display -> {
            display.setItemStack(item);
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            display.setBillboard(Display.Billboard.VERTICAL);
            display.setPersistent(false);
            display.setTeleportDuration(2);
            display.setTransformation(transformation(0f));
            display.getPersistentDataContainer().set(Keys.WHEEL, PersistentDataType.BYTE, (byte) 1);
        });
    }

    private Transformation transformation(float angle) {
        float scale = (float) cfg().getDouble("wheel.scale", 1.2);
        return new Transformation(new Vector3f(), new AxisAngle4f(angle, 0f, 0f, 1f),
                new Vector3f(scale, scale, scale), new AxisAngle4f());
    }

    private ItemStack wheelItem(int stage) {
        ConfigurationSection w = cfg().getConfigurationSection("wheel");
        String materialName = w == null ? "CLOCK" : w.getString("material", "CLOCK");
        Material material = Material.matchMaterial(materialName);
        if (material == null || material.isAir() || !material.isItem()) {
            material = Material.CLOCK;
        }
        final int base = w == null ? 7000 : w.getInt("custom-model-data-base", 7000);
        final String model = w == null ? "" : w.getString("item-model", "");
        ItemStack item = new ItemStack(material);
        item.editMeta(meta -> ItemFactory.applyModel(meta, base > 0 ? base + stage : 0, model));
        return item;
    }

    /** Stage shown by the wheel: sum of all adaptation levels, capped. */
    private int stageOf(Instance inst) {
        int sum = 0;
        for (int level : inst.levels.values()) {
            sum += level;
        }
        return Math.min(sum, Math.max(1, cfg().getInt("wheel.max-stage", 32)));
    }

    private void refreshWheel(Instance inst) {
        inst.spin += (float) Math.toRadians(cfg().getDouble("wheel.degrees-per-level", 45.0));
        ItemStack item = wheelItem(stageOf(inst));
        Transformation transformation = transformation(inst.spin);
        for (ItemDisplay display : new ItemDisplay[]{inst.golemWheel, inst.ownerWheel}) {
            if (display == null || !display.isValid()) {
                continue;
            }
            display.setItemStack(item);
            display.setInterpolationDelay(0);
            display.setInterpolationDuration(10);
            display.setTransformation(transformation);
        }
    }

    // ------------------------------------------------------------------ adaptation

    private static String meleeType(Material material) {
        String name = material.name();
        if (material == Material.MACE) {
            return "mace";
        }
        if (name.endsWith("_SWORD")) {
            return "sword";
        }
        if (name.endsWith("_AXE")) {
            return "axe";
        }
        if (name.endsWith("_SPEAR")) {
            return "spear";
        }
        return null;
    }

    private static String classify(Entity damager) {
        if (damager instanceof TNTPrimed) {
            return "tnt";
        }
        if (damager instanceof ExplosiveMinecart) {
            return "tnt_minecart";
        }
        if (damager instanceof AbstractArrow arrow) {
            ItemStack weapon = arrow.getWeapon();
            return weapon != null && weapon.getType() == Material.CROSSBOW ? "crossbow" : "bow";
        }
        if (damager instanceof Player player) {
            return meleeType(player.getInventory().getItemInMainHand().getType());
        }
        return null;
    }

    private double resistance(Instance inst, String type) {
        ConfigurationSection a = cfg().getConfigurationSection("adaptation");
        double perLevel = a == null ? 20.0 : a.getDouble("percent-per-level", 20.0);
        double cap = a == null ? 80.0 : a.getDouble("max-resistance-percent", 80.0);
        double percent = Math.min(cap, inst.levels.getOrDefault(type, 0) * perLevel);
        return Math.max(0.0, Math.min(100.0, percent)) / 100.0;
    }

    private void registerHit(Instance inst, String type) {
        ConfigurationSection a = cfg().getConfigurationSection("adaptation");
        int need = Math.max(1, a == null ? 3 : a.getInt("hits-per-level." + type, 3));
        int maxLevel = Math.max(1, a == null ? 4 : a.getInt("max-level", 4));
        int level = inst.levels.getOrDefault(type, 0);
        int hits = inst.hits.merge(type, 1, Integer::sum);
        if (level >= maxLevel || hits < need) {
            return;
        }
        inst.hits.put(type, 0);
        inst.levels.put(type, level + 1);
        refreshWheel(inst);
        Player owner = Bukkit.getPlayer(inst.owner);
        if (owner != null) {
            plugin.send(owner, "mahoraga-adapted", "type", typeName(type),
                    "level", String.valueOf(level + 1),
                    "percent", String.valueOf((int) Math.round(resistance(inst, type) * 100)));
        }
        inst.golem.getWorld().spawnParticle(Particle.END_ROD, inst.golem.getLocation().add(0, 2, 0),
                25, 0.5, 0.8, 0.5, 0.05);
        inst.golem.getWorld().playSound(inst.golem.getLocation(), Sound.BLOCK_BELL_USE, 1f, 0.7f);
    }

    private String typeName(String type) {
        return plugin.getConfig().getString("mahoraga.adaptation.names." + type, type);
    }

    /** Lets the creator know the current resistance (used by /ffa mahoraga info). */
    public String describe(Player owner) {
        Instance inst = byOwner.get(owner.getUniqueId());
        if (inst == null) {
            return "-";
        }
        StringBuilder sb = new StringBuilder();
        for (String type : TYPES) {
            sb.append(typeName(type).toLowerCase(Locale.ROOT)).append(": ")
                    .append(inst.levels.getOrDefault(type, 0)).append(" (")
                    .append((int) Math.round(resistance(inst, type) * 100)).append("%) ");
        }
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        Entity damager = event.getDamager();
        Entity victim = event.getEntity();

        if (damager instanceof Player attacker && frozen.contains(attacker.getUniqueId())) {
            event.setCancelled(true);
            return;
        }

        // the golem hits players only, never its creator
        Instance attackerInst = byGolem.get(damager.getUniqueId());
        if (attackerInst != null) {
            if (!attackerInst.ready || !(victim instanceof Player target)
                    || target.getUniqueId().equals(attackerInst.owner)) {
                event.setCancelled(true);
            }
            return;
        }

        Instance inst = byGolem.get(victim.getUniqueId());
        boolean victimIsGolem = inst != null;
        if (inst == null && victim instanceof Player player) {
            inst = byOwner.get(player.getUniqueId());
        }
        if (inst == null) {
            return;
        }
        if (victimIsGolem) {
            Player source = null;
            if (damager instanceof Player p) {
                source = p;
            } else if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Player p) {
                source = p;
            }
            if (!inst.ready || (source != null && source.getUniqueId().equals(inst.owner))) {
                event.setCancelled(true);
                return;
            }
        }

        String type = classify(damager);
        if (type == null) {
            return;
        }
        double resist = resistance(inst, type);
        if (resist > 0) {
            event.setDamage(event.getDamage() * (1.0 - resist));
        }
        registerHit(inst, type); // shared between the golem and its creator
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTarget(EntityTargetLivingEntityEvent event) {
        Instance inst = byGolem.get(event.getEntity().getUniqueId());
        if (inst == null || event.getTarget() == null) {
            return;
        }
        if (!(event.getTarget() instanceof Player target) || target.getUniqueId().equals(inst.owner)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDeath(EntityDeathEvent event) {
        Instance golemInst = byGolem.get(event.getEntity().getUniqueId());
        if (golemInst != null) {
            event.getDrops().clear();
            event.setDroppedExp(0);
            remove(golemInst, "golem-killed");
            return;
        }
        if (event.getEntity() instanceof Player player) {
            Instance inst = byOwner.get(player.getUniqueId());
            if (inst != null) {
                remove(inst, "owner-died");
            }
            frozen.remove(player.getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        frozen.remove(id);
        Instance inst = byOwner.get(id);
        if (inst != null) {
            remove(inst, "owner-left");
        }
    }

    // ------------------------------------------------------------------ scene freeze

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (frozen.isEmpty() || !frozen.contains(event.getPlayer().getUniqueId())) {
            return;
        }
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        Location fixed = from.clone();
        // falling is allowed, walking, jumping and mouse look are not (the plugin turns the view itself)
        fixed.setY(Math.min(to.getY(), from.getY()));
        event.setTo(fixed);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteractFrozen(PlayerInteractEvent event) {
        if (!frozen.isEmpty() && frozen.contains(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLaunch(ProjectileLaunchEvent event) {
        if (event.getEntity().getShooter() instanceof Player shooter && frozen.contains(shooter.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /** True while the player is held by the summon scene. */
    public boolean isFrozen(Player player) {
        return frozen.contains(player.getUniqueId());
    }

    // ------------------------------------------------------------------ crediting / removal

    /** Owner of the Mahoraga that dealt the last damage to {@code victim}, or null. */
    public Player creditedOwner(Player victim) {
        EntityDamageEvent last = victim.getLastDamageCause();
        if (last instanceof EntityDamageByEntityEvent byEntity) {
            Instance inst = byGolem.get(byEntity.getDamager().getUniqueId());
            if (inst != null) {
                return Bukkit.getPlayer(inst.owner);
            }
        }
        return null;
    }

    public void removeAll(String reason) {
        for (Instance inst : new ArrayList<>(byOwner.values())) {
            remove(inst, reason);
        }
        frozen.clear();
    }

    private void remove(Instance inst, String reason) {
        if (inst.removed) {
            return;
        }
        inst.removed = true;
        for (BukkitTask task : new BukkitTask[]{inst.ai, inst.follow, inst.scene}) {
            if (task != null) {
                task.cancel();
            }
        }
        for (UUID id : inst.audience) {
            frozen.remove(id);
        }
        byOwner.remove(inst.owner);
        if (inst.golem != null) {
            byGolem.remove(inst.golem.getUniqueId());
            inst.golem.remove();
        }
        if (inst.golemWheel != null) {
            inst.golemWheel.remove();
        }
        if (inst.ownerWheel != null) {
            inst.ownerWheel.remove();
        }
        if (!"shutdown".equals(reason)) {
            Bukkit.broadcast(plugin.msg("mahoraga-gone", "player", inst.ownerName));
        }
    }
}
