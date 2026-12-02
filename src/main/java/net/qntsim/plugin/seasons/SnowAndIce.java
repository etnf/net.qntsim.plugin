package net.qntsim.plugin.seasons;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import net.qntsim.plugin.calendar.Season;
import net.qntsim.plugin.util.AtomicFiles;
import org.bukkit.Bukkit;
import org.bukkit.GameRules;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Snow;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.BoundingBox;

/**
 * Real snow and ice in temperate biomes in winter, made like vanilla snowfall, and their thaw
 * (_docs/plugin/seasons.md#snow-and-ice). Main thread; files on the file thread.
 */
final class SnowAndIce implements Listener {
    private enum Mode { LOADING, BUILD, THAW, BROKEN }

    private final Plugin plugin;
    private final Rules rules;
    private final ExecutorService files;
    private final Path dir;
    private final Logger log;
    /** Only builds snow and ice while true (seasons enabled); false = thaw only. */
    private final boolean build;
    private SnowRecords records;
    private Mode mode = Mode.LOADING;
    /**
     * Recorded blocks of loaded chunks waiting to thaw, picked in random order so the snow melts in spots all over,
     * not chunk by chunk. Chunks loading during the thaw join it.
     */
    private final ArrayList<long[]> thawList = new ArrayList<>();
    private final Set<Long> thawQueued = new HashSet<>();
    /** Server tick by which the thaw of loaded chunks should be done (thaw_minutes after it started). */
    private long thawEndTick;
    private final ArrayDeque<int[]> columns = new ArrayDeque<>();
    /** Regions where chunks unloaded since the last save. Serializing on every unload would cost main-thread time. */
    private final Set<Long> unloadedRegions = new HashSet<>();
    private static final int MAX_COLUMNS = 4096;

    SnowAndIce(Plugin plugin, Rules rules, ExecutorService files, boolean build) {
        this.plugin = plugin;
        this.rules = rules;
        this.files = files;
        this.build = build;
        this.log = plugin.getLogger();
        this.dir = plugin.getDataFolder().toPath().resolve("seasons").resolve(rules.world().getName());
    }

    /** Reads the records on the file thread; starts building or thawing when they're in. */
    void start() {
        files.execute(() -> {
            try {
                SnowRecords loaded = SnowRecords.readAll(dir);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    records = loaded;
                    log.info("Seasons: " + loaded.size() + " recorded snow and ice blocks loaded");
                    seasonChanged();
                });
            } catch (IOException e) {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    mode = Mode.BROKEN;
                    log.severe("Seasons: snow and ice records in " + dir + " can't be read: " + e.getMessage());
                    log.severe("Seasons: snow and ice are OFF (no snow, no thaw) and the files are left untouched until fixed.");
                });
            }
        });
    }

    /** Saves everything that changed and waits for it (disable, reload, server stop). */
    void stop() {
        if (records != null && mode != Mode.BROKEN) {
            save(null, true);
        }
        records = null;
        unloadedRegions.clear();
        mode = Mode.LOADING;
        thawList.clear();
        thawQueued.clear();
        columns.clear();
    }

    /** Into winter: build up. Anything else (or seasons disabled): thaw. */
    void seasonChanged() {
        if (records == null || mode == Mode.BROKEN) {
            return;
        }
        if (build && rules.season() == Season.WINTER) {
            mode = Mode.BUILD;
            thawList.clear();
            thawQueued.clear();
            return;
        }
        long t0 = System.nanoTime();
        mode = Mode.THAW;
        columns.clear();
        for (org.bukkit.Chunk c : rules.world().getLoadedChunks()) {
            queueThaw(SnowRecords.chunkKey(c.getX(), c.getZ()));
        }
        thawEndTick = Bukkit.getCurrentTick() + rules.config().thawMinutes() * 1200L;
        if (!thawList.isEmpty()) {
            log.info(String.format(java.util.Locale.ROOT, "Seasons: thawing %d recorded blocks in loaded chunks over %d min (queued in %.1f ms)",
                    thawList.size(), rules.config().thawMinutes(), (System.nanoTime() - t0) / 1e6));
        }
    }

    private void queueThaw(long chunkKey) {
        Map<Integer, Byte> c = records.chunk(chunkKey);
        if (c == null || !thawQueued.add(chunkKey)) {
            return;
        }
        for (Integer local : c.keySet()) {
            thawList.add(new long[] {chunkKey, local});
        }
    }

    /** Blocks to thaw this tick so the list is done by thawEndTick (or within a minute once that has passed). */
    private int thawAllowance() {
        long left = thawEndTick - Bukkit.getCurrentTick();
        long ticks = left > 0 ? left : rules.config().lateThawSeconds() * 20L;
        return (int) Math.min(thawList.size(), (thawList.size() + ticks - 1) / ticks);
    }

    // ---- per tick ----

    void tick() {
        if (records == null || (mode != Mode.BUILD && mode != Mode.THAW)) {
            return;
        }
        if (!unloadedRegions.isEmpty() && Bukkit.getCurrentTick() % 20 == 0) {
            save(new HashSet<>(unloadedRegions), false); // regions with unloaded chunks, at most once a second
            unloadedRegions.clear();
        }
        long deadline = System.nanoTime() + rules.config().tickBudgetMs() * 1_000_000L;
        if (mode == Mode.BUILD) {
            pickColumns();
            while (!columns.isEmpty() && System.nanoTime() < deadline) {
                int[] col = columns.poll();
                column(col[0], col[1]);
            }
        } else {
            ThreadLocalRandom r = ThreadLocalRandom.current();
            int n = thawAllowance();
            while (n-- > 0 && !thawList.isEmpty() && System.nanoTime() < deadline) {
                int i = r.nextInt(thawList.size());
                long[] e = thawList.get(i);
                thawList.set(i, thawList.get(thawList.size() - 1)); // swap-remove: O(1), order doesn't matter
                thawList.remove(thawList.size() - 1);
                thaw(e[0], (int) e[1]);
            }
            if (thawList.isEmpty()) {
                thawQueued.clear();
            }
        }
    }

    /** Like vanilla: each ticking chunk near players has a 1 in chunk_chance chance to pick one random column. */
    private void pickColumns() {
        World w = rules.world();
        int sim = w.getSimulationDistance();
        int chance = rules.config().snowChunkChance();
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Set<Long> seen = new HashSet<>();
        for (Player p : w.getPlayers()) {
            int pcx = p.getLocation().getBlockX() >> 4;
            int pcz = p.getLocation().getBlockZ() >> 4;
            for (int cx = pcx - sim; cx <= pcx + sim; cx++) {
                for (int cz = pcz - sim; cz <= pcz + sim; cz++) {
                    if (!seen.add(SnowRecords.chunkKey(cx, cz)) || r.nextInt(chance) != 0 || !w.isChunkLoaded(cx, cz)
                            || columns.size() >= MAX_COLUMNS) {
                        continue;
                    }
                    columns.add(new int[] {(cx << 4) + r.nextInt(16), (cz << 4) + r.nextInt(16)});
                }
            }
        }
    }

    private void column(int x, int z) {
        World w = rules.world();
        if (!w.isChunkLoaded(x >> 4, z >> 4)) {
            return;
        }
        Block surface = w.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING);
        freeze(surface);
        if (w.hasStorm()) {
            snow(surface.getRelative(0, 1, 0));
        }
    }

    /**
     * A full water source on top, block light at most snow.max_block_light, nothing inside, in a temperate biome,
     * and (snow.freeze_from_edges, like vanilla) next to a block that isn't water → ice.
     */
    private void freeze(Block b) {
        if (b.getType() != Material.WATER || !(b.getBlockData() instanceof Levelled l) || l.getLevel() != 0
                || b.getLightFromBlocks() > rules.config().snowMaxBlockLight() || rules.classAt(b) != BiomeClass.TEMPERATE
                || (rules.config().freezeFromEdges() && isWater(b.getRelative(1, 0, 0)) && isWater(b.getRelative(-1, 0, 0))
                    && isWater(b.getRelative(0, 0, 1)) && isWater(b.getRelative(0, 0, -1)))
                || !b.getWorld().getNearbyEntities(BoundingBox.of(b)).isEmpty()) {
            return;
        }
        b.setType(Material.ICE);
        records.put(b.getX(), b.getY(), b.getZ(), SnowRecords.ICE);
    }

    /** Any block holding water, like vanilla's isWaterAt. */
    private static boolean isWater(Block b) {
        Material m = b.getType();
        return m == Material.WATER || m == Material.BUBBLE_COLUMN || m == Material.KELP || m == Material.KELP_PLANT
                || m == Material.SEAGRASS || m == Material.TALL_SEAGRASS
                || (b.getBlockData() instanceof org.bukkit.block.data.Waterlogged w && w.isWaterlogged());
    }

    /** One snow layer on free ground, or one more on a layer the plugin placed, up to max_snow_accumulation_height. */
    private void snow(Block top) {
        Block target = top;
        Block below = top.getRelative(0, -1, 0);
        if (top.getType().isAir() && below.getType() == Material.SNOW) {
            target = below; // layers 2+ block motion, so the heightmap ends above them
        }
        if (target.getLightFromBlocks() > rules.config().snowMaxBlockLight() || rules.classAt(target) != BiomeClass.TEMPERATE) {
            return;
        }
        if (target.getType() == Material.SNOW) {
            Byte rec = records.get(target.getX(), target.getY(), target.getZ());
            Integer max = rules.world().getGameRuleValue(GameRules.MAX_SNOW_ACCUMULATION_HEIGHT);
            Snow s = (Snow) target.getBlockData();
            if (rec == null || rec != s.getLayers() || s.getLayers() >= Math.min(max == null ? 1 : max, s.getMaximumLayers())) {
                return; // never add to snow the plugin didn't place
            }
            s.setLayers(s.getLayers() + 1);
            target.setBlockData(s);
            records.put(target.getX(), target.getY(), target.getZ(), (byte) s.getLayers());
        } else if (target.getType().isAir()) {
            BlockData layer = Material.SNOW.createBlockData();
            if (!target.canPlace(layer)) {
                return;
            }
            target.setBlockData(layer);
            records.put(target.getX(), target.getY(), target.getZ(), (byte) 1);
        }
    }

    /** Snow → air, ice → water, only if the block is still exactly what the plugin placed. */
    private void thaw(long chunkKey, int local) {
        int x = (SnowRecords.chunkX(chunkKey) << 4) + SnowRecords.localX(local);
        int z = (SnowRecords.chunkZ(chunkKey) << 4) + SnowRecords.localZ(local);
        int y = SnowRecords.localY(local);
        World w = rules.world();
        if (!w.isChunkLoaded(x >> 4, z >> 4)) {
            return; // stays recorded; thawed when the chunk loads again
        }
        Byte rec = records.get(x, y, z);
        if (rec == null) {
            return;
        }
        Block b = w.getBlockAt(x, y, z);
        if (matches(b, rec)) {
            b.setType(rec == SnowRecords.ICE ? Material.WATER : Material.AIR);
        }
        records.remove(x, y, z);
    }

    private static boolean matches(Block b, byte rec) {
        if (rec == SnowRecords.ICE) {
            return b.getType() == Material.ICE;
        }
        return b.getType() == Material.SNOW && ((Snow) b.getBlockData()).getLayers() == rec;
    }

    // ---- saving with the world ----

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent e) {
        if (e.getWorld() == rules.world() && mode == Mode.THAW) {
            queueThaw(SnowRecords.chunkKey(e.getChunk().getX(), e.getChunk().getZ()));
        }
    }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        if (e.getWorld() == rules.world() && records != null && mode != Mode.BROKEN) {
            thawQueued.remove(SnowRecords.chunkKey(e.getChunk().getX(), e.getChunk().getZ()));
            unloadedRegions.add(SnowRecords.regionOfChunk(e.getChunk().getX(), e.getChunk().getZ())); // saved within a second
        }
    }

    @EventHandler
    public void onWorldSave(WorldSaveEvent e) {
        if (e.getWorld() == rules.world() && records != null && mode != Mode.BROKEN) {
            save(null, false);
        }
    }

    private void save(Set<Long> regions, boolean wait) {
        Map<Long, byte[]> dirty = records.takeDirty(regions);
        if (dirty.isEmpty()) {
            return;
        }
        Runnable write = () -> {
            for (Map.Entry<Long, byte[]> d : dirty.entrySet()) {
                Path f = dir.resolve(SnowRecords.fileName(d.getKey()));
                try {
                    if (d.getValue().length == 0) {
                        Files.deleteIfExists(f);
                    } else {
                        AtomicFiles.write(f, d.getValue());
                    }
                } catch (IOException ex) {
                    log.severe("Seasons: can't write " + f + ": " + ex);
                }
            }
        };
        if (wait) {
            try {
                files.submit(write).get(30, TimeUnit.SECONDS);
            } catch (Exception ex) {
                log.severe("Seasons: saving snow and ice records failed: " + ex);
            }
        } else {
            files.execute(write);
        }
    }

    // ---- anything else touching a recorded block drops the record ----

    private void forget(Block b) {
        if (records != null && b.getWorld() == rules.world()) {
            records.remove(b.getX(), b.getY(), b.getZ());
        }
    }

    private void forget(List<Block> blocks) {
        blocks.forEach(this::forget);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        forget(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        forget(e.getBlock()); // includes a player adding a layer to plugin snow
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) {
        forget(e.getBlock()); // melted by light
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) {
        forget(e.getBlock()); // vanilla forming snow or ice there (also EntityBlockFormEvent)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        forget(e.getToBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        forget(e.getBlocks());
        e.getBlocks().forEach(b -> forget(b.getRelative(e.getDirection())));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        forget(e.getBlocks());
        e.getBlocks().forEach(b -> forget(b.getRelative(e.getDirection())));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        forget(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        forget(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent e) {
        forget(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDestroy(com.destroystokyo.paper.event.block.BlockDestroyEvent e) {
        forget(e.getBlock()); // physics: lost its support, washed away
    }

    // ---- status ----

    String describe() {
        return switch (mode) {
            case LOADING -> "loading records";
            case BROKEN -> "OFF: record files can't be read (see log)";
            case BUILD -> records.size() + " recorded blocks, building up (" + columns.size() + " columns queued)";
            case THAW -> {
                long left = Math.max(0, thawEndTick - Bukkit.getCurrentTick());
                yield records.size() + " recorded blocks, thawing (" + thawList.size() + " in loaded chunks, "
                        + (left > 0 ? (left / 1200) + " min " + (left % 1200) / 20 + " s left" : "thaw time over, late chunks within a minute")
                        + "); the rest thaws when its chunk loads";
            }
        };
    }

}
