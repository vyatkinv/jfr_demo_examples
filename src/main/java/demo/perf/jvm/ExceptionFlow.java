package demo.perf.jvm;

import demo.perf.Scenario;

/**
 * Scenario: Using exceptions for normal control flow (e.g., parsing, validation).
 * Throwing an exception captures a full stack trace — expensive!
 * JIT cannot optimize through exception paths as aggressively.
 *
 * JFR view: jdk.ExceptionStatistics — shows exceptions/second rate.
 *           jdk.ExceptionThrow — each throw event with stack trace and type.
 *           Method Profiling: Throwable.fillInStackTrace() appears in hot methods.
 *
 * Fix: use explicit return codes, Optional, or parse-then-validate pattern
 *      instead of try/catch for expected cases.
 *
 * Note: if you throw the SAME exception object repeatedly (pre-allocated),
 *       JVM may suppress stack trace (OSR or -XX:-OmitStackTraceInFastThrow).
 *       This scenario forces new exception each time.
 */
public class ExceptionFlow implements Scenario {

    private static final int ITERATIONS = 1_000_000;

    @Override public String name() { return "exception-flow"; }

    @Override public String description() {
        return "Throws NumberFormatException " + ITERATIONS + "× for non-numeric input validation";
    }

    @Override public String jfrHint() {
        return """
            JFR → Exceptions (jdk.ExceptionStatistics or jdk.ExceptionThrow):
            You'll see 1,000,000+ NumberFormatException events in ~5 seconds.
            Method Profiling: Throwable.fillInStackTrace() will be prominent.
            Compare exception-based parsing vs regex/manual check: 10-50x speedup.
            Tip: -XX:+UnlockDiagnosticVMOptions -XX:+TraceExceptions will log to stdout.
            Real production sign: exception rate > 1000/sec in any steady-state flow.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[exception-flow] Parsing with exceptions: " + ITERATIONS + " iterations...");
        String[] inputs = {"123", "abc", "456", "xyz", "789", "bad!", "0", "nope"};
        long validSum = 0;
        long start = System.currentTimeMillis();

        for (int i = 0; i < ITERATIONS; i++) {
            String input = inputs[i % inputs.length];
            validSum += parseIntBad(input);
        }

        long elapsed = System.currentTimeMillis() - start;
        System.out.printf("[exception-flow] sum=%d in %dms%n", validSum, elapsed);

        System.out.println("[exception-flow] Same work with explicit check...");
        validSum = 0;
        start = System.currentTimeMillis();
        for (int i = 0; i < ITERATIONS; i++) {
            String input = inputs[i % inputs.length];
            validSum += parseIntGood(input);
        }
        elapsed = System.currentTimeMillis() - start;
        System.out.printf("[exception-flow] sum=%d in %dms (good version)%n", validSum, elapsed);
    }

    // BAD: exception for expected case
    private long parseIntBad(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0; // expected for non-numeric
        }
    }

    // GOOD: check first, parse only when valid
    private long parseIntGood(String s) {
        if (s == null || s.isEmpty()) return 0;
        for (int i = (s.charAt(0) == '-') ? 1 : 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') return 0;
        }
        return Integer.parseInt(s);
    }
}
