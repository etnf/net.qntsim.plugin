package net.qntsim.plugin.seasons;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Logger;
import java.util.stream.Stream;
import net.kyori.adventure.key.Key;
import net.qntsim.plugin.calendar.Season;
import net.qntsim.plugin.util.AtomicFiles;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * Writes {@code <world>/datapacks/qntsim-seasons/}: for each temperate vanilla biome a copy per seasonal look
 * (_docs/plugin/seasons.md#visuals). Datapacks load before plugins, so a change takes effect after the next restart.
 */
final class SeasonalDatapack {
    static final String NAME = "qntsim-seasons";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Temperate biome → its look copies are in the loaded registry. */
    record Result(List<String> biomes, boolean loaded) {
    }

    static Result write(Plugin plugin, SeasonsConfig config, Looks looks) throws IOException {
        Logger log = plugin.getLogger();
        Map<String, int[]> table = startColors(plugin);
        ClassLoader server = Bukkit.getServer().getClass().getClassLoader();
        int[] fall = parse(config.colors().get(Season.FALL));
        int[] winter = parse(config.colors().get(Season.WINTER));
        // Sky and fog a biome doesn't set come from the overworld dimension type.
        JsonObject dimension = read(server, "data/minecraft/dimension_type/overworld.json");
        JsonObject dimAttributes = dimension == null ? new JsonObject() : dimension.getAsJsonObject("attributes");
        int defaultSky = colorAttribute(dimAttributes, SKY, 0x78A7FF);
        int defaultFog = colorAttribute(dimAttributes, FOG, 0xC0D8FF);

        Map<String, String> files = new TreeMap<>();
        files.put("pack.mcmeta", GSON.toJson(packMeta(server)));
        List<String> biomes = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (Map.Entry<String, BiomeClass> e : new TreeMap<>(config.biomeClasses()).entrySet()) {
            if (e.getValue() != BiomeClass.TEMPERATE) {
                continue;
            }
            String id = e.getKey();
            JsonObject vanilla = id.startsWith("minecraft:") ? read(server, "data/minecraft/worldgen/biome/" + id.substring(10) + ".json") : null;
            if (vanilla == null) {
                skipped.add(id);
                continue;
            }
            String biome = id.substring(10);
            JsonObject effects = vanilla.getAsJsonObject("effects");
            int[] start = table.get(biome);
            int grass0 = effects.has("grass_color") ? Looks.parse(effects.get("grass_color").getAsString()) : start == null ? -1 : start[0];
            int foliage0 = effects.has("foliage_color") ? Looks.parse(effects.get("foliage_color").getAsString()) : start == null ? -1 : start[1];
            if (grass0 < 0 || foliage0 < 0) {
                skipped.add(id + " (no start colour)");
                continue;
            }
            JsonObject attributes = vanilla.has("attributes") ? vanilla.getAsJsonObject("attributes") : new JsonObject();
            int[] startColors = {grass0, foliage0, colorAttribute(attributes, SKY, defaultSky), colorAttribute(attributes, FOG, defaultFog)};
            for (int look = 1; look < looks.count(); look++) {
                JsonObject copy = vanilla.deepCopy();
                JsonObject fx = copy.getAsJsonObject("effects");
                int[] c = looks.colors(look, startColors, fall, winter);
                fx.addProperty("grass_color", Looks.hex(c[0]));
                fx.addProperty("foliage_color", Looks.hex(c[1]));
                if (!copy.has("attributes")) {
                    copy.add("attributes", new JsonObject());
                }
                copy.getAsJsonObject("attributes").addProperty(SKY, Looks.hex(c[2]));
                copy.getAsJsonObject("attributes").addProperty(FOG, Looks.hex(c[3]));
                if (config.swampGrassFollowsSeason() && fx.has("grass_color_modifier")
                        && fx.get("grass_color_modifier").getAsString().equals("swamp")) {
                    fx.remove("grass_color_modifier"); // swamp ignores grass_color otherwise
                }
                if (looks.isWinter(look)) {
                    copy.addProperty("temperature", config.winterTemperature()); // below 0.15: the client draws snowfall
                    copy.remove("temperature_modifier");
                    copy.addProperty("has_precipitation", true);
                }
                files.put("data/" + SeasonsConfig.OWN_NAMESPACE + "/worldgen/biome/" + biome + "_" + looks.suffix(look) + ".json", GSON.toJson(copy));
            }
            biomes.add(biome);
        }
        if (!skipped.isEmpty()) {
            log.warning("Seasons: no seasonal look for " + String.join(", ", skipped) + " (not a vanilla biome); they stay vanilla");
        }

        // Datapacks belong to the level (all dimensions): <world container>/<main level>/datapacks. Since 26.x,
        // World#getWorldFolder() of the overworld is <level>/dimensions/minecraft/overworld, so it isn't used here.
        Path dir = Bukkit.getWorldContainer().toPath().resolve(Bukkit.getWorlds().getFirst().getName()).resolve("datapacks").resolve(NAME);
        if (!files.equals(readDir(dir))) {
            replace(dir, files);
            log.warning("Seasons: wrote datapack " + dir + " (" + (files.size() - 1) + " seasonal biomes). "
                    + "Datapacks load before plugins: restart the server once more to load it.");
        }
        boolean loaded = isLoaded(biomes, looks);
        if (!loaded) {
            log.warning("Seasons: the seasonal biomes are not loaded yet: visuals stay vanilla until the next restart.");
        }
        return new Result(List.copyOf(biomes), loaded);
    }

    private static final String SKY = "minecraft:visual/sky_color";
    private static final String FOG = "minecraft:visual/fog_color";

    private static int[] parse(String[] hex) {
        int[] out = new int[hex.length];
        for (int i = 0; i < hex.length; i++) {
            out[i] = Looks.parse(hex[i]);
        }
        return out;
    }

    /** A colour attribute given as a plain "#rrggbb" value; anything else (missing, a modifier object) → the fallback. */
    private static int colorAttribute(JsonObject attributes, String key, int fallback) {
        if (attributes != null && attributes.has(key) && attributes.get(key).isJsonPrimitive()) {
            String v = attributes.get(key).getAsString();
            if (v.matches("#[0-9A-Fa-f]{6}")) {
                return Looks.parse(v);
            }
        }
        return fallback;
    }

    private static boolean isLoaded(List<String> biomes, Looks looks) {
        var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME);
        for (String b : biomes) {
            for (int look = 1; look < looks.count(); look++) {
                if (registry.get(Key.key(SeasonsConfig.OWN_NAMESPACE, b + "_" + looks.suffix(look))) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The data pack format of this server (version.json in the server jar). */
    private static JsonObject packMeta(ClassLoader server) throws IOException {
        JsonObject version = read(server, "version.json");
        if (version == null) {
            throw new IOException("version.json not found in the server jar");
        }
        JsonObject pv = version.getAsJsonObject("pack_version");
        int major = pv.get("data_major").getAsInt();
        JsonObject pack = new JsonObject();
        pack.addProperty("description", "qntsim seasonal biomes (written by the qntsim plugin; don't edit)");
        pack.addProperty("min_format", major);
        pack.addProperty("max_format", major);
        JsonObject root = new JsonObject();
        root.add("pack", pack);
        return root;
    }

    private static JsonObject read(ClassLoader loader, String path) throws IOException {
        try (InputStream in = loader.getResourceAsStream(path)) {
            return in == null ? null : JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    /** seasons/start-colors.txt, generated by server-plugin/tools/start-colors.py. */
    private static Map<String, int[]> startColors(Plugin plugin) throws IOException {
        Map<String, int[]> out = new HashMap<>();
        try (InputStream in = plugin.getResource("seasons/start-colors.txt")) {
            if (in == null) {
                throw new IOException("seasons/start-colors.txt missing from the plugin jar");
            }
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String[] p = line.trim().split("\\s+");
                if (p.length == 3 && !p[0].startsWith("#")) {
                    out.put(p[0], new int[] {Looks.parse(p[1]), Looks.parse(p[2])});
                }
            }
        }
        return out;
    }

    private static Map<String, String> readDir(Path dir) throws IOException {
        Map<String, String> out = new TreeMap<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path f : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                out.put(dir.relativize(f).toString().replace('\\', '/'), Files.readString(f));
            }
        }
        return out;
    }

    /** Writes the new pack next to the old one, then swaps them, so a crash never leaves half a pack. */
    private static void replace(Path dir, Map<String, String> files) throws IOException {
        Path tmp = dir.resolveSibling(NAME + ".tmp");
        Path old = dir.resolveSibling(NAME + ".old");
        deleteTree(tmp);
        deleteTree(old);
        for (Map.Entry<String, String> f : files.entrySet()) {
            AtomicFiles.write(tmp.resolve(f.getKey()), f.getValue());
        }
        if (Files.exists(dir)) {
            Files.move(dir, old);
        }
        Files.move(tmp, dir);
        deleteTree(old);
    }

    private static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(p)) {
            for (Path f : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                Files.delete(f);
            }
        }
    }
}
