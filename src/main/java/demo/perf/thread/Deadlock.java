package demo.perf.thread;

import demo.perf.Scenario;
import java.util.concurrent.*;

/**
 * Scenario: Classic A→B / B→A deadlock.
 * Thread-1 locks A then tries to lock B.
 * Thread-2 locks B then tries to lock A.
 * Both block forever.
 *
 * JFR view: jdk.JavaMonitorEnter events with infinite duration.
 *           Thread Activity: two threads frozen in BLOCKED state.
 *           JFR → Deadlock Detection: JFR may explicitly report the deadlock cycle.
 *
 * Also detectable with: jcmd <pid> Thread.print (shows "Found deadlock").
 *
 * Fix: always acquire locks in a consistent global order (alphabetical, by ID, etc.)
 */
public class Deadlock implements Scenario {

    private static final Object LOCK_A = new Object();
    private static final Object LOCK_B = new Object();

    @Override public String name() { return "deadlock"; }

    @Override public String description() {
        return "Two threads deadlock: T1 holds A→wants B, T2 holds B→wants A";
    }

    @Override public String jfrHint() {
        return """
            JFR → Thread Activity: two threads freeze (no transitions after lock).
            JFR → jdk.JavaMonitorEnter: two events with unbounded duration.
            JVM will also log "Found one Java-level deadlock" to stderr.
            Alternatively: jcmd <pid> Thread.print | grep -A 20 "deadlock"
            Fix: lock A before B in BOTH threads (consistent ordering).
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[deadlock] Starting deadlock scenario (will hang for 10s then timeout)...");
        CountDownLatch latch = new CountDownLatch(2);
        CountDownLatch deadlockReady = new CountDownLatch(2);

        Thread t1 = new Thread(() -> {
            synchronized (LOCK_A) {
                latch.countDown();
                try { deadlockReady.await(); } catch (InterruptedException e) { return; }
                System.out.println("[deadlock] T1 holds A, waiting for B...");
                synchronized (LOCK_B) {
                    System.out.println("[deadlock] T1 got B (unreachable)");
                }
            }
        }, "Deadlock-T1");

        Thread t2 = new Thread(() -> {
            synchronized (LOCK_B) {
                latch.countDown();
                try { deadlockReady.await(); } catch (InterruptedException e) { return; }
                System.out.println("[deadlock] T2 holds B, waiting for A...");
                synchronized (LOCK_A) {
                    System.out.println("[deadlock] T2 got A (unreachable)");
                }
            }
        }, "Deadlock-T2");

        t1.start();
        t2.start();
        latch.await();
        deadlockReady.countDown();
        deadlockReady.countDown();

        // Wait 10s to observe in JFR, then interrupt
        Thread.sleep(10_000);
        t1.interrupt();
        t2.interrupt();
        t1.join(2000);
        t2.join(2000);
        System.out.println("[deadlock] Threads interrupted (in production you never get here)");
    }
}
