package net.blumonium.craftystoragebus.gametest;

import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.templates.FluidTank;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import appeng.api.config.Actionable;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.parts.IPartHost;
import appeng.api.parts.PartHelper;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.api.util.AEColor;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import appeng.me.helpers.IGridConnectedBlockEntity;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEParts;
import appeng.me.helpers.BaseActionSource;
import appeng.me.helpers.MachineSource;
import appeng.parts.AEBasePart;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;
import net.blumonium.craftystoragebus.CraftyStorageBusPart;
import net.blumonium.craftystoragebus.menu.CraftableListMenu;

/**
 * Builds a tiny real AE2 network:
 *
 * <pre>
 *   [assembler]
 *   [cell][cpu][provider][cable+bus →][chest]
 * </pre>
 *
 * The provider holds a "4 stone → 4 stone bricks" crafting pattern, the chest starts with 4 stone, and we ask for 16
 * stone bricks (needs 16 stone). For the Crafty Storage Bus, stone is put on its craftable list.
 */
@GameTestHolder(CraftyStorageBusMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CraftyStorageBusGameTests {
    private static final BlockPos CELL = new BlockPos(0, 1, 0);
    private static final BlockPos CPU = new BlockPos(1, 1, 0);
    private static final BlockPos PROVIDER = new BlockPos(2, 1, 0);
    private static final BlockPos ASSEMBLER = new BlockPos(2, 2, 0);
    private static final BlockPos BUS = new BlockPos(3, 1, 0);
    private static final BlockPos CHEST = new BlockPos(4, 1, 0);

    private static final AEItemKey STONE = AEItemKey.of(Items.STONE);
    private static final AEItemKey STONE_BRICKS = AEItemKey.of(Items.STONE_BRICKS);
    private static final int REQUESTED_BRICKS = 16;
    private static final int STONE_IN_CHEST = 4;

    private CraftyStorageBusGameTests() {
    }

    /**
     * Crafty bus with stone on its craftable list: the plan has nothing missing, the shortfall is "emitted", the job is
     * accepted and then completes as stone trickles into the chest.
     */
    @GameTest(template = "empty", timeoutTicks = 600)
    public static void craftyBusPlansAndCompletesCraft(GameTestHelper helper) {
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> {
                    build(helper, true);
                    craftyBus(helper).getCraftableConfig().setStack(0, new GenericStack(STONE, 1));
                })
                .thenWaitUntil(() -> waitForNetwork(helper))
                .thenWaitUntil(() -> helper.assertTrue(grid(helper).getCraftingService().canEmitFor(STONE),
                        "Crafty Storage Bus should promise stone to the crafting system"))
                .thenExecute(() -> state.plan = beginPlan(helper))
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "crafting plan still calculating"))
                .thenExecute(() -> {
                    var plan = get(state.plan);
                    helper.assertTrue(plan.missingItems().isEmpty(),
                            "plan should have no missing items, but had " + fmt(plan.missingItems()));
                    helper.assertTrue(plan.emittedItems().get(STONE) == REQUESTED_BRICKS - STONE_IN_CHEST,
                            "expected " + (REQUESTED_BRICKS - STONE_IN_CHEST) + " stone to be promised, got "
                                    + fmt(plan.emittedItems()));
                    var result = grid(helper).getCraftingService().submitJob(plan, null, null, true,
                            new BaseActionSource());
                    helper.assertTrue(result.successful(), "job submission failed: " + result.errorCode());
                })
                // The 4 real stone were taken out at submission; the CPU now waits for the promised 12.
                .thenWaitUntil(() -> helper.assertTrue(chest(helper).countItem(Items.STONE) == 0,
                        "stone in the chest should have been pulled into the job"))
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(grid(helper).getCraftingService().isRequesting(STONE),
                            "CPU should be waiting for the promised stone");
                    chest(helper).setItem(5, new ItemStack(Items.STONE, 5)); // a "farm" produces some...
                })
                .thenExecuteAfter(20, () -> chest(helper).setItem(6, new ItemStack(Items.STONE, 7))) // ...and the rest
                .thenWaitUntil(() -> helper.assertTrue(
                        chest(helper).countItem(Items.STONE_BRICKS) == REQUESTED_BRICKS,
                        "waiting for " + REQUESTED_BRICKS + " stone bricks, chest has "
                                + chest(helper).countItem(Items.STONE_BRICKS)))
                // AE2 refreshes its "currently requesting" set on its own tick, so wait for it to catch up.
                .thenWaitUntil(() -> {
                    helper.assertTrue(chest(helper).countItem(Items.STONE) == 0, "all stone should be consumed");
                    var cs = grid(helper).getCraftingService();
                    helper.assertFalse(cs.isRequestingAny(), "nothing should still be requested");
                    helper.assertTrue(cs.getCpus().stream().noneMatch(cpu -> cpu.isBusy()), "CPU should be idle");
                })
                .thenSucceed();
    }

    /**
     * Control: the stock AE2 storage bus reports the shortfall as missing.
     */
    @GameTest(template = "empty", timeoutTicks = 300)
    public static void regularBusReportsMissingItems(GameTestHelper helper) {
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> build(helper, false))
                .thenWaitUntil(() -> waitForNetwork(helper))
                .thenExecuteAfter(25, () -> state.plan = beginPlan(helper))
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "crafting plan still calculating"))
                .thenExecute(() -> {
                    var plan = get(state.plan);
                    helper.assertTrue(plan.missingItems().get(STONE) == REQUESTED_BRICKS - STONE_IN_CHEST,
                            "regular bus should report missing stone, got " + fmt(plan.missingItems()));
                    helper.assertTrue(plan.emittedItems().isEmpty(), "regular bus must not promise anything");
                })
                .thenSucceed();
    }

    /**
     * Crafty bus with an empty craftable list behaves exactly like the regular one for crafting.
     */
    @GameTest(template = "empty", timeoutTicks = 300)
    public static void craftyBusWithEmptyListPromisesNothing(GameTestHelper helper) {
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> build(helper, true))
                .thenWaitUntil(() -> waitForNetwork(helper))
                .thenExecuteAfter(25, () -> {
                    helper.assertFalse(grid(helper).getCraftingService().canEmitFor(STONE),
                            "nothing is on the craftable list, so nothing may be promised");
                    state.plan = beginPlan(helper);
                })
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "crafting plan still calculating"))
                .thenExecute(() -> {
                    var plan = get(state.plan);
                    helper.assertTrue(plan.missingItems().get(STONE) == REQUESTED_BRICKS - STONE_IN_CHEST,
                            "expected missing stone, got " + fmt(plan.missingItems()));
                    helper.assertTrue(plan.emittedItems().isEmpty(), "nothing should be promised");
                })
                .thenSucceed();
    }

    /**
     * Storage behaviour is unchanged: everything in the chest is visible to the network (not just listed items), and
     * inserting/extracting goes to/from the chest.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void craftyBusStillActsAsStorage(GameTestHelper helper) {
        helper.startSequence()
                .thenExecute(() -> {
                    build(helper, true);
                    chest(helper).setItem(1, new ItemStack(Items.OAK_LOG, 7));
                    craftyBus(helper).getCraftableConfig().setStack(0, new GenericStack(STONE, 1));
                })
                .thenWaitUntil(() -> waitForNetwork(helper))
                .thenExecute(() -> {
                    var grid = grid(helper);
                    helper.assertTrue(grid.getStorageService().getCachedInventory().get(AEItemKey.of(Items.OAK_LOG)) == 7,
                            "unlisted items must still be visible to the network");
                    var inv = grid.getStorageService().getInventory();
                    var src = new BaseActionSource();
                    var dirt = AEItemKey.of(Items.DIRT);
                    helper.assertTrue(inv.insert(dirt, 10, Actionable.MODULATE, src) == 10, "insert failed");
                    helper.assertTrue(chest(helper).countItem(Items.DIRT) == 10, "dirt should be in the chest");
                    helper.assertTrue(inv.extract(STONE, 3, Actionable.MODULATE, src) == 3, "extract failed");
                    helper.assertTrue(chest(helper).countItem(Items.STONE) == 1, "stone should be taken from chest");
                })
                .thenSucceed();
    }

    /**
     * The "Add From Attached Inventory" button adds every type in the chest, keeps existing entries, and doesn't
     * duplicate.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void addFromInventoryButtonFillsCraftableList(GameTestHelper helper) {
        helper.startSequence()
                .thenExecute(() -> {
                    build(helper, true);
                    chest(helper).setItem(1, new ItemStack(Items.OAK_LOG, 7));
                    chest(helper).setItem(2, new ItemStack(Items.REDSTONE, 2));
                    // Already listed (and present) + listed but absent: both must survive.
                    craftyBus(helper).getCraftableConfig().setStack(3, new GenericStack(STONE, 1));
                    craftyBus(helper).getCraftableConfig().setStack(4,
                            new GenericStack(AEItemKey.of(Items.DIAMOND), 1));
                })
                .thenWaitUntil(() -> waitForNetwork(helper))
                .thenExecute(() -> {
                    var player = FakePlayerFactory.getMinecraft(helper.getLevel());
                    var menu = new CraftableListMenu(0, player.getInventory(), craftyBus(helper));
                    menu.addFromInventory();
                    menu.addFromInventory(); // pressing twice must not duplicate

                    var config = craftyBus(helper).getCraftableConfig();
                    var keys = new java.util.ArrayList<AEKey>();
                    for (int i = 0; i < config.size(); i++) {
                        if (config.getKey(i) != null) {
                            keys.add(config.getKey(i));
                        }
                    }
                    var expected = Set.of(STONE, AEItemKey.of(Items.DIAMOND), AEItemKey.of(Items.OAK_LOG),
                            AEItemKey.of(Items.REDSTONE));
                    helper.assertTrue(keys.size() == expected.size() && Set.copyOf(keys).equals(expected),
                            "craftable list should be " + expected + " but was " + keys);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        grid(helper).getCraftingService().canEmitFor(AEItemKey.of(Items.OAK_LOG)),
                        "newly listed items should become promised"))
                .thenSucceed();
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Upgrade cards: same cards and counts as AE2's storage bus; capacity cards also scale the craftable list.
    // ---------------------------------------------------------------------------------------------------------------

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void upgradeCardsMatchRegularStorageBus(GameTestHelper helper) {
        helper.startSequence()
                .thenExecute(() -> build(helper, true))
                .thenExecute(() -> {
                    var crafty = CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get();
                    var regular = AEParts.STORAGE_BUS.asItem();
                    int checked = 0;
                    for (var item : net.minecraftforge.registries.ForgeRegistries.ITEMS) {
                        if (appeng.api.upgrades.Upgrades.isUpgradeCardItem(item)) {
                            int ours = appeng.api.upgrades.Upgrades.getMaxInstallable(item, crafty);
                            int theirs = appeng.api.upgrades.Upgrades.getMaxInstallable(item, regular);
                            helper.assertTrue(ours == theirs, item + ": Crafty bus accepts " + ours
                                    + ", storage bus accepts " + theirs);
                            checked++;
                        }
                    }
                    helper.assertTrue(checked > 5, "expected to check AE2's upgrade cards, found " + checked);

                    // Insert through the normal (validated) path, as a player would.
                    var upgrades = craftyBus(helper).getUpgrades();
                    for (var card : List.of(appeng.core.definitions.AEItems.FUZZY_CARD,
                            appeng.core.definitions.AEItems.INVERTER_CARD,
                            appeng.core.definitions.AEItems.CAPACITY_CARD,
                            appeng.core.definitions.AEItems.VOID_CARD)) {
                        int max = appeng.api.upgrades.Upgrades.getMaxInstallable(card, regular);
                        for (int i = 0; i < upgrades.size(); i++) {
                            upgrades.setItemDirect(i, ItemStack.EMPTY); // 5 slots: test each card type on its own
                        }
                        for (int i = 0; i < max; i++) {
                            helper.assertTrue(upgrades.addItems(card.stack()).isEmpty(), card + " #" + (i + 1)
                                    + " should be accepted");
                        }
                        helper.assertFalse(upgrades.addItems(card.stack()).isEmpty(), card + " beyond " + max
                                + " should be rejected");
                        helper.assertTrue(craftyBus(helper).getInstalledUpgrades(card) == max, card + " count");
                    }
                    helper.assertFalse(upgrades.addItems(appeng.core.definitions.AEItems.SPEED_CARD.stack()).isEmpty(),
                            "the storage bus doesn't take speed cards, so neither may the Crafty bus");
                })
                .thenSucceed();
    }

    /**
     * The craftable list has 18 slots plus 9 per capacity card, like the storage bus filter.
     */
    @GameTest(template = "empty", timeoutTicks = 400)
    public static void capacityCardsScaleCraftableList(GameTestHelper helper) {
        var emerald = AEItemKey.of(Items.EMERALD);
        var state = new Object() {
            CraftableListMenu menu;
            List<AEKey> chestKeys = new java.util.ArrayList<>();
        };
        helper.startSequence()
                .thenExecute(() -> {
                    build(helper, true);
                    // 25 item types in the chest.
                    int slot = 1;
                    for (var item : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
                        if (slot >= 25) {
                            break;
                        }
                        if (item != Items.AIR && item != Items.STONE && item != Items.EMERALD
                                && item.getMaxStackSize() == 64) {
                            chest(helper).setItem(slot++, new ItemStack(item, 3));
                        }
                    }
                })
                .thenWaitUntil(() -> waitForNetwork(helper))
                .thenExecute(() -> {
                    var player = FakePlayerFactory.getMinecraft(helper.getLevel());
                    state.menu = new CraftableListMenu(0, player.getInventory(), craftyBus(helper));
                    state.menu.broadcastChanges();
                    helper.assertTrue(craftyBus(helper).getCraftableSlotsInUse() == 18, "18 slots without cards");
                    helper.assertFalse(state.menu.isSlotEnabled(0), "row 3 locked without capacity cards");
                    state.menu.addFromInventory();
                    helper.assertTrue(listed(helper) == 18, "only the 18 unlocked slots may be filled, got "
                            + listed(helper));
                    // An entry in row 4 (needs 2 cards).
                    craftyBus(helper).getCraftableConfig().setStack(30, new GenericStack(emerald, 1));
                })
                .thenExecuteAfter(10, () -> {
                    var cs = grid(helper).getCraftingService();
                    var config = craftyBus(helper).getCraftableConfig();
                    for (int i = 0; i < 18; i++) {
                        helper.assertTrue(cs.canEmitFor(config.getKey(i)), "slot " + i + " should be promised");
                    }
                    helper.assertFalse(cs.canEmitFor(emerald), "row 4 entry must not count without 2 cards");
                    helper.assertTrue(craftyBus(helper).getUpgrades()
                            .addItems(appeng.core.definitions.AEItems.CAPACITY_CARD.stack()).isEmpty(), "card 1");
                    state.menu.broadcastChanges();
                    helper.assertTrue(state.menu.isSlotEnabled(0) && !state.menu.isSlotEnabled(1),
                            "1 card unlocks exactly row 3");
                    state.menu.addFromInventory(); // now fills row 3 too
                })
                .thenExecuteAfter(10, () -> {
                    // With the list open, the still-locked row 4 entry was cleared (as AE2 does for the filter); row 3
                    // took the remaining 7 chest types.
                    helper.assertTrue(listed(helper) == 25, "all 25 chest types, and the locked emerald entry cleared, got "
                            + listed(helper));
                    helper.assertTrue(craftyBus(helper).getCraftableConfig().getKey(30) == null,
                            "locked row 4 entry should have been cleared");
                    craftyBus(helper).getCraftableConfig().setStack(30, new GenericStack(emerald, 1));
                    helper.assertTrue(craftyBus(helper).getUpgrades()
                            .addItems(appeng.core.definitions.AEItems.CAPACITY_CARD.stack()).isEmpty(), "card 2");
                })
                .thenWaitUntil(() -> helper.assertTrue(grid(helper).getCraftingService().canEmitFor(emerald),
                        "2 cards unlock row 4: the emerald entry should be promised"))
                .thenExecute(() -> {
                    var upgrades = craftyBus(helper).getUpgrades();
                    for (int i = 0; i < upgrades.size(); i++) {
                        upgrades.setItemDirect(i, ItemStack.EMPTY);
                    }
                })
                .thenWaitUntil(() -> helper.assertFalse(grid(helper).getCraftingService().canEmitFor(emerald),
                        "removing the cards must drop the extra rows' promises"))
                .thenExecute(() -> {
                    state.menu.broadcastChanges(); // the open UI clears locked rows, like AE2's storage bus filter
                    helper.assertTrue(listed(helper) == 18, "locked rows should be cleared, " + listed(helper)
                            + " entries left");
                    for (int i = 0; i < 18; i++) {
                        helper.assertTrue(craftyBus(helper).getCraftableConfig().getKey(i) != null,
                                "the always-unlocked rows must keep their entries");
                    }
                })
                .thenSucceed();
    }

    private static int listed(GameTestHelper helper) {
        var config = craftyBus(helper).getCraftableConfig();
        int n = 0;
        for (int i = 0; i < config.size(); i++) {
            if (config.getKey(i) != null) {
                n++;
            }
        }
        return n;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Conservation: the bus only *promises* items. Nothing may ever come out of it that wasn't physically put in.
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Listing stone must not make storage look bigger: the network sees exactly what's in the chest, and extraction
     * only yields what exists.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void conservationStorageViewIsReal(GameTestHelper helper) {
        helper.startSequence()
                .thenExecute(() -> {
                    build(helper, true);
                    craftyBus(helper).getCraftableConfig().setStack(0, new GenericStack(STONE, 1));
                })
                .thenWaitUntil(() -> waitForNetwork(helper))
                .thenWaitUntil(() -> helper.assertTrue(grid(helper).getCraftingService().canEmitFor(STONE),
                        "stone should be promised"))
                .thenExecute(() -> {
                    var grid = grid(helper);
                    helper.assertTrue(grid.getStorageService().getCachedInventory().get(STONE) == STONE_IN_CHEST,
                            "network must see only the real stone");
                    long got = grid.getStorageService().getInventory().extract(STONE, 100, Actionable.MODULATE,
                            new BaseActionSource());
                    helper.assertTrue(got == STONE_IN_CHEST, "extracting 100 must yield only the 4 real stone, got "
                            + got);
                    helper.assertTrue(chest(helper).countItem(Items.STONE) == 0, "chest should now be empty");
                })
                .thenSucceed();
    }

    /**
     * 4 stone in the chest, 16 bricks requested (16 stone promised). 6 more stone arrive: exactly 2 crafts (8 bricks)
     * may happen and the job keeps waiting. Cancelling returns the 2 stone left in the CPU. 10 stone in = 8 bricks + 2
     * stone out, and the network never shows stone that doesn't exist.
     */
    @GameTest(template = "empty", timeoutTicks = 600)
    public static void conservationPartialArrivalThenCancel(GameTestHelper helper) {
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> {
                    build(helper, true);
                    craftyBus(helper).getCraftableConfig().setStack(0, new GenericStack(STONE, 1));
                })
                .thenWaitUntil(() -> waitForNetwork(helper))
                .thenWaitUntil(() -> helper.assertTrue(grid(helper).getCraftingService().canEmitFor(STONE),
                        "stone should be promised"))
                .thenExecute(() -> state.plan = beginPlan(helper))
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "crafting plan still calculating"))
                .thenExecute(() -> submit(helper, get(state.plan)))
                .thenExecuteAfter(40, () -> {
                    helper.assertTrue(grid(helper).getStorageService().getCachedInventory().get(STONE) == 0,
                            "network must not show promised stone");
                    helper.assertTrue(chest(helper).countItem(Items.STONE_BRICKS) == 4,
                            "only the 4 real stone may have been crafted (4 bricks), chest has "
                                    + chest(helper).countItem(Items.STONE_BRICKS));
                    chest(helper).setItem(5, new ItemStack(Items.STONE, 6));
                })
                .thenWaitUntil(() -> helper.assertTrue(chest(helper).countItem(Items.STONE_BRICKS) == 8,
                        "expected 8 bricks from 8 of the 10 real stone, chest has "
                                + chest(helper).countItem(Items.STONE_BRICKS)))
                .thenExecuteAfter(60, () -> {
                    helper.assertTrue(chest(helper).countItem(Items.STONE_BRICKS) == 8,
                            "no more bricks than the real stone allows: " + chest(helper).countItem(Items.STONE_BRICKS));
                    helper.assertTrue(chest(helper).countItem(Items.STONE) == 0, "all stone went to the CPU");
                    var cs = grid(helper).getCraftingService();
                    helper.assertTrue(cs.getRequestedAmount(STONE) == 6,
                            "CPU should still wait for 6 stone, waits for " + cs.getRequestedAmount(STONE));
                    for (var cpu : cs.getCpus()) {
                        cpu.cancelJob();
                    }
                })
                .thenWaitUntil(() -> helper.assertTrue(chest(helper).countItem(Items.STONE) == 2,
                        "cancelling must return exactly the 2 leftover stone, chest has "
                                + chest(helper).countItem(Items.STONE)))
                .thenExecuteAfter(40, () -> {
                    helper.assertTrue(chest(helper).countItem(Items.STONE) == 2, "stone changed after cancel");
                    helper.assertTrue(chest(helper).countItem(Items.STONE_BRICKS) == 8, "bricks changed after cancel");
                    helper.assertTrue(grid(helper).getStorageService().getCachedInventory().size() == 2,
                            "nothing else may exist on the network");
                })
                .thenSucceed();
    }

    /**
     * Cancelling a job that relies on a promise right away gives back exactly the real items it took.
     */
    @GameTest(template = "empty", timeoutTicks = 300)
    public static void conservationImmediateCancel(GameTestHelper helper) {
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> {
                    build(helper, true);
                    craftyBus(helper).getCraftableConfig().setStack(0, new GenericStack(STONE, 1));
                    // No assembler: nothing gets crafted, the CPU just holds the stone.
                    helper.setBlock(ASSEMBLER, Blocks.AIR);
                })
                .thenWaitUntil(() -> waitForNetwork(helper))
                .thenWaitUntil(() -> helper.assertTrue(grid(helper).getCraftingService().canEmitFor(STONE),
                        "stone should be promised"))
                .thenExecute(() -> state.plan = beginPlan(helper))
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "crafting plan still calculating"))
                .thenExecute(() -> submit(helper, get(state.plan)))
                .thenWaitUntil(() -> helper.assertTrue(chest(helper).countItem(Items.STONE) == 0,
                        "job should have taken the 4 stone"))
                .thenExecute(() -> {
                    for (var cpu : grid(helper).getCraftingService().getCpus()) {
                        cpu.cancelJob();
                    }
                })
                .thenWaitUntil(() -> helper.assertTrue(chest(helper).countItem(Items.STONE) == STONE_IN_CHEST,
                        "cancel must return exactly 4 stone, chest has " + chest(helper).countItem(Items.STONE)))
                .thenExecuteAfter(40, () -> {
                    helper.assertTrue(chest(helper).countItem(Items.STONE) == STONE_IN_CHEST, "stone changed");
                    helper.assertTrue(grid(helper).getStorageService().getCachedInventory().size() == 1,
                            "nothing else may exist on the network");
                })
                .thenSucceed();
    }

    /**
     * Directly requesting a listed item ("craft 10 stone" with 4 in the chest): existing stock counts once, so the job
     * waits for 6 more and must not complete by cycling the same 4. It ends with exactly 10.
     */
    @GameTest(template = "empty", timeoutTicks = 600)
    public static void conservationDirectRequest(GameTestHelper helper) {
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> {
                    build(helper, true);
                    craftyBus(helper).getCraftableConfig().setStack(0, new GenericStack(STONE, 1));
                })
                .thenWaitUntil(() -> waitForNetwork(helper))
                .thenWaitUntil(() -> helper.assertTrue(grid(helper).getCraftingService().canEmitFor(STONE),
                        "stone should be promised"))
                .thenExecute(() -> state.plan = beginPlan(helper, STONE, 10))
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "crafting plan still calculating"))
                .thenExecute(() -> submit(helper, get(state.plan)))
                .thenExecuteAfter(150, () -> {
                    var cs = grid(helper).getCraftingService();
                    helper.assertTrue(cs.getCpus().stream().anyMatch(cpu -> cpu.isBusy()),
                            "job must not complete from 4 real stone");
                    helper.assertTrue(chest(helper).countItem(Items.STONE) == STONE_IN_CHEST,
                            "chest must hold exactly the 4 real stone, has " + chest(helper).countItem(Items.STONE));
                    chest(helper).setItem(5, new ItemStack(Items.STONE, 6));
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        grid(helper).getCraftingService().getCpus().stream().noneMatch(cpu -> cpu.isBusy()),
                        "job should complete once 10 stone exist"))
                .thenExecuteAfter(40, () -> helper.assertTrue(chest(helper).countItem(Items.STONE) == 10,
                        "exactly 10 stone should exist, chest has " + chest(helper).countItem(Items.STONE)))
                .thenSucceed();
    }

    /**
     * Two Crafty buses promising the same item must not double-deliver: 5 stone arriving at each delivers exactly 10.
     */
    @GameTest(template = "empty", timeoutTicks = 600)
    public static void conservationTwoBusesSameKey(GameTestHelper helper) {
        var secondChest = new BlockPos(3, 1, 1);
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> {
                    build(helper, true);
                    chest(helper).setItem(0, ItemStack.EMPTY);
                    craftyBus(helper).getCraftableConfig().setStack(0, new GenericStack(STONE, 1));
                    helper.setBlock(secondChest, Blocks.CHEST);
                    var second = PartHelper.setPart(helper.getLevel(), helper.absolutePos(BUS), Direction.SOUTH, null,
                            CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
                    second.getCraftableConfig().setStack(0, new GenericStack(STONE, 1));
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(grid(helper).getCraftingService().canEmitFor(STONE), "stone not promised");
                    helper.assertTrue(grid(helper).getCraftingService().isCraftable(STONE_BRICKS), "no pattern");
                })
                .thenExecute(() -> state.plan = beginPlan(helper))
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "crafting plan still calculating"))
                .thenExecute(() -> {
                    var plan = get(state.plan);
                    helper.assertTrue(plan.emittedItems().get(STONE) == 16, "all 16 stone should be promised");
                    submit(helper, plan);
                })
                .thenExecuteAfter(20, () -> {
                    chest(helper).setItem(5, new ItemStack(Items.STONE, 5));
                    ((ChestBlockEntity) helper.getBlockEntity(secondChest)).setItem(5, new ItemStack(Items.STONE, 5));
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        grid(helper).getCraftingService().getRequestedAmount(STONE) == 6,
                        "CPU should wait for 6 more, waits for "
                                + grid(helper).getCraftingService().getRequestedAmount(STONE)))
                .thenExecuteAfter(60, () -> {
                    var second = (ChestBlockEntity) helper.getBlockEntity(secondChest);
                    int bricks = chest(helper).countItem(Items.STONE_BRICKS) + second.countItem(Items.STONE_BRICKS);
                    int stone = chest(helper).countItem(Items.STONE) + second.countItem(Items.STONE);
                    helper.assertTrue(bricks == 8, "10 real stone allow 8 bricks, found " + bricks);
                    helper.assertTrue(stone == 0, "all real stone went to the CPU, found " + stone);
                    helper.assertTrue(grid(helper).getCraftingService().getRequestedAmount(STONE) == 6,
                            "still waiting for exactly 6");
                })
                .thenSucceed();
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Fluids: same setup, but the bus is attached to a fluid tank holding 1000 mB of water, and the provider has a
    // processing pattern "1000 mB water -> 1 ice".
    // ---------------------------------------------------------------------------------------------------------------

    private static final AEFluidKey WATER = AEFluidKey.of(Fluids.WATER);
    private static final AEItemKey ICE = AEItemKey.of(Items.ICE);
    private static final int WATER_IN_TANK = 1000;
    private static final int REQUESTED_ICE = 4;

    /**
     * "Add From Attached Inventory" lists the tank's water; the planner then treats water as unlimited.
     */
    @GameTest(template = "empty", timeoutTicks = 300)
    public static void craftyBusPromisesFluids(GameTestHelper helper) {
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> buildFluid(helper, true))
                .thenWaitUntil(() -> waitForFluidNetwork(helper))
                .thenExecute(() -> {
                    var player = FakePlayerFactory.getMinecraft(helper.getLevel());
                    new CraftableListMenu(0, player.getInventory(), craftyBus(helper)).addFromInventory();
                    helper.assertTrue(WATER.equals(craftyBus(helper).getCraftableConfig().getKey(0)),
                            "water should have been added to the craftable list");
                })
                .thenWaitUntil(() -> helper.assertTrue(grid(helper).getCraftingService().canEmitFor(WATER),
                        "water should be promised"))
                .thenExecute(() -> state.plan = beginPlan(helper, ICE, REQUESTED_ICE))
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "crafting plan still calculating"))
                .thenExecute(() -> {
                    var plan = get(state.plan);
                    helper.assertTrue(plan.missingItems().isEmpty(),
                            "plan should have no missing items, but had " + fmt(plan.missingItems()));
                    helper.assertTrue(plan.emittedItems().get(WATER) == REQUESTED_ICE * 1000L - WATER_IN_TANK,
                            "expected 3000 mB water to be promised, got " + fmt(plan.emittedItems()));
                })
                .thenSucceed();
    }

    /**
     * Control: a regular bus on the same tank reports the missing water.
     */
    @GameTest(template = "empty", timeoutTicks = 300)
    public static void regularBusReportsMissingFluid(GameTestHelper helper) {
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> buildFluid(helper, false))
                .thenWaitUntil(() -> waitForFluidNetwork(helper))
                .thenExecuteAfter(25, () -> state.plan = beginPlan(helper, ICE, REQUESTED_ICE))
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "crafting plan still calculating"))
                .thenExecute(() -> {
                    var plan = get(state.plan);
                    helper.assertTrue(plan.missingItems().get(WATER) == REQUESTED_ICE * 1000L - WATER_IN_TANK,
                            "expected 3000 mB missing water, got " + fmt(plan.missingItems()));
                })
                .thenSucceed();
    }

    /**
     * Full fluid round trip, requesting the listed fluid itself: 5000 mB of water with only 1000 mB in the tank. AE2
     * promises the whole 5000 mB for a direct request. The bus forwards the 1000 mB present (which goes back into the
     * tank as the job's output) and must not count it twice: the job only completes once 4000 mB more has been poured
     * in, leaving 5000 mB in the tank.
     */
    @GameTest(template = "empty", timeoutTicks = 600)
    public static void craftyBusDeliversFluidToWaitingJob(GameTestHelper helper) {
        var state = new State();
        helper.startSequence()
                .thenExecute(() -> {
                    buildFluid(helper, true);
                    craftyBus(helper).getCraftableConfig().setStack(0, new GenericStack(WATER, 1));
                })
                .thenWaitUntil(() -> waitForFluidNetwork(helper))
                .thenWaitUntil(() -> helper.assertTrue(grid(helper).getCraftingService().canEmitFor(WATER),
                        "water should be promised"))
                .thenExecute(() -> state.plan = beginPlan(helper, WATER, 5000))
                .thenWaitUntil(() -> helper.assertTrue(state.plan.isDone(), "crafting plan still calculating"))
                .thenExecute(() -> {
                    var plan = get(state.plan);
                    helper.assertTrue(plan.missingItems().isEmpty(), "missing: " + fmt(plan.missingItems()));
                    helper.assertTrue(plan.emittedItems().get(WATER) == 5000, "promised: " + fmt(plan.emittedItems()));
                    var result = grid(helper).getCraftingService().submitJob(plan, null, null, true,
                            new BaseActionSource());
                    helper.assertTrue(result.successful(), "job submission failed: " + result.errorCode());
                })
                .thenExecuteAfter(40, () -> {
                    helper.assertTrue(grid(helper).getCraftingService().isRequesting(WATER),
                            "CPU should still be waiting: only 1000 of 5000 mB exist so far");
                    helper.assertTrue(tank(helper).getFluidAmount() == WATER_IN_TANK,
                            "the existing water should be back in the tank, has " + tank(helper).getFluidAmount());
                    tank(helper).fill(new FluidStack(Fluids.WATER, 1500), IFluidHandler.FluidAction.EXECUTE);
                })
                .thenExecuteAfter(20,
                        () -> tank(helper).fill(new FluidStack(Fluids.WATER, 2500), IFluidHandler.FluidAction.EXECUTE))
                .thenWaitUntil(() -> {
                    var cs = grid(helper).getCraftingService();
                    helper.assertFalse(cs.isRequestingAny(), "still waiting for water");
                    helper.assertTrue(cs.getCpus().stream().noneMatch(cpu -> cpu.isBusy()), "CPU should be idle");
                    // Everything ends up back in network storage, i.e. the tank.
                    helper.assertTrue(tank(helper).getFluidAmount() == 5000,
                            "tank should hold the 5000 mB result, has " + tank(helper).getFluidAmount());
                })
                .thenSucceed();
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static final class State {
        Future<ICraftingPlan> plan;
    }

    private static void build(GameTestHelper helper, boolean crafty) {
        helper.setBlock(CELL, AEBlocks.CREATIVE_ENERGY_CELL.block());
        helper.setBlock(CPU, AEBlocks.CRAFTING_STORAGE_1K.block());
        helper.setBlock(PROVIDER, AEBlocks.PATTERN_PROVIDER.block());
        helper.setBlock(ASSEMBLER, AEBlocks.MOLECULAR_ASSEMBLER.block());
        helper.setBlock(CHEST, Blocks.CHEST);
        chest(helper).setItem(0, new ItemStack(Items.STONE, STONE_IN_CHEST));

        var level = helper.getLevel();
        var busPos = helper.absolutePos(BUS);
        PartHelper.setPart(level, busPos, null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
        if (crafty) {
            PartHelper.setPart(level, busPos, Direction.EAST, null, CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
        } else {
            PartHelper.setPart(level, busPos, Direction.EAST, null, AEParts.STORAGE_BUS.asItem());
        }

        var recipe = (CraftingRecipe) level.getRecipeManager()
                .byKey(new ResourceLocation("minecraft", "stone_bricks"))
                .orElseThrow();
        var inputs = new ItemStack[9];
        for (int i = 0; i < 9; i++) {
            inputs[i] = ItemStack.EMPTY;
        }
        inputs[0] = inputs[1] = inputs[3] = inputs[4] = new ItemStack(Items.STONE);
        var pattern = PatternDetailsHelper.encodeCraftingPattern(recipe, inputs, new ItemStack(Items.STONE_BRICKS, 4),
                false, false);
        var provider = (PatternProviderBlockEntity) helper.getBlockEntity(PROVIDER);
        provider.getLogic().getPatternInv().addItems(pattern);
        provider.getLogic().updatePatterns();
    }

    private static void submit(GameTestHelper helper, ICraftingPlan plan) {
        helper.assertTrue(plan.missingItems().isEmpty(), "plan has missing items: " + fmt(plan.missingItems()));
        var result = grid(helper).getCraftingService().submitJob(plan, null, null, true, new BaseActionSource());
        helper.assertTrue(result.successful(), "job submission failed: " + result.errorCode());
    }

    private static void buildFluid(GameTestHelper helper, boolean crafty) {
        helper.setBlock(CELL, AEBlocks.CREATIVE_ENERGY_CELL.block());
        helper.setBlock(CPU, AEBlocks.CRAFTING_STORAGE_1K.block());
        helper.setBlock(PROVIDER, AEBlocks.PATTERN_PROVIDER.block());
        helper.setBlock(CHEST, TestTank.BLOCK);
        tank(helper).fill(new FluidStack(Fluids.WATER, WATER_IN_TANK), IFluidHandler.FluidAction.EXECUTE);

        var level = helper.getLevel();
        var busPos = helper.absolutePos(BUS);
        PartHelper.setPart(level, busPos, null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
        if (crafty) {
            PartHelper.setPart(level, busPos, Direction.EAST, null, CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
        } else {
            PartHelper.setPart(level, busPos, Direction.EAST, null, AEParts.STORAGE_BUS.asItem());
        }

        var pattern = PatternDetailsHelper.encodeProcessingPattern(
                new GenericStack[] { new GenericStack(WATER, 1000) },
                new GenericStack[] { new GenericStack(ICE, 1) });
        var provider = (PatternProviderBlockEntity) helper.getBlockEntity(PROVIDER);
        provider.getLogic().getPatternInv().addItems(pattern);
        provider.getLogic().updatePatterns();
    }

    private static void waitForFluidNetwork(GameTestHelper helper) {
        var grid = grid(helper);
        helper.assertFalse(grid.getPathingService().isNetworkBooting(), "network booting");
        var host = (IPartHost) helper.getBlockEntity(BUS);
        var bus = (AEBasePart) host.getPart(Direction.EAST);
        helper.assertTrue(bus != null && bus.getMainNode().isActive(), "storage bus not active yet");
        helper.assertTrue(grid.getStorageService().getCachedInventory().get(WATER) == WATER_IN_TANK,
                "network doesn't see the tank contents yet");
        helper.assertTrue(grid.getCraftingService().isCraftable(ICE), "pattern not available yet");
    }

    private static FluidTank tank(GameTestHelper helper) {
        return ((TestTank.TankBlockEntity) helper.getBlockEntity(CHEST)).tank;
    }

    private static Future<ICraftingPlan> beginPlan(GameTestHelper helper, AEKey what, long amount) {
        var grid = grid(helper);
        var src = new MachineSource(grid::getPivot);
        return grid.getCraftingService().beginCraftingCalculation(helper.getLevel(), () -> src, what, amount,
                CalculationStrategy.REPORT_MISSING_ITEMS);
    }

    private static void waitForNetwork(GameTestHelper helper) {
        var grid = grid(helper);
        helper.assertFalse(grid.getPathingService().isNetworkBooting(), "network booting");
        var host = (IPartHost) helper.getBlockEntity(BUS);
        var bus = (AEBasePart) host.getPart(Direction.EAST);
        helper.assertTrue(bus != null && bus.getMainNode().isActive(), "storage bus not active yet");
        helper.assertTrue(grid.getStorageService().getCachedInventory().get(STONE) == STONE_IN_CHEST,
                "network doesn't see the chest contents yet");
        helper.assertTrue(grid.getCraftingService().isCraftable(STONE_BRICKS), "pattern not available yet");
    }

    private static Future<ICraftingPlan> beginPlan(GameTestHelper helper) {
        var grid = grid(helper);
        // The planner only considers patterns when the request comes from a grid node.
        var src = new MachineSource(grid::getPivot);
        return grid.getCraftingService().beginCraftingCalculation(helper.getLevel(), () -> src, STONE_BRICKS,
                REQUESTED_BRICKS, CalculationStrategy.REPORT_MISSING_ITEMS);
    }

    private static IGrid grid(GameTestHelper helper) {
        var be = helper.getBlockEntity(CELL);
        var node = be instanceof IGridConnectedBlockEntity host ? host.getMainNode().getNode() : null;
        helper.assertTrue(node != null, "no grid node at the energy cell");
        return node.getGrid();
    }

    private static CraftyStorageBusPart craftyBus(GameTestHelper helper) {
        var host = (IPartHost) helper.getBlockEntity(BUS);
        return (CraftyStorageBusPart) host.getPart(Direction.EAST);
    }

    private static String fmt(KeyCounter counter) {
        var sb = new StringBuilder("[");
        for (var entry : counter) {
            sb.append(entry.getLongValue()).append("x ").append(entry.getKey()).append(", ");
        }
        return sb.append("]").toString();
    }

    private static ChestBlockEntity chest(GameTestHelper helper) {
        return (ChestBlockEntity) helper.getBlockEntity(CHEST);
    }

    private static ICraftingPlan get(Future<ICraftingPlan> future) {
        try {
            return future.get();
        } catch (Exception e) {
            throw new RuntimeException("crafting calculation failed", e);
        }
    }
}
