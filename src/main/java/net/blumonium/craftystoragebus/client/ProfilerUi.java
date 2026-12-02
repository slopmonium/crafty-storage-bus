package net.blumonium.craftystoragebus.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

import org.jetbrains.annotations.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.loading.FMLPaths;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;
import net.blumonium.craftystoragebus.profiler.NetworkOverhead;
import net.blumonium.craftystoragebus.profiler.ProfilerEntry;

/**
 * The profiler's windows. Shown read-only on the HUD while playing; fully interactive (drag, collapse, resize,
 * scroll, sort, filter, select, settings) in {@link ProfilerScreen}, which doesn't pause or darken the game. Layout and
 * settings persist in {@code config/craftystoragebus-profiler.json}.
 */
public final class ProfilerUi {
    enum WindowId {
        CONTROL, NODES, OVERHEAD, TYPES
    }

    enum Sort {
        TIME, NAME, POSITION
    }

    /** Persisted layout and settings. */
    static final class State {
        boolean boxes = true;
        boolean labels = true;
        boolean cables = true;
        boolean hudPanels = true;
        float minLabelMicros = 0;
        float uiScale = 0.75f;
        Sort sort = Sort.TIME;
        WindowState[] windows = new WindowState[] { new WindowState(WindowId.CONTROL),
                new WindowState(WindowId.NODES), new WindowState(WindowId.OVERHEAD), new WindowState(WindowId.TYPES) };
    }

    static final class WindowState {
        WindowId id;
        int x = -1;
        int y = -1;
        int w = -1;
        int h = -1;
        boolean collapsed;
        transient int scroll;

        WindowState(WindowId id) {
            this.id = id;
        }
    }

    // Colours
    private static final int BG_HUD = 0x88101014;
    private static final int BG_INTERACTIVE = 0xC8101014;
    private static final int TITLE = 0xFF294A7A;
    private static final int TITLE_HOVER = 0xFF3A62A0;
    private static final int TEXT = 0xFFE6E6E6;
    private static final int DIM = 0xFF9A9AA6;
    private static final int ROW_HOVER = 0x30FFFFFF;
    private static final int ROW_SELECTED = 0x803A62A0;
    private static final int BUTTON = 0xFF30303A;
    private static final int BUTTON_ON = 0xFF2E6B3A;
    private static final int BUTTON_HOVER = 0xFF4A4A58;
    private static final int BAR = 0xFF3A7BD5;

    private static final int TITLE_H = 12;
    private static final int ROW_H = 10;
    private static final int PAD = 4;
    private static final int MIN_W = 150;
    private static final int MIN_H = 40;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FMLPaths.CONFIGDIR.get().resolve("craftystoragebus-profiler.json");

    static State state = load();

    // Interaction (only used by ProfilerScreen)
    private record Hit(int x0, int y0, int x1, int y1, Runnable action, @Nullable Component tooltip) {
        boolean contains(double x, double y) {
            return x >= x0 && x < x1 && y >= y0 && y < y1;
        }
    }

    private static final List<Hit> hits = new ArrayList<>();
    private static final List<Hit> tooltips = new ArrayList<>();
    @Nullable
    private static WindowState dragging;
    @Nullable
    private static WindowState resizing;
    private static double dragDx;
    private static double dragDy;
    static String filter = "";
    static boolean filterFocused;

    private ProfilerUi() {
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Rendering
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * @param interactive true inside ProfilerScreen (mouse coordinates are GUI coordinates), false on the HUD.
     */
    static void render(GuiGraphics g, int guiWidth, int guiHeight, double mouseX, double mouseY, boolean interactive) {
        if (!ProfilerClient.isActive() || (!interactive && !state.hudPanels)) {
            return;
        }
        float scale = state.uiScale;
        int width = (int) (guiWidth / scale);
        int height = (int) (guiHeight / scale);
        double mx = mouseX / scale;
        double my = mouseY / scale;
        hits.clear();
        tooltips.clear();
        applyDefaults(width, height);

        var font = Minecraft.getInstance().font;
        var pose = g.pose();
        pose.pushPose();
        pose.translate(0, 0, 400); // above the HUD
        pose.scale(scale, scale, 1);
        for (var window : state.windows) {
            clamp(window, width, height);
            if (!interactive && window.id == WindowId.CONTROL) {
                renderHudStatus(g, font, window);
                continue;
            }
            renderWindow(g, font, window, mx, my, interactive, scale);
        }
        pose.popPose();

        if (interactive) {
            for (var tip : tooltips) {
                if (tip.contains(mx, my)) {
                    g.renderTooltip(font, font.split(tip.tooltip(), 220), (int) mouseX, (int) mouseY);
                    break;
                }
            }
        }
    }

    private static void renderWindow(GuiGraphics g, Font font, WindowState w, double mx, double my,
            boolean interactive, float scale) {
        // Windows shrink to their content, so they never cover more of the game than needed.
        int bodyH = w.collapsed ? 0 : (w.id == WindowId.CONTROL ? controlHeight()
                : Math.min(w.h - TITLE_H, contentHeight(w.id, interactive)));
        int x1 = w.x + w.w;
        int y1 = w.y + TITLE_H + bodyH;

        if (bodyH > 0) {
            g.fill(w.x, w.y + TITLE_H, x1, y1, interactive ? BG_INTERACTIVE : BG_HUD);
        }
        boolean titleHover = interactive && mx >= w.x && mx < x1 && my >= w.y && my < w.y + TITLE_H;
        g.fill(w.x, w.y, x1, w.y + TITLE_H, titleHover ? TITLE_HOVER : TITLE);
        g.drawString(font, (w.collapsed ? "▶ " : "▼ ") + title(w.id), w.x + 3, w.y + 2, 0xFFFFFFFF, false);
        if (interactive) {
            hits.add(new Hit(w.x, w.y, w.x + 12, w.y + TITLE_H, () -> w.collapsed = !w.collapsed, null));
            hits.add(new Hit(w.x + 12, w.y, x1, w.y + TITLE_H, () -> startDrag(w, mx, my), null));
        }
        if (w.collapsed) {
            return;
        }

        int cx = w.x + PAD;
        int cy = w.y + TITLE_H + 3;
        int cw = w.w - 2 * PAD;
        int ch = bodyH - 5;
        // Clip the content (scissor works in GUI coordinates, so undo our scale).
        g.enableScissor((int) (w.x * scale), (int) ((w.y + TITLE_H) * scale), (int) Math.ceil(x1 * scale),
                (int) Math.ceil(y1 * scale));
        switch (w.id) {
            case CONTROL -> renderControl(g, font, cx, cy, cw, mx, my, interactive);
            case NODES -> renderNodes(g, font, w, cx, cy, cw, ch, mx, my, interactive);
            case OVERHEAD -> renderOverhead(g, font, w, cx, cy, cw, ch, mx, my, interactive);
            case TYPES -> renderTypes(g, font, w, cx, cy, cw, ch, mx, my, interactive);
        }
        g.disableScissor();

        if (interactive && w.id != WindowId.CONTROL) {
            // Resize handle
            g.fill(x1 - 5, y1 - 5, x1, y1, 0x80FFFFFF);
            hits.add(new Hit(x1 - 7, y1 - 7, x1, y1, () -> startResize(w, mx, my), null));
        }
    }

    /** On the HUD the control window shrinks to a status line. */
    private static void renderHudStatus(GuiGraphics g, Font font, WindowState w) {
        var lines = List.of(statusLine(), totalLine(), Component.translatable("gui.craftystoragebus.profiler.hud_hint",
                ProfilerClient.INTERACT.getTranslatedKeyMessage(), ProfilerClient.TOGGLE.getTranslatedKeyMessage())
                .getString());
        int h = lines.size() * ROW_H + 4;
        g.fill(w.x, w.y, w.x + w.w, w.y + h, BG_HUD);
        g.fill(w.x, w.y, w.x + 2, w.y + h, TITLE);
        for (int i = 0; i < lines.size(); i++) {
            g.drawString(font, font.plainSubstrByWidth(lines.get(i), w.w - 8), w.x + 5, w.y + 3 + i * ROW_H,
                    i == 2 ? DIM : TEXT, false);
        }
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static int contentHeight(WindowId id, boolean interactive) {
        return switch (id) {
            case NODES -> (interactive ? 14 : 0) + ROW_H + 2 + Math.max(1, nodeRows().size()) * ROW_H + 5;
            case OVERHEAD -> (NetworkOverhead.PHASES + 3) * ROW_H + 5;
            case TYPES -> Math.max(1, typeCount()) * ROW_H + 5;
            case CONTROL -> controlHeight();
        };
    }

    private static int typeCount() {
        return derived().types.size();
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Derived data, computed once per server update (about once a second) instead of every frame
    // ---------------------------------------------------------------------------------------------------------------

    /** One block type's totals. */
    record TypeTotal(ResourceLocation id, String name, double nanos, int count) {
    }

    private record Derived(List<ProfilerEntry> source, double nodeNanos, List<TypeTotal> types) {
    }

    @Nullable
    private static Derived derived;
    @Nullable
    private static List<ProfilerEntry> rowsSource;
    @Nullable
    private static Sort rowsSort;
    @Nullable
    private static String rowsFilter;
    private static List<ProfilerEntry> rows = List.of();

    private static Derived derived() {
        var source = ProfilerClient.entries();
        var d = derived;
        if (d == null || d.source() != source) { // a new update replaces the list, so identity tells us
            double sum = 0;
            var byType = new LinkedHashMap<ResourceLocation, double[]>();
            for (var e : source) {
                sum += e.nanosPerTick();
                var agg = byType.computeIfAbsent(e.id(), k -> new double[2]);
                agg[0] += e.nanosPerTick();
                agg[1]++;
            }
            var types = new ArrayList<TypeTotal>(byType.size());
            byType.forEach((id, agg) -> types.add(new TypeTotal(id, name(id), agg[0], (int) agg[1])));
            types.sort((a, b) -> Double.compare(b.nanos(), a.nanos()));
            d = derived = new Derived(source, sum, List.copyOf(types));
        }
        return d;
    }

    private static int controlHeight() {
        return 5 * 12 + 6;
    }

    private static void renderControl(GuiGraphics g, Font font, int x, int y, int w, double mx, double my,
            boolean interactive) {
        g.drawString(font, statusLine(), x, y, TEXT, false);
        g.drawString(font, totalLine(), x, y + 11, DIM, false);
        int by = y + 24;
        int bx = x;
        bx = toggle(g, font, bx, by, mx, my, "boxes", state.boxes, () -> state.boxes = !state.boxes);
        bx = toggle(g, font, bx, by, mx, my, "labels", state.labels, () -> state.labels = !state.labels);
        bx = toggle(g, font, bx, by, mx, my, "cables", state.cables, () -> state.cables = !state.cables);
        toggle(g, font, bx, by, mx, my, "hud", state.hudPanels, () -> state.hudPanels = !state.hudPanels);

        by += 13;
        var minLabel = Component.translatable("gui.craftystoragebus.profiler.min_label",
                ProfilerClient.formatMicros(state.minLabelMicros * 1000)).getString();
        g.drawString(font, minLabel, x, by + 2, TEXT, false);
        int afterLabel = x + font.width(minLabel) + 3;
        afterLabel = button(g, font, afterLabel, by, mx, my, "−", false,
                () -> state.minLabelMicros = stepDown(state.minLabelMicros), "min_label");
        afterLabel = button(g, font, afterLabel, by, mx, my, "+", false,
                () -> state.minLabelMicros = stepUp(state.minLabelMicros), "min_label");
        var size = Component.translatable("gui.craftystoragebus.profiler.text_size").getString();
        int sx = afterLabel + 8;
        g.drawString(font, size, sx, by + 2, TEXT, false);
        sx += font.width(size) + 3;
        sx = button(g, font, sx, by, mx, my, "−", false,
                () -> state.uiScale = Math.max(0.5f, Math.round((state.uiScale - 0.125f) * 8) / 8f), null);
        button(g, font, sx, by, mx, my, "+", false,
                () -> state.uiScale = Math.min(1.5f, Math.round((state.uiScale + 0.125f) * 8) / 8f), null);

        by += 13;
        int stopX = button(g, font, x, by, mx, my,
                Component.translatable("gui.craftystoragebus.profiler.stop",
                        ProfilerClient.TOGGLE.getTranslatedKeyMessage()).getString(),
                false, ProfilerClient::toggle, null);
        button(g, font, stopX + 4, by, mx, my, Component.translatable("gui.craftystoragebus.profiler.reset_layout")
                .getString(), false, ProfilerUi::resetLayout, null);
    }

    private static float stepUp(float v) {
        return v < 1 ? Math.min(1, v + 0.5f) : v < 10 ? v + 1 : v + 5;
    }

    private static float stepDown(float v) {
        return v > 10 ? v - 5 : v > 1 ? v - 1 : Math.max(0, v - 0.5f);
    }

    private static int toggle(GuiGraphics g, Font font, int x, int y, double mx, double my, String key, boolean on,
            Runnable action) {
        var label = (on ? "☑ " : "☐ ") + Component.translatable("gui.craftystoragebus.profiler.toggle." + key)
                .getString();
        return button(g, font, x, y, mx, my, label, on, action, "toggle." + key) + 3;
    }

    private static int button(GuiGraphics g, Font font, int x, int y, double mx, double my, String label, boolean on,
            Runnable action, @Nullable String tooltipKey) {
        int w = font.width(label) + 6;
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + 11;
        g.fill(x, y, x + w, y + 11, hover ? BUTTON_HOVER : on ? BUTTON_ON : BUTTON);
        g.drawString(font, label, x + 3, y + 2, TEXT, false);
        hits.add(new Hit(x, y, x + w, y + 11, action, null));
        if (tooltipKey != null) {
            tooltips.add(new Hit(x, y, x + w, y + 11, () -> {
            }, Component.translatable("gui.craftystoragebus.profiler." + tooltipKey + ".desc")));
        }
        return x + w;
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static void renderNodes(GuiGraphics g, Font font, WindowState w, int x, int y, int cw, int ch, double mx,
            double my, boolean interactive) {
        int top = y;
        if (interactive) {
            // Filter box
            boolean hover = mx >= x && mx < x + cw && my >= y && my < y + 11;
            g.fill(x, y, x + cw, y + 11, filterFocused ? 0xFF2A2A36 : hover ? 0xFF24242E : 0xFF1C1C24);
            String shown = filter.isEmpty() && !filterFocused
                    ? Component.translatable("gui.craftystoragebus.profiler.filter").getString()
                    : filter + (filterFocused && (System.currentTimeMillis() / 500) % 2 == 0 ? "_" : "");
            g.drawString(font, shown, x + 3, y + 2, filter.isEmpty() && !filterFocused ? DIM : TEXT, false);
            hits.add(new Hit(x, y, x + cw, y + 11, () -> filterFocused = true, null));
            top += 14;
        }
        // Column headers (click to sort)
        int posX = x + (int) (cw * 0.52);
        header(g, font, x, top, mx, my, "name", Sort.NAME, interactive);
        header(g, font, posX, top, mx, my, "position", Sort.POSITION, interactive);
        var timeHeader = (state.sort == Sort.TIME ? "▼ " : "")
                + Component.translatable("gui.craftystoragebus.profiler.col.time").getString();
        g.drawString(font, timeHeader, x + cw - font.width(timeHeader), top, DIM, false);
        if (interactive) {
            hits.add(new Hit(x + cw - font.width(timeHeader), top, x + cw, top + ROW_H,
                    () -> state.sort = Sort.TIME, null));
        }
        top += ROW_H + 2;

        var rows = nodeRows();
        int visible = Math.max(1, (y + ch - top) / ROW_H);
        w.scroll = Math.max(0, Math.min(w.scroll, rows.size() - visible));
        var selected = ProfilerClient.selected;
        for (int i = 0; i < visible && i + w.scroll < rows.size(); i++) {
            var e = rows.get(i + w.scroll);
            int ry = top + i * ROW_H;
            boolean isSelected = selected != null && selected.matches(e);
            boolean hover = interactive && mx >= x && mx < x + cw && my >= ry - 1 && my < ry + ROW_H - 1;
            if (isSelected || hover) {
                g.fill(x - 2, ry - 1, x + cw + 2, ry + ROW_H - 1, isSelected ? ROW_SELECTED : ROW_HOVER);
            }
            g.drawString(font, font.plainSubstrByWidth(name(e.id()), posX - x - 4), x, ry, TEXT, false);
            g.drawString(font, position(e), posX, ry, DIM, false);
            var value = ProfilerClient.formatMicros(e.nanosPerTick());
            g.drawString(font, value, x + cw - font.width(value), ry, ProfilerClient.Heat.of(e.nanosPerTick())
                    .textColor(), false);
            if (interactive) {
                hits.add(new Hit(x, ry - 1, x + cw, ry + ROW_H - 1, () -> ProfilerClient.select(e), null));
            }
        }
        scrollbar(g, w, x + cw + 1, top, visible * ROW_H, rows.size(), visible);
        if (rows.isEmpty()) {
            g.drawString(font, Component.translatable("gui.craftystoragebus.profiler.no_rows").getString(), x, top,
                    DIM, false);
        }
    }

    private static void header(GuiGraphics g, Font font, int x, int y, double mx, double my, String key, Sort sort,
            boolean interactive) {
        var text = (state.sort == sort ? "▲ " : "")
                + Component.translatable("gui.craftystoragebus.profiler.col." + key).getString();
        g.drawString(font, text, x, y, DIM, false);
        if (interactive) {
            hits.add(new Hit(x, y, x + font.width(text), y + ROW_H, () -> state.sort = sort, null));
        }
    }

    /**
     * The block list as shown: filtered and sorted. Recomputed only when the data, the sort or the filter changed.
     */
    static List<ProfilerEntry> nodeRows() {
        var source = ProfilerClient.entries();
        if (source != rowsSource || state.sort != rowsSort || !filter.equals(rowsFilter)) {
            rows = computeRows(source);
            rowsSource = source;
            rowsSort = state.sort;
            rowsFilter = filter;
        }
        return rows;
    }

    private static List<ProfilerEntry> computeRows(List<ProfilerEntry> source) {
        var rows = new ArrayList<ProfilerEntry>();
        var f = filter.toLowerCase(Locale.ROOT);
        for (var e : source) {
            if (f.isEmpty() || name(e.id()).toLowerCase(Locale.ROOT).contains(f)
                    || e.id().toString().contains(f) || position(e).contains(f)) {
                rows.add(e);
            }
        }
        rows.sort(switch (state.sort) {
            case TIME -> Comparator.comparingDouble((ProfilerEntry e) -> -e.nanosPerTick());
            case NAME -> Comparator.comparing((ProfilerEntry e) -> name(e.id()))
                    .thenComparingDouble(e -> -e.nanosPerTick());
            case POSITION -> Comparator.comparingInt((ProfilerEntry e) -> e.pos().getX())
                    .thenComparingInt(e -> e.pos().getZ()).thenComparingInt(e -> e.pos().getY());
        });
        return List.copyOf(rows);
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static void renderOverhead(GuiGraphics g, Font font, WindowState w, int x, int y, int cw, int ch,
            double mx, double my, boolean interactive) {
        var overhead = ProfilerClient.overhead();
        double nodes = derived().nodeNanos();
        double networkOverhead = 0;
        for (int i = 0; i < NetworkOverhead.PHASES; i++) {
            networkOverhead += overhead[i];
        }

        var rows = new ArrayList<Object[]>(); // key, nanos, bold
        rows.add(new Object[] { "nodes", nodes, false });
        for (var phase : NetworkOverhead.Phase.values()) {
            rows.add(new Object[] { "phase." + phase.name().toLowerCase(Locale.ROOT), (double) overhead[phase.ordinal()],
                    false });
        }
        rows.add(new Object[] { "total", nodes + networkOverhead, true });
        rows.add(new Object[] { "global_setup", (double) overhead[NetworkOverhead.PHASES], false });

        double max = 1;
        for (int i = 0; i < rows.size() - 2; i++) {
            max = Math.max(max, (double) rows.get(i)[1]);
        }
        int visible = Math.max(1, ch / ROW_H);
        w.scroll = Math.max(0, Math.min(w.scroll, rows.size() - visible));
        int labelW = (int) (cw * 0.55);
        for (int i = 0; i < visible && i + w.scroll < rows.size(); i++) {
            var row = rows.get(i + w.scroll);
            int ry = y + i * ROW_H;
            var key = (String) row[0];
            double nanos = (double) row[1];
            boolean bold = (boolean) row[2];
            boolean separate = key.equals("total") || key.equals("global_setup");
            if (key.equals("total")) {
                g.fill(x, ry - 2, x + cw, ry - 1, 0x60FFFFFF);
            }
            var label = Component.translatable("gui.craftystoragebus.profiler.overhead." + key).getString();
            g.drawString(font, font.plainSubstrByWidth(label, labelW - 2), x, ry, bold ? 0xFFFFFFFF : separate ? DIM
                    : TEXT, false);
            if (!separate) {
                int barMax = cw - labelW - 52;
                int bar = (int) Math.round(barMax * Math.min(1, nanos / max));
                g.fill(x + labelW, ry + 1, x + labelW + Math.max(bar, nanos > 0 ? 1 : 0), ry + 7, BAR);
            }
            var value = key.equals("total") ? String.format("%.3f ms/t", nanos / 1e6)
                    : ProfilerClient.formatMicros((float) nanos);
            g.drawString(font, value, x + cw - font.width(value), ry, bold ? 0xFFFFFFFF : TEXT, false);
            if (interactive) {
                tooltips.add(new Hit(x, ry - 1, x + cw, ry + ROW_H - 1, () -> {
                }, Component.translatable("gui.craftystoragebus.profiler.overhead." + key + ".desc")));
            }
        }
        scrollbar(g, w, x + cw + 1, y, visible * ROW_H, rows.size(), visible);
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static void renderTypes(GuiGraphics g, Font font, WindowState w, int x, int y, int cw, int ch, double mx,
            double my, boolean interactive) {
        var types = derived().types();
        int visible = Math.max(1, ch / ROW_H);
        w.scroll = Math.max(0, Math.min(w.scroll, types.size() - visible));
        for (int i = 0; i < visible && i + w.scroll < types.size(); i++) {
            var type = types.get(i + w.scroll);
            int ry = y + i * ROW_H;
            var name = type.name();
            boolean hover = interactive && mx >= x && mx < x + cw && my >= ry - 1 && my < ry + ROW_H - 1;
            if (hover) {
                g.fill(x - 2, ry - 1, x + cw + 2, ry + ROW_H - 1, ROW_HOVER);
            }
            g.drawString(font, font.plainSubstrByWidth(name + "  ×" + type.count(), cw - 50), x, ry, TEXT, false);
            var value = ProfilerClient.formatMicros((float) type.nanos());
            g.drawString(font, value, x + cw - font.width(value), ry,
                    ProfilerClient.Heat.of((float) type.nanos()).textColor(), false);
            if (interactive) {
                // Click a type to filter the node list by it.
                hits.add(new Hit(x, ry - 1, x + cw, ry + ROW_H - 1, () -> {
                    filter = filter.equals(name) ? "" : name;
                    window(WindowId.NODES).scroll = 0;
                }, null));
                tooltips.add(new Hit(x, ry - 1, x + cw, ry + ROW_H - 1, () -> {
                }, Component.translatable("gui.craftystoragebus.profiler.types.desc")));
            }
        }
        scrollbar(g, w, x + cw + 1, y, visible * ROW_H, types.size(), visible);
    }

    private static void scrollbar(GuiGraphics g, WindowState w, int x, int y, int h, int total, int visible) {
        if (total <= visible || h <= 0) {
            return;
        }
        int thumb = Math.max(6, h * visible / total);
        int ty = y + (h - thumb) * w.scroll / Math.max(1, total - visible);
        g.fill(x, y, x + 2, y + h, 0x30FFFFFF);
        g.fill(x, ty, x + 2, ty + thumb, 0xA0FFFFFF);
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static String statusLine() {
        return Component.translatable("gui.craftystoragebus.profiler.status", ProfilerClient.gridNodes(),
                ProfilerClient.entries().size()).getString();
    }

    private static String totalLine() {
        double nodes = derived().nodeNanos();
        double overhead = 0;
        var o = ProfilerClient.overhead();
        for (int i = 0; i < NetworkOverhead.PHASES; i++) {
            overhead += o[i];
        }
        return Component.translatable("gui.craftystoragebus.profiler.total", String.format("%.3f", (nodes + overhead) / 1e6),
                String.format("%.3f", nodes / 1e6), String.format("%.3f", overhead / 1e6)).getString();
    }

    private static String title(WindowId id) {
        return Component.translatable("gui.craftystoragebus.profiler.window." + id.name().toLowerCase(Locale.ROOT))
                .getString();
    }

    private static final java.util.Map<ResourceLocation, String> NAMES = new java.util.HashMap<>();
    @Nullable
    private static String namesLanguage;

    /** Display name of a block/part id, cached (the cache is dropped when the game language changes). */
    static String name(ResourceLocation id) {
        var language = Minecraft.getInstance().getLanguageManager().getSelected();
        if (!language.equals(namesLanguage)) {
            NAMES.clear();
            namesLanguage = language;
        }
        return NAMES.computeIfAbsent(id, ProfilerUi::lookUpName);
    }

    private static String lookUpName(ResourceLocation id) {
        var item = BuiltInRegistries.ITEM.get(id);
        if (item != net.minecraft.world.item.Items.AIR) {
            return item.getDescription().getString();
        }
        return BuiltInRegistries.BLOCK.get(id).getName().getString();
    }

    static String position(ProfilerEntry e) {
        return e.pos().getX() + " " + e.pos().getY() + " " + e.pos().getZ()
                + (e.side() != null ? " " + e.side().getName().charAt(0) : "");
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Input (from ProfilerScreen, in GUI coordinates)
    // ---------------------------------------------------------------------------------------------------------------

    static boolean mouseClicked(double mouseX, double mouseY, int button) {
        double mx = mouseX / state.uiScale;
        double my = mouseY / state.uiScale;
        filterFocused = false;
        // Later hits are drawn on top (e.g. a row inside a window), so test them first.
        for (int i = hits.size() - 1; i >= 0; i--) {
            var hit = hits.get(i);
            if (hit.contains(mx, my)) {
                if (button == 0) {
                    hit.action().run();
                }
                return true;
            }
        }
        return false;
    }

    static void mouseDragged(double mouseX, double mouseY) {
        double mx = mouseX / state.uiScale;
        double my = mouseY / state.uiScale;
        if (dragging != null) {
            dragging.x = (int) (mx - dragDx);
            dragging.y = (int) (my - dragDy);
        } else if (resizing != null) {
            resizing.w = Math.max(MIN_W, (int) (mx - resizing.x + dragDx));
            resizing.h = Math.max(MIN_H, (int) (my - resizing.y + dragDy));
        }
    }

    static void mouseReleased() {
        dragging = null;
        resizing = null;
    }

    static boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        double mx = mouseX / state.uiScale;
        double my = mouseY / state.uiScale;
        for (var w : state.windows) {
            if (!w.collapsed && w.id != WindowId.CONTROL && mx >= w.x && mx < w.x + w.w && my >= w.y
                    && my < w.y + w.h) {
                w.scroll = Math.max(0, w.scroll - (int) Math.signum(delta) * 3);
                return true;
            }
        }
        return false;
    }

    static void typed(char c) {
        if (filterFocused && c >= ' ') {
            filter += c;
            window(WindowId.NODES).scroll = 0;
        }
    }

    static void backspace() {
        if (filterFocused && !filter.isEmpty()) {
            filter = filter.substring(0, filter.length() - 1);
        }
    }

    private static void startDrag(WindowState w, double mx, double my) {
        dragging = w;
        dragDx = mx - w.x;
        dragDy = my - w.y;
    }

    private static void startResize(WindowState w, double mx, double my) {
        resizing = w;
        dragDx = w.x + w.w - mx;
        dragDy = w.y + w.h - my;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Automation hooks (used by the dev-only screenshot director)
    // ---------------------------------------------------------------------------------------------------------------

    public static void setFilter(String text) {
        filter = text;
        window(WindowId.NODES).scroll = 0;
    }

    public static void setHudPanels(boolean on) {
        state.hudPanels = on;
    }

    /**
     * GUI coordinates of the middle of a content row of the overhead window (after it was rendered once).
     */
    public static int[] overheadRow(int row) {
        var w = window(WindowId.OVERHEAD);
        float s = state.uiScale;
        return new int[] { (int) ((w.x + w.w / 2f) * s), (int) ((w.y + TITLE_H + 3 + row * ROW_H + 4) * s) };
    }

    public static void resetForScreenshots() {
        state = new State();
        filter = "";
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Layout and persistence
    // ---------------------------------------------------------------------------------------------------------------

    static WindowState window(WindowId id) {
        for (var w : state.windows) {
            if (w.id == id) {
                return w;
            }
        }
        throw new IllegalStateException(id.name());
    }

    /**
     * Default layout: controls and nodes top-right, overhead and types top-left; the centre (crosshair) and the bottom
     * (hotbar, chat) stay free.
     */
    private static void applyDefaults(int width, int height) {
        int right = 270;
        for (var w : state.windows) {
            if (w.x >= 0) {
                continue;
            }
            switch (w.id) {
                case CONTROL -> set(w, width - right - 4, 4, right, controlHeight() + TITLE_H);
                case NODES -> set(w, width - right - 4, controlHeight() + TITLE_H + 8, right,
                        Math.min(TITLE_H + 14 + ROW_H + 2 + 12 * ROW_H + 5, height / 2));
                case OVERHEAD -> set(w, 4, 4, 230, 12 * ROW_H + TITLE_H + 6);
                case TYPES -> set(w, 4, 12 * ROW_H + TITLE_H + 14, 230, 7 * ROW_H + TITLE_H + 6);
            }
        }
    }

    private static void set(WindowState w, int x, int y, int width, int height) {
        w.x = x;
        w.y = y;
        w.w = width;
        w.h = height;
    }

    private static void clamp(WindowState w, int width, int height) {
        w.w = Math.max(MIN_W, Math.min(w.w, width));
        w.h = Math.max(MIN_H, Math.min(w.h, height));
        w.x = Math.max(0, Math.min(w.x, width - w.w));
        w.y = Math.max(0, Math.min(w.y, height - TITLE_H));
    }

    static void resetLayout() {
        for (var w : state.windows) {
            w.x = -1;
            w.collapsed = false;
            w.scroll = 0;
        }
        state.uiScale = 0.75f;
    }

    private static State load() {
        try {
            if (Files.exists(FILE)) {
                var loaded = GSON.fromJson(Files.readString(FILE), State.class);
                if (loaded != null && loaded.windows != null && loaded.windows.length == WindowId.values().length) {
                    return loaded;
                }
            }
        } catch (Exception e) {
            CraftyStorageBusMod.LOG.warn("Couldn't read {}, using defaults", FILE, e);
        }
        return new State();
    }

    static void save() {
        try {
            Files.writeString(FILE, GSON.toJson(state));
        } catch (IOException e) {
            CraftyStorageBusMod.LOG.warn("Couldn't save {}", FILE, e);
        }
    }
}
