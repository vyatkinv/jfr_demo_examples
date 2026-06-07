package demo.perf.cpu;

import demo.perf.Scenario;

/**
 * Scenario: String += in a loop creates a new String object every iteration.
 * For N iterations this is O(n²) in both time and allocation.
 *
 * JFR view: Method Profiling + Allocation Profiling (TLAB)
 * Look for: String.concat / AbstractStringBuilder.append flooding allocation events.
 *           Each += copies the entire accumulated string.
 *
 * Fix: StringBuilder.append() — O(n) total.
 */
public class StringConcatLoop implements Scenario {

    private static final int N = 50_000;

    @Override public String name() { return "string-concat"; }

    @Override public String description() {
        return "String += in a loop (" + N + " iterations) — O(n²) allocation";
    }

    @Override public String jfrHint() {
        return """
            JFR → Allocation Profiling (jdk.ObjectAllocationInNewTLAB).
            String[] and char[] objects will dominate allocations.
            The allocation rate graph will show a constant upward slope (each
            string gets longer, each copy is bigger). Total allocated: ~1.25 GB.
            Fix: StringBuilder — allocation rate drops 99%, time from ~5s to <50ms.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[string-concat] Building string with += over " + N + " iterations...");
        long start = System.currentTimeMillis();

        // BAD: each += allocates a new String of growing length
        String result = "";
        for (int i = 0; i < N; i++) {
            result += "item" + i + ",";  // O(n) copy each time → O(n²) total
        }

        long elapsed = System.currentTimeMillis() - start;
        System.out.println("[string-concat] result length=" + result.length() + " in " + elapsed + "ms");
    }
}
