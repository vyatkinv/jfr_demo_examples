package demo.perf.cpu;

import demo.perf.Scenario;
import java.util.regex.Pattern;

/**
 * Scenario: Pattern.compile() called inside a hot loop.
 *
 * JFR view: Method Profiling
 * Look for: Pattern.compile() and Pattern.<clinit> (class init for Pattern internals)
 *           eating significant CPU even though the regex itself is trivial.
 *
 * Fix: hoist Pattern.compile() out of the loop (static final field).
 *      The compiled Pattern is thread-safe and reusable.
 */
public class RegexAbuse implements Scenario {

    private static final int ITERATIONS = 500_000;

    // FIX (comment out the bad version and use this):
    // private static final Pattern EMAIL = Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");

    @Override public String name() { return "regex-abuse"; }

    @Override public String description() {
        return "Pattern.compile() called inside loop " + ITERATIONS + " times";
    }

    @Override public String jfrHint() {
        return """
            JFR → Method Profiling.
            You'll see Pattern.compile() and sun.misc.Unsafe calls from regex internals
            eating 30-50% of samples. The actual matching logic is dwarfed by compilation.
            Fix: static final Pattern field. Re-profile — regex cost drops to noise.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[regex-abuse] Validating " + ITERATIONS + " emails (bad: compile in loop)...");
        String[] emails = {
            "user@example.com", "bad-email", "admin@corp.org",
            "no-at-sign.com", "valid+tag@sub.domain.io"
        };
        int valid = 0;
        long start = System.currentTimeMillis();
        for (int i = 0; i < ITERATIONS; i++) {
            // BAD: compiles the regex on every iteration
            Pattern pattern = Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");
            if (pattern.matcher(emails[i % emails.length]).matches()) valid++;
        }
        System.out.println("[regex-abuse] valid=" + valid + " in " + (System.currentTimeMillis() - start) + "ms");
    }
}
