package net.blumonium.craftystoragebus.extraction;

import java.util.Set;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Picks a {@link FastExtractor} for the block a Crafty Storage Bus is attached to. Only storage mods where it was
 * measured to help are handled; everything else keeps AE2's normal path. Detection is by block entity namespace, so
 * no storage mod is required (or even referenced) at compile time or runtime.
 */
public final class FastExtraction {
    public enum Mode {
        /** Normal operation: the slot cache for the storage mods listed in {@link #SLOT_CACHE_NAMESPACES}. */
        AUTO,
        /** Always AE2's generic path (benchmark baseline). */
        AE2_ONLY
    }

    /**
     * Storage mods whose controllers measurably benefit from the slot cache (see the README's benchmark).
     */
    private static final Set<String> SLOT_CACHE_NAMESPACES = Set.of("functionalstorage", "sophisticatedstorage");

    /**
     * Benchmark/test hook. Always {@link Mode#AUTO} in normal play.
     */
    public static volatile Mode mode = Mode.AUTO;

    private FastExtraction() {
    }

    @Nullable
    public static FastExtractor forTarget(@Nullable BlockEntity target, Direction side) {
        if (target == null || mode == Mode.AE2_ONLY) {
            return null;
        }
        var typeId = ForgeRegistries.BLOCK_ENTITY_TYPES.getKey(target.getType());
        if (typeId == null || !SLOT_CACHE_NAMESPACES.contains(typeId.getNamespace())) {
            return null;
        }
        return target.getCapability(ForgeCapabilities.ITEM_HANDLER, side)
                .resolve()
                .map(handler -> (FastExtractor) new SlotHintExtractor(target, handler))
                .orElse(null);
    }
}
