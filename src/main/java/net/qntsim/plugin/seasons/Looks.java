package net.qntsim.plugin.seasons;

import net.qntsim.plugin.calendar.Season;

/**
 * The looks a temperate biome goes through, in one cycle of {@code 3n} looks for {@code n = transition_steps}:
 * 0 = vanilla, 1…n = fall steps (vanilla → fall colours), n+1…2n = winter steps (fall → winter colours, snowfall),
 * 2n+1…3n−1 = spring steps (winter → vanilla colours), then vanilla again. A fade always moves forward along the cycle.
 */
record Looks(int steps) {
    int count() {
        return 3 * steps;
    }

    int target(Season s) {
        return switch (s) {
            case SPRING, SUMMER -> 0;
            case FALL -> steps;
            case WINTER -> 2 * steps;
        };
    }

    /** Looks still to go from {@code from} to {@code to}, moving forward. */
    int distance(int from, int to) {
        return Math.floorMod(to - from, count());
    }

    int next(int look) {
        return (look + 1) % count();
    }

    boolean isWinter(int look) {
        return look > steps && look <= 2 * steps;
    }

    /** Biome path of a look's copy, e.g. {@code plains_winter_3}; null for vanilla. */
    String suffix(int look) {
        if (look == 0) {
            return null;
        }
        if (look <= steps) {
            return "fall_" + look;
        }
        if (look <= 2 * steps) {
            return "winter_" + (look - steps);
        }
        return "spring_" + (look - 2 * steps);
    }

    String name(int look) {
        if (look == 0) {
            return "vanilla";
        }
        String s = suffix(look);
        return s.replace('_', ' ') + "/" + (look <= 2 * steps ? steps : steps - 1);
    }

    /**
     * The colours of a look, channel by channel (grass, foliage, sky, fog), blended from the biome's own colours:
     * vanilla → fall during the fall steps, fall → winter during the winter steps, winter → vanilla in spring.
     */
    int[] colors(int look, int[] start, int[] fall, int[] winter) {
        int[] out = new int[start.length];
        for (int c = 0; c < start.length; c++) {
            if (look <= steps) {
                out[c] = mix(start[c], fall[c], look / (double) steps);
            } else if (look <= 2 * steps) {
                out[c] = mix(fall[c], winter[c], (look - steps) / (double) steps);
            } else {
                out[c] = mix(winter[c], start[c], (look - 2 * steps) / (double) steps);
            }
        }
        return out;
    }

    static int mix(int a, int b, double t) {
        int r = (int) Math.round(((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * t);
        int g = (int) Math.round(((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * t);
        int bl = (int) Math.round((a & 255) + ((b & 255) - (a & 255)) * t);
        return (r << 16) | (g << 8) | bl;
    }

    static int parse(String hex) {
        return Integer.parseInt(hex.substring(1), 16);
    }

    static String hex(int rgb) {
        return String.format("#%06X", rgb);
    }
}
