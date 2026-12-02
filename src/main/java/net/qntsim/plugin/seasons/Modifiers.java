package net.qntsim.plugin.seasons;

/** Multipliers of vanilla for one biome class in one season (1 = vanilla). All from config.yml. */
public record Modifiers(double cropOutdoors, double cropIndoors, double spawnPassive, double spawnHostileDay,
                        double spawnHostileNight) {
}
