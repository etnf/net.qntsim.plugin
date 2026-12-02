package net.qntsim.plugin.infobar;

import net.kyori.adventure.bossbar.BossBar;
import net.qntsim.plugin.calendar.Season;

/** One entry of messages.yml. {@code untilSeason} is set only for {@code progress: until:<season>}. */
record Message(String text, BossBar.Color color, BossBar.Overlay style, int durationSeconds, Progress progress,
               Season untilSeason) {

    enum Progress { FULL, EMPTY, COUNTDOWN, DAY, MONTH, SEASON, YEAR, UNTIL }
}
