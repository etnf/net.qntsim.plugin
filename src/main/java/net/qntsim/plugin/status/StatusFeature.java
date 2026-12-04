package net.qntsim.plugin.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import net.qntsim.plugin.Feature;
import net.qntsim.plugin.QntsimPlugin;
import net.qntsim.plugin.Service;
import net.qntsim.plugin.calendar.Calendar;
import net.qntsim.plugin.db.Database;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.scheduler.BukkitTask;

/** Keeps the status row up to date (_docs/plugin/status.md). */
public final class StatusFeature implements Feature {
    /**
     * Must stay identical to server-api/database/schema.sql apart from the table name
     * (_docs/api/database.md#changing-the-schema).
     */
    private static final String CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS `%s` (
                `id`                      TINYINT UNSIGNED NOT NULL DEFAULT 1,
                `status`                  ENUM('online', 'offline', 'error') NOT NULL,
                `last_snapshot`           DATETIME NOT NULL,
                `current_date`            INT UNSIGNED NOT NULL DEFAULT 0,
                `current_time`            INT UNSIGNED NOT NULL DEFAULT 0,
                `current_time_progresses` BOOLEAN NOT NULL DEFAULT TRUE,
                `lunar_phase`             TINYINT UNSIGNED NOT NULL DEFAULT 0,
                `weather`                 TINYINT UNSIGNED NOT NULL DEFAULT 0,
                `player_count`            SMALLINT UNSIGNED NOT NULL DEFAULT 0,
                `player_count_max`        SMALLINT UNSIGNED NOT NULL DEFAULT 0,
                PRIMARY KEY (`id`),
                CONSTRAINT `single_row` CHECK (`id` = 1),
                CONSTRAINT `lunar_phase_range` CHECK (`lunar_phase` <= 7),
                CONSTRAINT `weather_range` CHECK (`weather` <= 2)
            ) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci""";

    /** The upsert at the bottom of server-api/database/schema.sql. */
    private static final String UPSERT = """
            INSERT INTO `%s`
                (`id`, `status`, `last_snapshot`, `current_date`, `current_time`, `current_time_progresses`,
                 `lunar_phase`, `weather`, `player_count`, `player_count_max`)
            VALUES (1, ?, UTC_TIMESTAMP(), ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                `status`                  = VALUES(`status`),
                `last_snapshot`           = VALUES(`last_snapshot`),
                `current_date`            = VALUES(`current_date`),
                `current_time`            = VALUES(`current_time`),
                `current_time_progresses` = VALUES(`current_time_progresses`),
                `lunar_phase`             = VALUES(`lunar_phase`),
                `weather`                 = VALUES(`weather`),
                `player_count`            = VALUES(`player_count`),
                `player_count_max`        = VALUES(`player_count_max`)""";

    private static final long WARN_EVERY_MS = 60_000;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final QntsimPlugin plugin;
    private final Database database;
    private final Calendar calendar;
    private final Logger log;

    private int intervalSeconds;
    private String table;
    private BukkitTask task;
    private Snapshot lastHandedOff;
    private long lastHandedOffAt;
    /** The default clock's total and the world's game time at the last check, to notice time jumps; -1 = none yet. */
    private long prevClock = -1;
    private long prevGameTime;
    /** The newest snapshot not yet written; a newer one replaces it instead of queueing. */
    private final AtomicReference<Snapshot> pending = new AtomicReference<>();
    // Written on the database thread, read by the command on the main thread.
    private volatile boolean tableReady;
    private volatile boolean failing;
    private volatile long lastWarnAt;
    private volatile long lastSuccessAt;
    private volatile String lastError;

    public StatusFeature(QntsimPlugin plugin, Database database, Calendar calendar) {
        this.plugin = plugin;
        this.database = database;
        this.calendar = calendar;
        this.log = plugin.getLogger();
    }

    @Override
    public String name() {
        return "Status writer";
    }

    @Override
    public List<Service> needs() {
        return List.of(database, calendar);
    }

    @Override
    public void enable() {
        intervalSeconds = plugin.config().getInt("status.interval_seconds", 1, 59);
        table = database.table("server_status");
        tableReady = false;
        failing = false;
        lastHandedOff = null;
        prevClock = -1;
        lastError = null;
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::check, 0, 20);
    }

    @Override
    public void disable() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        pending.set(null);
        if (plugin.isShuttingDown() && calendar.isRunning() && database.isRunning()) {
            Snapshot offline = Snapshot.capture("online", calendar).offline();
            Throwable error = database.runNow((c, timeout) -> write(c, timeout, offline));
            if (error != null) {
                log.warning("Status: could not write offline: " + error.getMessage());
            }
        }
    }

    /** Every second on the main thread: write on any change, or as a heartbeat. */
    private void check() {
        if (!calendar.isRunning()) {
            return;
        }
        Snapshot now = Snapshot.capture("online", calendar);
        boolean jumped = clockJumped(now.timeProgresses());
        long ms = System.currentTimeMillis();
        if (jumped || !now.sameAs(lastHandedOff) || ms - lastHandedOffAt >= intervalSeconds * 1000L) {
            lastHandedOff = now;
            lastHandedOffAt = ms;
            if (pending.getAndSet(now) == null) {
                database.submit((c, timeout) -> {
                    Snapshot s = pending.getAndSet(null);
                    if (s != null) {
                        write(c, timeout, s);
                    }
                }).whenComplete((ok, error) -> {
                    if (error == null) {
                        succeeded();
                    } else {
                        // The work may not have run (no connection): free the slot so the next write tries again.
                        pending.set(null);
                        failed(error);
                    }
                });
            }
        }
    }

    /**
     * Whether the clock moved differently from the game ticks since the last check (/time set, /time add, sleeping),
     * so the website's extrapolated clock is wrong until the next write. Game time ignores time commands and stops
     * with the ticks (lag, /tick freeze), so neither looks like a jump. A changed clock rate may count once.
     */
    private boolean clockJumped(boolean progresses) {
        World w = calendar.world();
        long clock = w.getFullTime();
        long game = w.getGameTime();
        boolean jumped = false;
        if (prevClock >= 0) {
            double expected = progresses ? (game - prevGameTime) * (double) w.getClockRate(w.getDefaultClock()) : 0;
            jumped = Math.abs(clock - prevClock - expected) > 1; // fractional clock rates round by up to 1 tick
        }
        prevClock = clock;
        prevGameTime = game;
        return jumped;
    }

    /** Database thread. Creates the table before the first write. */
    private void write(Connection c, int timeout, Snapshot s) throws SQLException {
        if (!tableReady) {
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(timeout);
                st.execute(CREATE_TABLE.formatted(table));
            }
            tableReady = true;
        }
        try (PreparedStatement ps = c.prepareStatement(UPSERT.formatted(table))) {
            ps.setQueryTimeout(timeout);
            ps.setString(1, s.status());
            ps.setLong(2, s.currentDate());
            ps.setLong(3, s.currentTime());
            ps.setBoolean(4, s.timeProgresses());
            ps.setInt(5, s.lunarPhase());
            ps.setInt(6, s.weather());
            ps.setInt(7, s.playerCount());
            ps.setInt(8, s.playerCountMax());
            ps.executeUpdate();
        }
    }

    private void succeeded() {
        lastSuccessAt = System.currentTimeMillis();
        if (failing) {
            failing = false;
            log.info("Status: database reconnected, writing again");
        }
    }

    private void failed(Throwable error) {
        Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null ? error.getCause() : error;
        lastError = cause.getClass().getSimpleName() + ": " + cause.getMessage();
        failing = true;
        long ms = System.currentTimeMillis();
        if (ms - lastWarnAt >= WARN_EVERY_MS) {
            lastWarnAt = ms;
            log.warning("Status: can't write " + table + ": " + lastError + " (retrying; this warning repeats at most once a minute)");
        }
    }

    @Override
    public List<String> statusDetails() {
        return List.of(
                "Table: " + table + ", heartbeat every " + intervalSeconds + " s",
                "Now: " + Snapshot.capture("online", calendar).describe(),
                "Last successful write: " + (lastSuccessAt == 0 ? "never" : TIME.format(Instant.ofEpochMilli(lastSuccessAt))),
                failing ? "FAILING: " + lastError : "Last error: " + (lastError == null ? "none" : lastError + " (recovered)"));
    }
}
