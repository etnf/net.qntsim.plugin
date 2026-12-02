package net.qntsim.plugin.seasons;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Which snow and ice blocks the plugin placed (_docs/plugin/seasons.md#snow-and-ice). Main thread only; files are
 * read and written by the caller's file thread with copies made here. One file per region (32 × 32 chunks):
 * {@code r.<rx>.<rz>.bin}.
 *
 * <p>Value per block: {@link #ICE}, or the number of snow layers (1–8).
 */
final class SnowRecords {
    static final byte ICE = 0;
    private static final int MAGIC = 0x51534931; // "QSI1"
    private static final Pattern FILE = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.bin");

    /** chunk key → (local key → value). */
    private final Map<Long, Map<Integer, Byte>> chunks = new HashMap<>();
    private final Set<Long> dirtyRegions = new HashSet<>();
    private int size;

    static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    static int chunkX(long key) {
        return (int) (key >> 32);
    }

    static int chunkZ(long key) {
        return (int) key;
    }

    /** x and z inside the chunk (0–15), y shifted to stay positive. */
    static int localKey(int x, int y, int z) {
        return ((y + 2048) << 8) | ((z & 15) << 4) | (x & 15);
    }

    static int localX(int key) {
        return key & 15;
    }

    static int localZ(int key) {
        return (key >> 4) & 15;
    }

    static int localY(int key) {
        return (key >> 8) - 2048;
    }

    private static long regionKey(long chunkKey) {
        return chunkKey(chunkX(chunkKey) >> 5, chunkZ(chunkKey) >> 5);
    }

    int size() {
        return size;
    }

    Byte get(int x, int y, int z) {
        Map<Integer, Byte> c = chunks.get(chunkKey(x >> 4, z >> 4));
        return c == null ? null : c.get(localKey(x, y, z));
    }

    void put(int x, int y, int z, byte value) {
        long ck = chunkKey(x >> 4, z >> 4);
        if (chunks.computeIfAbsent(ck, k -> new HashMap<>()).put(localKey(x, y, z), value) == null) {
            size++;
        }
        dirtyRegions.add(regionKey(ck));
    }

    boolean remove(int x, int y, int z) {
        long ck = chunkKey(x >> 4, z >> 4);
        Map<Integer, Byte> c = chunks.get(ck);
        if (c == null || c.remove(localKey(x, y, z)) == null) {
            return false;
        }
        if (c.isEmpty()) {
            chunks.remove(ck);
        }
        size--;
        dirtyRegions.add(regionKey(ck));
        return true;
    }

    /** The records of one chunk (live view, don't modify), or null. */
    Map<Integer, Byte> chunk(long chunkKey) {
        return chunks.get(chunkKey);
    }


    // ---- files ----

    /** Serialized dirty regions (region key → file bytes, empty array = delete), and marks them clean. */
    Map<Long, byte[]> takeDirty(Set<Long> onlyRegions) {
        Map<Long, byte[]> out = new HashMap<>();
        for (Long rk : new HashSet<>(dirtyRegions)) {
            if (onlyRegions == null || onlyRegions.contains(rk)) {
                out.put(rk, serialize(rk));
                dirtyRegions.remove(rk);
            }
        }
        return out;
    }

    static long regionOfChunk(int cx, int cz) {
        return chunkKey(cx >> 5, cz >> 5);
    }

    private byte[] serialize(long rk) {
        int rx = chunkX(rk);
        int rz = chunkZ(rk);
        Map<Long, Map<Integer, Byte>> inRegion = new HashMap<>();
        for (int cx = rx << 5; cx < (rx + 1) << 5; cx++) {
            for (int cz = rz << 5; cz < (rz + 1) << 5; cz++) {
                Map<Integer, Byte> c = chunks.get(chunkKey(cx, cz));
                if (c != null && !c.isEmpty()) {
                    inRegion.put(chunkKey(cx, cz), c);
                }
            }
        }
        if (inRegion.isEmpty()) {
            return new byte[0];
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(MAGIC);
            out.writeInt(inRegion.size());
            for (Map.Entry<Long, Map<Integer, Byte>> e : inRegion.entrySet()) {
                out.writeInt(chunkX(e.getKey()));
                out.writeInt(chunkZ(e.getKey()));
                out.writeInt(e.getValue().size());
                for (Map.Entry<Integer, Byte> r : e.getValue().entrySet()) {
                    out.writeInt(r.getKey());
                    out.writeByte(r.getValue());
                }
            }
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e); // in-memory stream
        }
    }

    static String fileName(long regionKey) {
        return "r." + chunkX(regionKey) + "." + chunkZ(regionKey) + ".bin";
    }

    /** Reads every region file of a world folder (file thread). Throws on a broken file: records are never guessed. */
    static SnowRecords readAll(Path dir) throws IOException {
        SnowRecords r = new SnowRecords();
        if (!Files.isDirectory(dir)) {
            return r;
        }
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                Matcher m = FILE.matcher(f.getFileName().toString());
                if (!m.matches()) {
                    continue;
                }
                try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(Files.readAllBytes(f)))) {
                    if (in.readInt() != MAGIC) {
                        throw new IOException(f + ": not a qntsim snow record file");
                    }
                    int n = in.readInt();
                    for (int i = 0; i < n; i++) {
                        long ck = chunkKey(in.readInt(), in.readInt());
                        int count = in.readInt();
                        Map<Integer, Byte> c = r.chunks.computeIfAbsent(ck, k -> new HashMap<>());
                        for (int j = 0; j < count; j++) {
                            if (c.put(in.readInt(), in.readByte()) == null) {
                                r.size++;
                            }
                        }
                    }
                } catch (IOException e) {
                    throw new IOException(f.getFileName() + ": " + e.getMessage(), e);
                }
            }
        }
        return r;
    }
}
