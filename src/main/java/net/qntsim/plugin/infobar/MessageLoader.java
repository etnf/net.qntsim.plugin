package net.qntsim.plugin.infobar;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import net.kyori.adventure.bossbar.BossBar;
import net.qntsim.plugin.calendar.Season;
import org.bukkit.configuration.file.YamlConfiguration;

/** Reads messages.yml (_docs/plugin/infobar.md#config). Invalid messages are skipped with one warning each. */
final class MessageLoader {
    private MessageLoader() {
    }

    /** The valid messages, or null if the file can't be parsed. */
    static List<Message> load(File file, Logger log) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (Exception e) {
            log.severe("messages.yml can't be read: " + e.getMessage());
            return null;
        }
        List<Map<?, ?>> raw = yaml.getMapList("messages");
        List<Message> out = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            try {
                out.add(parse(raw.get(i)));
            } catch (IllegalArgumentException e) {
                log.warning("messages.yml: message " + (i + 1) + " skipped: " + e.getMessage());
            }
        }
        return List.copyOf(out);
    }

    private static Message parse(Map<?, ?> m) {
        if (!(m.get("text") instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("no text");
        }
        BossBar.Color color = named(BossBar.Color.class, m, "color", "white");
        BossBar.Overlay style = named(BossBar.Overlay.class, m, "style", "progress");
        Object d = m.containsKey("duration") ? m.get("duration") : 5;
        if (!(d instanceof Integer duration) || duration < 1) {
            throw new IllegalArgumentException("duration " + d + " is not a whole number ≥ 1");
        }
        String p = m.containsKey("progress") ? String.valueOf(m.get("progress")).toLowerCase(Locale.ROOT) : "full";
        Season until = null;
        Message.Progress progress;
        if (p.startsWith("until:")) {
            until = Season.byId(p.substring("until:".length()));
            if (until == null) {
                throw new IllegalArgumentException("unknown season in progress: " + p);
            }
            progress = Message.Progress.UNTIL;
        } else {
            progress = switch (p) {
                case "full" -> Message.Progress.FULL;
                case "empty" -> Message.Progress.EMPTY;
                case "countdown" -> Message.Progress.COUNTDOWN;
                case "day" -> Message.Progress.DAY;
                case "month" -> Message.Progress.MONTH;
                case "season" -> Message.Progress.SEASON;
                case "year" -> Message.Progress.YEAR;
                default -> throw new IllegalArgumentException("unknown progress: " + p);
            };
        }
        return new Message(text, color, style, duration, progress, until, seasons(m));
    }

    /** Optional {@code seasons}: one season or a list of them. Missing = every season. */
    private static Set<Season> seasons(Map<?, ?> m) {
        if (!m.containsKey("seasons")) {
            return Set.of();
        }
        Object v = m.get("seasons");
        List<?> names = v instanceof List<?> list ? list : List.of(String.valueOf(v));
        if (names.isEmpty()) {
            throw new IllegalArgumentException("seasons is empty (leave it out to show the message all year)");
        }
        EnumSet<Season> out = EnumSet.noneOf(Season.class);
        for (Object name : names) {
            Season s = Season.byId(String.valueOf(name));
            if (s == null) {
                throw new IllegalArgumentException("unknown season in seasons: " + name);
            }
            out.add(s);
        }
        return Collections.unmodifiableSet(out);
    }

    private static <E extends Enum<E>> E named(Class<E> type, Map<?, ?> m, String key, String def) {
        String v = m.containsKey(key) ? String.valueOf(m.get(key)) : def;
        for (E e : type.getEnumConstants()) {
            if (e.name().equalsIgnoreCase(v)) {
                return e;
            }
        }
        throw new IllegalArgumentException("unknown " + key + ": " + v);
    }
}
