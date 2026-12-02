package net.blumonium.craftystoragebus.gametest;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.pathing.ChannelMode;
import appeng.api.parts.IPartHost;
import appeng.api.parts.PartHelper;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.util.AEColor;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import appeng.core.AEConfig;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEParts;
import appeng.me.helpers.BaseActionSource;
import appeng.me.helpers.IGridConnectedBlockEntity;
import appeng.me.helpers.MachineSource;
import appeng.me.service.TickManagerService;
import appeng.parts.AEBasePart;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;
import net.blumonium.craftystoragebus.CraftyStorageBusPart;

/**
 * Performance benchmark: 200 storage buses on one network, each on its own chest, with:
 * <ul>
 * <li>10 crafting CPUs permanently busy with an unrelated job (a processing pattern whose output never returns), so
 * the network is always "requesting" something;</li>
 * <li>(Crafty variant) 180 buses listing 30 item types each, and 20 buses listing diamonds on empty chests, with an
 * 11th CPU waiting for 64 promised diamonds.</li>
 * </ul>
 * The regular-storage-bus variant is the control. Measures AE2's own per-node tick time summed over all bus nodes, and
 * the server's average tick time, over a 600 tick window. Results are logged with the prefix "[benchmark]".
 * <p>
 * Each variant runs in its own batch so the two never run at the same time.
 */
@GameTestHolder(CraftyStorageBusMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BenchmarkGameTests {
    private static final int LINES = 4;
    private static final int BUSES_PER_SIDE = 25; // per line and side -> 4 * 25 * 2 = 200 buses
    private static final int WAITING_BUSES = 20;
    private static final int LISTED_KEYS = 30;
    private static final int UNRELATED_JOBS = 10;
    private static final int WARMUP_TICKS = 100;
    private static final int MEASURE_TICKS = 600;

    private static final BlockPos CELL = new BlockPos(1, 1, 0);
    private static final BlockPos PROVIDER = new BlockPos(2, 2, 0);
    private static final int TRUNK_X = 2;

    private BenchmarkGameTests() {
    }

    @GameTest(template = "bench", batch = "benchmark_crafty", timeoutTicks = 2400, required = false)
    public static void benchmarkCraftyBuses(GameTestHelper helper) {
        run(helper, true);
    }

    @GameTest(template = "bench", batch = "benchmark_regular", timeoutTicks = 2400, required = false)
    public static void benchmarkRegularBuses(GameTestHelper helper) {
        run(helper, false);
    }

    private static final class Bench {
        final List<BlockPos> busHosts = new ArrayList<>();
        final List<Direction> busSides = new ArrayList<>();
        ChannelMode previousMode;
        final List<java.util.concurrent.Future<ICraftingPlan>> plans = new ArrayList<>();
        long nodeTimeStart;
        long tickStart;
    }

    private static void run(GameTestHelper helper, boolean crafty) {
        if (!BenchmarkFilter.enabled("network")) {
            helper.succeed();
            return;
        }
        var bench = new Bench();
        var pool = itemPool();
        helper.startSequence()
                .thenExecute(() -> {
                    bench.previousMode = AEConfig.instance().getChannelMode();
                    AEConfig.instance().setChannelModel(ChannelMode.INFINITE);
                    build(helper, bench, crafty, pool);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(allActive(helper, bench), "buses not active yet");
                    helper.assertTrue(grid(helper).getCraftingService().isCraftable(AEItemKey.of(Items.GOLD_BLOCK)),
                            "pattern not ready");
                })
                .thenWaitUntil(() -> {
                    // Storage buses retry attaching every few seconds if the target chunk wasn't ticking yet.
                    var inv = grid(helper).getStorageService().getCachedInventory();
                    helper.assertTrue(inv.get(AEItemKey.of(Items.DIRT)) == 64, "network doesn't see the chests yet");
                    helper.assertTrue(inv.size() >= 40, "network doesn't see all chests yet");
                })
                .thenExecuteAfter(30, () -> planJobs(helper, bench, crafty))
                // AE2 runs crafting calculations in steps on the server tick: wait across ticks, never block.
                .thenWaitUntil(() -> helper.assertTrue(bench.plans.stream().allMatch(f -> f.isDone()),
                        "plans still calculating"))
                .thenExecute(() -> submitJobs(helper, bench))
                .thenExecuteAfter(WARMUP_TICKS, () -> {
                    var cs = grid(helper).getCraftingService();
                    helper.assertTrue(cs.getCpus().stream().filter(c -> c.isBusy()).count()
                            == UNRELATED_JOBS + (crafty ? 1 : 0), "jobs should be running");
                    TickManagerService.MONITORING_ENABLED = true; // AE2's "/ae2 tickmonitor" flag
                    bench.nodeTimeStart = busNodeTime(helper, bench);
                    bench.tickStart = helper.getTick();
                })
                .thenExecuteAfter(MEASURE_TICKS, () -> {
                    long ticks = helper.getTick() - bench.tickStart;
                    double busMsPerTick = (busNodeTime(helper, bench) - bench.nodeTimeStart) / 1e6 / ticks;
                    var server = helper.getLevel().getServer();
                    CraftyStorageBusMod.LOG.info(
                            "[benchmark] {} storage buses ({}): bus node tick time {} ms/tick ({} us per bus), "
                                    + "server avg tick {} ms (last 100 ticks), measured over {} ticks",
                            bench.busHosts.size(), crafty ? "crafty" : "regular",
                            String.format("%.4f", busMsPerTick),
                            String.format("%.2f", busMsPerTick * 1000 / bench.busHosts.size()),
                            String.format("%.2f", server.getAverageTickTime()), ticks);
                    TickManagerService.MONITORING_ENABLED = false;
                    cancelAll(helper);
                    AEConfig.instance().setChannelModel(bench.previousMode);
                })
                .thenSucceed();
    }

    private static List<Item> itemPool() {
        var pool = new ArrayList<Item>();
        for (var item : BuiltInRegistries.ITEM) {
            if (item != Items.AIR && item != Items.DIAMOND && item != Items.DIRT && item != Items.GOLD_BLOCK
                    && item.getMaxStackSize() == 64 && pool.size() < 60) {
                pool.add(item);
            }
        }
        return pool;
    }

    private static void build(GameTestHelper helper, Bench bench, boolean crafty, List<Item> pool) {
        var level = helper.getLevel();
        helper.setBlock(CELL, AEBlocks.CREATIVE_ENERGY_CELL.block());

        // Trunk cable along z, branch lines along x.
        for (int z = 0; z <= 2 + UNRELATED_JOBS * 2 + 1; z++) { // long enough to reach every CPU
            PartHelper.setPart(level, helper.absolutePos(new BlockPos(TRUNK_X, 1, z)), null, null,
                    AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
        }
        // Separate (non-adjacent) 1k crafting storages = separate CPUs, next to the trunk.
        for (int i = 0; i < UNRELATED_JOBS + 1; i++) {
            helper.setBlock(new BlockPos(1, 1, 2 + i * 2), AEBlocks.CRAFTING_STORAGE_1K.block());
        }
        // Provider on top of the trunk; it pushes dirt into the chest above, the "output" never comes back.
        helper.setBlock(PROVIDER, AEBlocks.PATTERN_PROVIDER.block());
        helper.setBlock(PROVIDER.above(), Blocks.CHEST);
        var pattern = PatternDetailsHelper.encodeProcessingPattern(
                new GenericStack[] { new GenericStack(AEItemKey.of(Items.DIRT), 1) },
                new GenericStack[] { new GenericStack(AEItemKey.of(Items.GOLD_BLOCK), 1) });
        var provider = (PatternProviderBlockEntity) helper.getBlockEntity(PROVIDER);
        provider.getLogic().getPatternInv().addItems(pattern);
        provider.getLogic().updatePatterns();

        int busIndex = 0;
        for (int line = 0; line < LINES; line++) {
            int z = 2 + line * 5;
            for (int i = 0; i < BUSES_PER_SIDE; i++) {
                int x = TRUNK_X + 1 + i;
                var hostPos = new BlockPos(x, 1, z);
                PartHelper.setPart(level, helper.absolutePos(hostPos), null, null,
                        AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
                for (var side : new Direction[] { Direction.NORTH, Direction.SOUTH }) {
                    var chestPos = hostPos.relative(side);
                    helper.setBlock(chestPos, Blocks.CHEST);
                    boolean waiting = busIndex >= 2 * LINES * BUSES_PER_SIDE - WAITING_BUSES;
                    var chest = (ChestBlockEntity) helper.getBlockEntity(chestPos);
                    if (!waiting) {
                        for (int k = 0; k < 9; k++) {
                            chest.setItem(k, new ItemStack(pool.get((busIndex + k) % pool.size()), 16));
                        }
                        if (busIndex == 0) {
                            chest.setItem(20, new ItemStack(Items.DIRT, 64));
                        }
                    }

                    if (crafty) {
                        var part = PartHelper.setPart(level, helper.absolutePos(hostPos), side, null,
                                CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
                        var config = part.getCraftableConfig();
                        int slot = 0;
                        if (waiting) {
                            config.setStack(slot++, new GenericStack(AEItemKey.of(Items.DIAMOND), 1));
                        }
                        for (int k = 0; slot < LISTED_KEYS; k++) {
                            config.setStack(slot++,
                                    new GenericStack(AEItemKey.of(pool.get((busIndex + k) % pool.size())), 1));
                        }
                    } else {
                        PartHelper.setPart(level, helper.absolutePos(hostPos), side, null,
                                AEParts.STORAGE_BUS.asItem());
                    }
                    bench.busHosts.add(hostPos);
                    bench.busSides.add(side);
                    busIndex++;
                }
            }
        }
    }

    private static void planJobs(GameTestHelper helper, Bench bench, boolean crafty) {
        var grid = grid(helper);
        var src = new MachineSource(grid::getPivot);
        var cs = grid.getCraftingService();
        var plans = bench.plans;
        for (int i = 0; i < UNRELATED_JOBS; i++) {
            plans.add(cs.beginCraftingCalculation(helper.getLevel(), () -> src, AEItemKey.of(Items.GOLD_BLOCK), 1,
                    CalculationStrategy.REPORT_MISSING_ITEMS));
        }
        if (crafty) {
            plans.add(cs.beginCraftingCalculation(helper.getLevel(), () -> src, AEItemKey.of(Items.DIAMOND), 64,
                    CalculationStrategy.REPORT_MISSING_ITEMS));
        }
    }

    private static void submitJobs(GameTestHelper helper, Bench bench) {
        var cs = grid(helper).getCraftingService();
        for (var future : bench.plans) {
            ICraftingPlan plan;
            try {
                plan = future.get(); // already done, see the waitUntil before this step
            } catch (Exception e) {
                helper.fail("crafting calculation failed: " + e);
                return;
            }
            var missing = new StringBuilder();
            for (var entry : plan.missingItems()) {
                missing.append(entry.getLongValue()).append("x ").append(entry.getKey()).append(' ');
            }
            helper.assertTrue(plan.missingItems().isEmpty(),
                    "plan for " + plan.finalOutput() + " is missing: " + missing);
            var result = cs.submitJob(plan, null, null, false, new BaseActionSource());
            helper.assertTrue(result.successful(), "job submission failed: " + result.errorCode());
        }
    }

    private static void cancelAll(GameTestHelper helper) {
        for (var cpu : grid(helper).getCraftingService().getCpus()) {
            cpu.cancelJob();
        }
    }

    private static long busNodeTime(GameTestHelper helper, Bench bench) {
        var tm = (TickManagerService) grid(helper).getTickManager();
        long sum = 0;
        for (var node : busNodes(helper, bench)) {
            sum += tm.getOverallTime(node);
        }
        return sum;
    }

    private static List<IGridNode> busNodes(GameTestHelper helper, Bench bench) {
        var nodes = new ArrayList<IGridNode>();
        for (int i = 0; i < bench.busHosts.size(); i++) {
            var host = (IPartHost) helper.getBlockEntity(bench.busHosts.get(i));
            var part = (AEBasePart) host.getPart(bench.busSides.get(i));
            if (part != null && part.getGridNode() != null) {
                nodes.add(part.getGridNode());
            }
        }
        return nodes;
    }

    private static boolean allActive(GameTestHelper helper, Bench bench) {
        for (int i = 0; i < bench.busHosts.size(); i++) {
            var host = (IPartHost) helper.getBlockEntity(bench.busHosts.get(i));
            var part = (AEBasePart) host.getPart(bench.busSides.get(i));
            if (part == null || !part.getMainNode().isActive()) {
                return false;
            }
        }
        return true;
    }

    private static IGrid grid(GameTestHelper helper) {
        var be = helper.getBlockEntity(CELL);
        var node = be instanceof IGridConnectedBlockEntity host ? host.getMainNode().getNode() : null;
        helper.assertTrue(node != null, "no grid node at the energy cell");
        return node.getGrid();
    }
}
