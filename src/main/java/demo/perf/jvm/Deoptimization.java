package demo.perf.jvm;

import demo.perf.Scenario;

/**
 * Scenario: "Type pollution" — a method called with objects of many different
 * concrete types prevents the JIT compiler from inlining virtual dispatch.
 * The JIT deoptimizes the compiled code ("bimorphic → megamorphic callsite").
 *
 * JFR view: jdk.Deoptimization events — each shows the method, reason, and action.
 *           jdk.Compilation events — recompilation after deoptimization.
 *           Method Profiling: the polymorphic method appears hot due to missed inlining.
 *
 * Fix: keep callsites monomorphic (one concrete type per callsite), or use
 *      sealed interfaces/final classes to help the JIT.
 */
public class Deoptimization implements Scenario {

    interface Processor { long process(long value); }

    static final class FastA  implements Processor { public long process(long v) { return v * 31 + 17; } }
    static final class FastB  implements Processor { public long process(long v) { return v ^ (v >>> 17); } }
    static final class FastC  implements Processor { public long process(long v) { return Long.reverse(v) + v; } }
    static final class FastD  implements Processor { public long process(long v) { return v * v + v; } }
    static final class FastE  implements Processor { public long process(long v) { return ~v * 1000003; } }

    private static final long ITERATIONS = 100_000_000L;

    @Override public String name() { return "deoptimization"; }

    @Override public String description() {
        return "Megamorphic callsite (5 types) prevents JIT inlining — deoptimization events";
    }

    @Override public String jfrHint() {
        return """
            JFR → Compiler Events (jdk.Compilation + jdk.Deoptimization):
            Watch for Deoptimization events with reason="class_check" or "bimorphic".
            After deoptimization, the JIT recompiles without inlining → slower.
            Compare monomorphic (only FastA) vs megamorphic (5 types) run times.
            The megamorphic run will be noticeably slower despite identical arithmetic.
            JFR → Method Profiling: processValue() will be hotter in megamorphic run.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[deoptimization] Monomorphic callsite (1 type, JIT inlines)...");
        Processor[] mono = { new FastA() };
        long monoTime = benchmark(mono);

        System.out.println("[deoptimization] Megamorphic callsite (5 types, JIT can't inline)...");
        Processor[] mega = { new FastA(), new FastB(), new FastC(), new FastD(), new FastE() };
        long megaTime = benchmark(mega);

        System.out.printf("[deoptimization] mono=%dms  mega=%dms  overhead=%.1fx%n",
            monoTime, megaTime, (double) megaTime / monoTime);
    }

    private long benchmark(Processor[] procs) throws Exception {
        // Warm up first to trigger compilation
        long sink = 0;
        for (int w = 0; w < 10_000; w++) sink += processValue(procs[w % procs.length], w);

        long start = System.currentTimeMillis();
        for (long i = 0; i < ITERATIONS; i++) {
            sink += processValue(procs[(int)(i % procs.length)], i);
        }
        long elapsed = System.currentTimeMillis() - start;
        System.out.println("  sink=" + sink + " in " + elapsed + "ms");
        return elapsed;
    }

    private long processValue(Processor p, long v) {
        return p.process(v); // JIT inlines when monomorphic, can't when megamorphic
    }
}
