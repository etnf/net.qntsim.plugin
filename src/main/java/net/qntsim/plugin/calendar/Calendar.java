package net.qntsim.plugin.calendar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.logging.Logger;
import net.qntsim.plugin.QntsimPlugin;
import net.qntsim.plugin.Service;
import net.qntsim.plugin.util.AtomicFiles;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * The server date and its only source of truth (_docs/plugin/calendar.md). Counts in-game midnights of
 * {@code calendar.world}, ignores {@code /time set}, keeps its state in {@code calendar.yml}. Main thread only.
 */
public final class Calendar implements Service, Listener {
    private static final long TICKS_PER_DAY = 24000;
    /** Midnight is tick 18000 of the day, so shifting by 6000 makes the index go up at midnight. */
    private static final long MIDNIGHT_OFFSET = 6000;

    private final QntsimPlugin plugin;
    private final Logger log;
    private final Path file;
    private World world;
    private long epoch;
    private long lastMidnightIndex;
    private boolean running;
    private String unavailableReason = "not started";
    private BukkitTask task;
    /** A /time set command ran this tick: the next tick only remembers the new index. */
    private boolean timeSetPending;

    public Calendar(QntsimPlugin plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        this.file = plugin.getDataFolder().toPath().resolve("calendar.yml");
    }

    @Override
    public String name() {
        return "Calendar";
    }

    @Override
    public void start() {
        String worldName = plugin.config().getString("calendar.world");
        World w = Bukkit.getWorld(worldName);
        if (w == null || w.getDefaultClock() == null) {
            unavailableReason = w == null ? "unknown world '" + worldName + "' (calendar.world)"
                    : "world '" + worldName + "' has no clock (calendar.world must be an overworld)";
            log.severe("Calendar: " + unavailableReason);
            return;
        }
        world = w;
        if (!load()) {
            return;
        }
        if (Bukkit.getPauseWhenEmptyTime() > 0) {
            log.warning("Calendar: pause-when-empty-seconds is " + Bukkit.getPauseWhenEmptyTime()
                    + " in server.properties: the date stops while nobody is online. Set it to -1.");
        }
        running = true;
        unavailableReason = null;
        check();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20, 20);
    }

    @Override
    public void stop() {
        if (!running) {
            return;
        }
        if (task != null) {
            task.cancel();
            task = null;
        }
        HandlerList.unregisterAll(this);
        save();
        running = false;
        unavailableReason = "stopped";
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public String unavailableReason() {
        return unavailableReason;
    }

    // ---- state ----

    /** Reads calendar.yml. A missing file starts at epoch 0; a broken one never does. */
    private boolean load() {
        if (!Files.exists(file)) {
            epoch = 0;
            lastMidnightIndex = midnightIndex();
            if (!save()) {
                unavailableReason = "calendar.yml can't be written";
                return false;
            }
            log.info("Calendar: no calendar.yml, started at epoch 0 (" + CalendarDate.of(0).text() + ")");
            return true;
        }
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(file.toFile());
            long e = readLong(yaml, "epoch");
            long i = readLong(yaml, "last_midnight_index");
            if (e < 0 || e > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("epoch " + e + " is out of range 0–" + Integer.MAX_VALUE);
            }
            epoch = e;
            lastMidnightIndex = i;
            return true;
        } catch (Exception ex) {
            unavailableReason = "calendar.yml is invalid: " + ex.getMessage();
            log.severe("==========================================================");
            log.severe("CALENDAR NOT STARTED: " + file + " can't be read:");
            log.severe("  " + ex.getMessage());
            log.severe("The date was NOT reset and the file was not touched.");
            log.severe("Seasons, the info bar date and the status writer stay off.");
            log.severe("Fix the file (epoch: <days>, last_midnight_index: <n>), then run /qntsim reload.");
            log.severe("==========================================================");
            return false;
        }
    }

    private static long readLong(YamlConfiguration yaml, String key) {
        Object v = yaml.get(key);
        if (!(v instanceof Integer || v instanceof Long)) {
            throw new IllegalArgumentException(key + " is " + (v == null ? "missing" : "not a whole number: " + v));
        }
        return ((Number) v).longValue();
    }

    private boolean save() {
        String content = "# qntsim calendar state (_docs/plugin/calendar.md#state). Edit only while the server is off.\n"
                + "epoch: " + epoch + "\n"
                + "last_midnight_index: " + lastMidnightIndex + "\n";
        try {
            AtomicFiles.write(file, content);
            return true;
        } catch (IOException e) {
            log.severe("Calendar: can't write " + file + ": " + e);
            return false;
        }
    }

    // ---- counting ----

    private long midnightIndex() {
        return Math.floorDiv(world.getFullTime() + MIDNIGHT_OFFSET, TICKS_PER_DAY);
    }

    private void tick() {
        if (!timeSetPending) {
            check();
        }
    }

    /** Counts midnights passed since the last check; the date never goes back on its own. */
    private void check() {
        long index = midnightIndex();
        if (index > lastMidnightIndex) {
            long passed = index - lastMidnightIndex;
            lastMidnightIndex = index;
            changeEpoch(epoch + passed, ChangeCause.TIME);
        } else if (index < lastMidnightIndex) {
            lastMidnightIndex = index;
            save();
        }
    }

    private void timeSetCommand() {
        if (!running) {
            return;
        }
        check(); // a midnight already passed still counts
        if (!timeSetPending) {
            timeSetPending = true;
            Bukkit.getScheduler().runTask(plugin, () -> {
                timeSetPending = false;
                if (running) {
                    lastMidnightIndex = midnightIndex();
                    save();
                }
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent e) {
        if (isTimeSet(e.getMessage())) {
            timeSetCommand();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onServerCommand(ServerCommandEvent e) {
        if (isTimeSet(e.getCommand())) {
            timeSetCommand();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRemoteCommand(RemoteServerCommandEvent e) {
        if (isTimeSet(e.getCommand())) {
            timeSetCommand();
        }
    }

    /** Matches {@code time [of <clock>] set}, with or without {@code minecraft:}, also after {@code execute … run}. */
    static boolean isTimeSet(String command) {
        String[] t = command.trim().toLowerCase(Locale.ROOT).replaceFirst("^/", "").split("\\s+");
        for (int i = 0; i < t.length; i++) {
            boolean commandStart = i == 0 || t[i - 1].equals("run");
            if (commandStart && t[i].replaceFirst("^minecraft:", "").equals("time")) {
                int j = i + 1;
                if (j < t.length && t[j].equals("of")) {
                    j += 2;
                }
                if (j < t.length && t[j].equals("set")) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- changing the date ----

    private void changeEpoch(long newEpoch, ChangeCause cause) {
        long oldEpoch = epoch;
        if (newEpoch == oldEpoch) {
            return;
        }
        epoch = newEpoch;
        save();
        Season oldSeason = CalendarDate.of(oldEpoch).season();
        Season newSeason = CalendarDate.of(newEpoch).season();
        log.info("Calendar: " + CalendarDate.of(oldEpoch).text() + " -> " + CalendarDate.of(newEpoch).text()
                + " (epoch " + newEpoch + ", " + cause.name().toLowerCase(Locale.ROOT) + ")");
        Bukkit.getPluginManager().callEvent(new DateChangeEvent(oldEpoch, newEpoch, cause));
        if (oldSeason != newSeason) {
            log.info("Calendar: season " + oldSeason.displayName() + " -> " + newSeason.displayName());
            Bukkit.getPluginManager().callEvent(new SeasonChangeEvent(oldSeason, newSeason, cause));
        }
    }

    /** Sets the date by command (may go backwards). Saves, then fires the events with cause COMMAND. */
    public void setEpoch(long newEpoch) {
        if (!running) {
            throw new IllegalStateException("calendar not running");
        }
        if (newEpoch < 0 || newEpoch > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("epoch out of range: " + newEpoch);
        }
        if (newEpoch == epoch) {
            save();
            return;
        }
        changeEpoch(newEpoch, ChangeCause.COMMAND);
    }

    // ---- reading ----

    public long epoch() {
        return epoch;
    }

    public CalendarDate date() {
        return CalendarDate.of(epoch);
    }

    public World world() {
        return world;
    }

    /** Part of the current calendar day passed, midnight to midnight, 0–1. */
    public double dayProgress() {
        return Math.floorMod(world.getFullTime() + MIDNIGHT_OFFSET, TICKS_PER_DAY) / (double) TICKS_PER_DAY;
    }

    public double monthProgress() {
        return ((date().day() - 1) + dayProgress()) / CalendarDate.DAYS_PER_MONTH;
    }

    public double seasonProgress() {
        return (date().dayOfSeason() + dayProgress()) / CalendarDate.DAYS_PER_SEASON;
    }

    public double yearProgress() {
        return (date().dayOfYear() + dayProgress()) / CalendarDate.DAYS_PER_YEAR;
    }

    /** In-game clock of the calendar world, "HH:mm" (tick 0 = 06:00, 18000 = 00:00). */
    public String clockTime() {
        long t = world.getTime();
        long hours = (t / 1000 + 6) % 24;
        long minutes = (t % 1000) * 60 / 1000;
        return String.format(Locale.ROOT, "%02d:%02d", hours, minutes);
    }
}
