package net.qntsim.plugin.command;

import com.mojang.brigadier.Command;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;

/** Command replies. The methods return the Brigadier result so executors can {@code return Msg.error(...)}. */
public final class Msg {
    private Msg() {
    }

    public static int info(CommandSender to, String text) {
        to.sendMessage(Component.text(text, NamedTextColor.GRAY));
        return Command.SINGLE_SUCCESS;
    }

    public static int ok(CommandSender to, String text) {
        to.sendMessage(Component.text(text, NamedTextColor.GREEN));
        return Command.SINGLE_SUCCESS;
    }

    public static int error(CommandSender to, String text) {
        to.sendMessage(Component.text(text, NamedTextColor.RED));
        return 0;
    }
}
