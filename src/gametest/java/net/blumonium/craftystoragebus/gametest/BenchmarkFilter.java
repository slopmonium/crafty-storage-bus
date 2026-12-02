package net.blumonium.craftystoragebus.gametest;

/**
 * Selects optional benchmark groups: -Dcraftystoragebus.benchmarks=all (default), none, or a comma-separated list of
 * groups (network, storage, systems). Required tests always run.
 */
final class BenchmarkFilter {
    private BenchmarkFilter() {
    }

    static boolean enabled(String group) {
        var value = System.getProperty("craftystoragebus.benchmarks", "all");
        return value.equals("all") || java.util.Arrays.asList(value.split(",")).contains(group);
    }
}
