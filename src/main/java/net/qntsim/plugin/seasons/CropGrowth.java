package net.qntsim.plugin.seasons;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.Directional;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.player.PlayerInteractEvent;

/**
 * Seasonal crop growth (_docs/plugin/seasons.md#crops). Only natural growth: bone meal fires the same
 * BlockGrowEvent, so blocks bone-mealed in the current tick are remembered and left alone.
 */
final class CropGrowth implements Listener {
    private final Rules rules;
    private final Set<Long> boneMealed = new HashSet<>();
    private int boneMealTick = -1;

    CropGrowth(Rules rules) {
        this.rules = rules;
    }

    // ---- bone meal ----

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK && e.getItem() != null && e.getItem().getType() == Material.BONE_MEAL
                && e.getClickedBlock() != null) {
            markBoneMeal(e.getClickedBlock());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDispense(BlockDispenseEvent e) {
        if (e.getItem().getType() == Material.BONE_MEAL && e.getBlock().getBlockData() instanceof Directional d) {
            markBoneMeal(e.getBlock().getRelative(d.getFacing()));
        }
    }

    private void markBoneMeal(Block b) {
        if (Bukkit.getCurrentTick() != boneMealTick) {
            boneMealTick = Bukkit.getCurrentTick();
            boneMealed.clear();
        }
        boneMealed.add(key(b));
    }

    /** x, z: 26 bits each, y: 12 bits (−2048…2047). */
    static long key(Block b) {
        return ((long) b.getX() & 0x3FFFFFF) << 38 | ((long) b.getZ() & 0x3FFFFFF) << 12 | (b.getY() & 0xFFF);
    }

    private boolean isBoneMeal(Block b) {
        return Bukkit.getCurrentTick() == boneMealTick && boneMealed.contains(key(b));
    }

    // ---- growth ----

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent e) {
        Block b = e.getBlock();
        if (b.getWorld() != rules.world() || (rules.config().boneMealIgnoresSeason() && isBoneMeal(b))) {
            return;
        }
        BlockState next = e.getNewState();
        boolean fruit = isFruit(b.getType(), next.getType());
        if (!fruit && !rules.config().crops().contains(b.getType())) {
            return;
        }
        double m = multiplier(b);
        ThreadLocalRandom r = ThreadLocalRandom.current();
        if (m < 1) {
            if (r.nextDouble() < 1 - m) {
                e.setCancelled(true);
            }
        } else if (m > 1 && !fruit && r.nextDouble() < m - 1 && next.getBlockData() instanceof Ageable a
                && a.getAge() < a.getMaximumAge()) {
            a.setAge(a.getAge() + 1);
            next.setBlockData(a);
        }
    }

    /** Mushrooms spreading and cave vines extending: only the normal step, or cancelled. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        Block source = e.getSource();
        if (source.getWorld() != rules.world() || !rules.config().crops().contains(source.getType())) {
            return;
        }
        double m = multiplier(source);
        if (m < 1 && ThreadLocalRandom.current().nextDouble() < 1 - m) {
            e.setCancelled(true);
        }
    }

    /** A stem placing its melon or pumpkin: counts if the stem is in the crop list. */
    private boolean isFruit(Material before, Material after) {
        if (before.isAir() && after == Material.MELON) {
            return rules.config().crops().contains(Material.MELON_STEM);
        }
        if (before.isAir() && after == Material.PUMPKIN) {
            return rules.config().crops().contains(Material.PUMPKIN_STEM);
        }
        return false;
    }

    private double multiplier(Block b) {
        Modifiers m = rules.forClass(rules.classAt(b));
        return isOutdoors(b) ? m.cropOutdoors() : m.cropIndoors();
    }

    /** Nothing with collision between the block and the sky; glass counts, leaves only with crop_rules.leaves_are_roof. */
    private boolean isOutdoors(Block b) {
        HeightMap map = rules.config().leavesAreRoof() ? HeightMap.MOTION_BLOCKING : HeightMap.MOTION_BLOCKING_NO_LEAVES;
        return b.getWorld().getHighestBlockYAt(b.getX(), b.getZ(), map) <= b.getY();
    }
}
