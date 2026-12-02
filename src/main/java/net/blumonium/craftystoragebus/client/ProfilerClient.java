package net.blumonium.craftystoragebus.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;
import net.blumonium.craftystoragebus.profiler.ProfilerEntry;
import net.blumonium.craftystoragebus.profiler.ProfilerNetwork;

/**
 * Client side of the AE2 network profiler: a keybind (default F7) to start/stop profiling the network under the
 * crosshair, an in-world heatmap of per-node tick time and results panels, styled after the Observable mod.
 */
public final class ProfilerClient {
    public static final KeyMapping TOGGLE = new KeyMapping("key.craftystoragebus.network_profiler",
            KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F7,
            "key.categories.craftystoragebus");
    /** Opens/closes the interactive profiler windows (cursor, no pause, game stays visible). */
    public static final KeyMapping INTERACT = new KeyMapping("key.craftystoragebus.network_profiler_interact",
            KeyConflictContext.UNIVERSAL, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F8,
            "key.categories.craftystoragebus");

    /** Tick time (µs per tick) shown fully red. AE2 nodes are much cheaper than entities, hence lower than Observable's. */
    private static final double FULL_SCALE_MICROS = 20.0;
    private static final double LABEL_DISTANCE = 32.0;
    /** Observable's label size and colour (white). */
    private static final float LABEL_SCALE = 0.025f;
    private static final int LABEL_COLOR = 0xFFFFFFFF;
    /** Translucent dark plate behind each label, so white text stays readable on the coloured boxes. */
    private static final int LABEL_BACKGROUND = 0xA0000000;
    /** Text colour for the plate pass: practically invisible (alpha 0 would be forced opaque by the font renderer). */
    private static final int LABEL_PLATE_PASS_TEXT = 0x04FFFFFF;
    /**
     * Label size follows distance / LABEL_GROWTH_START, clamped to [LABEL_MIN_SCALE, LABEL_MAX_GROWTH]: labels close
     * to the camera don't get huge, far ones stay legible.
     */
    private static final double LABEL_GROWTH_START = 8.0;
    private static final double LABEL_MIN_SCALE = 0.6;
    private static final double LABEL_MAX_GROWTH = 2.0;
    private static final int CABLE_R = 64;
    private static final int CABLE_G = 160;
    private static final int CABLE_B = 255;
    private static final int CABLE_A = 220;

    private static volatile List<ProfilerEntry> entries = List.of();
    /** The same entries, hottest first: the label declutter order, sorted once per update instead of per frame. */
    private static volatile List<ProfilerEntry> byHeat = List.of();
    private static volatile boolean active;
    private static int gridNodes;
    private static float[] overhead = new float[net.blumonium.craftystoragebus.profiler.NetworkOverhead.PHASES + 1];
    private static long[] cables = new long[0];

    /** The node selected in the Nodes window: highlighted in the world with a guide line. */
    record Selection(net.minecraft.core.BlockPos pos, @org.jetbrains.annotations.Nullable Direction side) {
        boolean matches(ProfilerEntry e) {
            return e.pos().equals(pos) && e.side() == side;
        }
    }

    @org.jetbrains.annotations.Nullable
    static Selection selected;

    private ProfilerClient() {
    }

    // ---------------------------------------------------------------------------------------------------------------

    public static void receive(ProfilerNetwork.ProfileUpdate update) {
        active = update.active();
        gridNodes = update.gridNodes();
        entries = List.copyOf(update.entries());
        var hottestFirst = new ArrayList<>(entries);
        hottestFirst.sort(Comparator.comparingDouble((ProfilerEntry e) -> -e.nanosPerTick()));
        byHeat = List.copyOf(hottestFirst);
        overhead = update.overhead();
        if (update.cables() != null) {
            cables = update.cables();
        }
        if (!active) {
            selected = null;
        }
    }

    static List<ProfilerEntry> entries() {
        return entries;
    }

    static float[] overhead() {
        return overhead;
    }

    static int gridNodes() {
        return gridNodes;
    }

    /** Automation hook: selects the most expensive node whose id contains {@code idPart}. */
    public static void selectHottest(String idPart) {
        entries.stream().filter(e -> e.id().getPath().contains(idPart))
                .max(Comparator.comparingDouble(ProfilerEntry::nanosPerTick))
                .ifPresent(e -> selected = new Selection(e.pos(), e.side()));
    }

    public static void clearSelection() {
        selected = null;
    }

    static void select(ProfilerEntry e) {
        var selection = new Selection(e.pos(), e.side());
        selected = selection.equals(selected) ? null : selection;
    }

    public static boolean isActive() {
        return active;
    }

    /**
     * What the keybind does: stop if profiling, otherwise profile the network of the block/part under the crosshair.
     */
    public static void toggle() {
        var mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        if (active) {
            ProfilerNetwork.sendToServer(ProfilerNetwork.ToggleRequest.stop());
            active = false;
            entries = List.of();
            byHeat = List.of();
            cables = new long[0];
            selected = null;
            return;
        }
        if (mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            ProfilerNetwork.sendToServer(new ProfilerNetwork.ToggleRequest(true, hit.getBlockPos(), hit.getDirection(),
                    hit.getLocation()));
        } else {
            mc.player.displayClientMessage(Component.translatable("message.craftystoragebus.profiler.look_at")
                    .withStyle(ChatFormatting.YELLOW), true);
        }
    }

    // ---------------------------------------------------------------------------------------------------------------

    @Mod.EventBusSubscriber(modid = CraftyStorageBusMod.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class ModEvents {
        private ModEvents() {
        }

        @SubscribeEvent
        public static void registerKeys(RegisterKeyMappingsEvent event) {
            event.register(TOGGLE);
            event.register(INTERACT);
        }

        @SubscribeEvent
        public static void registerOverlays(RegisterGuiOverlaysEvent event) {
            event.registerAboveAll("network_profiler", (gui, graphics, partialTick, width, height) -> {
                if (!(Minecraft.getInstance().screen instanceof ProfilerScreen)) {
                    ProfilerUi.render(graphics, width, height, 0, 0, false);
                }
            });
        }
    }

    @Mod.EventBusSubscriber(modid = CraftyStorageBusMod.MOD_ID, value = Dist.CLIENT)
    public static final class ForgeEvents {
        private ForgeEvents() {
        }

        @SubscribeEvent
        public static void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase == TickEvent.Phase.END) {
                while (TOGGLE.consumeClick()) {
                    toggle();
                }
                while (INTERACT.consumeClick()) {
                    var mc = Minecraft.getInstance();
                    if (active && mc.screen == null) {
                        mc.setScreen(new ProfilerScreen());
                    }
                }
            }
        }

        @SubscribeEvent
        public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
            active = false;
            entries = List.of();
            byHeat = List.of();
            cables = new long[0];
            selected = null;
        }

        @SubscribeEvent
        public static void onRenderLevel(RenderLevelStageEvent event) {
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS && active) {
                renderWorld(event.getPoseStack(), event.getCamera());
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // World overlay: see-through, additively blended boxes plus "x μs/t" labels (like Observable).
    // ---------------------------------------------------------------------------------------------------------------

    private static void renderWorld(PoseStack poseStack, net.minecraft.client.Camera camera) {
        var list = entries;
        var cam = camera.getPosition();
        var settings = ProfilerUi.state;
        if (settings.cables) {
            renderCables(poseStack, cam);
        }
        @org.jetbrains.annotations.Nullable
        ProfilerEntry selectedEntry = null;
        if (selected != null) {
            for (var e : list) {
                if (selected.matches(e)) {
                    selectedEntry = e;
                }
            }
        }
        if (selectedEntry != null) {
            renderSelection(poseStack, cam, selectedEntry);
        }
        if (list.isEmpty() || (!settings.boxes && !settings.labels)) {
            return;
        }
        if (!settings.boxes) {
            renderLabels(poseStack, camera, list, selectedEntry);
            return;
        }

        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);
        var tesselator = Tesselator.getInstance();
        BufferBuilder buf = tesselator.getBuilder();
        buf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);
        var matrix = poseStack.last().pose();
        for (var entry : list) {
            var color = Heat.of(entry.nanosPerTick());
            addBox(buf, matrix, box(entry), color.r, color.g, color.b, color.a);
        }
        poseStack.popPose();
        tesselator.end();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();

        if (settings.labels) {
            renderLabels(poseStack, camera, list, selectedEntry);
        }
    }

    private static void renderLabels(PoseStack poseStack, net.minecraft.client.Camera camera, List<ProfilerEntry> list,
            @org.jetbrains.annotations.Nullable ProfilerEntry selectedEntry) {
        var cam = camera.getPosition();
        float minNanos = ProfilerUi.state.minLabelMicros * 1000;
        // Labels, like Observable: white "N μs/t" over the centre of each box, facing the camera, visible through
        // blocks. For readability, each label gets a dark backing plate, keeps a legible size further away, and nearer
        // labels are drawn last (on top).
        var mc = Minecraft.getInstance();
        var font = mc.font;
        var buffers = mc.renderBuffers().bufferSource();
        var labelled = new ArrayList<ProfilerEntry>();
        if (selectedEntry != null) {
            labelled.add(selectedEntry); // the selection always keeps its label
        }
        for (var entry : byHeat) {
            if (entry == selectedEntry) {
                continue;
            }
            var c = box(entry).getCenter();
            if (entry.nanosPerTick() >= minNanos && cam.distanceToSqr(c) <= LABEL_DISTANCE * LABEL_DISTANCE) {
                labelled.add(entry);
            }
        }
        // Declutter: where labels would overlap on screen, keep the hotter one (then the nearer one). Then draw the
        // kept labels far to near, so nearer ones end up on top.
        var toCameraSpace = new org.joml.Quaternionf(camera.rotation()).conjugate();
        // (Already in order: selection first, then hottest first.)
        var placed = new ArrayList<float[]>(); // screen-space rectangles (tangent units): x0, y0, x1, y1
        var kept = new ArrayList<Object[]>(); // entry, label position, scale
        for (var entry : labelled) {
            var b = box(entry);
            var center = b.getCenter();
            // Keep the label on the line from the camera to the box centre (so on screen it sits exactly over the
            // block), but pull it in front of the box, so the box's own faces can't cut through the letters.
            var toCamera = cam.subtract(center);
            double clearance = Math.min(0.5 * Math.sqrt(b.getXsize() * b.getXsize() + b.getYsize() * b.getYsize()
                    + b.getZsize() * b.getZsize()) + 0.05, Math.max(0, toCamera.length() - 0.3));
            var c = center.add(toCamera.normalize().scale(clearance));
            double distance = Math.sqrt(cam.distanceToSqr(c));
            float scale = LABEL_SCALE * (float) Math.max(LABEL_MIN_SCALE,
                    Math.min(LABEL_MAX_GROWTH, distance / LABEL_GROWTH_START));

            var v = new org.joml.Vector3f((float) (c.x - cam.x), (float) (c.y - cam.y), (float) (c.z - cam.z))
                    .rotate(toCameraSpace);
            if (v.z <= 0.05f) {
                continue; // behind the camera
            }
            float halfWidth = (font.width(formatMicros(entry.nanosPerTick())) + 2) * scale / 2 / v.z;
            float halfHeight = (font.lineHeight + 1) * scale / 2 / v.z;
            float sx = v.x / v.z;
            float sy = v.y / v.z;
            var rect = new float[] { sx - halfWidth, sy - halfHeight, sx + halfWidth, sy + halfHeight };
            boolean overlaps = false;
            for (var other : placed) {
                if (rect[0] < other[2] && rect[2] > other[0] && rect[1] < other[3] && rect[3] > other[1]) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) {
                placed.add(rect);
                kept.add(new Object[] { entry, c, scale, distance });
            }
        }
        kept.sort(Comparator.comparingDouble(k -> -(double) k[3]));
        for (var k : kept) {
            var entry = (ProfilerEntry) k[0];
            var c = (net.minecraft.world.phys.Vec3) k[1];
            float scale = (float) k[2];
            var text = formatMicros(entry.nanosPerTick());
            poseStack.pushPose();
            poseStack.translate(c.x - cam.x, c.y - cam.y, c.z - cam.z);
            poseStack.mulPose(camera.rotation());
            poseStack.scale(-scale, -scale, scale);
            float x = -font.width(text) / 2f;
            float y = -font.lineHeight / 2f + 1;
            var labelMatrix = poseStack.last().pose();
            // Two passes, like vanilla nameplates: with see-through text there is no depth sorting, so the backing
            // plate must be flushed before the letters, or it is drawn over them.
            font.drawInBatch(text, x, y, LABEL_PLATE_PASS_TEXT, false, labelMatrix, buffers, Font.DisplayMode.SEE_THROUGH,
                    LABEL_BACKGROUND, 0xF000F0);
            endBatchOnTop(buffers);
            font.drawInBatch(text, x, y, LABEL_COLOR, false, labelMatrix, buffers, Font.DisplayMode.SEE_THROUGH, 0,
                    0xF000F0);
            endBatchOnTop(buffers);
            poseStack.popPose();
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Lines: cables (thin blue, over everything) and the selected node's outline + guide line.
    // ---------------------------------------------------------------------------------------------------------------

    private static void renderCables(PoseStack poseStack, net.minecraft.world.phys.Vec3 cam) {
        var segments = cables;
        if (segments.length == 0) {
            return;
        }
        var buf = beginLines(2.0f);
        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);
        var pose = poseStack.last();
        for (int i = 0; i + 1 < segments.length; i += 2) {
            var a = net.minecraft.core.BlockPos.of(segments[i]);
            var b = net.minecraft.core.BlockPos.of(segments[i + 1]);
            line(buf, pose, a.getX() + 0.5, a.getY() + 0.5, a.getZ() + 0.5, b.getX() + 0.5, b.getY() + 0.5,
                    b.getZ() + 0.5, CABLE_R, CABLE_G, CABLE_B, CABLE_A);
        }
        poseStack.popPose();
        endLines();
    }

    private static void renderSelection(PoseStack poseStack, net.minecraft.world.phys.Vec3 cam, ProfilerEntry entry) {
        var b = box(entry).inflate(0.03);
        int alpha = 160 + (int) (95 * Math.abs(Math.sin(System.currentTimeMillis() / 300.0)));
        var buf = beginLines(3.0f);
        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);
        var pose = poseStack.last();
        double[][] corners = new double[8][];
        for (int i = 0; i < 8; i++) {
            corners[i] = new double[] { (i & 1) == 0 ? b.minX : b.maxX, (i & 2) == 0 ? b.minY : b.maxY,
                    (i & 4) == 0 ? b.minZ : b.maxZ };
        }
        int[][] edges = { { 0, 1 }, { 2, 3 }, { 4, 5 }, { 6, 7 }, { 0, 2 }, { 1, 3 }, { 4, 6 }, { 5, 7 }, { 0, 4 },
                { 1, 5 }, { 2, 6 }, { 3, 7 } };
        for (var e : edges) {
            var p = corners[e[0]];
            var q = corners[e[1]];
            line(buf, pose, p[0], p[1], p[2], q[0], q[1], q[2], 255, 255, 255, alpha);
        }
        // Guide line from just below the view centre to the node, to find it even when it's far away.
        var look = net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera().getLookVector();
        var from = cam.add(look.x() * 0.6, look.y() * 0.6 - 0.25, look.z() * 0.6);
        var to = b.getCenter();
        line(buf, pose, from.x, from.y, from.z, to.x, to.y, to.z, 120, 230, 255, 230);
        poseStack.popPose();
        endLines();
    }

    private static BufferBuilder beginLines(float width) {
        RenderSystem.setShader(GameRenderer::getRendertypeLinesShader);
        RenderSystem.lineWidth(width);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest(); // drawn over everything
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);
        var buf = Tesselator.getInstance().getBuilder();
        buf.begin(VertexFormat.Mode.LINES, DefaultVertexFormat.POSITION_COLOR_NORMAL);
        return buf;
    }

    private static void endLines() {
        Tesselator.getInstance().end();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
        RenderSystem.lineWidth(1.0f);
    }

    private static void line(BufferBuilder buf, PoseStack.Pose pose, double x0, double y0, double z0, double x1,
            double y1, double z1, int r, int g, int b, int a) {
        float nx = (float) (x1 - x0);
        float ny = (float) (y1 - y0);
        float nz = (float) (z1 - z0);
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-4) {
            return;
        }
        nx /= len;
        ny /= len;
        nz /= len;
        buf.vertex(pose.pose(), (float) x0, (float) y0, (float) z0).color(r, g, b, a).normal(pose.normal(), nx, ny, nz)
                .endVertex();
        buf.vertex(pose.pose(), (float) x1, (float) y1, (float) z1).color(r, g, b, a).normal(pose.normal(), nx, ny, nz)
                .endVertex();
    }

    /**
     * Flushes the batch with every fragment pinned to the nearest depth, so labels show through blocks (like
     * Observable's) whatever depth test the text render type uses.
     */
    private static void endBatchOnTop(net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers) {
        org.lwjgl.opengl.GL11.glDepthRange(0.0, 0.0);
        try {
            buffers.endBatch();
        } finally {
            org.lwjgl.opengl.GL11.glDepthRange(0.0, 1.0);
        }
    }

    /**
     * The whole block for devices; a plate on the right side for cable bus parts.
     */
    private static AABB box(ProfilerEntry entry) {
        double x = entry.pos().getX();
        double y = entry.pos().getY();
        double z = entry.pos().getZ();
        Direction side = entry.side();
        if (side == null) {
            return new AABB(x, y, z, x + 1, y + 1, z + 1).inflate(0.002);
        }
        double lo = 2 / 16.0;
        double hi = 14 / 16.0;
        double depth = 4 / 16.0;
        return switch (side) {
            case DOWN -> new AABB(x + lo, y, z + lo, x + hi, y + depth, z + hi);
            case UP -> new AABB(x + lo, y + 1 - depth, z + lo, x + hi, y + 1, z + hi);
            case NORTH -> new AABB(x + lo, y + lo, z, x + hi, y + hi, z + depth);
            case SOUTH -> new AABB(x + lo, y + lo, z + 1 - depth, x + hi, y + hi, z + 1);
            case WEST -> new AABB(x, y + lo, z + lo, x + depth, y + hi, z + hi);
            case EAST -> new AABB(x + 1 - depth, y + lo, z + lo, x + 1, y + hi, z + hi);
        };
    }

    private static void addBox(BufferBuilder buf, Matrix4f m, AABB b, int r, int g, int bl, int a) {
        float x0 = (float) b.minX, y0 = (float) b.minY, z0 = (float) b.minZ;
        float x1 = (float) b.maxX, y1 = (float) b.maxY, z1 = (float) b.maxZ;
        float[][] quads = {
                { x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0 }, // top
                { x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1 }, // bottom
                { x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0 }, // north
                { x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1 }, // south
                { x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0 }, // west
                { x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1 }, // east
        };
        for (var q : quads) {
            for (int i = 0; i < 12; i += 3) {
                buf.vertex(m, q[i], q[i + 1], q[i + 2]).color(r, g, bl, a).endVertex();
            }
        }
    }

    static String formatMicros(float nanos) {
        double micros = nanos / 1000.0;
        return micros < 10 ? String.format("%.1f μs/t", micros) : String.format("%d μs/t", Math.round(micros));
    }

    /**
     * Observable's colour mapping (green -> red, more opaque when hotter), scaled for AE2 node tick times.
     */
    record Heat(int r, int g, int b, int a) {
        static Heat of(float nanos) {
            double micros = nanos / 1000.0;
            int r = clamp(micros / FULL_SCALE_MICROS * 255, 0, 255);
            int g = clamp((FULL_SCALE_MICROS - micros) / FULL_SCALE_MICROS * 255, 0, 255);
            int a = clamp(micros / FULL_SCALE_MICROS * 255, 28, 110);
            return new Heat(r, g, 0, a);
        }

        int textColor() {
            int red = r > g ? 255 : (g == 0 ? 0 : 255 * r / g);
            int green = g > r ? 255 : (r == 0 ? 0 : 255 * g / r);
            return 0xFF000000 | (red << 16) | (green << 8);
        }

        private static int clamp(double v, int lo, int hi) {
            return (int) Math.max(lo, Math.min(hi, Math.round(v)));
        }
    }
}
