package net.blumonium.craftystoragebus.gametest;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;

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
import net.minecraftforge.fml.ModList;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import net.minecraftforge.items.IItemHandler;

import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.parts.IPartHost;
import appeng.api.parts.PartHelper;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.util.AEColor;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEParts;
import appeng.me.helpers.BaseActionSource;
import appeng.me.helpers.IGridConnectedBlockEntity;
import appeng.me.helpers.MachineSource;
import appeng.me.service.TickManagerService;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;
import net.blumonium.craftystoragebus.CraftyStorageBusPart;
import net.blumonium.craftystoragebus.extraction.FastExtraction;
import net.blumonium.craftystoragebus.extraction.SlotHintExtractor;

/**
 * Crafty Storage Bus on Sophisticated Storage / Functional Storage controllers: correctness (required when the mod is
 * installed, trivially passing when it isn't) and the extraction benchmark (optional).
 * <p>
 * Network: energy cell, crafting CPU, a pattern provider with "1 X -> 1 gold block" pushing X into a sink chest (the
 * gold never comes back), and a Crafty bus attached to the storage mod's controller with X on its craftable list.
 */
@GameTestHolder(CraftyStorageBusMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class StorageModGameTests {
    private static final boolean SOPHISTICATED = ModList.get().isLoaded("sophisticatedstorage");
    private static final boolean FUNCTIONAL = ModList.get().isLoaded("functionalstorage");

    private StorageModGameTests() {
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Correctness (small layout in the "empty" template)
    // ---------------------------------------------------------------------------------------------------------------

    private static final BlockPos CELL = new BlockPos(0, 1, 0);
    private static final BlockPos CPU = new BlockPos(1, 1, 0);
    private static final BlockPos PROVIDER = new BlockPos(2, 1, 0);
    private static final BlockPos SINK = new BlockPos(2, 2, 0);
    private static final BlockPos BUS = new BlockPos(3, 1, 0);
    private static final BlockPos CONTROLLER = new BlockPos(4, 1, 0);

    /**
     * 10 + 30 stone arrive in two barrels at once while the job needs 25: exactly 25 must leave storage and 15 stay.
     * (Regression test: Sophisticated's own item-indexed extractItem(ItemStack, ...) loses items in exactly this case,
     * which is why the bus never uses it.)
     */
    @GameTest(template = "empty", timeoutTicks = 600)
    public static void sophisticatedControllerDeliversExactly(GameTestHelper helper) {
        if (!SOPHISTICATED) {
            helper.succeed(); // optional integration not installed
            return;
        }
        var state = new State();
        var barrelA = new BlockPos(5, 1, 0);
        var barrelB = new BlockPos(6, 1, 0);
        helper.startSequence()
                .thenExecute(() -> {
                    buildNetwork(helper, CELL, CPU, PROVIDER, SINK, BUS, Direction.EAST, Items.STONE,
                            AEBlocks.CRAFTING_STORAGE_1K.block());
                    state.storages = StorageModScenes.buildSophisticated(helper, CONTROLLER,
                            List.of(barrelA, barrelB, new BlockPos(4, 1, 1)),
                            List.of("sophisticatedstorage:limited_barrel_1", "sophisticatedstorage:limited_barrel_1",
                                    "sophisticatedstorage:chest"));
                    StorageModScenes.insert(state.storages.get(2), new ItemStack(Items.DIRT, 16));
                })
                .thenWaitUntil(() -> waitForBus(helper, BUS, Direction.EAST, CELL))
                .thenExecute(() -> {
                    var extractor = FastExtraction.forTarget(helper.getBlockEntity(CONTROLLER), Direction.WEST);
                    helper.assertTrue(extractor instanceof SlotHintExtractor, "expected the slot cache, got "
                            + extractor);
                    state.plan = plan(helper, CELL, AEItemKey.of(Items.GOLD_BLOCK), 25);
                })
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "planning"))
                .thenExecute(() -> submit(helper, CELL, state.plan))
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(grid(helper, CELL).getCraftingService().getRequestedAmount(
                            AEItemKey.of(Items.STONE)) == 25, "CPU should wait for 25 promised stone");
                    StorageModScenes.insert(state.storages.get(0), new ItemStack(Items.STONE, 10));
                    StorageModScenes.insert(state.storages.get(1), new ItemStack(Items.STONE, 30));
                })
                .thenWaitUntil(() -> helper.assertTrue(sink(helper, SINK).countItem(Items.STONE) == 25,
                        "25 stone should end up pushed to the sink, sink has " + sink(helper, SINK).countItem(Items.STONE)))
                .thenExecuteAfter(40, () -> {
                    helper.assertTrue(StorageModScenes.count(state.storages, Items.STONE) == 15,
                            "exactly 15 stone must remain in storage, found "
                                    + StorageModScenes.count(state.storages, Items.STONE));
                    helper.assertTrue(sink(helper, SINK).countItem(Items.STONE) == 25, "no more than 25 delivered");
                    helper.assertTrue(grid(helper, CELL).getCraftingService().getRequestedAmount(
                            AEItemKey.of(Items.STONE)) == 0, "nothing more requested");
                })
                .thenSucceed();
    }

    /**
     * Functional Storage: deliver from one drawer, then the item shows up in a different drawer (stale cached slot):
     * the fallback scan must find it. Exact counts throughout.
     */
    @GameTest(template = "empty", timeoutTicks = 600)
    public static void functionalStorageSlotCacheFollowsMovedItems(GameTestHelper helper) {
        if (!FUNCTIONAL) {
            helper.succeed(); // optional integration not installed
            return;
        }
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> {
                    buildNetwork(helper, CELL, CPU, PROVIDER, SINK, BUS, Direction.EAST, Items.STONE,
                            AEBlocks.CRAFTING_STORAGE_1K.block());
                    state.storages = StorageModScenes.buildFunctional(helper, CONTROLLER,
                            List.of(new BlockPos(5, 1, 0), new BlockPos(6, 1, 0), new BlockPos(5, 1, 1)),
                            "functionalstorage:oak_1");
                    StorageModScenes.insert(state.storages.get(0), new ItemStack(Items.DIRT, 16));
                })
                .thenWaitUntil(() -> waitForBus(helper, BUS, Direction.EAST, CELL))
                .thenExecute(() -> {
                    var extractor = FastExtraction.forTarget(helper.getBlockEntity(CONTROLLER), Direction.WEST);
                    helper.assertTrue(extractor instanceof SlotHintExtractor, "expected the slot cache, got "
                            + extractor);
                    state.plan = plan(helper, CELL, AEItemKey.of(Items.GOLD_BLOCK), 20);
                })
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "planning"))
                .thenExecute(() -> submit(helper, CELL, state.plan))
                .thenExecuteAfter(20, () -> StorageModScenes.insert(state.storages.get(1),
                        new ItemStack(Items.STONE, 8)))
                .thenWaitUntil(() -> helper.assertTrue(grid(helper, CELL).getCraftingService().getRequestedAmount(
                        AEItemKey.of(Items.STONE)) == 12, "8 of 20 should be delivered"))
                .thenExecute(() -> StorageModScenes.insert(state.storages.get(2), new ItemStack(Items.STONE, 12)))
                .thenWaitUntil(() -> helper.assertTrue(sink(helper, SINK).countItem(Items.STONE) == 20,
                        "all 20 should reach the sink, sink has " + sink(helper, SINK).countItem(Items.STONE)))
                .thenExecuteAfter(40, () -> {
                    helper.assertTrue(StorageModScenes.count(state.storages, Items.STONE) == 0, "no stone left");
                    helper.assertTrue(sink(helper, SINK).countItem(Items.STONE) == 20, "exactly 20 delivered");
                    helper.assertTrue(StorageModScenes.count(state.storages, Items.DIRT) == 16, "dirt untouched");
                })
                .thenSucceed();
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Normal storage bus traffic: the fast path must behave exactly like AE2's own storage bus inventory.
    // ---------------------------------------------------------------------------------------------------------------

    private static final BlockPos D_CELL = new BlockPos(6, 1, 7);
    private static final BlockPos D_BUS = new BlockPos(6, 1, 6);
    private static final BlockPos D_CONTROLLER_A = new BlockPos(7, 1, 6); // bus faces EAST
    private static final BlockPos D_CONTROLLER_B = new BlockPos(5, 1, 6); // bus faces WEST

    @GameTest(template = "bench_storage", batch = "diff_functional", timeoutTicks = 400)
    public static void functionalStorageFastPathMatchesAe2(GameTestHelper helper) {
        if (!FUNCTIONAL) {
            helper.succeed();
            return;
        }
        differential(helper, "functional");
    }

    @GameTest(template = "bench_storage", batch = "diff_sophisticated", timeoutTicks = 400)
    public static void sophisticatedFastPathMatchesAe2(GameTestHelper helper) {
        if (!SOPHISTICATED) {
            helper.succeed();
            return;
        }
        differential(helper, "sophisticated");
    }

    /**
     * Two identical controllers. AE2's normally mounted storage bus inventory on one, the Crafty fast path on the
     * other. Every operation, under every combination of bus settings, must return the same result and leave the same
     * contents.
     */
    private static void differential(GameTestHelper helper, String mod) {
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> {
                    helper.setBlock(D_CELL, AEBlocks.CREATIVE_ENERGY_CELL.block());
                    var level = helper.getLevel();
                    PartHelper.setPart(level, helper.absolutePos(D_BUS), null, null,
                            AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
                    PartHelper.setPart(level, helper.absolutePos(D_BUS), Direction.EAST, null,
                            CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
                    PartHelper.setPart(level, helper.absolutePos(D_BUS), Direction.WEST, null,
                            CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
                    state.storages = buildDiffSide(helper, mod, D_CONTROLLER_A, 8);
                    state.storagesB = buildDiffSide(helper, mod, D_CONTROLLER_B, 3);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(diffBus(helper, Direction.EAST).getMainNode().isActive()
                            && diffBus(helper, Direction.WEST).getMainNode().isActive(), "buses not active");
                    helper.assertTrue(!(diffBus(helper, Direction.EAST).getInternalHandler()
                            instanceof appeng.me.storage.NullInventory)
                            && !(diffBus(helper, Direction.WEST).getInternalHandler()
                                    instanceof appeng.me.storage.NullInventory), "buses not attached");
                })
                .thenExecute(() -> {
                    var busA = diffBus(helper, Direction.EAST);
                    var busB = diffBus(helper, Direction.WEST);
                    var ae2 = mounted(busA, FastExtraction.Mode.AE2_ONLY);
                    var fast = mounted(busB, FastExtraction.Mode.AUTO);
                    helper.assertTrue(!(ae2 instanceof net.blumonium.craftystoragebus.extraction.FastPathStorage),
                            "A should use AE2's path");
                    helper.assertTrue(fast instanceof net.blumonium.craftystoragebus.extraction.FastPathStorage,
                            "B should use the fast path, got " + fast);
                    var pool = itemPool();
                    var dirt = AEItemKey.of(Items.DIRT);
                    var present = AEItemKey.of(pool.get(1));
                    var absent = AEItemKey.of(Items.EMERALD);
                    var fresh = AEItemKey.of(Items.APPLE);
                    // Fuzzy filter: a slightly damaged sword in the filter matches a badly damaged one.
                    var swordStack = new ItemStack(Items.IRON_SWORD);
                    swordStack.setDamageValue(10);
                    var swordFilter = AEItemKey.of(swordStack);
                    swordStack.setDamageValue(200);
                    var sword = AEItemKey.of(swordStack);
                    var src = new BaseActionSource();
                    // Contents evolve over the combinations, identically on both sides (compared after each one).
                    int combos = 0;
                    for (var access : appeng.api.config.AccessRestriction.values()) {
                        if (access == appeng.api.config.AccessRestriction.NO_ACCESS) {
                            continue; // not selectable on a storage bus
                        }
                        for (var filterOnExtract : appeng.api.config.YesNo.values()) {
                            if (filterOnExtract == appeng.api.config.YesNo.UNDECIDED) {
                                continue;
                            }
                            // none, whitelist, blacklist (inverter), whitelist in a capacity-card row, fuzzy whitelist
                            for (int filterMode = 0; filterMode < 5; filterMode++) {
                                for (boolean voidCard : new boolean[] { false, true }) {
                                    for (var bus : List.of(busA, busB)) {
                                        configure(bus, access, filterOnExtract, filterMode, voidCard,
                                                filterMode == 4 ? swordFilter : dirt);
                                    }
                                    String ctx = access + "/filterOnExtract=" + filterOnExtract + "/filter="
                                            + filterMode + "/void=" + voidCard;
                                    var ops = new ArrayList<java.util.function.Function<appeng.api.storage.MEStorage, Object>>();
                                    for (var mode : appeng.api.config.Actionable.values()) {
                                        ops.add(st -> st.insert(dirt, 10, mode, src));
                                        ops.add(st -> st.insert(present, 7, mode, src));
                                        ops.add(st -> st.insert(fresh, 5, mode, src));
                                        ops.add(st -> st.extract(dirt, 3, mode, src));
                                        ops.add(st -> st.extract(present, 4, mode, src));
                                        ops.add(st -> st.extract(absent, 5, mode, src));
                                        ops.add(st -> st.extract(present, 100000, mode, src));
                                    }
                                    for (var mode : appeng.api.config.Actionable.values()) {
                                        ops.add(st -> st.insert(sword, 1, mode, src));
                                        ops.add(st -> st.extract(sword, 1, mode, src));
                                    }
                                    ops.add(st -> st.isPreferredStorageFor(sword, src));
                                    ops.add(st -> st.isPreferredStorageFor(dirt, src));
                                    ops.add(st -> st.isPreferredStorageFor(present, src));
                                    ops.add(st -> st.isPreferredStorageFor(absent, src));
                                    ops.add(st -> st.isPreferredStorageFor(fresh, src));
                                    for (int i = 0; i < ops.size(); i++) {
                                        var a = ops.get(i).apply(ae2);
                                        var b = ops.get(i).apply(fast);
                                        helper.assertTrue(a.equals(b), ctx + ": operation " + i + " returned " + a
                                                + " on AE2's path but " + b + " on the fast path");
                                    }
                                    var contentsA = busA.getInternalHandler().getAvailableStacks();
                                    var contentsB = busB.getInternalHandler().getAvailableStacks();
                                    helper.assertTrue(sameContents(contentsA, contentsB),
                                            ctx + ": contents differ after the operations");
                                    combos++;
                                }
                            }
                        }
                    }
                    CraftyStorageBusMod.LOG.info("[differential] {}: {} setting combinations identical", mod, combos);
                })
                .thenSucceed();
    }

    private static List<IItemHandler> buildDiffSide(GameTestHelper helper, String mod, BlockPos controller, int x0) {
        var positions = new ArrayList<BlockPos>();
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = 0; dx < 2; dx++) {
                positions.add(new BlockPos(x0 + dx, 1, 6 + dz));
            }
        }
        List<IItemHandler> storages;
        if (mod.equals("sophisticated")) {
            var blocks = List.of("sophisticatedstorage:limited_barrel_4", "sophisticatedstorage:limited_barrel_4",
                    "sophisticatedstorage:chest");
            storages = StorageModScenes.buildSophisticated(helper, controller, positions, blocks);
        } else {
            storages = StorageModScenes.buildFunctional(helper, controller, positions, "functionalstorage:oak_4");
        }
        var pool = itemPool();
        StorageModScenes.insert(storages.get(0), new ItemStack(Items.DIRT, 40));
        for (int i = 0; i < storages.size(); i++) {
            for (int k = 0; k < 3; k++) {
                StorageModScenes.insert(storages.get(i), new ItemStack(pool.get((i * 3 + k) % 6), 20));
            }
        }
        return storages;
    }

    private static CraftyStorageBusPart diffBus(GameTestHelper helper, Direction side) {
        return (CraftyStorageBusPart) ((IPartHost) helper.getBlockEntity(D_BUS)).getPart(side);
    }

    /**
     * What the bus mounts into the network with the given extraction mode (mode restored right away).
     */
    private static appeng.api.storage.MEStorage mounted(CraftyStorageBusPart bus, FastExtraction.Mode mode) {
        var holder = new appeng.api.storage.MEStorage[1];
        FastExtraction.mode = mode;
        try {
            bus.mountInventories((inventory, priority) -> holder[0] = inventory);
        } finally {
            FastExtraction.mode = FastExtraction.Mode.AUTO;
        }
        return holder[0];
    }

    private static void configure(CraftyStorageBusPart bus, appeng.api.config.AccessRestriction access,
            appeng.api.config.YesNo filterOnExtract, int filterMode, boolean voidCard, AEItemKey filtered) {
        var cm = bus.getConfigManager();
        cm.putSetting(appeng.api.config.Settings.ACCESS, access);
        cm.putSetting(appeng.api.config.Settings.FILTER_ON_EXTRACT, filterOnExtract);
        cm.putSetting(appeng.api.config.Settings.FUZZY_MODE, appeng.api.config.FuzzyMode.IGNORE_ALL);
        var config = bus.getConfig();
        for (int i = 0; i < config.size(); i++) {
            config.setStack(i, null);
        }
        // filterMode 3 puts the entry in row 3, which only counts with a capacity card.
        if (filterMode != 0) {
            config.setStack(filterMode == 3 ? 20 : 0, new GenericStack(filtered, 1));
        }
        var upgrades = bus.getUpgrades();
        for (int i = 0; i < upgrades.size(); i++) {
            upgrades.setItemDirect(i, ItemStack.EMPTY);
        }
        int slot = 0;
        if (filterMode == 2) {
            upgrades.setItemDirect(slot++, appeng.core.definitions.AEItems.INVERTER_CARD.stack());
        }
        if (filterMode == 3) {
            upgrades.setItemDirect(slot++, appeng.core.definitions.AEItems.CAPACITY_CARD.stack());
        }
        if (filterMode == 4) {
            upgrades.setItemDirect(slot++, appeng.core.definitions.AEItems.FUZZY_CARD.stack());
        }
        if (voidCard) {
            upgrades.setItemDirect(slot, appeng.core.definitions.AEItems.VOID_CARD.stack());
        }
    }

    private static boolean sameContents(appeng.api.stacks.KeyCounter a, appeng.api.stacks.KeyCounter b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (var entry : a) {
            if (b.get(entry.getKey()) != entry.getLongValue()) {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Benchmark: a controller with 64 storages; X sits in the storage that comes last; a farm adds 4 X every 5 ticks
    // while a job keeps consuming it.
    // ---------------------------------------------------------------------------------------------------------------

    private static final BlockPos B_CELL = new BlockPos(0, 1, 2);
    private static final BlockPos B_CPU = new BlockPos(0, 1, 3);
    private static final BlockPos B_BUS = new BlockPos(1, 1, 2);
    private static final BlockPos B_PROVIDER = new BlockPos(1, 2, 2);
    private static final BlockPos B_SINK = new BlockPos(1, 3, 2);
    private static final BlockPos B_CONTROLLER = new BlockPos(2, 1, 2);
    private static final int WARMUP = 100;
    private static final int MEASURE = 600;

    @GameTest(template = "bench_storage", batch = "bench_soph_ae2", timeoutTicks = 2000, required = false)
    public static void benchSophisticatedAe2Path(GameTestHelper helper) {
        bench(helper, "sophisticated", FastExtraction.Mode.AE2_ONLY);
    }

    @GameTest(template = "bench_storage", batch = "bench_soph_slot", timeoutTicks = 2000, required = false)
    public static void benchSophisticatedSlotCache(GameTestHelper helper) {
        bench(helper, "sophisticated", FastExtraction.Mode.AUTO); // AUTO = slot cache for Sophisticated Storage
    }

    @GameTest(template = "bench_storage", batch = "bench_fs_ae2", timeoutTicks = 2000, required = false)
    public static void benchFunctionalAe2Path(GameTestHelper helper) {
        bench(helper, "functional", FastExtraction.Mode.AE2_ONLY);
    }

    @GameTest(template = "bench_storage", batch = "bench_fs_slot", timeoutTicks = 2000, required = false)
    public static void benchFunctionalSlotCache(GameTestHelper helper) {
        bench(helper, "functional", FastExtraction.Mode.AUTO); // AUTO = slot cache for Functional Storage
    }

    @GameTest(template = "bench_storage", batch = "bench_soph_calls", timeoutTicks = 600, required = false)
    public static void benchSophisticatedCalls(GameTestHelper helper) {
        benchCalls(helper, "sophisticated");
    }

    @GameTest(template = "bench_storage", batch = "bench_fs_calls", timeoutTicks = 600, required = false)
    public static void benchFunctionalCalls(GameTestHelper helper) {
        benchCalls(helper, "functional");
    }

    /**
     * Times the individual operations on the real controller (interleaved, median of many rounds), which isn't
     * drowned out by tick-to-tick noise: AE2's full inventory scan (what its change monitor does on every bus tick),
     * AE2's extract of X, and the slot-cache extract of X.
     */
    private static void benchCalls(GameTestHelper helper, String mod) {
        if (!BenchmarkFilter.enabled("storage")) {
            helper.succeed();
            return;
        }
        if (mod.equals("sophisticated") ? !SOPHISTICATED : !FUNCTIONAL) {
            helper.succeed();
            return;
        }
        var x = Items.DIAMOND;
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> buildBenchStorage(helper, mod, state, x))
                .thenWaitUntil(() -> waitForBus(helper, B_BUS, Direction.EAST, B_CELL))
                .thenWaitUntil(() -> helper.assertTrue(grid(helper, B_CELL).getStorageService().getCachedInventory()
                        .get(AEItemKey.of(x)) == 1, "network doesn't see the controller yet"))
                .thenExecute(() -> {
                    var part = (CraftyStorageBusPart) ((IPartHost) helper.getBlockEntity(B_BUS)).getPart(Direction.EAST);
                    var ae2 = part.getInternalHandler();
                    var src = new BaseActionSource();
                    var key = AEItemKey.of(x);
                    var controller = helper.getBlockEntity(B_CONTROLLER);
                    var handler = controller.getCapability(net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER,
                            Direction.WEST).orElseThrow(IllegalStateException::new);
                    var cache = new SlotHintExtractor(controller, handler);
                    cache.extract(key, 1, true); // learn the slot
                    var ae2Mounted = mounted(part, FastExtraction.Mode.AE2_ONLY);
                    var fastMounted = mounted(part, FastExtraction.Mode.AUTO);
                    var absent = AEItemKey.of(Items.EMERALD);
                    fastMounted.extract(key, 1, appeng.api.config.Actionable.SIMULATE, src); // learn the slot
                    var sim = appeng.api.config.Actionable.SIMULATE;

                    var names = List.of("full scan (AE2 monitor)", "crafting delivery: AE2 extract",
                            "crafting delivery: slot cache", "bus extract (hit): AE2", "bus extract (hit): fast",
                            "bus insert (stored item): AE2", "bus insert (stored item): fast",
                            "preferred-storage check: AE2", "preferred-storage check: fast",
                            "bus extract (miss): AE2", "bus extract (miss): fast");
                    List<java.util.function.LongSupplier> ops = List.of(
                            () -> ae2.getAvailableStacks().size(),
                            () -> ae2.extract(key, 1, sim, src),
                            () -> cache.extract(key, 1, true),
                            () -> ae2Mounted.extract(key, 1, sim, src),
                            () -> fastMounted.extract(key, 1, sim, src),
                            () -> ae2Mounted.insert(key, 1, sim, src),
                            () -> fastMounted.insert(key, 1, sim, src),
                            () -> ae2Mounted.isPreferredStorageFor(key, src) ? 1 : 0,
                            () -> fastMounted.isPreferredStorageFor(key, src) ? 1 : 0,
                            () -> ae2Mounted.extract(absent, 1, sim, src),
                            () -> fastMounted.extract(absent, 1, sim, src));
                    int rounds = 41;
                    int perRound = 20;
                    var times = new long[ops.size()][rounds];
                    long sink = 0;
                    for (int r = 0; r < rounds; r++) {
                        for (int o = 0; o < ops.size(); o++) {
                            long t0 = System.nanoTime();
                            for (int i = 0; i < perRound; i++) {
                                sink += ops.get(o).getAsLong();
                            }
                            times[o][r] = (System.nanoTime() - t0) / perRound;
                        }
                    }
                    var sb = new StringBuilder();
                    for (int o = 0; o < ops.size(); o++) {
                        java.util.Arrays.sort(times[o]);
                        sb.append(String.format("%n    %-32s %8.2f us", names.get(o), times[o][rounds / 2] / 1000.0));
                    }
                    CraftyStorageBusMod.LOG.info("[benchmark-calls] {} controller, {} slots, X at slot {} (medians, "
                            + "check {}):{}", mod, StorageModScenes.controllerSlots(helper, B_CONTROLLER),
                            StorageModScenes.firstSlotOf(helper, B_CONTROLLER, x), sink, sb);
                })
                .thenSucceed();
    }

    private static void bench(GameTestHelper helper, String mod, FastExtraction.Mode mode) {
        if (!BenchmarkFilter.enabled("storage")) {
            helper.succeed();
            return;
        }
        if (mod.equals("sophisticated") ? !SOPHISTICATED : !FUNCTIONAL) {
            helper.succeed();
            return;
        }
        var state = new State();
        var x = Items.DIAMOND;
        helper.startSequence()
                .thenExecute(() -> {
                    FastExtraction.mode = mode;
                    buildBenchStorage(helper, mod, state, x);
                })
                .thenWaitUntil(() -> waitForBus(helper, B_BUS, Direction.EAST, B_CELL))
                .thenWaitUntil(() -> helper.assertTrue(grid(helper, B_CELL).getStorageService().getCachedInventory()
                        .get(AEItemKey.of(x)) == 1, "network doesn't see the controller yet"))
                .thenExecute(() -> state.plan = plan(helper, B_CELL, AEItemKey.of(Items.GOLD_BLOCK), 2000))
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "planning"))
                .thenExecute(() -> {
                    submit(helper, B_CELL, state.plan);
                    // The "farm": 4 X into X's storage every 5 ticks.
                    helper.onEachTick(() -> {
                        if (++state.ticks % 5 == 0) {
                            StorageModScenes.insert(state.xStorage, new ItemStack(x, 4));
                        }
                    });
                })
                .thenExecuteAfter(WARMUP, () -> {
                    TickManagerService.MONITORING_ENABLED = true;
                    state.nodeTimeStart = busNodeTime(helper);
                    state.sinkStart = sink(helper, B_SINK).countItem(x);
                })
                .thenExecuteAfter(MEASURE, () -> {
                    double msPerTick = (busNodeTime(helper) - state.nodeTimeStart) / 1e6 / MEASURE;
                    int delivered = sink(helper, B_SINK).countItem(x) - state.sinkStart;
                    CraftyStorageBusMod.LOG.info(
                            "[benchmark-storage] {} controller, {} storages / {} slots, X at slot {}, mode {}: "
                                    + "bus tick time {} ms/tick ({} X delivered in {} ticks)",
                            mod, state.storages.size(), StorageModScenes.controllerSlots(helper, B_CONTROLLER),
                            StorageModScenes.firstSlotOf(helper, B_CONTROLLER, x), mode,
                            String.format("%.4f", msPerTick), delivered, MEASURE);
                    TickManagerService.MONITORING_ENABLED = false;
                    FastExtraction.mode = FastExtraction.Mode.AUTO;
                    for (var cpu : grid(helper, B_CELL).getCraftingService().getCpus()) {
                        cpu.cancelJob();
                    }
                    helper.assertTrue(delivered > 0, "nothing was delivered during the measurement");
                })
                .thenSucceed();
    }

    private static void buildBenchStorage(GameTestHelper helper, String mod, State state, Item x) {
                    buildNetwork(helper, B_CELL, B_CPU, B_PROVIDER, B_SINK, B_BUS, Direction.EAST, x,
                            AEBlocks.CRAFTING_STORAGE_256K.block());
                    var positions = new ArrayList<BlockPos>();
                    for (int dz = 0; dz < 8; dz++) {
                        for (int dx = 0; dx < 8; dx++) {
                            positions.add(new BlockPos(3 + dx, 1, 2 + dz));
                        }
                    }
                    if (mod.equals("sophisticated")) {
                        var blocks = new ArrayList<String>();
                        for (int i = 0; i < positions.size(); i++) {
                            blocks.add(i % 4 == 3 ? "sophisticatedstorage:chest"
                                    : "sophisticatedstorage:limited_barrel_4");
                        }
                        state.storages = StorageModScenes.buildSophisticated(helper, B_CONTROLLER, positions, blocks);
                    } else {
                        state.storages = StorageModScenes.buildFunctional(helper, B_CONTROLLER, positions,
                                "functionalstorage:oak_4");
                    }
                    // Worst case for slot scanning: X lives in the storage whose slots the controller lists last.
                    int last = mod.equals("sophisticated")
                            ? StorageModScenes.sophisticatedLastStorageIndex(helper, B_CONTROLLER, positions)
                            : positions.size() - 1;
                    var pool = itemPool();
                    int n = 0;
                    for (int i = 0; i < state.storages.size(); i++) {
                        var handler = state.storages.get(i);
                        if (i == last) {
                            StorageModScenes.insert(handler, new ItemStack(x, 1));
                        }
                        int types = Math.min(handler.getSlots(), 27);
                        for (int k = 0; k < types; k++) {
                            StorageModScenes.insert(handler, new ItemStack(pool.get(n++ % pool.size()), 32));
                        }
                    }
                    state.xStorage = state.storages.get(last);
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static final class State {
        List<IItemHandler> storages;
        List<IItemHandler> storagesB;
        IItemHandler xStorage;
        Future<ICraftingPlan> plan;
        int ticks;
        long nodeTimeStart;
        int sinkStart;
    }

    private static void buildNetwork(GameTestHelper helper, BlockPos cell, BlockPos cpu, BlockPos provider,
            BlockPos sink, BlockPos bus, Direction busSide, Item x, net.minecraft.world.level.block.Block cpuBlock) {
        helper.setBlock(cell, AEBlocks.CREATIVE_ENERGY_CELL.block());
        helper.setBlock(cpu, cpuBlock);
        helper.setBlock(provider, AEBlocks.PATTERN_PROVIDER.block());
        helper.setBlock(sink, Blocks.CHEST);
        var level = helper.getLevel();
        PartHelper.setPart(level, helper.absolutePos(bus), null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
        var part = PartHelper.setPart(level, helper.absolutePos(bus), busSide, null,
                CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
        part.getCraftableConfig().setStack(0, new GenericStack(AEItemKey.of(x), 1));

        var pattern = PatternDetailsHelper.encodeProcessingPattern(
                new GenericStack[] { new GenericStack(AEItemKey.of(x), 1) },
                new GenericStack[] { new GenericStack(AEItemKey.of(Items.GOLD_BLOCK), 1) });
        var providerBe = (PatternProviderBlockEntity) helper.getBlockEntity(provider);
        providerBe.getLogic().getPatternInv().addItems(pattern);
        providerBe.getLogic().updatePatterns();
    }

    private static void waitForBus(GameTestHelper helper, BlockPos bus, Direction side, BlockPos cell) {
        var part = (CraftyStorageBusPart) ((IPartHost) helper.getBlockEntity(bus)).getPart(side);
        helper.assertTrue(part != null && part.getMainNode().isActive(), "bus not active yet");
        var grid = grid(helper, cell);
        helper.assertTrue(grid.getCraftingService().isCraftable(AEItemKey.of(Items.GOLD_BLOCK)), "pattern not ready");
        helper.assertTrue(grid.getCraftingService().canEmitFor(
                part.getCraftableConfig().getKey(0)), "promise not registered yet");
    }

    private static Future<ICraftingPlan> plan(GameTestHelper helper, BlockPos cell, AEItemKey what, long amount) {
        var grid = grid(helper, cell);
        var src = new MachineSource(grid::getPivot);
        return grid.getCraftingService().beginCraftingCalculation(helper.getLevel(), () -> src, what, amount,
                CalculationStrategy.REPORT_MISSING_ITEMS);
    }

    private static void submit(GameTestHelper helper, BlockPos cell, Future<ICraftingPlan> future) {
        ICraftingPlan plan;
        try {
            plan = future.get();
        } catch (Exception e) {
            helper.fail("planning failed: " + e);
            return;
        }
        helper.assertTrue(plan.missingItems().isEmpty(), "plan has missing items");
        var result = grid(helper, cell).getCraftingService().submitJob(plan, null, null, true,
                new BaseActionSource());
        helper.assertTrue(result.successful(), "job submission failed: " + result.errorCode());
    }

    private static long busNodeTime(GameTestHelper helper) {
        var part = (CraftyStorageBusPart) ((IPartHost) helper.getBlockEntity(B_BUS)).getPart(Direction.EAST);
        var tm = (TickManagerService) grid(helper, B_CELL).getTickManager();
        return tm.getOverallTime(part.getGridNode());
    }

    private static ChestBlockEntity sink(GameTestHelper helper, BlockPos pos) {
        return (ChestBlockEntity) helper.getBlockEntity(pos);
    }

    private static IGrid grid(GameTestHelper helper, BlockPos cell) {
        var be = helper.getBlockEntity(cell);
        var node = be instanceof IGridConnectedBlockEntity host ? host.getMainNode().getNode() : null;
        helper.assertTrue(node != null, "no grid node at the energy cell");
        return node.getGrid();
    }

    private static List<Item> itemPool() {
        var pool = new ArrayList<Item>();
        for (var item : BuiltInRegistries.ITEM) {
            if (item != Items.AIR && item != Items.DIAMOND && item != Items.STONE && item != Items.GOLD_BLOCK
                    && item.getMaxStackSize() == 64 && pool.size() < 120) {
                pool.add(item);
            }
        }
        return pool;
    }
}
