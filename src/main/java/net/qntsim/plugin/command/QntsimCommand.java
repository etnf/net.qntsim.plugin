package net.qntsim.plugin.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.qntsim.plugin.QntsimPlugin;
import org.bukkit.command.CommandSender;

/**
 * The {@code /qntsim} command. Parts add their subcommands with {@link #add} and their help lines with
 * {@link #describe}; every node checks its own permission with {@link #has}, so players only see and tab-complete
 * what they may use.
 */
public final class QntsimCommand {
    public record Entry(String usage, String permission, String description) {
    }

    private final QntsimPlugin plugin;
    private final List<Entry> entries = new ArrayList<>();
    private final List<LiteralArgumentBuilder<CommandSourceStack>> nodes = new ArrayList<>();

    public QntsimCommand(QntsimPlugin plugin) {
        this.plugin = plugin;
        describe("/qntsim help", "qntsim.help", "Lists the commands you can use");
        describe("/qntsim reload", "qntsim.admin.reload", "Reloads config.yml and messages.yml, reconnects the database");
        describe("/qntsim status", "qntsim.admin.status", "Shows the plugin's state: services, status writer, seasons, info bar");
    }

    /** True if the sender has any of the permissions. */
    public static Predicate<CommandSourceStack> has(String... permissions) {
        return src -> Arrays.stream(permissions).anyMatch(p -> src.getSender().hasPermission(p));
    }

    public static CommandSender sender(CommandContext<CommandSourceStack> ctx) {
        return ctx.getSource().getSender();
    }

    public void add(LiteralArgumentBuilder<CommandSourceStack> node) {
        nodes.add(node);
    }

    public void describe(String usage, String permission, String description) {
        entries.add(new Entry(usage, permission, description));
    }

    public LiteralCommandNode<CommandSourceStack> build() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("qntsim")
                .requires(src -> entries.stream().anyMatch(e -> src.getSender().hasPermission(e.permission())))
                .executes(this::help)
                .then(Commands.literal("help").requires(has("qntsim.help")).executes(this::help))
                .then(Commands.literal("reload").requires(has("qntsim.admin.reload")).executes(this::reload))
                .then(Commands.literal("status").requires(has("qntsim.admin.status")).executes(this::status));
        nodes.forEach(root::then);
        return root.build();
    }

    private int help(CommandContext<CommandSourceStack> ctx) {
        CommandSender to = sender(ctx);
        List<Entry> allowed = entries.stream().filter(e -> to.hasPermission(e.permission())).toList();
        if (allowed.isEmpty()) {
            return Msg.error(to, "You can't use any /qntsim commands.");
        }
        to.sendMessage(Component.text("qntsim commands:", NamedTextColor.GOLD));
        for (Entry e : allowed) {
            to.sendMessage(Component.text(e.usage(), NamedTextColor.YELLOW)
                    .append(Component.text(" – " + e.description(), NamedTextColor.GRAY)));
        }
        return allowed.size();
    }

    private int status(CommandContext<CommandSourceStack> ctx) {
        CommandSender to = sender(ctx);
        to.sendMessage(Component.text("qntsim status:", NamedTextColor.GOLD));
        for (String line : plugin.statusLines()) {
            boolean bad = line.contains("not running") || line.contains("disabled") || line.contains("FAILING");
            to.sendMessage(Component.text(line, bad ? NamedTextColor.RED : NamedTextColor.GRAY));
        }
        return 1;
    }

    private int reload(CommandContext<CommandSourceStack> ctx) {
        CommandSender to = sender(ctx);
        String error = plugin.reload();
        if (error != null) {
            return Msg.error(to, error);
        }
        List<String> off = plugin.notRunning();
        if (off.isEmpty()) {
            return Msg.ok(to, "qntsim reloaded; everything is running.");
        }
        Msg.ok(to, "qntsim reloaded.");
        off.forEach(line -> Msg.error(to, line));
        return 1;
    }
}
