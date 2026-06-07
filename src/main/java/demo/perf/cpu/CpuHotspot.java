package demo.perf.cpu;

import demo.perf.Scenario;

/**
 * Scenario: CPU Hotspot — one method burning 100% CPU.
 *
 * JFR view: Method Profiling → Hot Methods
 * Look for: computeHash() appearing in 80%+ of samples.
 *
 * Fix: replace naive hash loop with MessageDigest (hardware-accelerated).
 */
public class CpuHotspot implements Scenario {

    @Override public String name() { return "cpu-hotspot"; }

    @Override public String description() {
        return "Tight loop with naive hashing — one method eats all CPU";
    }

    @Override public String jfrHint() {
        return """
            JFR → Method Profiling (Flame Graph or Hot Methods tab).
            computeHash() will dominate. Note: it appears without any I/O or locks,
            meaning the bottleneck is pure CPU, not waiting.
            Fix: pre-compute or use MessageDigest (hardware CRC/SHA instruction).
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[cpu-hotspot] Burning CPU for 20 seconds...");
        long deadline = System.currentTimeMillis() + 20_000;
        long sink = 0;
        while (System.currentTimeMillis() < deadline) {
            sink += computeHash("user:session:" + sink);
        }
        System.out.println("[cpu-hotspot] done, sink=" + sink);
    }

    // Deliberately slow: XOR over every char, 1000 rounds
    private long computeHash(String input) {
        long h = 0xcafebabe_deadbeefL;
        for (int round = 0; round < 1_000; round++) {
            for (int i = 0; i < input.length(); i++) {
                h ^= (long) input.charAt(i) << (i % 56);
                h = Long.rotateLeft(h, 13) * 6364136223846793005L + 1442695040888963407L;
            }
        }
        return h;
    }
}
