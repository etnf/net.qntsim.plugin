package net.qntsim.plugin.calendar;

public enum ChangeCause {
    /** The world time passed one or more midnights. */
    TIME,
    /** {@code /qntsim date set} or {@code /qntsim season set}. */
    COMMAND
}
