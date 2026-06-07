package demo.perf.io;

import demo.perf.Scenario;
import java.io.*;
import java.nio.file.*;

/**
 * Scenario: Reading a file byte-by-byte (no buffering) vs BufferedInputStream.
 * Each read() call on an unbuffered FileInputStream makes a syscall.
 * For a 1 MB file: 1,048,576 syscalls vs ~256 syscalls with 4KB buffer.
 *
 * JFR view: jdk.FileRead events — unbuffered version shows thousands of tiny
 *           read events (each 1 byte). Buffered version shows ~256 reads of 4096 bytes.
 *           Total time in jdk.FileRead for unbuffered >> buffered.
 *
 * Fix: always wrap FileInputStream in BufferedInputStream (or use Files.readAllBytes,
 *      NIO FileChannel, or Files.newBufferedReader).
 */
public class UnbufferedIo implements Scenario {

    private static final int FILE_SIZE = 1024 * 1024; // 1 MB
    private Path tempFile;

    @Override public String name() { return "unbuffered-io"; }

    @Override public String description() {
        return "Reads 1 MB file byte-by-byte (no buffer) vs BufferedInputStream";
    }

    @Override public String jfrHint() {
        return """
            JFR → File I/O Events (jdk.FileRead):
            BAD:  ~1,000,000 events, each size=1 byte, total duration >> 1s.
            GOOD: ~256 events, each size=4096 bytes, total duration < 50ms.
            Sorting events by duration and looking at the stack trace will point
            directly to UnbufferedIo.readUnbuffered() as the culprit.
            In production: look for FileRead events with bytes_read=1 in the stack.
            """;
    }

    @Override public void run() throws Exception {
        tempFile = createTempFile();
        try {
            System.out.println("[unbuffered-io] BAD: reading 1MB byte by byte...");
            long bad = readUnbuffered(tempFile);

            System.out.println("[unbuffered-io] GOOD: reading 1MB with BufferedInputStream...");
            long good = readBuffered(tempFile);

            System.out.printf("[unbuffered-io] unbuffered=%dms  buffered=%dms  speedup=%.0fx%n",
                bad, good, (double) bad / Math.max(good, 1));
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    private long readUnbuffered(Path path) throws Exception {
        long start = System.currentTimeMillis();
        long sum = 0;
        try (FileInputStream fis = new FileInputStream(path.toFile())) {
            int b;
            while ((b = fis.read()) != -1) { // one syscall per byte
                sum += b;
            }
        }
        System.out.println("[unbuffered-io]   sum=" + sum + " in " + (System.currentTimeMillis() - start) + "ms");
        return System.currentTimeMillis() - start;
    }

    private long readBuffered(Path path) throws Exception {
        long start = System.currentTimeMillis();
        long sum = 0;
        try (BufferedInputStream bis = new BufferedInputStream(new FileInputStream(path.toFile()), 8192)) {
            int b;
            while ((b = bis.read()) != -1) { // reads 8KB at a time, serves from buffer
                sum += b;
            }
        }
        System.out.println("[unbuffered-io]   sum=" + sum + " in " + (System.currentTimeMillis() - start) + "ms");
        return System.currentTimeMillis() - start;
    }

    private Path createTempFile() throws Exception {
        Path f = Files.createTempFile("jfr-demo-", ".bin");
        byte[] data = new byte[FILE_SIZE];
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        Files.write(f, data);
        return f;
    }
}
