package demo.perf;

public interface Scenario {
    String name();
    String description();
    String jfrHint();
    void run() throws Exception;
}
