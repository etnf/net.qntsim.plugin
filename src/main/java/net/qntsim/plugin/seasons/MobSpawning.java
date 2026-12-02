package net.qntsim.plugin.seasons;

import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.SpawnCategory;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.Plugin;

/**
 * Seasonal natural spawning (_docs/plugin/seasons.md#mob-spawning): world spawn limits follow the temperate
 * values; spawns in biomes of another class are corrected per spawn.
 */
final class MobSpawning implements Listener {
    private final Plugin plugin;
    private final Rules rules;
    private Boolean lastNight;
    private Modifiers lastMods;

    MobSpawning(Plugin plugin, Rules rules) {
        this.plugin = plugin;
        this.rules = rules;
    }

    /** Every second: applies the world limits when the season or night changed. */
    void tick() {
        boolean night = rules.isNight();
        Modifiers mods = rules.temperate();
        if (lastNight == null || night != lastNight || !mods.equals(lastMods)) {
            lastNight = night;
            lastMods = mods;
            World w = rules.world();
            w.setSpawnLimit(SpawnCategory.ANIMAL, limit(SpawnCategory.ANIMAL, mods.spawnPassive()));
            w.setSpawnLimit(SpawnCategory.MONSTER, limit(SpawnCategory.MONSTER, night ? mods.spawnHostileNight() : mods.spawnHostileDay()));
        }
    }

    private static int limit(SpawnCategory c, double m) {
        return (int) Math.round(Bukkit.getSpawnLimit(c) * m);
    }

    /** Back to the server's limits (bukkit.yml). */
    void restore() {
        World w = rules.world();
        if (w != null) {
            w.setSpawnLimit(SpawnCategory.ANIMAL, -1);
            w.setSpawnLimit(SpawnCategory.MONSTER, -1);
        }
        lastNight = null;
        lastMods = null;
    }

    String describeLimits() {
        World w = rules.world();
        return "animals " + w.getSpawnLimit(SpawnCategory.ANIMAL) + "/" + Bukkit.getSpawnLimit(SpawnCategory.ANIMAL)
                + ", monsters " + w.getSpawnLimit(SpawnCategory.MONSTER) + "/" + Bukkit.getSpawnLimit(SpawnCategory.MONSTER)
                + (rules.isNight() ? " (night)" : " (day)");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent e) {
        if (e.getSpawnReason() != CreatureSpawnEvent.SpawnReason.NATURAL || e.getLocation().getWorld() != rules.world()) {
            return;
        }
        SpawnCategory cat = e.getEntity().getSpawnCategory();
        if (cat != SpawnCategory.ANIMAL && cat != SpawnCategory.MONSTER) {
            return;
        }
        boolean night = rules.isNight();
        double world = value(rules.temperate(), cat, night);
        if (world <= 0) {
            return; // limit 0: nothing spawns naturally anyway
        }
        double wanted = value(rules.forClass(rules.classAt(e.getLocation().getBlock())), cat, night);
        double r = wanted / world;
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        if (r < 1) {
            if (rnd.nextDouble() < 1 - r) {
                e.setCancelled(true);
            }
        } else if (r > 1 && rnd.nextDouble() < Math.min(r - 1, 1)) {
            EntityType type = e.getEntityType();
            Location at = e.getLocation().clone();
            // Next tick, reason CUSTOM: not corrected again.
            Bukkit.getScheduler().runTask(plugin, () -> at.getWorld().spawnEntity(at, type));
        }
    }

    private static double value(Modifiers m, SpawnCategory cat, boolean night) {
        return cat == SpawnCategory.ANIMAL ? m.spawnPassive() : night ? m.spawnHostileNight() : m.spawnHostileDay();
    }
}
