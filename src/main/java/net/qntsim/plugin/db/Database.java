package net.qntsim.plugin.db;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import net.qntsim.plugin.QntsimPlugin;
import net.qntsim.plugin.Service;
import net.qntsim.plugin.config.ConfigReader;

/**
 * The plugin's one database connection (_docs/plugin/README.md#database). All work runs in order on one background
 * thread, so it never blocks the server. Connects on first use and again after any failure.
 */
public final class Database implements Service {
    private static final String PLACEHOLDER = "CHANGE_ME";

    /** Database work; runs on the database thread with a live connection. */
    @FunctionalInterface
    public interface Work {
        void run(Connection connection, int timeoutSeconds) throws SQLException;
    }

    private final QntsimPlugin plugin;
    private volatile boolean running;
    private String unavailableReason = "not started";
    private ExecutorService executor;
    private String url;
    private Properties properties;
    private String prefix;
    private int timeoutSeconds;
    /** Only touched on the database thread. */
    private Connection connection;

    public Database(QntsimPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String name() {
        return "Database";
    }

    @Override
    public void start() {
        ConfigReader c = plugin.config();
        String host = c.getString("database.host");
        int port = c.getInt("database.port", 1, 65535);
        String name = c.getString("database.name");
        String user = c.getString("database.user");
        String password = c.getSecret("database.password");
        boolean ssl = c.getBoolean("database.ssl");
        timeoutSeconds = c.getInt("database.timeout_seconds", 1, 60);
        prefix = c.getString("database.table_prefix", s -> s.matches("[A-Za-z0-9_]{1,32}"),
                "1–32 letters, digits or _");
        if (PLACEHOLDER.equals(host) || PLACEHOLDER.equals(name) || PLACEHOLDER.equals(user) || PLACEHOLDER.equals(password)) {
            unavailableReason = "not configured (database: still has CHANGE_ME placeholders)";
            return;
        }
        url = "jdbc:mariadb://" + host + ":" + port + "/" + name;
        properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("sslMode", ssl ? "verify-full" : "disable");
        properties.setProperty("connectTimeout", String.valueOf(timeoutSeconds * 1000));
        properties.setProperty("socketTimeout", String.valueOf(timeoutSeconds * 1000));
        executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "qntsim-db");
            t.setDaemon(true);
            return t;
        });
        running = true;
        unavailableReason = null;
        plugin.getLogger().info("Database: " + host + ":" + port + "/" + name + " as " + user
                + (ssl ? " (SSL)" : " (no SSL)") + ", table prefix " + prefix);
    }

    @Override
    public void stop() {
        if (!running) {
            return;
        }
        running = false;
        unavailableReason = "stopped";
        executor.execute(this::close);
        executor.shutdown();
        try {
            if (!executor.awaitTermination(timeoutSeconds, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public String unavailableReason() {
        return unavailableReason;
    }

    /** A table name with the configured prefix: {@code table("server_status")} → {@code qntsim_server_status}. */
    public String table(String name) {
        return prefix + name;
    }

    public int timeoutSeconds() {
        return timeoutSeconds;
    }

    /** Queues work on the database thread. The future fails with the SQL error; the connection is then reopened next time. */
    public CompletableFuture<Void> submit(Work work) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        if (!running) {
            result.completeExceptionally(new IllegalStateException("database not running"));
            return result;
        }
        executor.execute(() -> {
            try {
                work.run(connection(), timeoutSeconds);
                result.complete(null);
            } catch (Throwable e) {
                close();
                result.completeExceptionally(e);
            }
        });
        return result;
    }

    /** Runs work and waits for it at most {@code timeout_seconds}, e.g. during shutdown. Returns the error or null. */
    public Throwable runNow(Work work) {
        try {
            Future<Void> f = submit(work);
            f.get(timeoutSeconds, TimeUnit.SECONDS);
            return null;
        } catch (java.util.concurrent.ExecutionException e) {
            return e.getCause();
        } catch (java.util.concurrent.TimeoutException e) {
            return new SQLException("timed out after " + timeoutSeconds + " s");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return e;
        }
    }

    private Connection connection() throws SQLException {
        if (connection != null && connection.isValid(timeoutSeconds)) {
            return connection;
        }
        close();
        Driver driver;
        try {
            driver = (Driver) Class.forName("org.mariadb.jdbc.Driver", true, getClass().getClassLoader())
                    .getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new SQLException("MariaDB driver not loaded (libraries: in plugin.yml)", e);
        }
        connection = driver.connect(url, properties);
        if (connection == null) {
            throw new SQLException("driver refused URL " + url);
        }
        return connection;
    }

    private void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // closing a broken connection
            }
            connection = null;
        }
    }
}
