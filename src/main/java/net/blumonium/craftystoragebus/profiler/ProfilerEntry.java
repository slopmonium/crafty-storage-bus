package net.blumonium.craftystoragebus.profiler;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

/**
 * One ticking AE2 grid node: where it is (block, plus the side for cable bus parts), what it is, and how much tick time
 * it used per server tick during the last sample window.
 */
public record ProfilerEntry(BlockPos pos, @Nullable Direction side, ResourceLocation id, float nanosPerTick) {
    void write(FriendlyByteBuf buf) {
        buf.writeLong(pos.asLong());
        buf.writeByte(side == null ? -1 : side.get3DDataValue());
        buf.writeResourceLocation(id);
        buf.writeFloat(nanosPerTick);
    }

    static ProfilerEntry read(FriendlyByteBuf buf) {
        var pos = BlockPos.of(buf.readLong());
        int side = buf.readByte();
        return new ProfilerEntry(pos, side < 0 ? null : Direction.from3DDataValue(side), buf.readResourceLocation(),
                buf.readFloat());
    }
}
