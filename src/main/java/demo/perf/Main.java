package demo.perf;

import demo.perf.cpu.*;
import demo.perf.memory.*;
import demo.perf.thread.*;
import demo.perf.io.*;
import demo.perf.jvm.*;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

import java.io.File;
import java.nio.file.Path;
import java.util.*;

/**
 * JFR Performance Demo — entry point.
 *
 * QUICK START:
 *   # Build
 *   ./mvnw package -q
 *
 *   # Run a scenario (JFR recording auto-starts):
 *   java -jar target/perf-demo.jar cpu-hotspot
 *
 *   # Run with explicit JFR flags:
 *   java -XX:StartFlightRecording=filename=rec.jfr,settings=profile \
 *        -jar target/perf-demo.jar lock-contention
 *
 *   # Attach JFR to a running process:
 *   jcmd $(jcmd | grep perf-demo | cut -d' ' -f1) JFR.start \
 *        duration=30s filename=rec.jfr settings=profile
 *
 *   # Open recording:
 *   jmc rec.jfr                          # JDK Mission Control
 *   jfr print --events jdk.CPUSample rec.jfr  # CLI summary
 */
public class Main {

    private static final List<Scenario> SCENARIOS = List.of(
        // CPU
        new CpuHotspot(),
        new InefficientSort(),
        new RegexAbuse(),
        new StringConcatLoop(),
        // Memory / GC
        new MemoryLeak(),
        new AllocationStorm(),
        new HumongousAlloc(),
        new GcPressure(),
        // Threading
        new LockContention(),
        new Deadlock(),
        new ThreadStarvation(),
        new FalseSharing(),
        // I/O
        new UnbufferedIo(),
        // JVM Internals
        new ExceptionFlow(),
        new Deoptimization(),
        new ClassLoaderLeak()
    );

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            printMenu();
            return;
        }

        String name = args[0].toLowerCase();

        if (name.equals("all")) {
            for (Scenario s : SCENARIOS) {
                System.out.println("\n" + "=".repeat(60));
                runScenario(s);
            }
            return;
        }

        Scenario found = SCENARIOS.stream()
            .filter(s -> s.name().equals(name))
            .findFirst()
            .orElse(null);

        if (found == null) {
            System.err.println("Unknown scenario: " + name);
            printMenu();
            System.exit(1);
        }

        runScenario(found);
    }

    private static void runScenario(Scenario s) throws Exception {
        System.out.println("=== " + s.name() + " ===");
        System.out.println("Description: " + s.description());
        System.out.println();

        // Start an in-process JFR recording if one isn't already active
        boolean startedRecording = false;
        Recording recording = null;
        try {
            recording = new Recording();
            recording.enable("jdk.CPUSample").withPeriod(java.time.Duration.ofMillis(20));
            recording.enable("jdk.ObjectAllocationInNewTLAB");
            recording.enable("jdk.ObjectAllocationOutsideTLAB");
            recording.enable("jdk.GCHeapSummary");
            recording.enable("jdk.GarbageCollection");
            recording.enable("jdk.JavaMonitorEnter").withThreshold(java.time.Duration.ofMillis(1));
            recording.enable("jdk.ThreadSleep");
            recording.enable("jdk.FileRead");
            recording.enable("jdk.FileWrite");
            recording.enable("jdk.ExceptionStatistics");
            recording.enable("jdk.Deoptimization");
            recording.enable("jdk.ClassLoad");
            recording.start();
            startedRecording = true;
        } catch (Exception e) {
            System.out.println("[JFR] Could not start in-process recording: " + e.getMessage());
            System.out.println("[JFR] Use -XX:StartFlightRecording=... on the command line instead.");
        }

        long wallStart = System.currentTimeMillis();
        try {
            s.run();
        } finally {
            long elapsed = System.currentTimeMillis() - wallStart;
            System.out.printf("%n[%s] Wall time: %d ms%n", s.name(), elapsed);

            if (startedRecording && recording != null) {
                Path outFile = Path.of(s.name() + ".jfr");
                recording.dump(outFile);
                recording.stop();
                recording.close();
                System.out.println("[JFR] Recording saved: " + outFile.toAbsolutePath());
                System.out.println("[JFR] Open with: jmc " + outFile);
                System.out.println("[JFR] Or CLI:    jfr summary " + outFile);
            }

            System.out.println();
            System.out.println("--- JFR Hint ---");
            System.out.println(s.jfrHint());
        }
    }

    private static void printMenu() {
        System.out.println("""
            ╔══════════════════════════════════════════════════════════════╗
            ║           JFR Performance Demo — Scenario Runner            ║
            ╚══════════════════════════════════════════════════════════════╝

            Usage:
              java -jar target/perf-demo.jar <scenario-name>
              java -jar target/perf-demo.jar all

            Recommended JVM flags for full JFR coverage:
              java -Xmx512m \\
                   -XX:+UseG1GC \\
                   -XX:StartFlightRecording=filename=rec.jfr,settings=profile \\
                   -jar target/perf-demo.jar <scenario>

            Available scenarios:
            """);

        String[] categories = {"CPU", "Memory/GC", "Threading", "I/O", "JVM Internals"};
        int[] counts = {4, 4, 4, 1, 3};
        int idx = 0;
        int cat = 0;

        for (Scenario s : SCENARIOS) {
            if (idx == 0 || idx == 4 || idx == 8 || idx == 12 || idx == 13) {
                System.out.println("  ── " + categories[cat++] + " ──");
            }
            System.out.printf("  %-22s %s%n", s.name(), s.description());
            idx++;
        }
        System.out.println();
        System.out.println("See GUIDE.md for the full profiling walkthrough.");
    }
}
