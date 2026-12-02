package net.qntsim.plugin.calendar;

import java.util.Locale;

/**
 * A date derived from the epoch. The maths must match _docs/plugin/calendar.md#date-maths and
 * qntsim.net/src/lib/server-date.ts exactly.
 */
public record CalendarDate(long epoch, long year, int dayOfYear, int month, int day, Season season, Stage stage) {
    public static final int DAYS_PER_MONTH = 31;
    public static final int MONTHS_PER_SEASON = 3;
    public static final int DAYS_PER_SEASON = DAYS_PER_MONTH * MONTHS_PER_SEASON;
    public static final int DAYS_PER_YEAR = DAYS_PER_SEASON * 4;

    public static CalendarDate of(long epoch) {
        if (epoch < 0) {
            throw new IllegalArgumentException("epoch < 0: " + epoch);
        }
        long year = epoch / DAYS_PER_YEAR + 1;
        int dayOfYear = (int) (epoch % DAYS_PER_YEAR);
        int month = dayOfYear / DAYS_PER_MONTH;
        int day = dayOfYear % DAYS_PER_MONTH + 1;
        return new CalendarDate(epoch, year, dayOfYear, month, day,
                Season.values()[month / MONTHS_PER_SEASON], Stage.values()[month % MONTHS_PER_SEASON]);
    }

    /** Epoch of a day (1–31), month (0 = Early Spring … 11 = Late Winter) and year (≥ 1). */
    public static long epochOf(int day, int month, long year) {
        return (year - 1) * DAYS_PER_YEAR + (long) month * DAYS_PER_MONTH + (day - 1);
    }

    public static String ordinal(int n) {
        int mod100 = n % 100;
        String suffix = (mod100 >= 11 && mod100 <= 13) ? "th" : switch (n % 10) {
            case 1 -> "st";
            case 2 -> "nd";
            case 3 -> "rd";
            default -> "th";
        };
        return n + suffix;
    }

    /** "Early Spring" for month 0. */
    public static String monthName(int month) {
        return Stage.values()[month % MONTHS_PER_SEASON].displayName() + " " + Season.values()[month / MONTHS_PER_SEASON].displayName();
    }

    /** "early_spring" for month 0, as used in commands. */
    public static String monthId(int month) {
        return monthName(month).toLowerCase(Locale.ROOT).replace(' ', '_');
    }

    public String monthName() {
        return monthName(month);
    }

    /** "1st of Early Spring, Year 1". */
    public String text() {
        return ordinal(day) + " of " + monthName() + ", Year " + year;
    }

    /** Day within the current season, 0–92. */
    public int dayOfSeason() {
        return dayOfYear % DAYS_PER_SEASON;
    }

    /** Days until the 1st of Early {@code target}; 0 during that season. */
    public int daysUntil(Season target) {
        if (season == target) {
            return 0;
        }
        int start = target.ordinal() * DAYS_PER_SEASON;
        return Math.floorMod(start - dayOfYear, DAYS_PER_YEAR);
    }
}
