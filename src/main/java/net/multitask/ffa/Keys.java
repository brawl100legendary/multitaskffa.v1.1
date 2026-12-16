package net.multitask.ffa;

import java.util.Objects;
import org.bukkit.NamespacedKey;

/** Central place for every PersistentDataContainer key used by the plugin. */
public final class Keys {

    /** Byte 1 on every item granted by a rotating kit. */
    public static final NamespacedKey KIT_ITEM = key("kit_item");
    /** Byte 1 on shop items, the Crown, legendary items, etc. Survives rotations. */
    public static final NamespacedKey PERSISTENT_ITEM = key("persistent_item");
    /** String id of a legendary item. */
    public static final NamespacedKey LEGENDARY = key("legendary");
    /** Byte 1 on bows/crossbows whose projectiles ignite. */
    public static final NamespacedKey FLAMING = key("flaming");
    /** Integer: seconds after which a placed item is handed back. */
    public static final NamespacedKey REGEN_SECONDS = key("regen_seconds");
    /** String npc id stored on NPC entities. */
    public static final NamespacedKey NPC_ID = key("npc_id");
    /** String marker (kit id / shop id / free-form) stored next to custom_model_data. */
    public static final NamespacedKey MARKER = key("marker");
    /** Integer: index of the kit entry an item represents (used by /kit edit). */
    public static final NamespacedKey KIT_ENTRY = key("kit_entry");
    /** Byte 1: the item may never be dropped by the player. */
    public static final NamespacedKey NO_DROP = key("no_drop");
    /** Byte 1 on the Mahoraga summon item. */
    public static final NamespacedKey MAHORAGA_SUMMON = key("mahoraga_summon");
    /** String (owner uuid) on the Mahoraga golem entity. */
    public static final NamespacedKey MAHORAGA_ENTITY = key("mahoraga_entity");
    /** Byte 1 on the adaptation wheel display entities. */
    public static final NamespacedKey WHEEL = key("wheel");

    private Keys() {
    }

    private static NamespacedKey key(String path) {
        return Objects.requireNonNull(NamespacedKey.fromString("multitaskffa:" + path));
    }
}
