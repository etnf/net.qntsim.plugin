package net.qntsim.plugin;

import java.util.List;
import net.qntsim.plugin.command.QntsimCommand;

/**
 * A part of the plugin that players notice. Registered once in {@link QntsimPlugin}; one instance lives as long as the
 * plugin and may be enabled and disabled several times ({@code /qntsim reload}). Features use services and service
 * events, never each other.
 */
public interface Feature {
    String name();

    /** Services this feature needs. If one isn't running the feature stays disabled. */
    default List<Service> needs() {
        return List.of();
    }

    /** Reads its config section and starts. Throwing leaves the feature disabled; {@link #disable()} is called to clean up. */
    void enable() throws Exception;

    /** Stops everything {@link #enable()} started. Must work after a partial enable. */
    void disable();

    /** This feature's state for /qntsim status (op). Only called while the feature is enabled. */
    default List<String> statusDetails() {
        return List.of();
    }

    /** Adds this feature's subcommands. Called once; the commands must check {@link QntsimPlugin#isEnabled(Feature)}. */
    default void registerCommands(QntsimCommand command) {
    }
}
