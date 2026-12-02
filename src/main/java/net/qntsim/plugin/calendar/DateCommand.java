package net.qntsim.plugin.calendar;

import static net.qntsim.plugin.command.QntsimCommand.has;
import static net.qntsim.plugin.command.QntsimCommand.sender;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.qntsim.plugin.command.Msg;
import net.qntsim.plugin.command.QntsimCommand;
import org.bukkit.command.CommandSender;

/** {@code /qntsim date} and {@code /qntsim date set …}. */
public final class DateCommand {
    private static final int MAX_YEAR = Integer.MAX_VALUE / CalendarDate.DAYS_PER_YEAR;

    private final Calendar calendar;

    public DateCommand(Calendar calendar) {
        this.calendar = calendar;
    }

    public void register(QntsimCommand command) {
        command.describe("/qntsim date", "qntsim.date", "Shows the server date");
        command.describe("/qntsim date set <epoch> | <day> <month> <year>", "qntsim.admin.date", "Sets the server date");
        command.describe("/qntsim date set <spring|summer|fall|winter>", "qntsim.admin.date", "Jumps to the 1st of Early <season> of the current year");
        LiteralArgumentBuilder<CommandSourceStack> set = Commands.literal("set").requires(has("qntsim.admin.date"));
        for (Season season : Season.values()) {
            set.then(Commands.literal(season.id()).executes(ctx -> setSeason(sender(ctx), season)));
        }
        command.add(Commands.literal("date")
                .requires(has("qntsim.date", "qntsim.admin.date"))
                .executes(this::show)
                .then(set
                        .then(Commands.argument("epoch_or_day", IntegerArgumentType.integer(0))
                                .executes(this::setEpoch)
                                .then(Commands.argument("month", StringArgumentType.word())
                                        .suggests((ctx, b) -> {
                                            for (int m = 0; m < 12; m++) {
                                                if (CalendarDate.monthId(m).startsWith(b.getRemainingLowerCase())) {
                                                    b.suggest(CalendarDate.monthId(m));
                                                }
                                            }
                                            return b.buildFuture();
                                        })
                                        .then(Commands.argument("year", IntegerArgumentType.integer(1, MAX_YEAR))
                                                .executes(this::setDate))))));
    }

    private int show(CommandContext<CommandSourceStack> ctx) {
        CommandSender to = sender(ctx);
        if (!calendar.isRunning()) {
            return Msg.error(to, "The calendar is not running: " + calendar.unavailableReason());
        }
        CalendarDate d = calendar.date();
        to.sendMessage(Component.text(d.text(), NamedTextColor.WHITE)); // players see only the date, never the epoch
        return 1;
    }

    /** The 1st of Early <season> of the current year; never leaves the year (may go backwards within it). */
    private int setSeason(CommandSender to, Season season) {
        if (!calendar.isRunning()) {
            return Msg.error(to, "The calendar is not running: " + calendar.unavailableReason());
        }
        return set(to, CalendarDate.epochOf(1, season.ordinal() * CalendarDate.MONTHS_PER_SEASON, calendar.date().year()));
    }

    private int setEpoch(CommandContext<CommandSourceStack> ctx) {
        return set(sender(ctx), IntegerArgumentType.getInteger(ctx, "epoch_or_day"));
    }

    private int setDate(CommandContext<CommandSourceStack> ctx) {
        CommandSender to = sender(ctx);
        int day = IntegerArgumentType.getInteger(ctx, "epoch_or_day");
        String monthId = StringArgumentType.getString(ctx, "month");
        int year = IntegerArgumentType.getInteger(ctx, "year");
        if (day < 1 || day > CalendarDate.DAYS_PER_MONTH) {
            return Msg.error(to, "The day must be 1–31.");
        }
        int month = -1;
        for (int m = 0; m < 12; m++) {
            if (CalendarDate.monthId(m).equalsIgnoreCase(monthId)) {
                month = m;
            }
        }
        if (month < 0) {
            return Msg.error(to, "Unknown month '" + monthId + "'. Use early_spring … late_winter.");
        }
        return set(to, CalendarDate.epochOf(day, month, year));
    }

    private int set(CommandSender to, long epoch) {
        if (!calendar.isRunning()) {
            return Msg.error(to, "The calendar is not running: " + calendar.unavailableReason());
        }
        calendar.setEpoch(epoch);
        return Msg.ok(to, "Date set to " + CalendarDate.of(epoch).text() + ".");
    }
}
