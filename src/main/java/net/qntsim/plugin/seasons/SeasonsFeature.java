package net.qntsim.plugin.seasons;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.qntsim.plugin.Feature;
import net.qntsim.plugin.QntsimPlugin;
import net.qntsim.plugin.Service;
import net.qntsim.plugin.calendar.Calendar;
import net.qntsim.plugin.calendar.SeasonChangeEvent;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.scheduler.BukkitTask;

/** Seasonal gameplay and visuals of the overworld (_docs/plugin/seasons.md). */
public final class SeasonsFeature implements Feature, Listener {
    private final QntsimPlugin plugin;
    private final Calendar calendar;
    private SeasonsConfig config;
    private Rules rules;
    private final List<Listener> listeners = new ArrayList<>();
    private MobSpawning spawning;
    private SnowAndIce snow;
    private ExecutorService files;
    private BukkitTask task;
    private BukkitTask blockTask;
    /** Lives as long as the plugin (its chunk cache survives reloads). */
    private BiomeVisuals visuals;
    private Looks looks;
    /** transition_steps of the datapack loaded at server start; a change needs a restart. */
    private int startupSteps;

    public SeasonsFeature(QntsimPlugin plugin, Calendar calendar) {
        this.plugin = plugin;
        this.calendar = calendar;
    }

    @Override
    public String name() {
        return "Seasons";
    }

    @Override
    public List<Service> needs() {
        return List.of(calendar);
    }

    @Override
    public void enable() {
        config = SeasonsConfig.read(plugin.config(), plugin.getLogger());
        rules = new Rules(config, calendar);
        spawning = new MobSpawning(plugin, rules);
        files = Executors.newSingleThreadExecutor(r -> new Thread(r, "qntsim-files"));
        snow = new SnowAndIce(plugin, rules, files, config.enabled());
        listeners.add(snow);
        if (config.enabled()) {
            listeners.add(new CropGrowth(rules));
            listeners.add(spawning);
            listeners.add(new WeatherControl(plugin, rules));
            listeners.add(this);
            listeners.forEach(l -> Bukkit.getPluginManager().registerEvents(l, plugin));
            spawning.tick();
            task = Bukkit.getScheduler().runTaskTimer(plugin, spawning::tick, 20, 20);
        } else {
            spawning.restore();
            Bukkit.getPluginManager().registerEvents(snow, plugin);
            plugin.getLogger().info("Seasons: disabled in config (seasons.enabled: false); vanilla everywhere, recorded snow and ice thaw");
        }
        snow.start();
        blockTask = Bukkit.getScheduler().runTaskTimer(plugin, snow::tick, 1, 1);
        enableVisuals();
    }

    private void enableVisuals() {
        if (startupSteps == 0) {
            startupSteps = config.transitionSteps();
        } else if (startupSteps != config.transitionSteps()) {
            plugin.getLogger().warning("Seasons: transition_steps changed to " + config.transitionSteps()
                    + "; keeping " + startupSteps + " until the server restarts");
        }
        looks = new Looks(startupSteps);
        if (visuals == null) {
            visuals = new BiomeVisuals(plugin);
        }
        SeasonalDatapack.Result pack;
        try {
            pack = SeasonalDatapack.write(plugin, config, new Looks(config.transitionSteps()));
        } catch (Exception e) {
            plugin.getLogger().severe("Seasons: can't write the seasonal datapack, visuals stay vanilla: " + e);
            visuals.deactivate(false);
            return;
        }
        if (config.enabled() && pack.loaded()) {
            visuals.configure(calendar.world().getName(), looks, pack.biomes(), looks.target(calendar.date().season()));
        } else {
            visuals.deactivate(false);
        }
    }

    @Override
    public void disable() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        if (blockTask != null) {
            blockTask.cancel();
            blockTask = null;
        }
        listeners.forEach(HandlerList::unregisterAll);
        listeners.clear();
        if (spawning != null) {
            spawning.restore();
        }
        if (snow != null) {
            snow.stop(); // saves the records and waits for it
            snow = null;
        }
        if (visuals != null) {
            visuals.deactivate(plugin.isShuttingDown());
            if (plugin.isShuttingDown()) {
                visuals.close();
                visuals = null;
            }
        }
        if (files != null) {
            files.shutdown();
            try {
                files.awaitTermination(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            files = null;
        }
    }

    @EventHandler
    public void onSeasonChange(SeasonChangeEvent e) {
        spawning.tick(); // gameplay switches at once
        snow.seasonChanged();
        visuals.fadeTo(looks.target(e.newSeason()), config.transitionMinutes());
    }

    // ---- state for /qntsim status ----

    @Override
    public List<String> statusDetails() {
        List<String> out = new ArrayList<>();
        if (!config.enabled()) {
            out.add("Seasons: seasons.enabled is false, vanilla everywhere");
        }
        out.add("Visuals: " + (visuals == null ? "off" : visuals.describe()));
        out.add("Snow and ice: " + snow.describe());
        if (config.enabled()) {
            for (BiomeClass c : BiomeClass.values()) {
                Modifiers m = rules.forClass(c);
                out.add(String.format(Locale.ROOT, "%s: crops %.2f outdoors / %.2f indoors, spawns passive %.2f, hostile %.2f day / %.2f night",
                        c.name().toLowerCase(Locale.ROOT), m.cropOutdoors(), m.cropIndoors(), m.spawnPassive(),
                        m.spawnHostileDay(), m.spawnHostileNight()));
            }
            Weather w = rules.weather();
            out.add(String.format(Locale.ROOT, "Weather: rain %.2f, thunder %.2f", w.rain(), w.thunder()));
            out.add("Spawn limits (world/server): " + spawning.describeLimits());
        }
        return out;
    }
}
