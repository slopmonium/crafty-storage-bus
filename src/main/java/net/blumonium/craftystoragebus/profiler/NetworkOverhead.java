package net.blumonium.craftystoragebus.profiler;

import java.util.Map;
import java.util.WeakHashMap;

import org.jetbrains.annotations.Nullable;

import appeng.api.networking.IGrid;
import appeng.api.networking.IGridServiceProvider;
import appeng.me.service.CraftingService;
import appeng.me.service.EnergyService;
import appeng.me.service.PathingService;
import appeng.me.service.StorageService;
import appeng.me.service.TickManagerService;

/**
 * AE2's per-tick work that isn't any single block's node tick, accumulated per network while profiling. Fed by the
 * hooks in {@code net.blumonium.craftystoragebus.mixin} (all optional: if AE2 changes, a phase just reads 0).
 */
public final class NetworkOverhead {
    public enum Phase {
        /** Crafting CPUs running their jobs, plus crafting-status bookkeeping (CraftingService). */
        CRAFTING_CPUS,
        /** Crafting calculations ("planning") for this network. */
        CRAFTING_PLANNING,
        /** Rebuilding the network's item list for watchers, e.g. level emitters (StorageService). */
        STORAGE,
        /** Energy accounting (EnergyService). */
        ENERGY,
        /** Channel/pathing updates (PathingService). */
        PATHING,
        /** The tick scheduler itself: TickManagerService time minus the node ticks it ran. */
        SCHEDULER,
        /** Open terminals syncing the item list to players. */
        TERMINALS,
        /** Any other service with tick work (e.g. from addons). */
        OTHER
    }

    public static final int PHASES = Phase.values().length;

    /** Only accumulate while someone is profiling (one volatile read per hook otherwise). */
    public static volatile boolean enabled;

    private static final Map<IGrid, long[]> PER_GRID = new WeakHashMap<>();
    /** TickManagerService time per grid (node ticks + scheduler), to derive the scheduler's own share. */
    private static final Map<IGrid, long[]> TICK_MANAGER = new WeakHashMap<>();
    /** Bumped whenever a network's layout changes (see PathingServiceMixin). */
    private static final Map<IGrid, int[]> LAYOUT = new WeakHashMap<>();
    /** AE2's server-wide block setup queue (not attributable to one network). */
    private static long globalSetupNanos;

    private NetworkOverhead() {
    }

    public static synchronized void add(@Nullable IGrid grid, Phase phase, long nanos) {
        if (grid != null) {
            PER_GRID.computeIfAbsent(grid, g -> new long[PHASES])[phase.ordinal()] += nanos;
        }
    }

    /**
     * Called by the grid tick hook for each service tick.
     */
    public static synchronized void addService(IGrid grid, IGridServiceProvider service, long nanos) {
        if (service instanceof TickManagerService) {
            TICK_MANAGER.computeIfAbsent(grid, g -> new long[1])[0] += nanos;
            return;
        }
        Phase phase;
        if (service instanceof CraftingService) {
            phase = Phase.CRAFTING_CPUS;
        } else if (service instanceof StorageService) {
            phase = Phase.STORAGE;
        } else if (service instanceof EnergyService) {
            phase = Phase.ENERGY;
        } else if (service instanceof PathingService) {
            phase = Phase.PATHING;
        } else {
            phase = Phase.OTHER;
        }
        PER_GRID.computeIfAbsent(grid, g -> new long[PHASES])[phase.ordinal()] += nanos;
    }

    public static synchronized void layoutChanged(IGrid grid) {
        LAYOUT.computeIfAbsent(grid, g -> new int[1])[0]++;
    }

    public static synchronized int layoutGeneration(IGrid grid) {
        var generation = LAYOUT.get(grid);
        return generation == null ? 0 : generation[0];
    }

    public static synchronized void addGlobalSetup(long nanos) {
        globalSetupNanos += nanos;
    }

    /**
     * Running totals for one grid: the phases (SCHEDULER holds the raw TickManagerService time, see
     * {@link #perTick}), then the global setup time as the last element.
     */
    public static synchronized long[] snapshot(IGrid grid) {
        var result = new long[PHASES + 1];
        var phases = PER_GRID.get(grid);
        if (phases != null) {
            System.arraycopy(phases, 0, result, 0, PHASES);
        }
        var tickManager = TICK_MANAGER.get(grid);
        result[Phase.SCHEDULER.ordinal()] = tickManager == null ? 0 : tickManager[0];
        result[PHASES] = globalSetupNanos;
        return result;
    }

    /**
     * Per-tick values between two snapshots: the phases, then the global setup time. {@code nodeNanos} is the summed
     * node tick time over the same window, subtracted from the tick manager's time to get the scheduler's own cost.
     */
    public static float[] perTick(long[] now, long[] before, long elapsedTicks, double nodeNanos) {
        var result = new float[PHASES + 1];
        if (elapsedTicks <= 0) {
            return result;
        }
        for (int i = 0; i <= PHASES; i++) {
            double delta = now[i] - before[i];
            if (i == Phase.SCHEDULER.ordinal()) {
                delta = Math.max(0, delta - nodeNanos);
            }
            result[i] = (float) (delta / elapsedTicks);
        }
        return result;
    }

    public static synchronized void reset() {
        PER_GRID.clear();
        TICK_MANAGER.clear();
        LAYOUT.clear();
        globalSetupNanos = 0;
    }
}
