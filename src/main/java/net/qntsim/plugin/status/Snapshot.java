package net.qntsim.plugin.status;

import net.qntsim.plugin.calendar.Calendar;
import net.qntsim.plugin.util.Players;
import org.bukkit.Bukkit;
import org.bukkit.GameRules;
import org.bukkit.World;

/** One status row's values, read on the main thread (_docs/plugin/status.md#values). */
record Snapshot(String status, long currentDate, long currentTime, boolean timeProgresses, int lunarPhase,
                int weather, int playerCount, int playerCountMax) {

    static Snapshot capture(String status, Calendar calendar) {
        World w = calendar.world();
        Boolean advance = w.getGameRuleValue(GameRules.ADVANCE_TIME);
        boolean progresses = (advance == null || advance) && !w.isClockPaused(w.getDefaultClock());
        int weather = w.isThundering() ? 2 : w.hasStorm() ? 1 : 0;
        int players = Players.visibleCount();
        return new Snapshot(status, calendar.epoch(), w.getTime(), progresses, lunarPhase(w), weather, players,
                Bukkit.getMaxPlayers());
    }

    /** From the game, never from the date: Minecraft order, 0 = full moon, 4 = new moon. */
    static int lunarPhase(World w) {
        return (int) ((w.getFullTime() / 24000) % 8);
    }

    Snapshot offline() {
        return new Snapshot("offline", currentDate, currentTime, timeProgresses, lunarPhase, weather, 0, playerCountMax);
    }

    /** Equal apart from current_time, which changes every tick. */
    boolean sameAs(Snapshot o) {
        return o != null && status.equals(o.status) && currentDate == o.currentDate && timeProgresses == o.timeProgresses
                && lunarPhase == o.lunarPhase && weather == o.weather && playerCount == o.playerCount
                && playerCountMax == o.playerCountMax;
    }

    String describe() {
        return "status=" + status + ", current_date=" + currentDate + ", current_time=" + currentTime
                + ", current_time_progresses=" + timeProgresses + ", lunar_phase=" + lunarPhase + ", weather=" + weather
                + ", player_count=" + playerCount + "/" + playerCountMax;
    }
}
