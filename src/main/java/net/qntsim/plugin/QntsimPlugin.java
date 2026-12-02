package net.qntsim.plugin;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.io.File;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import net.qntsim.plugin.calendar.Calendar;
import net.qntsim.plugin.calendar.DateCommand;
import net.qntsim.plugin.command.QntsimCommand;
import net.qntsim.plugin.config.ConfigReader;
import net.qntsim.plugin.db.Database;
import net.qntsim.plugin.infobar.InfobarFeature;
import net.qntsim.plugin.seasons.SeasonsFeature;
import net.qntsim.plugin.status.StatusFeature;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/** Lifecycle: load config, start services, enable features in order; the reverse on disable. */
public final class QntsimPlugin extends JavaPlugin {
    private Database database;
    private Calendar calendar;
    private List<Service> services = List.of();
    private List<Feature> features = List.of();
    private final Set<Feature> enabled = new HashSet<>();
    private YamlConfiguration bundledConfig;
    private ConfigReader config;
    private boolean shuttingDown;

    @Override
    public void onEnable() {
        // Services first, then features in the order they are enabled. A new feature is one line here.
        database = new Database(this);
        calendar = new Calendar(this);
        services = List.of(database, calendar);
        features = List.of(
                new StatusFeature(this, database, calendar),
                new SeasonsFeature(this, calendar),
                new InfobarFeature(this, calendar));

        bundledConfig = loadBundled("config.yml");
        saveDefaultConfig();
        config = readConfig();
        if (config == null) {
            getLogger().severe("Using the default config until config.yml is fixed and /qntsim reload is run.");
            config = new ConfigReader(bundledConfig, bundledConfig, getLogger(), "config.yml");
        }
        startAll();

        QntsimCommand command = new QntsimCommand(this);
        new DateCommand(calendar).register(command);
        features.forEach(f -> f.registerCommands(command));
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
                event -> event.registrar().register(command.build(), "qntsim calendar, seasons, info bar and status"));
    }

    @Override
    public void onDisable() {
        shuttingDown = true;
        stopAll();
    }

    /** Reloads config.yml and restarts every service and feature. Returns an error, or null on success. */
    public String reload() {
        ConfigReader fresh = readConfig();
        if (fresh == null) {
            return "config.yml can't be read (see the log); nothing was reloaded.";
        }
        stopAll();
        config = fresh;
        startAll();
        return null;
    }

    private void startAll() {
        for (Service s : services) {
            try {
                s.start();
            } catch (RuntimeException e) {
                getLogger().log(Level.SEVERE, s.name() + " failed to start", e);
            }
            if (!s.isRunning()) {
                List<String> needing = features.stream().filter(f -> f.needs().contains(s)).map(Feature::name).toList();
                getLogger().warning(s.name() + " is not running: " + s.unavailableReason()
                        + (needing.isEmpty() ? "" : ". Disabled: " + String.join(", ", needing)));
            }
        }
        for (Feature f : features) {
            if (!f.needs().stream().allMatch(Service::isRunning)) {
                continue; // already logged with its service
            }
            try {
                f.enable();
                enabled.add(f);
            } catch (Exception e) {
                getLogger().log(Level.SEVERE, f.name() + " failed to enable and stays disabled", e);
                safeDisable(f);
            }
        }
    }

    private void stopAll() {
        for (Feature f : features.reversed()) {
            if (enabled.remove(f)) {
                safeDisable(f);
            }
        }
        for (Service s : services.reversed()) {
            try {
                s.stop();
            } catch (RuntimeException e) {
                getLogger().log(Level.SEVERE, s.name() + " failed to stop cleanly", e);
            }
        }
    }

    private void safeDisable(Feature f) {
        try {
            f.disable();
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, f.name() + " failed to disable cleanly", e);
        }
    }

    /** One line per service or feature that is not running, for commands. */
    public List<String> notRunning() {
        List<String> out = new ArrayList<>();
        for (Service s : services) {
            if (!s.isRunning()) {
                out.add(s.name() + " is not running: " + s.unavailableReason());
            }
        }
        for (Feature f : features) {
            if (!enabled.contains(f)) {
                out.add(f.name() + " is disabled: " + whyDisabled(f));
            }
        }
        return out;
    }

    /** /qntsim status: each service's state, then each feature's lines (or why it's off). */
    public List<String> statusLines() {
        List<String> out = new ArrayList<>();
        for (Service s : services) {
            out.add(s.name() + ": " + (s.isRunning() ? "running" : "not running: " + s.unavailableReason()));
        }
        for (Feature f : features) {
            if (!enabled.contains(f)) {
                out.add(f.name() + ": disabled: " + whyDisabled(f));
                continue;
            }
            List<String> lines = f.statusDetails();
            out.add(f.name() + (lines.isEmpty() ? ": enabled" : ":"));
            lines.forEach(l -> out.add("  " + l));
        }
        return out;
    }

    /** Why a feature is not enabled, for commands. */
    public String whyDisabled(Feature feature) {
        for (Service s : feature.needs()) {
            if (!s.isRunning()) {
                return s.name() + " is not running: " + s.unavailableReason();
            }
        }
        return "it failed to enable (see the server log)";
    }

    private ConfigReader readConfig() {
        File file = new File(getDataFolder(), "config.yml");
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (Exception e) {
            getLogger().severe("config.yml can't be read: " + e.getMessage());
            return null;
        }
        return new ConfigReader(yaml, bundledConfig, getLogger(), "config.yml");
    }

    /** A YAML file bundled in the jar. */
    public YamlConfiguration loadBundled(String name) {
        try (Reader r = new InputStreamReader(Objects.requireNonNull(getResource(name), name), StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(r);
        } catch (Exception e) {
            throw new IllegalStateException("Bundled " + name + " is missing or broken", e);
        }
    }

    public Calendar calendar() {
        return calendar;
    }

    public ConfigReader config() {
        return config;
    }

    public boolean isEnabled(Feature feature) {
        return enabled.contains(feature);
    }

    /** True during the final disable (server stop), false during {@code /qntsim reload}. */
    public boolean isShuttingDown() {
        return shuttingDown;
    }
}
