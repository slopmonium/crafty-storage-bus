package net.blumonium.craftystoragebus.gametest;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;

/**
 * Benchmark timing, per server tick:
 * <ul>
 * <li><b>server tick</b>: the whole tick, start to end;</li>
 * <li><b>AE2 grid update</b>: time spent in the normal-priority tick event handlers, which is where AE2 runs all of
 * its per-tick grid work (node ticks for buses/assemblers/providers, network storage, crafting CPUs, crafting
 * calculations). Measured by bracketing those handlers with highest- and lowest-priority listeners on the server and
 * level tick events, both phases. (Other mods' handlers on these events would be counted too; in these tests only AE2
 * does real work there.)</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = CraftyStorageBusMod.MOD_ID)
public final class TickTimer {
    private static long tickStart;
    private static long bracketStart;
    private static long handlerNanos;
    private static List<long[]> recording;

    private TickTimer() {
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void serverFirst(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            tickStart = System.nanoTime();
            handlerNanos = 0;
        }
        bracketStart = System.nanoTime();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void serverLast(TickEvent.ServerTickEvent event) {
        long now = System.nanoTime();
        handlerNanos += now - bracketStart;
        if (event.phase == TickEvent.Phase.END && recording != null) {
            recording.add(new long[] { now - tickStart, handlerNanos });
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void levelFirst(TickEvent.LevelTickEvent event) {
        if (event.level instanceof ServerLevel) {
            bracketStart = System.nanoTime();
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void levelLast(TickEvent.LevelTickEvent event) {
        if (event.level instanceof ServerLevel) {
            handlerNanos += System.nanoTime() - bracketStart;
        }
    }

    static void start() {
        recording = new ArrayList<>();
    }

    static Stats stop() {
        var samples = recording;
        recording = null;
        return Stats.of(samples);
    }

    record Stats(int ticks, double meanMs, double medianMs, double p95Ms, double aeMeanMs, double aeMedianMs,
            double aeP95Ms) {
        static Stats of(List<long[]> samples) {
            var whole = samples.stream().mapToLong(s -> s[0]).sorted().toArray();
            var ae = samples.stream().mapToLong(s -> s[1]).sorted().toArray();
            return new Stats(whole.length, mean(whole), pct(whole, 0.5), pct(whole, 0.95), mean(ae), pct(ae, 0.5),
                    pct(ae, 0.95));
        }

        private static double mean(long[] values) {
            double sum = 0;
            for (long v : values) {
                sum += v;
            }
            return sum / Math.max(1, values.length) / 1e6;
        }

        private static double pct(long[] sorted, double p) {
            return sorted[Math.min(sorted.length - 1, (int) (sorted.length * p))] / 1e6;
        }

        @Override
        public String toString() {
            return String.format("server tick %.3f / %.3f / %.3f ms, AE2 grid update %.3f / %.3f / %.3f ms "
                    + "(mean / median / p95, %d ticks)", meanMs, medianMs, p95Ms, aeMeanMs, aeMedianMs, aeP95Ms, ticks);
        }
    }
}
