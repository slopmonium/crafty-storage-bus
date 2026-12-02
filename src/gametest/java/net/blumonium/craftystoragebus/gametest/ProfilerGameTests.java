package net.blumonium.craftystoragebus.gametest;

import java.util.HashMap;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import appeng.api.networking.IGridNode;
import appeng.api.parts.PartHelper;
import appeng.api.util.AEColor;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEParts;
import appeng.me.helpers.IGridConnectedBlockEntity;
import appeng.me.service.TickManagerService;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;
import net.blumonium.craftystoragebus.CraftyStorageBusPart;
import net.blumonium.craftystoragebus.profiler.NetworkProfiler;

/**
 * Server side of the AE2 network profiler.
 */
@GameTestHolder(CraftyStorageBusMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ProfilerGameTests {
    private static final BlockPos CELL = new BlockPos(0, 1, 0);
    private static final BlockPos BUS = new BlockPos(1, 1, 0);
    private static final BlockPos CHEST = new BlockPos(2, 1, 0);
    private static final BlockPos SOURCE = new BlockPos(1, 1, 1);

    private ProfilerGameTests() {
    }

    /**
     * The network-overhead hooks (mixins into AE2) record a busy network's crafting CPUs, crafting planning, energy and
     * scheduler work, and the cable segments match the layout.
     */
    @GameTest(template = "bench_system", batch = "profiler_overhead", timeoutTicks = 1200)
    public static void overheadHooksRecordNetworkWork(GameTestHelper helper) {
        var state = new Object() {
            SystemBench bench;
            appeng.api.networking.pathing.ChannelMode previousMode;
            long[] before;
            boolean monitoringBefore;
        };
        helper.startSequence()
                .thenExecute(() -> {
                    state.previousMode = appeng.core.AEConfig.instance().getChannelMode();
                    appeng.core.AEConfig.instance().setChannelModel(appeng.api.networking.pathing.ChannelMode.INFINITE);
                    state.bench = new SystemBench(helper.getLevel(), helper.absolutePos(BlockPos.ZERO),
                            SystemBench.Storage.DRIVE);
                    state.bench.build();
                    helper.onEachTick(() -> state.bench.tick());
                })
                .thenWaitUntil(() -> helper.assertTrue(state.bench.ready(), "network not ready"))
                .thenExecute(() -> {
                    state.bench.activate();
                    state.monitoringBefore = TickManagerService.MONITORING_ENABLED;
                    TickManagerService.MONITORING_ENABLED = true;
                    net.blumonium.craftystoragebus.profiler.NetworkOverhead.enabled = true;
                })
                .thenExecuteAfter(40, () -> state.before = net.blumonium.craftystoragebus.profiler.NetworkOverhead
                        .snapshot(state.bench.grid()))
                .thenExecuteAfter(200, () -> {
                    var grid = state.bench.grid();
                    var now = net.blumonium.craftystoragebus.profiler.NetworkOverhead.snapshot(grid);
                    var perTick = net.blumonium.craftystoragebus.profiler.NetworkOverhead.perTick(now, state.before,
                            200, 0);
                    net.blumonium.craftystoragebus.profiler.NetworkOverhead.enabled = false;
                    net.blumonium.craftystoragebus.profiler.NetworkOverhead.reset();
                    TickManagerService.MONITORING_ENABLED = state.monitoringBefore;
                    for (var cpu : grid.getCraftingService().getCpus()) {
                        cpu.cancelJob();
                    }
                    appeng.core.AEConfig.instance().setChannelModel(state.previousMode);

                    var phases = net.blumonium.craftystoragebus.profiler.NetworkOverhead.Phase.values();
                    var text = new StringBuilder();
                    for (var phase : phases) {
                        text.append(phase).append('=').append(String.format("%.1f", perTick[phase.ordinal()] / 1000))
                                .append("us ");
                    }
                    CraftyStorageBusMod.LOG.info("[overhead-test] {}", text);
                    for (var phase : List.of(net.blumonium.craftystoragebus.profiler.NetworkOverhead.Phase.CRAFTING_CPUS,
                            net.blumonium.craftystoragebus.profiler.NetworkOverhead.Phase.CRAFTING_PLANNING,
                            net.blumonium.craftystoragebus.profiler.NetworkOverhead.Phase.ENERGY,
                            net.blumonium.craftystoragebus.profiler.NetworkOverhead.Phase.SCHEDULER)) {
                        helper.assertTrue(perTick[phase.ordinal()] > 0, phase + " was not recorded: " + text);
                    }

                    // Cables: the system's trunk is 16 glass cables in a row (x = 1..16), next to the energy cell.
                    var segments = net.blumonium.craftystoragebus.profiler.NetworkProfiler.cables(grid,
                            helper.getLevel());
                    int trunk = 0;
                    var trunkY = helper.absolutePos(new BlockPos(0, 1, 2)).getY();
                    var trunkZ = helper.absolutePos(new BlockPos(0, 1, 2)).getZ();
                    for (int i = 0; i + 1 < segments.length; i += 2) {
                        var a = BlockPos.of(segments[i]);
                        var b = BlockPos.of(segments[i + 1]);
                        helper.assertTrue(a.distManhattan(b) == 1, "a cable segment must join neighbours: " + a + b);
                        if (a.getY() == trunkY && b.getY() == trunkY && a.getZ() == trunkZ && b.getZ() == trunkZ) {
                            trunk++;
                        }
                    }
                    // 15 cable-to-cable links plus the link to the energy cell.
                    helper.assertTrue(trunk == 16, "expected 16 trunk segments, got " + trunk);
                })
                .thenSucceed();
    }

    /**
     * The cable lines are only rebuilt when the network's layout changes. The trigger (AE2 repathing, see
     * PathingServiceMixin) must stay still on an unchanged network and move when a cable is added or removed.
     */
    @GameTest(template = "empty", batch = "profiler_layout", timeoutTicks = 300)
    public static void layoutChangeSignalTracksCables(GameTestHelper helper) {
        var state = new Object() {
            int generation;
            boolean enabledBefore;
        };
        helper.startSequence()
                .thenExecute(() -> {
                    helper.setBlock(CELL, AEBlocks.CREATIVE_ENERGY_CELL.block());
                    PartHelper.setPart(helper.getLevel(), helper.absolutePos(BUS), null, null,
                            AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
                    state.enabledBefore = net.blumonium.craftystoragebus.profiler.NetworkOverhead.enabled;
                    net.blumonium.craftystoragebus.profiler.NetworkOverhead.enabled = true;
                })
                .thenWaitUntil(() -> helper.assertFalse(grid(helper).getPathingService().isNetworkBooting(),
                        "network booting"))
                .thenExecuteAfter(20, () -> state.generation = net.blumonium.craftystoragebus.profiler.NetworkOverhead
                        .layoutGeneration(grid(helper)))
                .thenExecuteAfter(40, () -> helper.assertTrue(net.blumonium.craftystoragebus.profiler.NetworkOverhead
                        .layoutGeneration(grid(helper)) == state.generation,
                        "nothing changed, so the cable lines must not be rebuilt"))
                .thenExecute(() -> PartHelper.setPart(helper.getLevel(), helper.absolutePos(new BlockPos(2, 1, 0)),
                        null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT)))
                .thenExecuteAfter(5, () -> {
                    int now = net.blumonium.craftystoragebus.profiler.NetworkOverhead.layoutGeneration(grid(helper));
                    helper.assertTrue(now > state.generation, "adding a cable must signal a layout change");
                    state.generation = now;
                    helper.destroyBlock(new BlockPos(2, 1, 0));
                })
                .thenExecuteAfter(5, () -> {
                    helper.assertTrue(net.blumonium.craftystoragebus.profiler.NetworkOverhead
                            .layoutGeneration(grid(helper)) > state.generation,
                            "removing a cable must signal a layout change");
                    net.blumonium.craftystoragebus.profiler.NetworkOverhead.enabled = state.enabledBefore;
                    if (!state.enabledBefore) {
                        net.blumonium.craftystoragebus.profiler.NetworkOverhead.reset();
                    }
                })
                .thenSucceed();
    }

    private static appeng.api.networking.IGrid grid(GameTestHelper helper) {
        var cell = (IGridConnectedBlockEntity) helper.getBlockEntity(CELL);
        var node = cell.getMainNode().getNode();
        helper.assertTrue(node != null && node.getGrid() != null, "grid not ready");
        return node.getGrid();
    }

    @GameTest(template = "empty", batch = "profiler", timeoutTicks = 300)
    public static void profilerSamplesTickingNodes(GameTestHelper helper) {
        var state = new Object() {
            IGridNode node;
            HashMap<IGridNode, Long> last = new HashMap<>();
            boolean monitoringBefore;
        };
        helper.startSequence()
                .thenExecute(() -> {
                    helper.setBlock(CELL, AEBlocks.CREATIVE_ENERGY_CELL.block());
                    helper.setBlock(CHEST, Blocks.CHEST);
                    helper.setBlock(SOURCE, Blocks.CHEST);
                    ((ChestBlockEntity) helper.getBlockEntity(SOURCE)).setItem(0, new ItemStack(Items.DIRT, 64));
                    var level = helper.getLevel();
                    var pos = helper.absolutePos(BUS);
                    PartHelper.setPart(level, pos, null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
                    PartHelper.setPart(level, pos, Direction.EAST, null, CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
                    PartHelper.setPart(level, pos, Direction.SOUTH, null, AEParts.IMPORT_BUS.asItem());
                })
                .thenWaitUntil(() -> {
                    var cell = (IGridConnectedBlockEntity) helper.getBlockEntity(CELL);
                    helper.assertTrue(cell.getMainNode().getNode() != null
                            && cell.getMainNode().getNode().getGrid() != null, "grid not ready");
                })
                .thenExecute(() -> {
                    // Non-operators are refused.
                    var fake = FakePlayerFactory.getMinecraft(helper.getLevel());
                    NetworkProfiler.start(fake, helper.absolutePos(BUS), Direction.EAST,
                            Vec3.atCenterOf(helper.absolutePos(BUS)));
                    helper.assertFalse(NetworkProfiler.isProfiling(fake), "a non-operator must not start profiling");

                    // Clicking the bus face selects the bus' node, not the cable's.
                    var hit = Vec3.atCenterOf(helper.absolutePos(BUS)).add(0.45, 0, 0);
                    state.node = NetworkProfiler.findNode(helper.getBlockEntity(BUS), Direction.EAST, hit);
                    helper.assertTrue(state.node != null && state.node.getOwner() instanceof CraftyStorageBusPart,
                            "expected the Crafty bus node, got " + (state.node == null ? null : state.node.getOwner()));

                    state.monitoringBefore = TickManagerService.MONITORING_ENABLED;
                    TickManagerService.MONITORING_ENABLED = true;
                    NetworkProfiler.collect(state.node.getGrid(), state.last, 0, helper.getLevel()); // baseline
                })
                .thenExecuteAfter(60, () -> {
                    var entries = NetworkProfiler.collect(state.node.getGrid(), state.last, 60, helper.getLevel());
                    TickManagerService.MONITORING_ENABLED = state.monitoringBefore;
                    var busPos = helper.absolutePos(BUS);
                    var crafty = entries.stream().filter(e -> e.pos().equals(busPos) && e.side() == Direction.EAST)
                            .findFirst().orElse(null);
                    helper.assertTrue(crafty != null, "Crafty bus missing from " + entries);
                    helper.assertTrue(crafty.id().equals(new ResourceLocation("craftystoragebus", "crafty_storage_bus")),
                            "wrong id " + crafty.id());
                    var importBus = entries.stream().filter(e -> e.pos().equals(busPos) && e.side() == Direction.SOUTH)
                            .findFirst().orElse(null);
                    helper.assertTrue(importBus != null && importBus.id().equals(new ResourceLocation("ae2", "import_bus")),
                            "import bus missing from " + entries);
                    for (var e : entries) {
                        helper.assertTrue(e.nanosPerTick() >= 0 && e.nanosPerTick() < 50_000_000,
                                "implausible tick time " + e);
                    }
                    helper.assertTrue(entries.stream().anyMatch(e -> e.nanosPerTick() > 0),
                            "monitoring should have recorded some tick time");
                })
                .thenSucceed();
    }
}
