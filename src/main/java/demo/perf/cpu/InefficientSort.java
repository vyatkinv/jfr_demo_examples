package demo.perf.cpu;

import demo.perf.Scenario;
import java.util.Random;

/**
 * Scenario: O(n²) bubble sort called repeatedly instead of Arrays.sort (O(n log n)).
 *
 * JFR view: Method Profiling → Hot Methods
 * Look for: bubbleSort() + swap inside it consuming nearly all samples.
 *           The call count ratio bubbleSort/run reveals the wasted work.
 *
 * Fix: replace with Arrays.sort() — same result, 100x faster for n=5000.
 */
public class InefficientSort implements Scenario {

    private static final int N = 5_000;
    private static final int ITERATIONS = 200;

    @Override public String name() { return "inefficient-sort"; }

    @Override public String description() {
        return "Bubble sort O(n²) called 200× on array of 5000 elements";
    }

    @Override public String jfrHint() {
        return """
            JFR → Method Profiling.
            bubbleSort() will be top method. Notice the loop inside it
            (inner swap) appears almost as often — classic O(n²) signature.
            Replace with Arrays.sort() and re-profile: both methods vanish.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[inefficient-sort] Sorting " + N + " elements × " + ITERATIONS + " iterations...");
        Random rng = new Random(42);
        int[] data = new int[N];

        long start = System.currentTimeMillis();
        for (int i = 0; i < ITERATIONS; i++) {
            for (int j = 0; j < N; j++) data[j] = rng.nextInt();
            bubbleSort(data);
        }
        System.out.println("[inefficient-sort] done in " + (System.currentTimeMillis() - start) + "ms");
    }

    private void bubbleSort(int[] arr) {
        int n = arr.length;
        for (int i = 0; i < n - 1; i++) {
            for (int j = 0; j < n - i - 1; j++) {
                if (arr[j] > arr[j + 1]) {
                    int tmp = arr[j];
                    arr[j] = arr[j + 1];
                    arr[j + 1] = tmp;
                }
            }
        }
    }
}
