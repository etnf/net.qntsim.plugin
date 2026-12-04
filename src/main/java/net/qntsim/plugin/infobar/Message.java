package net.qntsim.plugin.infobar;

import java.util.Set;
import net.kyori.adventure.bossbar.BossBar;
import net.qntsim.plugin.calendar.Season;

/**
 * One entry of messages.yml. {@code untilSeason} is set only for {@code progress: until:<season>}. {@code seasons}
 * lists the seasons the message is shown in; empty = always.
 */
record Message(String text, BossBar.Color color, BossBar.Overlay style, int durationSeconds, Progress progress,
               Season untilSeason, Set<Season> seasons) {

    enum Progress { FULL, EMPTY, COUNTDOWN, DAY, MONTH, SEASON, YEAR, UNTIL }

    /** Whether the message is shown in {@code season}; {@code null} = calendar not running, only unrestricted ones. */
    boolean shownIn(Season season) {
        return seasons.isEmpty() || (season != null && seasons.contains(season));
    }
}
