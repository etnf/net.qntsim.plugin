package net.qntsim.plugin.calendar;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/** The season changed (also by a jump over several seasons). Main thread; fired after {@link DateChangeEvent}. */
public final class SeasonChangeEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Season oldSeason;
    private final Season newSeason;
    private final ChangeCause cause;

    public SeasonChangeEvent(Season oldSeason, Season newSeason, ChangeCause cause) {
        this.oldSeason = oldSeason;
        this.newSeason = newSeason;
        this.cause = cause;
    }

    public Season oldSeason() {
        return oldSeason;
    }

    public Season newSeason() {
        return newSeason;
    }

    public ChangeCause cause() {
        return cause;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
