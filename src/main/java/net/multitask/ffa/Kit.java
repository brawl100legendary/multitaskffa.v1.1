package net.multitask.ffa;

import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.inventory.ItemStack;

/** Immutable kit definition loaded from config.yml. */
public final class Kit {

    /** One concrete item of a kit. {@code slot} is null for "normal inventory". */
    public record Entry(String slot, ItemStack item) {
    }

    private final String id;
    private final String name;
    private final String titlePrefix;
    private final String titleSuffix;
    private final boolean enabled;
    private final boolean infiniteBuffs;
    private final boolean replaceHelmetIfPumpkin;
    private final List<Entry> entries;

    public Kit(String id, String name, String titlePrefix, String titleSuffix, boolean enabled,
               boolean infiniteBuffs, boolean replaceHelmetIfPumpkin, List<Entry> entries) {
        this.id = id;
        this.name = name;
        this.titlePrefix = titlePrefix == null ? "" : titlePrefix;
        this.titleSuffix = titleSuffix == null ? "" : titleSuffix;
        this.enabled = enabled;
        this.infiniteBuffs = infiniteBuffs;
        this.replaceHelmetIfPumpkin = replaceHelmetIfPumpkin;
        this.entries = List.copyOf(entries);
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isInfiniteBuffs() {
        return infiniteBuffs;
    }

    public boolean isReplaceHelmetIfPumpkin() {
        return replaceHelmetIfPumpkin;
    }

    public List<Entry> getEntries() {
        return entries;
    }

    /** Title text including the optional resource-pack icon prefix/suffix. */
    public Component title() {
        return Text.parse(titlePrefix + name + titleSuffix);
    }
}
