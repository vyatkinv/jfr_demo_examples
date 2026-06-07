package demo.perf.jvm;

import demo.perf.Scenario;
import java.io.*;
import java.net.*;
import java.nio.file.*;

/**
 * Scenario: Creating new URLClassLoader instances without closing them.
 * Each ClassLoader keeps a reference to loaded classes AND their static fields.
 * The ClassLoader itself (and all its classes) can only be GCd when no live
 * references remain — if a static field holds a reference back, it never dies.
 * This is the #1 cause of "PermGen/Metaspace out of memory" in servlet containers.
 *
 * JFR view: jdk.ClassLoad events — Metaspace usage grows monotonically.
 *           jdk.MetaspaceSummary: used space grows even after GC.
 *           jdk.GCHeapSummary: heap might be fine while Metaspace fills up.
 *
 * Fix: close URLClassLoader (it implements Closeable since Java 7).
 *      Use OSGi or custom ClassLoader with explicit unload protocol.
 */
public class ClassLoaderLeak implements Scenario {

    @Override public String name() { return "classloader-leak"; }

    @Override public String description() {
        return "Creates URLClassLoaders without closing — Metaspace grows";
    }

    @Override public String jfrHint() {
        return """
            JFR → Memory: switch to "Metaspace" tab (not Heap).
            Metaspace will grow steadily. Heap may remain stable (classes are not heap).
            JFR → Class Loading (jdk.ClassLoad): each iteration loads the same class
            from a different ClassLoader — you'll see duplicate class-load events.
            Run with: -XX:MaxMetaspaceSize=64m to see OutOfMemoryError: Metaspace faster.
            Fix: try-with-resources on URLClassLoader. Watch Metaspace stabilize.
            """;
    }

    @Override public void run() throws Exception {
        Path jarDir = createMiniJar();
        System.out.println("[classloader-leak] Creating 500 unclosed ClassLoaders...");
        System.out.println("[classloader-leak] Run with -XX:MaxMetaspaceSize=64m to see OOM.");

        // Keep strong references to prevent GC — simulates a registration map that grows
        URLClassLoader[] leaked = new URLClassLoader[500];

        for (int i = 0; i < 500; i++) {
            URL[] urls = { jarDir.toUri().toURL() };
            URLClassLoader cl = new URLClassLoader(urls, null); // BAD: not closed
            cl.loadClass("demo.perf.jvm.ClassLoaderLeak$Payload");
            leaked[i] = cl; // BAD: strong reference → can never be GCd

            if (i % 50 == 0) {
                System.out.printf("[classloader-leak] created %d ClassLoaders%n", i + 1);
                Thread.sleep(100);
            }
        }
        System.out.println("[classloader-leak] Done. Close ClassLoaders to release Metaspace.");
        for (URLClassLoader cl : leaked) cl.close(); // too late — damage done
        Files.deleteIfExists(jarDir.resolve("demo/perf/jvm/ClassLoaderLeak$Payload.class"));
        deleteDir(jarDir);
    }

    // Payload class to load — must be in a real class file
    public static class Payload {
        static final long[] DATA = new long[1024]; // 8 KB of static data per ClassLoader
    }

    private Path createMiniJar() throws Exception {
        // Write our own class file as a temp "jar directory" (directory URL classloader)
        Path dir = Files.createTempDirectory("classloader-leak-");
        Path pkg = dir.resolve("demo/perf/jvm");
        Files.createDirectories(pkg);
        // Copy Payload.class from current classloader to temp dir
        String className = "demo/perf/jvm/ClassLoaderLeak$Payload.class";
        InputStream is = getClass().getClassLoader().getResourceAsStream(className);
        if (is == null) {
            // fallback: create a trivial class on-the-fly via bytecode
            Files.write(pkg.resolve("ClassLoaderLeak$Payload.class"), minimalClassBytes());
        } else {
            Files.copy(is, pkg.resolve("ClassLoaderLeak$Payload.class"), StandardCopyOption.REPLACE_EXISTING);
            is.close();
        }
        return dir;
    }

    private void deleteDir(Path dir) throws Exception {
        if (!Files.exists(dir)) return;
        Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
            try { Files.deleteIfExists(p); } catch (IOException ignored) {}
        });
    }

    // Minimal valid Java class bytecode for "class Payload {}"
    private byte[] minimalClassBytes() {
        return new byte[]{
            (byte)0xca,(byte)0xfe,(byte)0xba,(byte)0xbe, // magic
            0,0,0,61, // version 17
            0,10,      // constant pool count=10
            7,0,2,     // #1 Class -> #2
            1,0,30,    // #2 Utf8 "demo/perf/jvm/ClassLoaderLeak$Payload"
            'd','e','m','o','/','p','e','r','f','/','j','v','m','/',
            'C','l','a','s','s','L','o','a','d','e','r','L','e','a','k','$','P','a','y','l','o','a','d',
            7,0,4,     // #3 Class -> #4
            1,0,16,    // #4 Utf8 "java/lang/Object"
            'j','a','v','a','/','l','a','n','g','/','O','b','j','e','c','t',
            1,0,4,     // #5 Utf8 "Code"
            'C','o','d','e',
            1,0,6,     // #6 Utf8 "<init>"
            '<','i','n','i','t','>',
            1,0,3,     // #7 Utf8 "()V"
            '(',')',  'V',
            12,0,6,0,7,// #8 NameAndType #6:#7
            10,0,3,0,8, // #9 Methodref #3.#8
            0,33,      // access: public
            0,1,       // this class #1
            0,3,       // super class #3
            0,0,       // interfaces count
            0,0,       // fields count
            0,1,       // methods count
            // <init> method
            0,1,       // access: public
            0,6,       // name #6
            0,7,       // descriptor #7
            0,1,       // attributes count
            0,5,       // attribute name #5 "Code"
            0,0,0,17,  // attribute length = 17
            0,1,       // max_stack=1
            0,1,       // max_locals=1
            0,0,0,5,   // code length=5
            42,        // aload_0
            (byte)183,0,9, // invokespecial #9
            (byte)177, // return
            0,0,       // exception table length
            0,0        // attributes count
        };
    }
}
