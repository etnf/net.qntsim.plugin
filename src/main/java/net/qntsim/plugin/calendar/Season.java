package net.qntsim.plugin.calendar;

import java.util.Locale;

public enum Season {
    SPRING("Spring"), SUMMER("Summer"), FALL("Fall"), WINTER("Winter");

    private final String displayName;

    Season(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    /** Lower-case id used in commands and config: {@code spring} … {@code winter}. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public Season next() {
        return values()[(ordinal() + 1) % 4];
    }

    public static Season byId(String id) {
        for (Season s : values()) {
            if (s.id().equalsIgnoreCase(id)) {
                return s;
            }
        }
        return null;
    }
}
