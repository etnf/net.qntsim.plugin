package net.qntsim.plugin.seasons;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.GlobalPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.ListPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.PaletteType;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.SingletonPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.storage.BitStorage;
import com.github.retrooper.packetevents.protocol.world.dimension.DimensionTypes;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.util.Vector2i;
import com.github.retrooper.packetevents.util.mappings.IRegistry;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkBiomes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUnloadChunk;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Client-side seasonal biomes (_docs/plugin/seasons.md#visuals): rewrites the biome ids of overworld chunk packets
 * to the current look's copies and sends {@code ChunkBiomes} for every fade step. Lives as long as the plugin, so its
 * cache of original biomes survives {@code /qntsim reload}; {@link #configure} and {@link #deactivate} switch it.
 */
final class BiomeVisuals implements Listener {
    private static final int BATCH = 32;

    private final Plugin plugin;
    private final Logger log;
    private final PacketListenerCommon packetListener;
    /** Original biome ids per chunk, sections × 64 cells, from the outgoing chunk packets. */
    private final Map<Long, short[]> originals = new ConcurrentHashMap<>();
    private final Map<Long, AtomicInteger> refs = new ConcurrentHashMap<>();
    private final Map<UUID, Set<Long>> sent = new ConcurrentHashMap<>();
    /** Players whose Bukkit world is the calendar world (main thread updates). */
    private final Set<UUID> inWorld = ConcurrentHashMap.newKeySet();
    private Constructor<WrapperPlayServerChunkBiomes.ChunkBiomeData> chunkBiomeData;
    /** One thread, so updates reach players in the order they were made (vanilla, then the look, on reload). */
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "qntsim-biomes");
        t.setDaemon(true);
        return t;
    });
    private volatile long lastChunkError;

    // Configuration (main thread writes, network threads read).
    private volatile boolean active;
    private volatile String worldName;
    private volatile Looks looks;
    private volatile List<String> biomes = List.of();
    /** Per look: vanilla biome id → look id (identity elsewhere). Built from the first player's registry. */
    private volatile int[][] remaps;
    private volatile int look;
    private int target;
    private BukkitTask fade;
    private int fadeStepsTotal;

    BiomeVisuals(Plugin plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        try {
            chunkBiomeData = WrapperPlayServerChunkBiomes.ChunkBiomeData.class.getDeclaredConstructor(List.class);
            chunkBiomeData.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            log.severe("Seasons: PacketEvents' ChunkBiomeData(List) constructor not found (PacketEvents changed?): "
                    + "fade steps won't reach chunks players already have");
            chunkBiomeData = null;
        }
        packetListener = PacketEvents.getAPI().getEventManager().registerListener(new PacketListenerAbstract() {
            @Override
            public void onPacketSend(PacketSendEvent e) {
                handle(e);
            }
        });
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getOnlinePlayers().forEach(this::trackWorld);
    }

    /** Plugin disable: stop listening for good. */
    void close() {
        PacketEvents.getAPI().getEventManager().unregisterListener(packetListener);
        org.bukkit.event.HandlerList.unregisterAll(this);
        sender.shutdownNow();
    }

    /** Turns the visuals on with the final look of the current season (no fade: server start, reload). */
    void configure(String world, Looks looks, List<String> biomes, int targetLook) {
        stopFade();
        this.worldName = world;
        this.biomes = biomes;
        this.looks = looks;
        this.remaps = null; // biome lists may have changed: rebuilt from the next player's registry
        Bukkit.getOnlinePlayers().forEach(this::trackWorld);
        this.active = true;
        this.target = targetLook;
        if (look != targetLook) {
            look = targetLook;
            resendAsync();
        }
    }

    /** Back to vanilla for everyone (seasons disabled or reloading); keeps caching originals. */
    void deactivate(boolean shuttingDown) {
        stopFade();
        boolean wasSeasonal = active && look != 0;
        active = false;
        look = 0;
        target = 0;
        if (wasSeasonal && !shuttingDown) {
            resendAsync();
        }
    }

    /** Starts a fade towards the look of a new season, forward along the cycle, over transition_minutes. */
    void fadeTo(int targetLook, int transitionMinutes) {
        if (!active) {
            return;
        }
        stopFade();
        target = targetLook;
        int steps = looks.distance(look, targetLook);
        if (steps == 0) {
            return;
        }
        fadeStepsTotal = steps;
        long interval = Math.max(1, transitionMinutes * 1200L / steps);
        fade = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            look = looks.next(look);
            resendAsync();
            if (look == target) {
                stopFade();
            }
        }, 0, interval);
    }

    private void stopFade() {
        if (fade != null) {
            fade.cancel();
            fade = null;
        }
    }

    String describe() {
        if (!active || looks == null) {
            return "vanilla (visuals off)";
        }
        String s = "look " + looks.name(look);
        if (fade != null) {
            s += ", fading to " + looks.name(target) + " (" + (fadeStepsTotal - looks.distance(look, target)) + "/" + fadeStepsTotal + " steps)";
        }
        return s + ", " + originals.size() + " chunks cached, " + biomes.size() + " temperate biomes with seasonal looks";
    }

    // ---- players and worlds (main thread) ----

    private void trackWorld(Player p) {
        if (p.getWorld().getName().equals(worldName)) {
            inWorld.add(p.getUniqueId());
        } else {
            inWorld.remove(p.getUniqueId());
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        trackWorld(e.getPlayer());
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent e) {
        trackWorld(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        inWorld.remove(e.getPlayer().getUniqueId());
        forgetAll(e.getPlayer().getUniqueId());
    }

    // ---- packets (network threads) ----

    private void handle(PacketSendEvent e) {
        if (e.getPacketType() == PacketType.Play.Server.CHUNK_DATA) {
            try {
                onChunk(e);
            } catch (RuntimeException ex) {
                // The chunk goes out unchanged (not marked for re-encoding): vanilla look, never a broken packet.
                e.markForReEncode(false);
                long now = System.currentTimeMillis();
                if (now - lastChunkError > 60_000) {
                    lastChunkError = now;
                    log.log(java.util.logging.Level.SEVERE, "Seasons: can't rewrite a chunk packet; it is sent vanilla (repeats at most once a minute)", ex);
                }
            }
        } else if (e.getPacketType() == PacketType.Play.Server.UNLOAD_CHUNK) {
            WrapperPlayServerUnloadChunk w = new WrapperPlayServerUnloadChunk(e);
            forget(e.getUser().getUUID(), SnowRecords.chunkKey(w.getChunkX(), w.getChunkZ()));
        } else if (e.getPacketType() == PacketType.Play.Server.RESPAWN || e.getPacketType() == PacketType.Play.Server.JOIN_GAME) {
            forgetAll(e.getUser().getUUID()); // the client drops all chunks
        }
    }

    private boolean isOverworld(User user) {
        return user.getUUID() != null && inWorld.contains(user.getUUID())
                && user.getDimensionType().getName().equals(DimensionTypes.OVERWORLD.getName());
    }

    private void onChunk(PacketSendEvent e) {
        User user = e.getUser();
        if (!isOverworld(user)) {
            return;
        }
        WrapperPlayServerChunkData w = new WrapperPlayServerChunkData(e);
        Column col = w.getColumn();
        BaseChunk[] sections = col.getChunks();
        short[] ids = new short[sections.length * 64];
        int[] remap = currentRemap(user);
        int registrySize = registrySize(user);
        boolean changed = false;
        int[] mapped = new int[64];
        for (int s = 0; s < sections.length; s++) {
            DataPalette bp = ((Chunk_v1_18) sections[s]).getBiomeData();
            boolean sectionChanged = false;
            for (int i = 0; i < 64; i++) {
                int id = bp.get(i & 3, i >> 4, (i >> 2) & 3);
                ids[s * 64 + i] = (short) id;
                mapped[i] = remap != null && id < remap.length ? remap[id] : id;
                sectionChanged |= mapped[i] != id;
            }
            if (sectionChanged && registrySize > 0) {
                encode(bp, mapped, registrySize); // rebuilt, never edited in place (see encode)
                changed = true;
            }
        }
        long key = SnowRecords.chunkKey(col.getX(), col.getZ());
        originals.put(key, ids);
        if (sent.computeIfAbsent(user.getUUID(), u -> ConcurrentHashMap.newKeySet()).add(key)) {
            refs.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
        }
        if (changed) {
            e.markForReEncode(true);
        }
    }

    private void forget(UUID player, long key) {
        Set<Long> s = sent.get(player);
        if (s != null && s.remove(key)) {
            AtomicInteger r = refs.get(key);
            if (r != null && r.decrementAndGet() <= 0) {
                refs.remove(key);
                originals.remove(key);
            }
        }
    }

    private void forgetAll(UUID player) {
        Set<Long> s = sent.remove(player);
        if (s != null) {
            for (long key : s) {
                AtomicInteger r = refs.get(key);
                if (r != null && r.decrementAndGet() <= 0) {
                    refs.remove(key);
                    originals.remove(key);
                }
            }
        }
    }

    /** The id map of the current look, or null for vanilla. */
    private int[] currentRemap(User user) {
        int l = look;
        if (!active || l == 0) {
            return null;
        }
        int[][] r = remaps;
        if (r == null) {
            r = buildRemaps(user);
        }
        return r == null ? null : r[l];
    }

    /** Biome network ids from the player's synchronized registry, by name. */
    private synchronized int[][] buildRemaps(User user) {
        if (remaps != null) {
            return remaps;
        }
        IRegistry<?> reg = user.getRegistry(ResourceLocation.minecraft("worldgen/biome"), user.getClientVersion());
        Looks lk = looks;
        if (reg == null || lk == null) {
            return null;
        }
        int size = reg.getEntries().size();
        int[][] out = new int[lk.count()][];
        for (int l = 0; l < lk.count(); l++) {
            int[] map = new int[size];
            for (int i = 0; i < size; i++) {
                map[i] = i;
            }
            if (l > 0) {
                for (String b : biomes) {
                    int from = reg.getId("minecraft:" + b, user.getClientVersion());
                    int to = reg.getId(SeasonsConfig.OWN_NAMESPACE + ":" + b + "_" + lk.suffix(l), user.getClientVersion());
                    if (from >= 0 && from < size && to >= 0) {
                        map[from] = to;
                    }
                }
            }
            out[l] = map;
        }
        remaps = out;
        return out;
    }

    // ---- fade steps ----

    /** Sends the current look to every player in the world for every chunk they have, off the main thread. */
    private void resendAsync() {
        if (chunkBiomeData == null) {
            return;
        }
        List<Player> players = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (inWorld.contains(p.getUniqueId())) {
                players.add(p);
            }
        }
        int l = active ? look : 0;
        sender.execute(() -> {
            long t0 = System.nanoTime();
            int chunks = 0;
            for (Player p : players) {
                User user = PacketEvents.getAPI().getPlayerManager().getUser(p);
                if (user == null) {
                    continue;
                }
                int[] remap = l == 0 ? null : currentRemapFor(user, l);
                int registrySize = registrySize(user);
                if (registrySize == 0) {
                    continue;
                }
                Map<Vector2i, WrapperPlayServerChunkBiomes.ChunkBiomeData> batch = new HashMap<>();
                for (long key : sent.getOrDefault(p.getUniqueId(), Set.of())) {
                    short[] ids = originals.get(key);
                    if (ids == null) {
                        continue;
                    }
                    try {
                        batch.put(new Vector2i(SnowRecords.chunkX(key), SnowRecords.chunkZ(key)), chunkBiomeData.newInstance(sections(ids, remap, registrySize)));
                    } catch (ReflectiveOperationException ex) {
                        log.severe("Seasons: can't build ChunkBiomes: " + ex);
                        return;
                    }
                    chunks++;
                    if (batch.size() == BATCH) {
                        user.sendPacket(new WrapperPlayServerChunkBiomes(batch));
                        batch = new HashMap<>();
                    }
                }
                if (!batch.isEmpty()) {
                    user.sendPacket(new WrapperPlayServerChunkBiomes(batch));
                }
            }
            if (chunks > 0) {
                log.fine(String.format("Seasons: look %d sent for %d chunks in %.1f ms", l, chunks, (System.nanoTime() - t0) / 1e6));
            }
        });
    }

    private int[] currentRemapFor(User user, int l) {
        int[][] r = remaps;
        if (r == null) {
            r = buildRemaps(user);
        }
        return r == null ? null : r[l];
    }

    private static List<DataPalette> sections(short[] ids, int[] remap, int registrySize) {
        List<DataPalette> out = new ArrayList<>(ids.length / 64);
        int[] mapped = new int[64];
        for (int s = 0; s < ids.length / 64; s++) {
            for (int i = 0; i < 64; i++) {
                int id = ids[s * 64 + i];
                mapped[i] = remap != null && id < remap.length ? remap[id] : id;
            }
            DataPalette dp = PaletteType.BIOME.create();
            encode(dp, mapped, registrySize);
            out.add(dp);
        }
        return out;
    }

    /**
     * Writes 64 biome ids into a palette exactly as vanilla would: singleton for one id, a list of 1–3 bits for up to
     * 8, else the global palette at the client's width (ceil(log2(registry size))). PacketEvents' own resizing keeps
     * unused entries and widens a full biome list to a 15-bit global palette, which the 26.x client misreads
     * (it reads global biome data at its own width, without a length prefix) and disconnects.
     */
    static void encode(DataPalette dp, int[] ids, int registrySize) {
        int[] distinct = new int[64];
        int n = 0;
        for (int id : ids) {
            boolean seen = false;
            for (int j = 0; j < n && !seen; j++) {
                seen = distinct[j] == id;
            }
            if (!seen) {
                distinct[n++] = id;
            }
        }
        if (n == 1) {
            dp.palette = new SingletonPalette(ids[0]);
            dp.storage = null; // as PacketEvents reads it; BitStorage rejects 0 bits
            return;
        }
        if (n <= 8) {
            int bits = n <= 2 ? 1 : n <= 4 ? 2 : 3;
            ListPalette list = new ListPalette(bits);
            BitStorage storage = new BitStorage(bits, 64);
            for (int i = 0; i < 64; i++) {
                storage.set(i, list.stateToId(ids[i]));
            }
            dp.palette = list;
            dp.storage = storage;
            return;
        }
        int bits = 32 - Integer.numberOfLeadingZeros(Math.max(1, registrySize - 1));
        BitStorage storage = new BitStorage(bits, 64);
        for (int i = 0; i < 64; i++) {
            storage.set(i, ids[i]);
        }
        dp.palette = GlobalPalette.INSTANCE;
        dp.storage = storage;
    }

    /** Size of the player's biome registry (decides the global palette width), or 0 if unknown. */
    private static int registrySize(User user) {
        IRegistry<?> reg = user.getRegistry(ResourceLocation.minecraft("worldgen/biome"), user.getClientVersion());
        return reg == null ? 0 : reg.getEntries().size();
    }

}
