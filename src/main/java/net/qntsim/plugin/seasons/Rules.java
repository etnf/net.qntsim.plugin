package net.qntsim.plugin.seasons;

import net.qntsim.plugin.calendar.Calendar;
import net.qntsim.plugin.calendar.Season;
import org.bukkit.World;
import org.bukkit.block.Block;

/** Which multipliers apply where (_docs/plugin/seasons.md#effects-per-season). Main thread. */
final class Rules {
    private final SeasonsConfig config;
    private final Calendar calendar;

    Rules(SeasonsConfig config, Calendar calendar) {
        this.config = config;
        this.calendar = calendar;
    }

    SeasonsConfig config() {
        return config;
    }

    World world() {
        return calendar.world();
    }

    Season season() {
        return calendar.date().season();
    }

    /** The world-wide spawn values: temperate in the current season. */
    Modifiers temperate() {
        return forClass(BiomeClass.TEMPERATE);
    }

    /** seasons.modifiers.<season>.<class> */
    Modifiers forClass(BiomeClass c) {
        return config.modifiers().get(season()).get(c);
    }

    /** seasons.weather.<season>: one weather per world. */
    Weather weather() {
        return config.weather().get(season());
    }

    /** The class from the biome at the exact block (biomes are 3D). */
    BiomeClass classAt(Block b) {
        return config.classOf(b.getWorld().getBiome(b.getX(), b.getY(), b.getZ()));
    }

    boolean isNight() {
        return config.isNight(world().getTime());
    }
}
