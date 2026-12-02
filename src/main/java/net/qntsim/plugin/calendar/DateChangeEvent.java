package net.qntsim.plugin.calendar;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/** The epoch changed. Main thread; fired after the new state is saved. */
public final class DateChangeEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final long oldEpoch;
    private final long newEpoch;
    private final ChangeCause cause;

    public DateChangeEvent(long oldEpoch, long newEpoch, ChangeCause cause) {
        this.oldEpoch = oldEpoch;
        this.newEpoch = newEpoch;
        this.cause = cause;
    }

    public long oldEpoch() {
        return oldEpoch;
    }

    public long newEpoch() {
        return newEpoch;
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
