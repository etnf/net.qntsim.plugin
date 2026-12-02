package net.qntsim.plugin.calendar;

public enum Stage {
    EARLY("Early"), HIGH("High"), LATE("Late");

    private final String displayName;

    Stage(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
