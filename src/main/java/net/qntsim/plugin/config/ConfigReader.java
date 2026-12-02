package net.qntsim.plugin.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Reads values from a config file with the bundled file as defaults. A missing key quietly uses the default; a wrong
 * value (wrong type, out of range, unknown name) is logged with its key and replaced by the default.
 * Every key read must exist in the bundled file: defaults live there, not in code.
 */
public final class ConfigReader {
    private final ConfigurationSection values;
    private final ConfigurationSection defaults;
    private final Logger logger;
    private final String fileName;

    public ConfigReader(ConfigurationSection values, ConfigurationSection defaults, Logger logger, String fileName) {
        this.values = values;
        this.defaults = defaults;
        this.logger = logger;
        this.fileName = fileName;
    }

    private Object raw(String path) {
        if (!defaults.contains(path)) {
            throw new IllegalArgumentException("No bundled default for " + fileName + " key " + path);
        }
        return values.contains(path) ? values.get(path) : null;
    }

    /** Logs a wrong value and returns the default. */
    public <T> T invalid(String path, Object value, String rule, T def) {
        logger.warning(fileName + ": " + path + " = " + value + " is not " + rule + "; using the default " + def);
        return def;
    }

    public int getInt(String path, int min, int max) {
        int def = defaults.getInt(path);
        Object v = raw(path);
        if (v == null) {
            return def;
        }
        if (!(v instanceof Integer || v instanceof Long)) {
            return invalid(path, v, "a whole number", def);
        }
        long l = ((Number) v).longValue();
        if (l < min || l > max) {
            return invalid(path, v, "between " + min + " and " + max, def);
        }
        return (int) l;
    }

    public double getDouble(String path, double min, double max) {
        double def = defaults.getDouble(path);
        Object v = raw(path);
        if (v == null) {
            return def;
        }
        if (!(v instanceof Number n) || Double.isNaN(n.doubleValue())) {
            return invalid(path, v, "a number", def);
        }
        double d = n.doubleValue();
        if (d < min || d > max) {
            return invalid(path, v, "between " + min + " and " + max, def);
        }
        return d;
    }

    public boolean getBoolean(String path) {
        boolean def = defaults.getBoolean(path);
        Object v = raw(path);
        if (v == null) {
            return def;
        }
        if (!(v instanceof Boolean b)) {
            return invalid(path, v, "true or false", def);
        }
        return b;
    }

    public String getString(String path) {
        return getString(path, s -> true, "text");
    }

    public String getString(String path, Predicate<String> valid, String rule) {
        String def = defaults.getString(path);
        Object v = raw(path);
        if (v == null) {
            return def;
        }
        if (!(v instanceof String s) || !valid.test(s)) {
            return invalid(path, v, rule, def);
        }
        return s;
    }

    /** Like {@link #getString(String)}, but never logs the value. */
    public String getSecret(String path) {
        String def = defaults.getString(path);
        Object v = raw(path);
        if (v == null) {
            return def;
        }
        if (!(v instanceof String s)) {
            logger.warning(fileName + ": " + path + " must be quoted text; using the default");
            return def;
        }
        return s;
    }

    /** A list of names. Entries that are not text are dropped with a warning; the list itself is never replaced. */
    public List<String> getNameList(String path) {
        Object v = raw(path);
        if (v == null) {
            return defaults.getStringList(path).stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
        }
        if (!(v instanceof List<?> list)) {
            return invalid(path, v, "a list", defaults.getStringList(path));
        }
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            if (o instanceof String s && !s.isBlank()) {
                out.add(s.trim().toLowerCase(Locale.ROOT));
            } else {
                logger.warning(fileName + ": " + path + " entry " + o + " is not a name; skipped");
            }
        }
        return out;
    }


    public void warn(String message) {
        logger.warning(fileName + ": " + message);
    }
}
