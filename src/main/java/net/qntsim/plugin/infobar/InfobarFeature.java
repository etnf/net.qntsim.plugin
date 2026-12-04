package net.qntsim.plugin.infobar;

import static net.qntsim.plugin.command.QntsimCommand.has;

import io.papermc.paper.command.brigadier.Commands;
import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.qntsim.plugin.Feature;
import net.qntsim.plugin.QntsimPlugin;
import net.qntsim.plugin.calendar.Calendar;
import net.qntsim.plugin.calendar.CalendarDate;
import net.qntsim.plugin.calendar.Season;
import net.qntsim.plugin.command.Msg;
import net.qntsim.plugin.command.QntsimCommand;
import net.qntsim.plugin.util.Players;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

/** Cycling boss bar messages per player (_docs/plugin/infobar.md). */
public final class InfobarFeature implements Feature, Listener {
    private static final String UNKNOWN = "?";

    /** Where one player is in the cycle. */
    private static final class Cycle {
        final BossBar bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.WHITE, BossBar.Overlay.PROGRESS);
        int index;
        long shownSince;
        boolean visible;
    }

    private final QntsimPlugin plugin;
    private final Calendar calendar;
    private final NamespacedKey choiceKey;
    private final Map<UUID, Cycle> cycles = new HashMap<>();
    /** Kept across reloads: a broken messages.yml leaves the last good list in place. */
    private List<Message> messages = List.of();
    private boolean barEnabled;
    private BukkitTask task;

    public InfobarFeature(QntsimPlugin plugin, Calendar calendar) {
        this.plugin = plugin;
        this.calendar = calendar;
        this.choiceKey = new NamespacedKey(plugin, "infobar");
    }

    @Override
    public String name() {
        return "Info bar";
    }

    @Override
    public void enable() {
        barEnabled = plugin.config().getBoolean("infobar.enabled");
        int updateTicks = plugin.config().getInt("infobar.update_ticks", 1, 200);
        loadMessages();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::update, 0, updateTicks);
    }

    @Override
    public void disable() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        HandlerList.unregisterAll(this);
        hideAll();
    }

    /** Reads messages.yml; keeps the current list if the file can't be parsed. Every player restarts at message 1. */
    private boolean loadMessages() {
        File file = new File(plugin.getDataFolder(), "messages.yml");
        if (!file.exists()) {
            plugin.saveResource("messages.yml", false);
        }
        List<Message> loaded = MessageLoader.load(file, plugin.getLogger());
        hideAll();
        if (loaded == null) {
            plugin.getLogger().severe("messages.yml: keeping the " + messages.size() + " messages loaded before.");
            return false;
        }
        messages = loaded;
        return true;
    }

    private void hideAll() {
        for (Map.Entry<UUID, Cycle> e : cycles.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null) {
                p.hideBossBar(e.getValue().bar);
            }
        }
        cycles.clear();
    }

    // ---- per player ----

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        cycles.remove(e.getPlayer().getUniqueId());
        update(e.getPlayer(), System.currentTimeMillis());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Cycle c = cycles.remove(e.getPlayer().getUniqueId());
        if (c != null) {
            e.getPlayer().hideBossBar(c.bar);
        }
    }

    private boolean wantsBar(Player p) {
        Byte choice = p.getPersistentDataContainer().get(choiceKey, PersistentDataType.BYTE);
        return choice == null || choice == 1;
    }

    private void update() {
        long now = System.currentTimeMillis();
        Season season = currentSeason();
        int online = Players.visibleCount(); // once per redraw, not once per player
        for (Player p : Bukkit.getOnlinePlayers()) {
            update(p, now, season, online);
        }
    }

    private void update(Player p, long now) {
        update(p, now, currentSeason(), Players.visibleCount());
    }

    /** The season that picks the messages; null while the calendar isn't running. */
    private Season currentSeason() {
        return calendar.isRunning() ? calendar.date().season() : null;
    }

    /** The first message shown in {@code season} after {@code index} (wrapping, ending at {@code index}); -1 if none. */
    private int nextShown(int index, Season season) {
        for (int i = 1; i <= messages.size(); i++) {
            int j = (index + i) % messages.size();
            if (messages.get(j).shownIn(season)) {
                return j;
            }
        }
        return -1;
    }

    private void update(Player p, long now, Season season, int online) {
        Cycle c = cycles.get(p.getUniqueId());
        boolean show = barEnabled && !messages.isEmpty() && wantsBar(p) && nextShown(0, season) >= 0;
        if (!show) {
            if (c != null && c.visible) {
                p.hideBossBar(c.bar);
                c.visible = false;
            }
            return;
        }
        if (c == null) {
            c = new Cycle();
            c.shownSince = now;
            cycles.put(p.getUniqueId(), c);
        }
        if (c.index >= messages.size()) {
            c.index = 0;
            c.shownSince = now;
        }
        if (!messages.get(c.index).shownIn(season)) { // new cycle, or the season changed: next message of this season
            c.index = nextShown(c.index, season);
            c.shownSince = now;
        }
        while (now - c.shownSince >= messages.get(c.index).durationSeconds() * 1000L) {
            c.shownSince += messages.get(c.index).durationSeconds() * 1000L;
            c.index = nextShown(c.index, season);
            if (now - c.shownSince > 60_000) { // long pause (lag, hidden bar): don't replay every message
                c.shownSince = now;
            }
        }
        Message m = messages.get(c.index);
        double elapsed = (now - c.shownSince) / 1000.0;
        c.bar.name(MiniMessage.miniMessage().deserialize(m.text(), placeholders(p, online)));
        c.bar.progress((float) Math.max(0, Math.min(1, progress(m, elapsed))));
        c.bar.color(m.color());
        c.bar.overlay(m.style());
        if (!c.visible) {
            p.showBossBar(c.bar);
            c.visible = true;
        }
    }

    private double progress(Message m, double elapsedSeconds) {
        boolean cal = calendar.isRunning();
        return switch (m.progress()) {
            case FULL -> 1;
            case EMPTY -> 0;
            case COUNTDOWN -> 1 - elapsedSeconds / m.durationSeconds();
            case DAY -> cal ? calendar.dayProgress() : 0;
            case MONTH -> cal ? calendar.monthProgress() : 0;
            case SEASON -> cal ? calendar.seasonProgress() : 0;
            case YEAR -> cal ? calendar.yearProgress() : 0;
            case UNTIL -> cal ? untilProgress(m.untilSeason()) : 0;
        };
    }

    /** Full when the season has just ended, runs out until its 1st (empty), then fills up again during the season. */
    private double untilProgress(Season target) {
        CalendarDate d = calendar.date();
        double frac = calendar.dayProgress();
        if (d.season() == target) {
            return (d.dayOfSeason() + frac) / CalendarDate.DAYS_PER_SEASON;
        }
        int seasonEnd = (target.ordinal() + 1) * CalendarDate.DAYS_PER_SEASON;
        int daysSinceEnd = Math.floorMod(d.dayOfYear() - seasonEnd, CalendarDate.DAYS_PER_YEAR);
        return 1 - (daysSinceEnd + frac) / (CalendarDate.DAYS_PER_YEAR - CalendarDate.DAYS_PER_SEASON);
    }

    private TagResolver placeholders(Player p, int online) {
        TagResolver.Builder b = TagResolver.builder()
                .resolver(Placeholder.unparsed("player", p.getName()))
                .resolver(Placeholder.unparsed("online", String.valueOf(online)))
                .resolver(Placeholder.unparsed("max_players", String.valueOf(Bukkit.getMaxPlayers())));
        if (!calendar.isRunning()) {
            for (String key : List.of("date", "day", "day_number", "month", "stage", "season", "year", "epoch", "time",
                    "next_season", "days_until_next_season")) {
                b.resolver(Placeholder.unparsed(key, UNKNOWN));
            }
            b.resolver(TagResolver.resolver("days_until", (args, ctx) -> Tag.selfClosingInserting(Component.text(UNKNOWN))));
            return b.build();
        }
        CalendarDate d = calendar.date();
        Season next = d.season().next();
        return b.resolver(Placeholder.unparsed("date", d.text()))
                .resolver(Placeholder.unparsed("day", CalendarDate.ordinal(d.day())))
                .resolver(Placeholder.unparsed("day_number", String.valueOf(d.day())))
                .resolver(Placeholder.unparsed("month", d.monthName()))
                .resolver(Placeholder.unparsed("stage", d.stage().displayName()))
                .resolver(Placeholder.unparsed("season", d.season().displayName()))
                .resolver(Placeholder.unparsed("year", String.valueOf(d.year())))
                .resolver(Placeholder.unparsed("epoch", String.valueOf(d.epoch())))
                .resolver(Placeholder.unparsed("time", calendar.clockTime()))
                .resolver(Placeholder.unparsed("next_season", next.displayName()))
                .resolver(Placeholder.unparsed("days_until_next_season", String.valueOf(d.daysUntil(next))))
                .resolver(TagResolver.resolver("days_until", (args, ctx) -> {
                    Season s = Season.byId(args.popOr("days_until needs a season").lowerValue());
                    return Tag.selfClosingInserting(Component.text(s == null ? UNKNOWN : String.valueOf(d.daysUntil(s))));
                }))
                .build();
    }

    // ---- commands ----

    @Override
    public void registerCommands(QntsimCommand command) {
        command.describe("/qntsim infobar <on|off>", "qntsim.infobar", "Shows or hides your info bar");
        command.describe("/qntsim infobar reload", "qntsim.admin.infobar", "Reloads messages.yml");
        command.add(Commands.literal("infobar")
                .requires(has("qntsim.infobar", "qntsim.admin.infobar"))
                .executes(ctx -> Msg.error(ctx.getSource().getSender(), "Usage: /qntsim infobar <on|off>"))
                .then(Commands.literal("on").requires(has("qntsim.infobar")).executes(ctx -> choose(ctx.getSource().getSender(), true)))
                .then(Commands.literal("off").requires(has("qntsim.infobar")).executes(ctx -> choose(ctx.getSource().getSender(), false)))
                .then(Commands.literal("reload").requires(has("qntsim.admin.infobar")).executes(ctx -> {
                    CommandSender to = ctx.getSource().getSender();
                    if (!plugin.isEnabled(this)) {
                        return Msg.error(to, "The info bar is disabled: " + plugin.whyDisabled(this));
                    }
                    if (!loadMessages()) {
                        return Msg.error(to, "messages.yml can't be read (see the log); the old list is kept.");
                    }
                    return Msg.ok(to, "messages.yml reloaded: " + messages.size() + " messages.");
                })));
    }

    private int choose(CommandSender sender, boolean on) {
        if (!(sender instanceof Player p)) {
            return Msg.error(sender, "Only players can turn their info bar on or off.");
        }
        p.getPersistentDataContainer().set(choiceKey, PersistentDataType.BYTE, (byte) (on ? 1 : 0));
        if (plugin.isEnabled(this)) {
            update(p, System.currentTimeMillis());
        }
        return Msg.ok(p, on ? "Info bar on." : "Info bar off.");
    }
}
