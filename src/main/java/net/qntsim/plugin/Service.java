package net.qntsim.plugin;

/**
 * A core part other parts rely on (database, calendar). Services start before the features and stop after them.
 * {@link #start()} never throws: a service that can't start stays stopped and says why in {@link #unavailableReason()}.
 */
public interface Service {
    String name();

    void start();

    void stop();

    boolean isRunning();

    /** Why the service is not running, for the log and commands; {@code null} while it runs. */
    String unavailableReason();
}
