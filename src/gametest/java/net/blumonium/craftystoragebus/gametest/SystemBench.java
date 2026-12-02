package net.blumonium.craftystoragebus.gametest;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.registries.ForgeRegistries;

import com.buuz135.functionalstorage.block.tile.StorageControllerTile;
import com.buuz135.functionalstorage.item.LinkingToolItem;

import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.parts.PartHelper;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.storage.StorageCells;
import appeng.api.util.AEColor;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import appeng.blockentity.storage.DriveBlockEntity;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEItems;
import appeng.core.definitions.AEParts;
import appeng.me.helpers.BaseActionSource;
import appeng.me.helpers.IGridConnectedBlockEntity;
import appeng.me.helpers.MachineSource;
import appeng.parts.automation.IOBusPart;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;
import net.blumonium.craftystoragebus.CraftyStorageBusPart;

/**
 * A small AE2 system under constant load, built at any position (shared by the GameTest benchmark and the screenshot
 * client):
 * <ul>
 * <li>energy cell, 2 crafting CPUs, a pattern provider with 4 molecular assemblers and 4 crafting patterns (chest,
 * furnace, sticks, crafting table) that are re-requested whenever a CPU is free;</li>
 * <li>an import bus and two export buses (4 speed cards each) in a closed loop: export bus 1 pulls 9 item types into a
 * sink chest, which is moved into the import bus' source chest every tick; export bus 2 removes crafted products;
 * planks and cobblestone are topped up every second to feed the crafting;</li>
 * <li>a crafting terminal (for looking at it);</li>
 * <li>the storage under test, holding {@link #TYPES} item types x {@link #PER_TYPE} items. The 4 crafted products
 * start with no stock (so every product leaving the system was really crafted); with drawers, they get 4 empty
 * drawers.</li>
 * </ul>
 * Crafty buses list the raw materials they hold (never the crafted products, which would make AE2 take them from the
 * "unlimited" supply instead of crafting them).
 * Coordinates are relative to {@code origin} (x 0..42, y 0..4, z 0..13).
 */
final class SystemBench {
    enum Storage {
        /** ME Drive with ten 64k item cells. */
        DRIVE,
        /** One Crafty Storage Bus per drawer, listing that drawer's item. */
        CRAFTY_DRAWERS,
        /** One regular storage bus per drawer. */
        REGULAR_DRAWERS,
        /** One Crafty Storage Bus on a Functional Storage controller linking all drawers (63 items listed). */
        CRAFTY_CONTROLLER,
        /** One regular storage bus on the same controller. */
        REGULAR_CONTROLLER
    }

    static final int TYPES = 100;
    static final int PER_TYPE = 1000;
    static final int CIRCULATING_TYPES = 9;

    private static final BlockPos CELL = new BlockPos(0, 1, 2);
    private static final int TRUNK_END = 16;
    private static final BlockPos PROVIDER = new BlockPos(6, 1, 1);
    private static final BlockPos SOURCE = new BlockPos(9, 1, 1);
    private static final BlockPos SINK = new BlockPos(11, 1, 1);
    private static final BlockPos PRODUCTS = new BlockPos(13, 1, 1);
    private static final BlockPos DRIVE = new BlockPos(16, 1, 1);
    private static final BlockPos CONTROLLER = new BlockPos(18, 1, 6);

    static boolean isProduct(Item item) {
        return PRODUCT_ITEMS.contains(item);
    }

    private static int initialStock(Item item) {
        return isProduct(item) ? 0 : PER_TYPE;
    }

    private static final List<Item> PRODUCT_ITEMS = List.of(Items.CHEST, Items.FURNACE, Items.STICK,
            Items.CRAFTING_TABLE);
    private static final List<AEItemKey> JOBS = List.of(AEItemKey.of(Items.CHEST), AEItemKey.of(Items.FURNACE),
            AEItemKey.of(Items.STICK), AEItemKey.of(Items.CRAFTING_TABLE));
    private static final int[] JOB_AMOUNTS = { 8, 8, 32, 8 };

    final ServerLevel level;
    final BlockPos origin;
    final Storage storage;
    final List<Item> types;

    private boolean active;
    private int tick;
    private int nextJob;
    private final List<Future<ICraftingPlan>> planning = new ArrayList<>();

    long circulated;
    long jobsSubmitted;
    final long[] products = new long[PRODUCT_ITEMS.size()];

    SystemBench(ServerLevel level, BlockPos origin, Storage storage) {
        this.level = level;
        this.origin = origin;
        this.storage = storage;
        this.types = itemTypes();
    }

    /**
     * The stored item types: the crafting ingredients and products, plus stackable fillers.
     */
    static List<Item> itemTypes() {
        var result = new ArrayList<Item>(List.of(Items.OAK_PLANKS, Items.COBBLESTONE));
        result.addAll(PRODUCT_ITEMS);
        for (var item : BuiltInRegistries.ITEM) {
            if (result.size() >= TYPES) {
                break;
            }
            if (item != Items.AIR && !result.contains(item) && item.getMaxStackSize() == 64
                    && !new ItemStack(item).isDamageableItem()) {
                result.add(item);
            }
        }
        return result;
    }

    BlockPos abs(int x, int y, int z) {
        return origin.offset(x, y, z);
    }

    BlockPos abs(BlockPos rel) {
        return origin.offset(rel);
    }

    private void set(BlockPos rel, Block block) {
        level.setBlockAndUpdate(abs(rel), block.defaultBlockState());
    }

    private static Block block(String id) {
        return ForgeRegistries.BLOCKS.getValue(new ResourceLocation(id));
    }

    // ---------------------------------------------------------------------------------------------------------------

    void build() {
        set(CELL, AEBlocks.CREATIVE_ENERGY_CELL.block());
        for (int x = 1; x <= TRUNK_END; x++) {
            cable(new BlockPos(x, 1, 2));
        }
        set(new BlockPos(1, 1, 1), AEBlocks.CRAFTING_STORAGE_64K.block());
        set(new BlockPos(3, 1, 1), AEBlocks.CRAFTING_STORAGE_64K.block());

        set(PROVIDER, AEBlocks.PATTERN_PROVIDER.block());
        for (var pos : List.of(PROVIDER.above(), PROVIDER.west(), PROVIDER.east(), PROVIDER.north())) {
            set(pos, AEBlocks.MOLECULAR_ASSEMBLER.block());
        }
        var provider = (PatternProviderBlockEntity) level.getBlockEntity(abs(PROVIDER));
        provider.getLogic().getPatternInv().addItems(pattern("chest", Items.OAK_PLANKS, new int[] { 0, 1, 2, 3, 5, 6, 7, 8 },
                Items.CHEST, 1));
        provider.getLogic().getPatternInv().addItems(pattern("furnace", Items.COBBLESTONE,
                new int[] { 0, 1, 2, 3, 5, 6, 7, 8 }, Items.FURNACE, 1));
        provider.getLogic().getPatternInv().addItems(pattern("stick", Items.OAK_PLANKS, new int[] { 0, 3 }, Items.STICK, 4));
        provider.getLogic().getPatternInv().addItems(pattern("crafting_table", Items.OAK_PLANKS, new int[] { 0, 1, 3, 4 },
                Items.CRAFTING_TABLE, 1));
        provider.getLogic().updatePatterns();

        set(SOURCE, Blocks.CHEST);
        set(SINK, Blocks.CHEST);
        set(PRODUCTS, Blocks.CHEST);
        ioBus(new BlockPos(9, 1, 2), AEParts.IMPORT_BUS.asItem());
        ioBus(new BlockPos(11, 1, 2), AEParts.EXPORT_BUS.asItem());
        ioBus(new BlockPos(13, 1, 2), AEParts.EXPORT_BUS.asItem());
        PartHelper.setPart(level, abs(15, 1, 2), Direction.NORTH, null, AEParts.CRAFTING_TERMINAL.asItem());

        switch (storage) {
            case DRIVE -> buildDrive();
            case CRAFTY_DRAWERS, REGULAR_DRAWERS -> buildDrawers(storage == Storage.CRAFTY_DRAWERS);
            case CRAFTY_CONTROLLER, REGULAR_CONTROLLER -> buildController(storage == Storage.CRAFTY_CONTROLLER);
        }
    }

    private void cable(BlockPos rel) {
        PartHelper.setPart(level, abs(rel), null, null, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
    }

    private void ioBus(BlockPos rel, appeng.items.parts.PartItem<?> item) {
        var part = (IOBusPart) PartHelper.setPart(level, abs(rel), Direction.NORTH, null, item);
        part.getUpgrades().addItems(AEItems.SPEED_CARD.stack(4));
    }

    private net.minecraft.world.item.ItemStack pattern(String recipeId, Item input, int[] slots, Item output, int count) {
        var recipe = (CraftingRecipe) level.getRecipeManager().byKey(new ResourceLocation("minecraft", recipeId))
                .orElseThrow();
        var inputs = new ItemStack[9];
        java.util.Arrays.fill(inputs, ItemStack.EMPTY);
        for (int slot : slots) {
            inputs[slot] = new ItemStack(input);
        }
        return PatternDetailsHelper.encodeCraftingPattern(recipe, inputs, new ItemStack(output, count), false, false);
    }

    private void buildDrive() {
        set(DRIVE, AEBlocks.DRIVE.block());
        var drive = (DriveBlockEntity) level.getBlockEntity(abs(DRIVE));
        var src = new BaseActionSource();
        for (int cell = 0; cell < 10; cell++) {
            var stack = AEItems.ITEM_CELL_64K.stack();
            var inventory = StorageCells.getCellInventory(stack, null);
            for (int i = cell * 10; i < cell * 10 + 10 && i < types.size(); i++) {
                if (initialStock(types.get(i)) > 0) {
                    inventory.insert(AEItemKey.of(types.get(i)), initialStock(types.get(i)),
                            appeng.api.config.Actionable.MODULATE, src);
                }
            }
            inventory.persist();
            drive.getInternalInventory().setItemDirect(cell, stack);
        }
    }

    /**
     * Two lines of 25 cable buses along x, each with a bus on its north and south side facing a 1-slot drawer.
     */
    private void buildDrawers(boolean crafty) {
        for (int z = 3; z <= 9; z++) {
            cable(new BlockPos(TRUNK_END, 1, z));
        }
        int index = 0;
        for (int line = 0; line < 2; line++) {
            int z = 5 + line * 4;
            for (int i = 0; i < 25; i++) {
                var host = new BlockPos(TRUNK_END + 1 + i, 1, z);
                cable(host);
                for (var side : new Direction[] { Direction.NORTH, Direction.SOUTH }) {
                    var drawerPos = host.relative(side);
                    set(drawerPos, block("functionalstorage:oak_1"));
                    fillDrawer(drawerPos, types.get(index));
                    if (crafty) {
                        var part = PartHelper.setPart(level, abs(host), side, null,
                                CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
                        if (!isProduct(types.get(index))) {
                            part.getCraftableConfig().setStack(0, new GenericStack(AEItemKey.of(types.get(index)), 1));
                        }
                    } else {
                        PartHelper.setPart(level, abs(host), side, null, AEParts.STORAGE_BUS.asItem());
                    }
                    index++;
                }
            }
        }
    }

    /**
     * A Functional Storage controller linking all drawers, read by one storage bus.
     */
    private void buildController(boolean crafty) {
        for (int z = 3; z <= 6; z++) {
            cable(new BlockPos(TRUNK_END, 1, z));
        }
        var busHost = new BlockPos(17, 1, 6);
        cable(busHost);
        set(CONTROLLER, block("functionalstorage:storage_controller"));
        var drawers = new ArrayList<BlockPos>();
        outer:
        for (int z = 0; z <= 12; z++) {
            for (int x = 19; x <= 26; x++) {
                if (drawers.size() >= types.size()) {
                    break outer;
                }
                var pos = new BlockPos(x, 1, z);
                set(pos, block("functionalstorage:oak_1"));
                fillDrawer(pos, types.get(drawers.size()));
                drawers.add(pos);
            }
        }
        var controller = (StorageControllerTile<?>) level.getBlockEntity(abs(CONTROLLER));
        controller.addConnectedDrawers(LinkingToolItem.ActionMode.ADD,
                drawers.stream().map(this::abs).toArray(BlockPos[]::new));
        if (crafty) {
            var part = PartHelper.setPart(level, abs(busHost), Direction.EAST, null,
                    CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
            part.getUpgrades().addItems(AEItems.CAPACITY_CARD.stack(5));
            int slot = 0;
            for (var item : types) {
                if (slot < CraftyStorageBusPart.CRAFTABLE_SLOTS && !isProduct(item)) {
                    part.getCraftableConfig().setStack(slot++, new GenericStack(AEItemKey.of(item), 1));
                }
            }
        } else {
            PartHelper.setPart(level, abs(busHost), Direction.EAST, null, AEParts.STORAGE_BUS.asItem());
        }
    }

    private void fillDrawer(BlockPos rel, Item item) {
        var handler = level.getBlockEntity(abs(rel)).getCapability(ForgeCapabilities.ITEM_HANDLER, null)
                .orElseThrow(IllegalStateException::new);
        int remaining = initialStock(item);
        while (remaining > 0) {
            int amount = Math.min(64, remaining);
            var rest = handler.insertItem(0, new ItemStack(item, amount), false);
            remaining -= amount - rest.getCount();
            if (!rest.isEmpty()) {
                throw new IllegalStateException("drawer full");
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------

    IGrid grid() {
        var be = level.getBlockEntity(abs(CELL));
        var node = be instanceof IGridConnectedBlockEntity host ? host.getMainNode().getNode() : null;
        return node == null ? null : node.getGrid();
    }

    /**
     * Whether the network sees all stored types.
     */
    boolean ready() {
        var grid = grid();
        return grid != null && !grid.getPathingService().isNetworkBooting()
                && grid.getStorageService().getCachedInventory().size() >= TYPES - PRODUCT_ITEMS.size()
                && grid.getCraftingService().isCraftable(JOBS.get(0));
    }

    /**
     * Starts the load: configures the export buses and enables the crafting loop.
     */
    void activate() {
        var export1 = (IOBusPart) PartHelper.getPart(level, abs(11, 1, 2), Direction.NORTH);
        for (int i = 0; i < CIRCULATING_TYPES; i++) {
            // Fillers (not used by the crafting).
            export1.getConfig().setStack(i, new GenericStack(AEItemKey.of(types.get(6 + i)), 1));
        }
        var export2 = (IOBusPart) PartHelper.getPart(level, abs(13, 1, 2), Direction.NORTH);
        for (int i = 0; i < PRODUCT_ITEMS.size(); i++) {
            export2.getConfig().setStack(i, new GenericStack(AEItemKey.of(PRODUCT_ITEMS.get(i)), 1));
        }
        active = true;
    }

    /**
     * Call once per server tick.
     */
    void tick() {
        if (!active) {
            return;
        }
        tick++;
        var source = (ChestBlockEntity) level.getBlockEntity(abs(SOURCE));
        var sink = (ChestBlockEntity) level.getBlockEntity(abs(SINK));
        var productChest = (ChestBlockEntity) level.getBlockEntity(abs(PRODUCTS));

        // Close the loop: exported items go back to the import bus.
        circulated += moveAll(sink, source);
        // Products leave the system.
        for (int slot = 0; slot < productChest.getContainerSize(); slot++) {
            var stack = productChest.getItem(slot);
            int index = PRODUCT_ITEMS.indexOf(stack.getItem());
            if (index >= 0) {
                products[index] += stack.getCount();
            }
            productChest.setItem(slot, ItemStack.EMPTY);
        }
        // Feed the crafting.
        if (tick % 20 == 0) {
            addTo(source, new ItemStack(Items.OAK_PLANKS, 64));
            addTo(source, new ItemStack(Items.COBBLESTONE, 32));
        }

        // Keep both CPUs busy.
        var grid = grid();
        if (grid == null) {
            return;
        }
        var cs = grid.getCraftingService();
        planning.removeIf(future -> {
            if (!future.isDone()) {
                return false;
            }
            try {
                var plan = future.get();
                if (plan.missingItems().isEmpty()
                        && cs.submitJob(plan, null, null, false, new BaseActionSource()).successful()) {
                    jobsSubmitted++;
                }
            } catch (Exception ignored) {
                // count as not submitted
            }
            return true;
        });
        long busy = cs.getCpus().stream().filter(cpu -> cpu.isBusy()).count();
        if (planning.isEmpty() && busy < 2) {
            var src = new MachineSource(grid::getPivot);
            int job = nextJob++ % JOBS.size();
            planning.add(cs.beginCraftingCalculation(level, () -> src, JOBS.get(job), JOB_AMOUNTS[job],
                    CalculationStrategy.REPORT_MISSING_ITEMS));
        }
    }

    long productsTotal() {
        long total = 0;
        for (long p : products) {
            total += p;
        }
        return total;
    }

    private static int moveAll(Container from, Container to) {
        int moved = 0;
        for (int slot = 0; slot < from.getContainerSize(); slot++) {
            var stack = from.getItem(slot);
            if (!stack.isEmpty()) {
                int before = stack.getCount();
                var rest = addTo(to, stack.copy());
                moved += before - rest.getCount();
                from.setItem(slot, rest);
            }
        }
        return moved;
    }

    private static ItemStack addTo(Container to, ItemStack stack) {
        for (int slot = 0; slot < to.getContainerSize() && !stack.isEmpty(); slot++) {
            var existing = to.getItem(slot);
            if (existing.isEmpty()) {
                to.setItem(slot, stack.copy());
                stack.setCount(0);
            } else if (ItemStack.isSameItemSameTags(existing, stack) && existing.getCount() < existing.getMaxStackSize()) {
                int move = Math.min(stack.getCount(), existing.getMaxStackSize() - existing.getCount());
                existing.grow(move);
                stack.shrink(move);
                to.setChanged();
            }
        }
        return stack;
    }
}
