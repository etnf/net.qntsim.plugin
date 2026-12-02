package net.qntsim.plugin.seasons;

import org.bukkit.Bukkit;
import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.weather.ThunderChangeEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.plugin.Plugin;

/**
 * Seasonal weather (_docs/plugin/seasons.md#weather): after a natural end of rain or thunder, the time until it
 * starts again is divided by seasons.weather.<season>; 0 = never starts naturally. Durations are untouched.
 */
final class WeatherControl implements Listener {
    private final Plugin plugin;
    private final Rules rules;

    WeatherControl(Plugin plugin, Rules rules) {
        this.plugin = plugin;
        this.rules = rules;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRain(WeatherChangeEvent e) {
        if (e.getWorld() == rules.world() && e.getCause() == WeatherChangeEvent.Cause.NATURAL && !e.toWeatherState()) {
            // The game picks the next clear period one tick after the change: wait until it is set.
            adjustLater(true, 0);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onThunder(ThunderChangeEvent e) {
        if (e.getWorld() == rules.world() && e.getCause() == ThunderChangeEvent.Cause.NATURAL && !e.toThunderState()) {
            adjustLater(false, 0);
        }
    }

    /** Rescales the time until rain (or thunder) starts once the game has set it (it reads 0 until then). */
    private void adjustLater(boolean rain, int attempt) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            World w = rules.world();
            if (!advances(w) || (rain ? w.hasStorm() : w.isThundering())) {
                return;
            }
            int before = rain ? w.getWeatherDuration() : w.getThunderDuration();
            if (before <= 0) {
                if (attempt < 5) {
                    adjustLater(rain, attempt + 1);
                }
                return;
            }
            double m = rain ? rules.weather().rain() : rules.weather().thunder();
            int after = scaled(before, m);
            if (rain) {
                w.setWeatherDuration(after);
            } else {
                w.setThunderDuration(after);
            }
            log(rain ? "rain" : "thunder", before, after, m);
        }, 1);
    }

    private void log(String what, int before, int after, double m) {
        plugin.getLogger().info("Seasons: next " + what + " in " + (after == Integer.MAX_VALUE ? "never" : after + " ticks")
                + " (game chose " + before + ", " + rules.season().displayName() + " multiplier " + m + ")");
    }

    private static boolean advances(World w) {
        Boolean v = w.getGameRuleValue(GameRules.ADVANCE_WEATHER);
        return v == null || v;
    }

    static int scaled(int ticks, double m) {
        if (m <= 0) {
            return Integer.MAX_VALUE;
        }
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, Math.round(ticks / m)));
    }
}
