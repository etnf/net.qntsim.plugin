package net.qntsim.plugin.seasons;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.kyori.adventure.key.Key;
import net.qntsim.plugin.calendar.Season;
import net.qntsim.plugin.config.ConfigReader;
import org.bukkit.Material;
import org.bukkit.Registry;
import org.bukkit.block.Biome;

/** The {@code seasons:} section, validated (_docs/plugin/seasons.md#config). */
public record SeasonsConfig(boolean enabled, int transitionMinutes, int transitionSteps, int tickBudgetMs,
                            int nightStart, int nightEnd, Map<String, BiomeClass> biomeClasses,
                            Set<Material> crops, boolean boneMealIgnoresSeason, boolean leavesAreRoof,
                            Map<Season, Map<BiomeClass, Modifiers>> modifiers, Map<Season, Weather> weather,
                            int snowChunkChance, int thawMinutes, int lateThawSeconds, int snowMaxBlockLight,
                            boolean freezeFromEdges, double winterTemperature, boolean swampGrassFollowsSeason,
                            Map<Season, String[]> colors) {

    /** Nether and End biomes are never classified: the feature only works in the overworld. */
    private static final Set<String> NOT_OVERWORLD = Set.of("basalt_deltas", "crimson_forest", "nether_wastes",
            "soul_sand_valley", "warped_forest", "end_barrens", "end_highlands", "end_midlands", "small_end_islands",
            "the_end", "the_void");
    /** The plugin's own seasonal biomes (datapack namespace). */
    public static final String OWN_NAMESPACE = "qntsim";

    static SeasonsConfig read(ConfigReader c, java.util.logging.Logger log) {
        Registry<Biome> biomes = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME);
        Map<String, BiomeClass> classes = new HashMap<>();
        for (BiomeClass bc : List.of(BiomeClass.COLD, BiomeClass.VANILLA, BiomeClass.CAVE)) {
            String path = "seasons.biomes." + bc.name().toLowerCase(Locale.ROOT);
            for (String name : c.getNameList(path)) {
                String id = name.contains(":") ? name : "minecraft:" + name;
                if (biomes.get(Key.key(id)) == null) {
                    c.warn(path + ": unknown biome " + name + "; skipped");
                } else if (classes.putIfAbsent(id, bc) != null) {
                    c.warn(path + ": " + name + " is already in " + classes.get(id).name().toLowerCase(Locale.ROOT) + "; skipped");
                }
            }
        }
        Set<String> temperate = new TreeSet<>();
        for (Biome b : biomes) {
            String id = b.getKey().asString();
            if (!classes.containsKey(id) && !b.getKey().getNamespace().equals(OWN_NAMESPACE)
                    && !NOT_OVERWORLD.contains(b.getKey().getKey())) {
                classes.put(id, BiomeClass.TEMPERATE);
                temperate.add(b.getKey().getNamespace().equals("minecraft") ? b.getKey().getKey() : id);
            }
        }
        log.info("Seasons: temperate (not listed in config): " + String.join(", ", temperate));

        Set<Material> crops = new HashSet<>();
        for (String name : c.getNameList("seasons.crops")) {
            Material m = Material.matchMaterial(name);
            if (m == null || !m.isBlock()) {
                c.warn("seasons.crops: unknown block " + name + "; skipped");
            } else {
                crops.add(m);
            }
        }

        Map<Season, Map<BiomeClass, Modifiers>> mods = new EnumMap<>(Season.class);
        Map<Season, Weather> weather = new EnumMap<>(Season.class);
        Map<Season, String[]> colors = new EnumMap<>(Season.class);
        for (Season s : Season.values()) {
            Map<BiomeClass, Modifiers> perClass = new EnumMap<>(BiomeClass.class);
            for (BiomeClass bc : BiomeClass.values()) {
                String p = "seasons.modifiers." + s.id() + "." + bc.name().toLowerCase(Locale.ROOT) + ".";
                perClass.put(bc, new Modifiers(
                        c.getDouble(p + "crop_growth.outdoors", 0, 2), c.getDouble(p + "crop_growth.indoors", 0, 2),
                        c.getDouble(p + "spawns.passive", 0, 10), c.getDouble(p + "spawns.hostile_day", 0, 10),
                        c.getDouble(p + "spawns.hostile_night", 0, 10)));
            }
            mods.put(s, perClass);
            String w = "seasons.weather." + s.id() + ".";
            weather.put(s, new Weather(c.getDouble(w + "rain", 0, 10), c.getDouble(w + "thunder", 0, 10)));
        }
        for (Season s : List.of(Season.FALL, Season.WINTER)) {
            String p = "seasons.colors." + s.id() + ".";
            colors.put(s, new String[] {color(c, p + "grass"), color(c, p + "foliage"), color(c, p + "sky"), color(c, p + "fog")});
        }
        return new SeasonsConfig(
                c.getBoolean("seasons.enabled"),
                c.getInt("seasons.transition_minutes", 1, 1440),
                c.getInt("seasons.transition_steps", 1, 20),
                c.getInt("seasons.tick_budget_ms", 1, 20),
                c.getInt("seasons.night_start", 0, 23999),
                c.getInt("seasons.night_end", 0, 23999),
                Map.copyOf(classes), Set.copyOf(crops),
                c.getBoolean("seasons.crop_rules.bone_meal_ignores_season"),
                c.getBoolean("seasons.crop_rules.leaves_are_roof"),
                mods, weather,
                c.getInt("seasons.snow.chunk_chance", 1, 100000),
                c.getInt("seasons.snow.thaw_minutes", 1, 10080),
                c.getInt("seasons.snow.late_thaw_seconds", 1, 3600),
                c.getInt("seasons.snow.max_block_light", 0, 15),
                c.getBoolean("seasons.snow.freeze_from_edges"),
                c.getDouble("seasons.visuals.winter_temperature", -2, 0.14),
                c.getBoolean("seasons.visuals.swamp_grass_follows_season"),
                colors);
    }

    private static String color(ConfigReader c, String path) {
        return c.getString(path, s -> s.matches("#[0-9A-Fa-f]{6}"), "a colour like #A1B2C3").toUpperCase(Locale.ROOT);
    }

    public BiomeClass classOf(Biome biome) {
        return biomeClasses.getOrDefault(biome.getKey().asString(), BiomeClass.TEMPERATE);
    }

    /** True if the world time (0–23999) is in the night window. */
    public boolean isNight(long timeOfDay) {
        return nightStart <= nightEnd ? timeOfDay >= nightStart && timeOfDay < nightEnd
                : timeOfDay >= nightStart || timeOfDay < nightEnd;
    }
}
