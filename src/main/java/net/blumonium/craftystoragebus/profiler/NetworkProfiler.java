package net.blumonium.craftystoragebus.profiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.IInWorldGridNodeHost;
import appeng.api.networking.ticking.IGridTickable;
import appeng.api.parts.IPartHost;
import appeng.me.helpers.IGridConnectedBlockEntity;
import appeng.me.service.TickManagerService;
import appeng.parts.AEBasePart;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;

/**
 * Server side of the AE2 network profiler: per operator, one profiled grid. While any profiling session is open, AE2's
 * own per-node tick monitoring is switched on (the same switch as {@code /ae2 tickmonitor true}); every second, each
 * ticking node's tick time since the previous sample is sent to the player.
 */
@Mod.EventBusSubscriber(modid = CraftyStorageBusMod.MOD_ID)
public final class NetworkProfiler {
    /** Operators only (same level as most server-management commands). */
    public static final int PERMISSION_LEVEL = 2;
    private static final int SAMPLE_TICKS = 20;
    /** Values are averaged over this many samples (5 seconds), updated every sample. */
    private static final int WINDOW_SAMPLES = 5;
    private static final int MAX_ENTRIES = 4096;

    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    private static boolean monitoringBefore;

    private NetworkProfiler() {
    }

    private record Snapshot(long tick, Map<IGridNode, Long> totals, long[] overhead) {
    }

    /** Safety net: rebuild the cable lines at least this often, even without a layout-change signal. */
    private static final int CABLE_REFRESH_TICKS = 600;

    private static final class Session {
        final IGridNode anchor;
        final java.util.ArrayDeque<Snapshot> window = new java.util.ArrayDeque<>();
        // Cable lines are only rebuilt when the network's layout changed.
        long[] cables = new long[0];
        @Nullable
        IGrid cablesGrid;
        int cablesGeneration = -1;
        int cablesNodeCount = -1;
        long cablesTick;
        boolean cablesSent;

        Session(IGridNode anchor) {
            this.anchor = anchor;
        }
    }

    public static boolean isProfiling(ServerPlayer player) {
        return SESSIONS.containsKey(player.getUUID());
    }

    public static void start(ServerPlayer player, BlockPos pos, Direction face, Vec3 hit) {
        if (!player.hasPermissions(PERMISSION_LEVEL)) {
            player.displayClientMessage(Component.translatable("message.craftystoragebus.profiler.not_op")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        var node = findNode(player.level().getBlockEntity(pos), face, hit);
        if (node == null || node.getGrid() == null) {
            player.displayClientMessage(Component.translatable("message.craftystoragebus.profiler.no_network")
                    .withStyle(ChatFormatting.YELLOW), true);
            return;
        }
        if (SESSIONS.isEmpty()) {
            monitoringBefore = TickManagerService.MONITORING_ENABLED;
        }
        TickManagerService.MONITORING_ENABLED = true;
        NetworkOverhead.enabled = true;
        var session = new Session(node);
        sample(session, player, false); // baseline
        SESSIONS.put(player.getUUID(), session);
        player.displayClientMessage(Component.translatable("message.craftystoragebus.profiler.started",
                count(node.getGrid())).withStyle(ChatFormatting.GREEN), true);
    }

    public static void stop(ServerPlayer player, boolean notify) {
        if (SESSIONS.remove(player.getUUID()) != null) {
            ProfilerNetwork.sendTo(player, ProfilerNetwork.ProfileUpdate.stopped());
            if (notify) {
                player.displayClientMessage(Component.translatable("message.craftystoragebus.profiler.stopped"), true);
            }
        }
        if (SESSIONS.isEmpty()) {
            TickManagerService.MONITORING_ENABLED = monitoringBefore;
            NetworkOverhead.enabled = false;
            NetworkOverhead.reset();
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || SESSIONS.isEmpty()
                || event.getServer().getTickCount() % SAMPLE_TICKS != 0) {
            return;
        }
        for (var id : new ArrayList<>(SESSIONS.keySet())) {
            var player = event.getServer().getPlayerList().getPlayer(id);
            var session = SESSIONS.get(id);
            if (player == null) {
                SESSIONS.remove(id);
            } else if (!isAlive(session.anchor) || session.anchor.getLevel() != player.level()) {
                stop(player, false);
                player.displayClientMessage(Component.translatable("message.craftystoragebus.profiler.lost"), true);
            } else {
                sample(session, player, true);
            }
        }
        if (SESSIONS.isEmpty()) {
            TickManagerService.MONITORING_ENABLED = monitoringBefore;
            NetworkOverhead.enabled = false;
            NetworkOverhead.reset();
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            stop(player, false);
        }
    }

    @SubscribeEvent
    public static void onChangeDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            stop(player, true);
        }
    }

    /**
     * Total tick time so far (AE2's per-node statistics) of every ticking node of the grid in the given level.
     */
    public static Map<IGridNode, Long> snapshot(IGrid grid, @Nullable net.minecraft.world.level.Level level) {
        var tickManager = (TickManagerService) grid.getTickManager();
        var totals = new HashMap<IGridNode, Long>();
        for (var node : grid.getNodes()) {
            if (node.getService(IGridTickable.class) != null && (level == null || node.getLevel() == level)) {
                totals.put(node, tickManager.getOverallTime(node));
            }
        }
        return totals;
    }

    /**
     * Each node's tick time per server tick between two snapshots taken {@code elapsedTicks} apart.
     */
    public static ArrayList<ProfilerEntry> entries(Map<IGridNode, Long> now, Map<IGridNode, Long> before, long elapsedTicks) {
        var entries = new ArrayList<ProfilerEntry>();
        if (elapsedTicks <= 0) {
            return entries;
        }
        for (var e : now.entrySet()) {
            Long previous = before.get(e.getKey());
            if (previous == null || entries.size() >= MAX_ENTRIES) {
                continue;
            }
            var location = locate(e.getKey());
            if (location != null) {
                entries.add(new ProfilerEntry(location.pos(), location.side(), location.id(),
                        (float) ((e.getValue() - previous) / (double) elapsedTicks)));
            }
        }
        return entries;
    }

    /**
     * Each ticking node's tick time per server tick since the previous call (which stored its totals in
     * {@code lastTime}).
     */
    public static ArrayList<ProfilerEntry> collect(IGrid grid, Map<IGridNode, Long> lastTime, long elapsedTicks,
            @Nullable net.minecraft.world.level.Level level) {
        var now = snapshot(grid, level);
        var result = entries(now, lastTime, elapsedTicks);
        lastTime.clear();
        lastTime.putAll(now);
        return result;
    }

    private static void sample(Session session, ServerPlayer player, boolean send) {
        var grid = session.anchor.getGrid();
        long tick = player.server.getTickCount();
        session.window.addLast(new Snapshot(tick, snapshot(grid, player.level()), NetworkOverhead.snapshot(grid)));
        while (session.window.size() > WINDOW_SAMPLES + 1) {
            session.window.removeFirst();
        }
        if (send && session.window.size() >= 2) {
            var oldest = session.window.peekFirst();
            var latest = session.window.peekLast();
            long elapsed = latest.tick() - oldest.tick();
            var entries = entries(latest.totals(), oldest.totals(), elapsed);
            double nodeNanos = 0;
            for (var e : entries) {
                nodeNanos += e.nanosPerTick() * (double) elapsed;
            }
            var overhead = NetworkOverhead.perTick(latest.overhead(), oldest.overhead(), elapsed, nodeNanos);
            int nodes = count(grid);
            var cables = cachedCables(session, grid, player.level(), nodes, tick);
            ProfilerNetwork.sendTo(player, new ProfilerNetwork.ProfileUpdate(true, nodes, entries, overhead,
                    session.cablesSent ? null : cables));
            session.cablesSent = true;
        }
    }

    private static final int MAX_CABLE_SEGMENTS = 16384;

    /**
     * The session's cable lines, rebuilt only when the network changed: AE2 repathed it (layout counter), its node
     * count changed, it's a different network (merged/split), or as a fallback every 30 seconds.
     */
    private static long[] cachedCables(Session session, IGrid grid, net.minecraft.world.level.Level level,
            int nodeCount, long tick) {
        int generation = NetworkOverhead.layoutGeneration(grid);
        if (grid != session.cablesGrid || generation != session.cablesGeneration
                || nodeCount != session.cablesNodeCount || tick - session.cablesTick >= CABLE_REFRESH_TICKS) {
            session.cables = cables(grid, level);
            session.cablesGrid = grid;
            session.cablesGeneration = generation;
            session.cablesNodeCount = nodeCount;
            session.cablesTick = tick;
            session.cablesSent = false;
        }
        return session.cables;
    }

    /**
     * The network's cable runs as line segments between the centres of connected blocks: every in-world connection
     * that has a cable on at least one end. Returned as pairs of packed block positions.
     */
    public static long[] cables(IGrid grid, net.minecraft.world.level.Level level) {
        var segments = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (var node : grid.getNodes()) {
            if (node.getLevel() != level) {
                continue;
            }
            for (var connection : node.getConnections()) {
                if (connection.a() != node || !connection.isInWorld()) {
                    continue; // each connection once; skip wireless/internal ones
                }
                var other = connection.b();
                if (!isCable(node) && !isCable(other)) {
                    continue;
                }
                var a = position(node);
                var b = position(other);
                if (a != null && b != null && !a.equals(b)) {
                    segments.add(a.asLong());
                    segments.add(b.asLong());
                    if (segments.size() >= 2 * MAX_CABLE_SEGMENTS) {
                        return segments.toLongArray();
                    }
                }
            }
        }
        return segments.toLongArray();
    }

    private static boolean isCable(IGridNode node) {
        return node.getOwner() instanceof appeng.api.implementations.parts.ICablePart;
    }

    @Nullable
    private static BlockPos position(IGridNode node) {
        var owner = node.getOwner();
        if (owner instanceof AEBasePart part && part.getBlockEntity() != null) {
            return part.getBlockEntity().getBlockPos();
        }
        if (owner instanceof BlockEntity be) {
            return be.getBlockPos();
        }
        return null;
    }

    record Location(BlockPos pos, @Nullable Direction side, net.minecraft.resources.ResourceLocation id) {
    }

    @Nullable
    static Location locate(IGridNode node) {
        var owner = node.getOwner();
        if (owner instanceof AEBasePart part && part.getBlockEntity() != null) {
            return new Location(part.getBlockEntity().getBlockPos(), part.getSide(),
                    BuiltInRegistries.ITEM.getKey(part.getPartItem().asItem()));
        }
        if (owner instanceof BlockEntity be) {
            return new Location(be.getBlockPos(), null, BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()));
        }
        return null;
    }

    @Nullable
    public static IGridNode findNode(@Nullable BlockEntity be, Direction face, Vec3 hit) {
        if (be instanceof IPartHost host) {
            var selected = host.selectPartWorld(hit);
            if (selected.part != null && selected.part.getGridNode() != null) {
                return selected.part.getGridNode();
            }
            var cable = host.getPart(null);
            if (cable != null && cable.getGridNode() != null) {
                return cable.getGridNode();
            }
        }
        if (be instanceof IGridConnectedBlockEntity connected && connected.getMainNode().getNode() != null) {
            return connected.getMainNode().getNode();
        }
        if (be instanceof IInWorldGridNodeHost host) {
            var node = host.getGridNode(face);
            if (node != null) {
                return node;
            }
            for (var side : Direction.values()) {
                node = host.getGridNode(side);
                if (node != null) {
                    return node;
                }
            }
        }
        return null;
    }

    private static boolean isAlive(IGridNode node) {
        var owner = node.getOwner();
        if (owner instanceof AEBasePart part) {
            return part.getBlockEntity() != null && !part.getBlockEntity().isRemoved()
                    && part.getGridNode() == node;
        }
        if (owner instanceof BlockEntity be) {
            return !be.isRemoved();
        }
        return node.getGrid() != null;
    }

    private static int count(IGrid grid) {
        int n = 0;
        for (var ignored : grid.getNodes()) {
            n++;
        }
        return n;
    }
}
