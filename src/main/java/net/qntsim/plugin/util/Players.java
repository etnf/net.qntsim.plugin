package net.qntsim.plugin.util;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.metadata.MetadataValue;

public final class Players {
    private Players() {
    }

    /** SuperVanish (and similar plugins) set the metadata {@code vanished}. Metadata is deprecated but not for removal. */
    @SuppressWarnings("deprecation")
    public static boolean isVanished(Player p) {
        for (MetadataValue v : p.getMetadata("vanished")) {
            if (v.asBoolean()) {
                return true;
            }
        }
        return false;
    }

    /** Players online, vanished ones not counted, so the public never learns about hidden staff. */
    public static int visibleCount() {
        int n = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!isVanished(p)) {
                n++;
            }
        }
        return n;
    }
}
