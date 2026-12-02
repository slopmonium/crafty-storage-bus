package net.blumonium.craftystoragebus.gametest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import appeng.api.networking.pathing.ChannelMode;
import appeng.core.AEConfig;
import appeng.me.service.TickManagerService;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;

/**
 * Whole-system benchmark: the same AE2 system under the same constant load (import/export loop + continuous
 * crafting), with different storage. Reports whole server tick time for an empty server, the idle system and the
 * loaded system, plus AE2's node tick time and throughput. Each variant runs alone in its own batch.
 */
@GameTestHolder(CraftyStorageBusMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class SystemBenchmarkGameTests {
    private static final int SETTLE = 100;
    private static final int BASELINE = 200;
    private static final int IDLE = 300;
    private static final int WARMUP = 100;
    private static final int ACTIVE = 1200;

    private SystemBenchmarkGameTests() {
    }

    @GameTest(template = "bench_system", batch = "system_drive", timeoutTicks = 3400, required = false)
    public static void systemDrive(GameTestHelper helper) {
        run(helper, SystemBench.Storage.DRIVE);
    }

    @GameTest(template = "bench_system", batch = "system_crafty_drawers", timeoutTicks = 3400, required = false)
    public static void systemCraftyDrawers(GameTestHelper helper) {
        run(helper, SystemBench.Storage.CRAFTY_DRAWERS);
    }

    @GameTest(template = "bench_system", batch = "system_regular_drawers", timeoutTicks = 3400, required = false)
    public static void systemRegularDrawers(GameTestHelper helper) {
        run(helper, SystemBench.Storage.REGULAR_DRAWERS);
    }

    @GameTest(template = "bench_system", batch = "system_crafty_controller", timeoutTicks = 3400, required = false)
    public static void systemCraftyController(GameTestHelper helper) {
        run(helper, SystemBench.Storage.CRAFTY_CONTROLLER);
    }

    @GameTest(template = "bench_system", batch = "system_regular_controller", timeoutTicks = 3400, required = false)
    public static void systemRegularController(GameTestHelper helper) {
        run(helper, SystemBench.Storage.REGULAR_CONTROLLER);
    }

    private static void run(GameTestHelper helper, SystemBench.Storage storage) {
        boolean needsDrawers = storage != SystemBench.Storage.DRIVE;
        if (!BenchmarkFilter.enabled("systems") || (needsDrawers && !ModList.get().isLoaded("functionalstorage"))) {
            helper.succeed();
            return;
        }
        var state = new Object() {
            SystemBench bench;
            ChannelMode previousMode;
            TickTimer.Stats baseline;
            TickTimer.Stats idle;
            long nodeTimeStart;
            long circulatedStart;
            long productsStart;
            long jobsStart;
            java.util.Map<appeng.api.networking.IGridNode, Long> nodesStart;
        };
        helper.startSequence()
                .thenExecuteAfter(SETTLE, TickTimer::start) // let the previous test's cleanup settle first
                .thenExecuteAfter(BASELINE, () -> {
                    state.baseline = TickTimer.stop();
                    state.previousMode = AEConfig.instance().getChannelMode();
                    AEConfig.instance().setChannelModel(ChannelMode.INFINITE);
                    state.bench = new SystemBench(helper.getLevel(), helper.absolutePos(net.minecraft.core.BlockPos.ZERO),
                            storage);
                    state.bench.build();
                    helper.onEachTick(() -> state.bench.tick());
                })
                .thenWaitUntil(() -> helper.assertTrue(state.bench.ready(), "network not ready"))
                .thenExecuteAfter(40, TickTimer::start)
                .thenExecuteAfter(IDLE, () -> {
                    state.idle = TickTimer.stop();
                    state.bench.activate();
                })
                .thenExecuteAfter(WARMUP, () -> {
                    TickManagerService.MONITORING_ENABLED = true;
                    state.nodeTimeStart = nodeTime(state.bench);
                    state.nodesStart = net.blumonium.craftystoragebus.profiler.NetworkProfiler.snapshot(
                            state.bench.grid(), null);
                    state.circulatedStart = state.bench.circulated;
                    state.productsStart = state.bench.productsTotal();
                    state.jobsStart = state.bench.jobsSubmitted;
                    TickTimer.start();
                })
                .thenExecuteAfter(ACTIVE, () -> {
                    var active = TickTimer.stop();
                    double nodeMs = (nodeTime(state.bench) - state.nodeTimeStart) / 1e6 / ACTIVE;
                    var grid = state.bench.grid();
                    // Per node type, with the profiler's own sampling code.
                    var perNode = net.blumonium.craftystoragebus.profiler.NetworkProfiler.entries(
                            net.blumonium.craftystoragebus.profiler.NetworkProfiler.snapshot(grid, null),
                            state.nodesStart, ACTIVE);
                    var byType = new java.util.TreeMap<String, double[]>();
                    for (var e : perNode) {
                        var agg = byType.computeIfAbsent(e.id().getPath(), k -> new double[2]);
                        agg[0] += e.nanosPerTick() / 1000.0;
                        agg[1]++;
                    }
                    var breakdown = new StringBuilder();
                    byType.forEach((type, agg) -> breakdown.append(String.format("%s x%d %.1f us/t, ", type,
                            (int) agg[1], agg[0])));
                    TickManagerService.MONITORING_ENABLED = false;
                    double seconds = ACTIVE / 20.0;
                    CraftyStorageBusMod.LOG.info(String.join("\n",
                            "[benchmark-system] " + storage + " (" + SystemBench.TYPES + " item types x "
                                    + SystemBench.PER_TYPE + ")",
                            "    empty server : " + state.baseline,
                            "    system idle  : " + state.idle,
                            "    under load   : " + active,
                            String.format("    of which AE2 node ticks (buses, assemblers, ...): %.3f ms per tick", nodeMs),
                            String.format("    grid: %d nodes", countNodes(grid)),
                            "    node ticks by type: " + breakdown,
                            String.format("    throughput: %.0f items/s through import/export, %.1f crafted items/s, "
                                    + "%d crafting jobs started",
                                    (state.bench.circulated - state.circulatedStart) / seconds,
                                    (state.bench.productsTotal() - state.productsStart) / seconds,
                                    state.bench.jobsSubmitted - state.jobsStart)));
                    for (var cpu : state.bench.grid().getCraftingService().getCpus()) {
                        cpu.cancelJob();
                    }
                    AEConfig.instance().setChannelModel(state.previousMode);
                    helper.assertTrue(state.bench.circulated - state.circulatedStart > 0, "nothing circulated");
                    helper.assertTrue(state.bench.productsTotal() - state.productsStart > 0, "nothing crafted");
                })
                .thenSucceed();
    }

    private static int countNodes(appeng.api.networking.IGrid grid) {
        int n = 0;
        for (var ignored : grid.getNodes()) {
            n++;
        }
        return n;
    }

    private static long nodeTime(SystemBench bench) {
        var grid = bench.grid();
        var tm = (TickManagerService) grid.getTickManager();
        long sum = 0;
        for (var node : grid.getNodes()) {
            sum += tm.getOverallTime(node);
        }
        return sum;
    }
}
