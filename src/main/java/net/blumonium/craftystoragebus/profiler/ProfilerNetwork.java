package net.blumonium.craftystoragebus.profiler;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;

/**
 * Packets of the AE2 network profiler.
 */
public final class ProfilerNetwork {
    private static final String VERSION = "1";
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(CraftyStorageBusMod.id("main"),
            () -> VERSION, VERSION::equals, VERSION::equals);

    private ProfilerNetwork() {
    }

    public static void register() {
        CHANNEL.messageBuilder(ToggleRequest.class, 0, NetworkDirection.PLAY_TO_SERVER)
                .encoder(ToggleRequest::write).decoder(ToggleRequest::read)
                .consumerMainThread(ToggleRequest::handle).add();
        CHANNEL.messageBuilder(ProfileUpdate.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(ProfileUpdate::write).decoder(ProfileUpdate::read)
                .consumerMainThread(ProfileUpdate::handle).add();
    }

    public static void sendToServer(ToggleRequest request) {
        CHANNEL.sendToServer(request);
    }

    static void sendTo(ServerPlayer player, ProfileUpdate update) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), update);
    }

    /**
     * Client -> server: start profiling the network of the targeted block/part, or stop.
     */
    public record ToggleRequest(boolean start, BlockPos pos, Direction face, Vec3 hit) {
        public static ToggleRequest stop() {
            return new ToggleRequest(false, BlockPos.ZERO, Direction.UP, Vec3.ZERO);
        }

        void write(FriendlyByteBuf buf) {
            buf.writeBoolean(start);
            buf.writeBlockPos(pos);
            buf.writeEnum(face);
            buf.writeDouble(hit.x);
            buf.writeDouble(hit.y);
            buf.writeDouble(hit.z);
        }

        static ToggleRequest read(FriendlyByteBuf buf) {
            return new ToggleRequest(buf.readBoolean(), buf.readBlockPos(), buf.readEnum(Direction.class),
                    new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()));
        }

        void handle(Supplier<NetworkEvent.Context> context) {
            var player = context.get().getSender();
            if (player != null) {
                if (start) {
                    NetworkProfiler.start(player, pos, face, hit);
                } else {
                    NetworkProfiler.stop(player, true);
                }
            }
            context.get().setPacketHandled(true);
        }
    }

    /**
     * Server -> client: the latest per-node tick times of the profiled network, its overhead (nanoseconds per tick per
     * {@link NetworkOverhead.Phase}, then AE2's server-wide block setup), and its cable connections (pairs of packed
     * block positions; null = unchanged since the last update, so the client keeps what it has), or "stopped".
     */
    public record ProfileUpdate(boolean active, int gridNodes, List<ProfilerEntry> entries, float[] overhead,
            @org.jetbrains.annotations.Nullable long[] cables) {
        public static ProfileUpdate stopped() {
            return new ProfileUpdate(false, 0, List.of(), new float[NetworkOverhead.PHASES + 1], new long[0]);
        }

        void write(FriendlyByteBuf buf) {
            buf.writeBoolean(active);
            buf.writeVarInt(gridNodes);
            buf.writeVarInt(entries.size());
            for (var entry : entries) {
                entry.write(buf);
            }
            buf.writeVarInt(overhead.length);
            for (float value : overhead) {
                buf.writeFloat(value);
            }
            buf.writeBoolean(cables != null);
            if (cables != null) {
                buf.writeLongArray(cables);
            }
        }

        static ProfileUpdate read(FriendlyByteBuf buf) {
            boolean active = buf.readBoolean();
            int gridNodes = buf.readVarInt();
            int count = buf.readVarInt();
            var entries = new ArrayList<ProfilerEntry>(count);
            for (int i = 0; i < count; i++) {
                entries.add(ProfilerEntry.read(buf));
            }
            var overhead = new float[buf.readVarInt()];
            for (int i = 0; i < overhead.length; i++) {
                overhead[i] = buf.readFloat();
            }
            return new ProfileUpdate(active, gridNodes, entries, overhead,
                    buf.readBoolean() ? buf.readLongArray() : null);
        }

        void handle(Supplier<NetworkEvent.Context> context) {
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> net.blumonium.craftystoragebus.client.ProfilerClient.receive(this));
            context.get().setPacketHandled(true);
        }
    }
}
