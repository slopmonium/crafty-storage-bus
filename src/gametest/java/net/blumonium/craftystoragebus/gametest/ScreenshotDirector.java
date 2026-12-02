package net.blumonium.craftystoragebus.gametest;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeX11;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.parts.PartHelper;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.util.AEColor;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import appeng.client.gui.widgets.TabButton;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEParts;
import appeng.menu.AEBaseMenu;
import appeng.menu.MenuOpener;
import appeng.menu.SlotSemantics;
import appeng.menu.locator.MenuLocators;
import appeng.menu.me.crafting.CraftAmountMenu;
import appeng.menu.me.crafting.CraftConfirmMenu;
import appeng.menu.me.crafting.CraftingStatusMenu;
import appeng.menu.me.items.CraftingTermMenu;
import appeng.parts.reporting.CraftingTerminalPart;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;
import net.blumonium.craftystoragebus.CraftyStorageBusPart;
import net.blumonium.craftystoragebus.client.CraftableListScreen;
import net.blumonium.craftystoragebus.client.CraftyStorageBusScreen;
import net.blumonium.craftystoragebus.menu.CraftableListMenu;
import net.blumonium.craftystoragebus.menu.CraftyStorageBusMenu;

/**
 * Dev-only: drives the client to produce the screenshots for the README. Only active with
 * {@code -Dcraftystoragebus.screenshots=true} (see the {@code screenshotClient} run). Never shipped.
 */
@Mod.EventBusSubscriber(modid = CraftyStorageBusMod.MOD_ID, value = Dist.CLIENT)
public final class ScreenshotDirector {
    /**
     * "true": the feature screenshots; "systems": the system benchmark setups under load.
     */
    private static final String MODE = System.getProperty("craftystoragebus.screenshots", "false");
    private static final boolean ENABLED = !MODE.equals("false");
    private static final List<SystemBench> SYSTEMS = new java.util.ArrayList<>();

    private static final int Y = -60; // surface of a default superflat world
    private static final int CRAFTY_X = 0;
    private static final int REGULAR_X = 7;
    private static final int FLUID_X = 14;

    private static final Deque<Step> STEPS = new ArrayDeque<>();
    private static boolean started;
    private static int wait;

    private record Step(String name, BooleanSupplier ready, Runnable action, int delayAfter) {
    }

    private ScreenshotDirector() {
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (!ENABLED || event.phase != TickEvent.Phase.END) {
            return;
        }
        var mc = Minecraft.getInstance();
        if (!started) {
            started = true;
            mc.options.pauseOnLostFocus = false;
            mc.options.hideGui = true;
            mc.options.bobView().set(false);
            if (MODE.equals("systems")) {
                planSystems();
            } else if (MODE.equals("profiler")) {
                mc.options.hideGui = false; // the profiler panels are part of the HUD
                planProfiler();
            } else {
                plan();
            }
        }
        if (wait > 0) {
            wait--;
            return;
        }
        var step = STEPS.peek();
        if (step == null) {
            return;
        }
        if (!step.ready().getAsBoolean()) {
            return;
        }
        STEPS.poll();
        CraftyStorageBusMod.LOG.info("[screenshots] {}", step.name());
        step.action().run();
        wait = step.delayAfter();
    }

    private static void step(String name, BooleanSupplier ready, Runnable action, int delayAfter) {
        STEPS.add(new Step(name, ready, action, delayAfter));
    }

    private static void step(String name, Runnable action, int delayAfter) {
        step(name, () -> true, action, delayAfter);
    }

    private static void plan() {
        var mc = Minecraft.getInstance();

        step("create world", () -> mc.level == null && mc.screen != null, ScreenshotDirector::createWorld, 20);
        step("build scene", () -> mc.player != null && mc.getSingleplayerServer() != null && mc.screen == null,
                () -> onServer(ScreenshotDirector::buildScene), 120);

        // 1) The scene: Crafty Storage Bus setup (left) and an identical regular Storage Bus setup (right).
        step("overview camera", () -> onServer(p -> look(p, new Vec3(9.0, Y + 4.6, 11.0), new Vec3(9.0, Y + 0.6, 0.5))),
                40);
        step("overview shot", () -> shot("01_scene_overview"), 5);

        // 2) Close-up of the part on the cable, attached to the chest.
        step("closeup camera",
                () -> onServer(p -> look(p, new Vec3(2.9, Y + 1.45, 2.35), new Vec3(3.8, Y + 0.45, 0.5))), 40);
        step("closeup shot", () -> shot("02_bus_closeup"), 5);

        // 3) Main UI = AE2's storage bus UI + "Craftable Items" tab (hovered to show its tooltip).
        step("open bus ui", () -> onServer(p -> MenuOpener.open(CraftyStorageBusMenu.TYPE, p,
                MenuLocators.forPart(craftyBus(p.serverLevel())))), 20);
        step("hover craftables tab", () -> mc.screen instanceof CraftyStorageBusScreen,
                () -> hoverWidget(w -> w instanceof TabButton
                        && w.getMessage().getString().equals(Component.translatable(
                                "gui.craftystoragebus.craftable_items").getString())),
                15);
        step("bus ui shot", () -> shot("03_bus_ui"), 5);

        // 4) Item tooltip (the bus in the hotbar).
        step("hover hotbar item", () -> hoverPlayerSlot(0), 15);
        step("tooltip shot", () -> shot("04_item_tooltip"), 5);

        // 5) Craftable list sub-screen, empty; hover the "Add From Attached Inventory" button.
        step("open craftable list", () -> onServer(p -> MenuOpener.open(CraftableListMenu.TYPE, p,
                MenuLocators.forPart(craftyBus(p.serverLevel())))), 20);
        step("hover add button", () -> mc.screen instanceof CraftableListScreen,
                () -> hoverWidget(w -> w.getMessage().getString().startsWith(Component.translatable(
                        "gui.craftystoragebus.add_from_inventory").getString())),
                15);
        step("empty list shot", () -> shot("05_craftable_list_empty"), 5);

        // 6) Press the button.
        step("press add", () -> ((CraftableListMenu) mc.player.containerMenu).addFromInventory(), 5);
        step("move mouse away", () -> moveMouse(5, 5), 15);
        step("filled list shot", () -> shot("06_craftable_list_filled"), 5);

        // 7) Ask both terminals for 16 Stone Bricks (needs 16 stone, each chest only has 4).
        step("close", () -> mc.player.closeContainer(), 10);
        craftConfirm("07_craft_plan_regular_bus", REGULAR_X, AEItemKey.of(Items.STONE_BRICKS), 16, false);
        craftConfirm("08_craft_plan_crafty_bus", CRAFTY_X, AEItemKey.of(Items.STONE_BRICKS), 16, true);

        // 9) Job is running: the CPU waits for the 12 promised stone.
        step("open crafting status", () -> mc.player.containerMenu instanceof CraftingTermMenu,
                () -> onServer(p -> MenuOpener.open(CraftingStatusMenu.TYPE, p,
                        MenuLocators.forPart(terminal(p.serverLevel(), CRAFTY_X)))),
                40);
        step("cpu waiting shot", () -> shot("09_cpu_waiting_for_promised_stone"), 5);

        // 10) "Farm" delivers 12 stone into the chest; the bus forwards it, the job completes.
        step("deliver stone", () -> onServer(p -> {
            var chest = (ChestBlockEntity) p.serverLevel().getBlockEntity(new BlockPos(CRAFTY_X + 4, Y, 0));
            chest.setItem(20, new ItemStack(Items.STONE, 12));
        }), 160);
        step("open terminal", () -> onServer(p -> MenuOpener.open(CraftingTermMenu.TYPE, p,
                MenuLocators.forPart(terminal(p.serverLevel(), CRAFTY_X)))), 40);
        step("result shot", () -> shot("10_job_done_terminal"), 5);
        step("close terminal", () -> mc.player.closeContainer(), 10);

        // 11-13) Fluids: a Crafty bus on a water tank (1000 mB) and a processing pattern "1000 mB water -> 1 ice".
        step("fluid camera", () -> onServer(p -> look(p, new Vec3(FLUID_X + 2.6, Y + 1.9, 3.0),
                new Vec3(FLUID_X + 3.9, Y + 0.45, 0.5))), 40);
        step("fluid setup shot", () -> shot("11_fluid_setup"), 5);
        step("open fluid craftable list", () -> onServer(p -> MenuOpener.open(CraftableListMenu.TYPE, p,
                MenuLocators.forPart(bus(p.serverLevel(), FLUID_X)))), 20);
        step("press add (fluid)", () -> mc.screen instanceof CraftableListScreen,
                () -> ((CraftableListMenu) mc.player.containerMenu).addFromInventory(), 5);
        step("move mouse away (fluid)", () -> moveMouse(5, 5), 15);
        step("fluid list shot", () -> shot("12_fluid_craftable_list"), 5);
        step("close fluid list", () -> mc.player.closeContainer(), 10);
        craftConfirm("13_fluid_craft_plan", FLUID_X, AEItemKey.of(Items.ICE), 4, false);

        step("quit", mc::stop, 0);
    }

    @SubscribeEvent
    public static void onServerTick(net.minecraftforge.event.TickEvent.ServerTickEvent event) {
        if (ENABLED && event.phase == net.minecraftforge.event.TickEvent.Phase.END) {
            for (var system : SYSTEMS) {
                system.tick();
            }
        }
    }

    /**
     * The five storage setups of SystemBenchmarkGameTests, side by side (20 blocks apart along z), all under load.
     */
    private static void planSystems() {
        var mc = Minecraft.getInstance();
        var variants = SystemBench.Storage.values();
        var labels = Map.of(
                SystemBench.Storage.DRIVE, new String[] { "ME Drive", "10 x 64k cells" },
                SystemBench.Storage.CRAFTY_DRAWERS, new String[] { "100 Crafty buses", "100 drawers" },
                SystemBench.Storage.REGULAR_DRAWERS, new String[] { "100 storage buses", "100 drawers" },
                SystemBench.Storage.CRAFTY_CONTROLLER, new String[] { "1 Crafty bus", "FS controller" },
                SystemBench.Storage.REGULAR_CONTROLLER, new String[] { "1 storage bus", "FS controller" });

        step("create world", () -> mc.level == null && mc.screen != null, ScreenshotDirector::createWorld, 20);
        step("build systems", () -> mc.player != null && mc.getSingleplayerServer() != null && mc.screen == null,
                () -> onServer(p -> {
                    p.serverLevel().setDayTime(6000);
                    p.getAbilities().flying = true;
                    p.onUpdateAbilities();
                    appeng.core.AEConfig.instance().setChannelModel(appeng.api.networking.pathing.ChannelMode.INFINITE);
                    for (int i = 0; i < variants.length; i++) {
                        var system = new SystemBench(p.serverLevel(), new BlockPos(0, Y - 1, i * 20), variants[i]);
                        system.build();
                        var label = labels.get(variants[i]);
                        sign(p.serverLevel(), new BlockPos(0, Y, i * 20 + 4), label[0], label[1]);
                        SYSTEMS.add(system);
                    }
                }), 200);
        step("activate", () -> onServer(p -> SYSTEMS.forEach(SystemBench::activate)), 400);

        step("overview camera", () -> onServer(p -> look(p, new Vec3(21, Y + 52, 92), new Vec3(21, Y, 46))), 60);
        step("overview shot", () -> shot("20_systems_overview"), 5);

        step("drive camera", () -> onServer(p -> look(p, new Vec3(8.5, Y + 3.2, 6.8), new Vec3(11.5, Y + 0.3, 1.2))), 60);
        step("drive shot", () -> shot("21_system_drive"), 5);

        step("drawers camera", () -> onServer(p -> look(p, new Vec3(14, Y + 6, 20 + 15),
                new Vec3(27, Y, 20 + 6))), 60);
        step("drawers shot", () -> shot("22_system_crafty_drawers"), 5);

        step("drawers closeup camera", () -> onServer(p -> look(p, new Vec3(16.5, Y + 1.7, 20 + 5.5),
                new Vec3(25, Y + 0.4, 20 + 5.5))), 60);
        step("drawers closeup shot", () -> shot("23_crafty_buses_on_drawers"), 5);

        step("controller camera", () -> onServer(p -> look(p, new Vec3(13, Y + 7, 60 + 15),
                new Vec3(22, Y, 60 + 6))), 60);
        step("controller shot", () -> shot("24_system_crafty_controller"), 5);

        step("open drive", () -> onServer(p -> MenuOpener.open(appeng.menu.implementations.DriveMenu.TYPE, p,
                MenuLocators.forBlockEntity(p.serverLevel().getBlockEntity(new BlockPos(16, Y, 1))))), 30);
        step("drive ui shot", () -> shot("25_drive_with_cells"), 5);
        step("open terminal", () -> onServer(p -> MenuOpener.open(CraftingTermMenu.TYPE, p,
                MenuLocators.forPart((appeng.parts.AEBasePart) PartHelper.getPart(p.serverLevel(),
                        new BlockPos(15, Y, 20 + 2), Direction.NORTH)))), 40);
        step("terminal shot", () -> shot("26_crafty_drawers_terminal"), 5);
        step("open crafting status", () -> onServer(p -> MenuOpener.open(CraftingStatusMenu.TYPE, p,
                MenuLocators.forPart((appeng.parts.AEBasePart) PartHelper.getPart(p.serverLevel(),
                        new BlockPos(15, Y, 20 + 2), Direction.NORTH)))), 40);
        step("crafting status shot", () -> shot("27_crafty_drawers_crafting"), 5);
        step("quit", mc::stop, 0);
    }

    /**
     * The AE2 network profiler on running systems: aim at a cable, press the real keybind, photograph.
     */
    private static void planProfiler() {
        var mc = Minecraft.getInstance();
        var variants = new SystemBench.Storage[] { SystemBench.Storage.CRAFTY_DRAWERS,
                SystemBench.Storage.CRAFTY_CONTROLLER, SystemBench.Storage.REGULAR_CONTROLLER };
        step("create world", () -> mc.level == null && mc.screen != null, ScreenshotDirector::createWorld, 20);
        step("build systems", () -> mc.player != null && mc.getSingleplayerServer() != null && mc.screen == null,
                () -> onServer(p -> {
                    p.serverLevel().setDayTime(6000);
                    appeng.core.AEConfig.instance().setChannelModel(appeng.api.networking.pathing.ChannelMode.INFINITE);
                    for (int i = 0; i < variants.length; i++) {
                        var system = new SystemBench(p.serverLevel(), new BlockPos(0, Y - 1, i * 20), variants[i]);
                        system.build();
                        SYSTEMS.add(system);
                    }
                }), 200);
        step("activate", () -> onServer(p -> SYSTEMS.forEach(SystemBench::activate)), 300);

        step("reset ui", net.blumonium.craftystoragebus.client.ProfilerUi::resetForScreenshots, 5);

        // 100 Crafty buses on drawers: the default HUD layout while playing.
        aimAndToggle(0);
        step("overview camera", () -> onServer(p -> look(p, new Vec3(7, Y + 8, 17), new Vec3(20, Y, 4))), 60);
        step("hud shot", () -> shot("35_profiler_hud_layout"), 5);

        // Interact mode: cursor, nothing paused or darkened; hover an overhead row for its explanation.
        step("open windows", () -> mc.setScreen(new net.blumonium.craftystoragebus.client.ProfilerScreen()), 10);
        step("hover crafting cpus", () -> {
            var p = net.blumonium.craftystoragebus.client.ProfilerUi.overheadRow(1);
            moveMouse(p[0], p[1]);
        }, 15);
        step("tooltip shot", () -> shot("36_profiler_interactive_tooltip"), 5);

        // Filter the block list and select a block: highlighted in the world with a guide line.
        step("filter and select", () -> {
            net.blumonium.craftystoragebus.client.ProfilerUi.setFilter("export");
            net.blumonium.craftystoragebus.client.ProfilerClient.selectHottest("export_bus");
            moveMouse(5, 5);
        }, 15);
        step("selection camera", () -> onServer(p -> look(p, new Vec3(30, Y + 6, 14), new Vec3(16, Y, 3))), 40);
        step("selection shot", () -> shot("37_profiler_filter_and_locate"), 5);
        step("close windows", () -> {
            net.blumonium.craftystoragebus.client.ProfilerUi.setFilter("");
            net.blumonium.craftystoragebus.client.ProfilerClient.clearSelection();
            mc.setScreen(null);
        }, 10);

        // Panels off: only the in-world overlay, with the cable lines.
        step("panels off", () -> net.blumonium.craftystoragebus.client.ProfilerUi.setHudPanels(false), 5);
        step("cables camera", () -> onServer(p -> look(p, new Vec3(1.5, Y + 2.6, 7.5), new Vec3(12, Y + 0.5, 2))),
                60);
        step("cables shot", () -> shot("38_profiler_cables_world_only"), 5);
        step("buses cables camera", () -> onServer(p -> look(p, new Vec3(14.5, Y + 5, 13.5),
                new Vec3(24, Y + 0.5, 6))), 60);
        step("buses cables shot", () -> shot("39_profiler_cables_buses"), 5);
        step("panels on", () -> net.blumonium.craftystoragebus.client.ProfilerUi.setHudPanels(true), 5);
        toggleKey();

        // One Crafty bus on a Functional Storage controller.
        aimAndToggle(20);
        step("crafty controller camera", () -> onServer(p -> look(p, new Vec3(13, Y + 5, 20 + 12),
                new Vec3(19, Y, 20 + 5))), 60);
        step("crafty controller shot", () -> shot("40_profiler_controller"), 5);
        toggleKey();
        step("quit", mc::stop, 0);
    }

    /**
     * Points the crosshair at the trunk cable of the system at {@code z0} and presses the profiler keybind.
     */
    private static void aimAndToggle(int z0) {
        step("aim at network " + z0, () -> onServer(p -> look(p, new Vec3(12.5, Y + 2.5, z0 + 4.5),
                new Vec3(12.5, Y + 0.5, z0 + 2.5))), 20);
        toggleKey();
        step("wait for samples " + z0, () -> net.blumonium.craftystoragebus.client.ProfilerClient.isActive(),
                () -> {
                }, 110); // let the 5 second window fill
    }

    private static void toggleKey() {
        step("press profiler key", () -> net.minecraft.client.KeyMapping.click(
                net.blumonium.craftystoragebus.client.ProfilerClient.TOGGLE.getKey()), 10);
    }

    private static void sign(ServerLevel level, BlockPos pos, String line1, String line2) {
        level.setBlockAndUpdate(pos, Blocks.OAK_SIGN.defaultBlockState());
        if (level.getBlockEntity(pos) instanceof SignBlockEntity sign) {
            sign.setText(new SignText().setMessage(1, Component.literal(line1)).setMessage(2, Component.literal(line2)),
                    true);
            level.sendBlockUpdated(pos, sign.getBlockState(), sign.getBlockState(), 3);
        }
    }

    private static void craftConfirm(String shotName, int x, AEKey what, int amount, boolean start) {
        var mc = Minecraft.getInstance();
        step("open craft amount " + shotName, () -> onServer(p -> CraftAmountMenu.open(p,
                MenuLocators.forPart(terminal(p.serverLevel(), x)), what, amount)), 20);
        step("confirm amount " + shotName, () -> mc.player.containerMenu instanceof CraftAmountMenu,
                () -> ((CraftAmountMenu) mc.player.containerMenu).confirm(amount, false, false), 10);
        step("wait for plan " + shotName, () -> mc.player.containerMenu instanceof CraftConfirmMenu m
                && m.getPlan() != null, () -> moveMouse(5, 5), 20);
        step(shotName, () -> shot(shotName), 5);
        if (start) {
            step("start job", () -> ((CraftConfirmMenu) mc.player.containerMenu).startJob(), 30);
        } else {
            step("close " + shotName, () -> mc.player.closeContainer(), 10);
        }
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static void createWorld() {
        var mc = Minecraft.getInstance();
        var rules = new GameRules();
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        var settings = new LevelSettings("crafty-screenshots", GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
                rules, new WorldDataConfiguration(DataPackConfig.DEFAULT, net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS));
        mc.createWorldOpenFlows().createFreshLevel("crafty-screenshots", settings, new WorldOptions(0L, false, false),
                registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                        .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions());
    }

    private static void buildScene(ServerPlayer player) {
        var level = player.serverLevel();
        level.setDayTime(6000);
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        player.getInventory().setItem(0, new ItemStack(CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get()));
        player.getInventory().selected = 0;

        buildSetup(level, player, CRAFTY_X, true);
        buildSetup(level, player, REGULAR_X, false);
        buildFluidSetup(level, player, FLUID_X);
    }

    private static void buildSetup(ServerLevel level, ServerPlayer player, int x, boolean crafty) {
        level.setBlockAndUpdate(new BlockPos(x, Y, 0), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(new BlockPos(x + 1, Y, 0), AEBlocks.CRAFTING_STORAGE_1K.block().defaultBlockState());
        level.setBlockAndUpdate(new BlockPos(x + 2, Y, 0), AEBlocks.PATTERN_PROVIDER.block().defaultBlockState());
        level.setBlockAndUpdate(new BlockPos(x + 2, Y + 1, 0),
                AEBlocks.MOLECULAR_ASSEMBLER.block().defaultBlockState());
        level.setBlockAndUpdate(new BlockPos(x + 4, Y, 0), Blocks.CHEST.defaultBlockState());

        var chest = (ChestBlockEntity) level.getBlockEntity(new BlockPos(x + 4, Y, 0));
        chest.setItem(0, new ItemStack(Items.STONE, 4));
        chest.setItem(1, new ItemStack(Items.OAK_LOG, 32));
        chest.setItem(2, new ItemStack(Items.COBBLESTONE, 64));
        chest.setItem(3, new ItemStack(Items.REDSTONE, 10));

        var busPos = new BlockPos(x + 3, Y, 0);
        PartHelper.setPart(level, busPos, null, player, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
        if (crafty) {
            var part = PartHelper.setPart(level, busPos, Direction.EAST, player,
                    CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
            part.getUpgrades().addItems(appeng.core.definitions.AEItems.CAPACITY_CARD.stack()); // unlocks row 3
        } else {
            PartHelper.setPart(level, busPos, Direction.EAST, player, AEParts.STORAGE_BUS.asItem());
        }
        PartHelper.setPart(level, busPos, Direction.NORTH, player, AEParts.CRAFTING_TERMINAL.asItem());

        var recipe = (CraftingRecipe) level.getRecipeManager()
                .byKey(new ResourceLocation("minecraft", "stone_bricks")).orElseThrow();
        var inputs = new ItemStack[9];
        java.util.Arrays.fill(inputs, ItemStack.EMPTY);
        inputs[0] = inputs[1] = inputs[3] = inputs[4] = new ItemStack(Items.STONE);
        var pattern = PatternDetailsHelper.encodeCraftingPattern(recipe, inputs,
                new ItemStack(Items.STONE_BRICKS, 4), false, false);
        var provider = (PatternProviderBlockEntity) level.getBlockEntity(new BlockPos(x + 2, Y, 0));
        provider.getLogic().getPatternInv().addItems(pattern);

        var signPos = new BlockPos(x + 1, Y + 1, 0);
        level.setBlockAndUpdate(signPos, Blocks.OAK_SIGN.defaultBlockState());
        if (level.getBlockEntity(signPos) instanceof SignBlockEntity sign) {
            var text = new SignText()
                    .setMessage(1, Component.literal(crafty ? "Crafty" : "Regular"))
                    .setMessage(2, Component.literal("Storage Bus"));
            sign.setText(text, true);
            level.sendBlockUpdated(signPos, sign.getBlockState(), sign.getBlockState(), 3);
        }
    }

    private static void buildFluidSetup(ServerLevel level, ServerPlayer player, int x) {
        level.setBlockAndUpdate(new BlockPos(x, Y, 0), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(new BlockPos(x + 1, Y, 0), AEBlocks.CRAFTING_STORAGE_1K.block().defaultBlockState());
        level.setBlockAndUpdate(new BlockPos(x + 2, Y, 0), AEBlocks.PATTERN_PROVIDER.block().defaultBlockState());
        level.setBlockAndUpdate(new BlockPos(x + 4, Y, 0), TestTank.BLOCK.defaultBlockState());
        var tank = (TestTank.TankBlockEntity) level.getBlockEntity(new BlockPos(x + 4, Y, 0));
        tank.tank.fill(new FluidStack(Fluids.WATER, 1000), IFluidHandler.FluidAction.EXECUTE);

        var busPos = new BlockPos(x + 3, Y, 0);
        PartHelper.setPart(level, busPos, null, player, AEParts.GLASS_CABLE.item(AEColor.TRANSPARENT));
        PartHelper.setPart(level, busPos, Direction.EAST, player, CraftyStorageBusMod.CRAFTY_STORAGE_BUS.get());
        PartHelper.setPart(level, busPos, Direction.NORTH, player, AEParts.CRAFTING_TERMINAL.asItem());

        var pattern = PatternDetailsHelper.encodeProcessingPattern(
                new GenericStack[] { new GenericStack(AEFluidKey.of(Fluids.WATER), 1000) },
                new GenericStack[] { new GenericStack(AEItemKey.of(Items.ICE), 1) });
        var provider = (PatternProviderBlockEntity) level.getBlockEntity(new BlockPos(x + 2, Y, 0));
        provider.getLogic().getPatternInv().addItems(pattern);

        var signPos = new BlockPos(x + 1, Y + 1, 0);
        level.setBlockAndUpdate(signPos, Blocks.OAK_SIGN.defaultBlockState());
        if (level.getBlockEntity(signPos) instanceof SignBlockEntity sign) {
            sign.setText(new SignText()
                    .setMessage(0, Component.literal("Crafty"))
                    .setMessage(1, Component.literal("Storage Bus"))
                    .setMessage(2, Component.literal("+ water tank")), true);
            level.sendBlockUpdated(signPos, sign.getBlockState(), sign.getBlockState(), 3);
        }
    }

    private static CraftyStorageBusPart bus(ServerLevel level, int x) {
        return (CraftyStorageBusPart) PartHelper.getPart(level, new BlockPos(x + 3, Y, 0), Direction.EAST);
    }

    private static void hoverConfigSlot(int index) {
        var mc = Minecraft.getInstance();
        if (mc.screen instanceof AbstractContainerScreen<?> screen && screen.getMenu() instanceof AEBaseMenu menu) {
            var slot = menu.getSlots(SlotSemantics.CONFIG).get(index);
            moveMouse(screen.getGuiLeft() + slot.x + 8, screen.getGuiTop() + slot.y + 8);
        }
    }

    private static CraftyStorageBusPart craftyBus(ServerLevel level) {
        return (CraftyStorageBusPart) PartHelper.getPart(level, new BlockPos(CRAFTY_X + 3, Y, 0), Direction.EAST);
    }

    private static CraftingTerminalPart terminal(ServerLevel level, int x) {
        return (CraftingTerminalPart) PartHelper.getPart(level, new BlockPos(x + 3, Y, 0), Direction.NORTH);
    }

    private static void look(ServerPlayer player, Vec3 eye, Vec3 target) {
        var d = target.subtract(eye);
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
        // Keep the camera player flying (on both sides), or it falls away from high camera positions.
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        player.setDeltaMovement(Vec3.ZERO);
        player.teleportTo(player.serverLevel(), eye.x, eye.y - player.getEyeHeight(), eye.z, yaw, pitch);
        Minecraft.getInstance().execute(() -> {
            var local = Minecraft.getInstance().player;
            if (local != null) {
                local.getAbilities().flying = true;
                local.setDeltaMovement(Vec3.ZERO);
            }
        });
    }

    private static void onServer(Consumer<ServerPlayer> action) {
        var mc = Minecraft.getInstance();
        var uuid = mc.player.getUUID();
        var server = mc.getSingleplayerServer();
        server.execute(() -> action.accept(server.getPlayerList().getPlayer(uuid)));
    }

    private static void shot(String name) {
        var mc = Minecraft.getInstance();
        mc.getToasts().clear();
        Screenshot.grab(mc.gameDirectory, name + ".png", mc.getMainRenderTarget(),
                msg -> CraftyStorageBusMod.LOG.info("[screenshots] {}", msg.getString()));
    }

    private static void hoverWidget(java.util.function.Predicate<AbstractWidget> predicate) {
        var mc = Minecraft.getInstance();
        for (var child : mc.screen.children()) {
            if (child instanceof AbstractWidget w && w.visible && predicate.test(w)) {
                moveMouse(w.getX() + w.getWidth() / 2.0, w.getY() + w.getHeight() / 2.0);
                return;
            }
        }
        CraftyStorageBusMod.LOG.warn("[screenshots] widget to hover not found on {}", mc.screen);
    }

    private static void hoverPlayerSlot(int index) {
        var mc = Minecraft.getInstance();
        if (mc.screen instanceof AbstractContainerScreen<?> screen) {
            for (var slot : screen.getMenu().slots) {
                if (slot.container instanceof Inventory && slot.getContainerSlot() == index) {
                    moveMouse(screen.getGuiLeft() + slot.x + 8, screen.getGuiTop() + slot.y + 8);
                    return;
                }
            }
        }
    }

    /**
     * Moves the mouse to GUI-scaled coordinates.
     */
    private static void moveMouse(double guiX, double guiY) {
        var window = Minecraft.getInstance().getWindow();
        double scale = window.getGuiScale();
        // GLFW cursor warps don't reach the game under Xvfb; move the real X pointer instead.
        long x11Window = GLFWNativeX11.glfwGetX11Window(window.getWindow());
        try {
            new ProcessBuilder("xdotool", "mousemove", "--window", Long.toString(x11Window),
                    Integer.toString((int) (guiX * scale)), Integer.toString((int) (guiY * scale)))
                    .inheritIO().start().waitFor();
        } catch (Exception e) {
            GLFW.glfwSetCursorPos(window.getWindow(), guiX * scale, guiY * scale);
        }
    }
}
