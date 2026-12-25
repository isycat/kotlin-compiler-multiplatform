package com.isycat.kotlin.compiler;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.InjectAccessors;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;

/**
 * Opens the modules of the JDK that is asked for ({@code kotlinc -jdk-home}), as a JVM does. A JVM loads that JDK's own reader
 * from its jrt-fs.jar, which an image can't: here the image's reader reads them.
 */
@TargetClass(className = "jdk.internal.jrtfs.JrtFileSystemProvider")
final class JdkFiles {
    @Substitute
    private FileSystem newFileSystem(String home, URI uri, Map<String, ?> environment) throws IOException {
        if (Files.notExists(Path.of(home, "lib", "jrt-fs.jar"))) throw new NoSuchFileException(home + "/lib/jrt-fs.jar");
        String outer = JdkHome.asked.get();
        JdkHome.asked.set(home);
        try {
            return (FileSystem) (Object) new OpenJdk(this, null);
        } finally {
            JdkHome.asked.set(outer);
        }
    }
}

@TargetClass(className = "jdk.internal.jrtfs.JrtFileSystem")
final class OpenJdk {
    @Alias
    OpenJdk(JdkFiles provider, Map<String, ?> environment) throws IOException {}
}

/** The JDK whose modules are being opened, in place of the one the program started with: what the class finds as it is made ready is dropped. */
@TargetClass(className = "jdk.internal.jrtfs.SystemImage")
final class JdkImage {
    @Alias @InjectAccessors(JdkHome.class) static String RUNTIME_HOME;
    @Alias @InjectAccessors(Modules.class) static Path moduleImageFile;
    @Alias @InjectAccessors(ModulesExist.class) static boolean modulesImageExists;
    @Alias @InjectAccessors(Exploded.class) static Path explodedModulesDir;

    static final class Modules {
        static Path get() { return Path.of(JdkHome.get(), "lib", "modules"); }
        static void set(Path found) {}
    }

    static final class ModulesExist {
        static boolean get() { return Files.isRegularFile(Modules.get()); }
        static void set(boolean found) {}
    }

    static final class Exploded {
        static Path get() { return Path.of(JdkHome.get(), "modules"); }
        static void set(Path found) {}
    }
}

final class JdkHome {
    static final ThreadLocal<String> asked = new ThreadLocal<>();

    static String get() {
        String home = asked.get();
        return home != null ? home : System.getProperty("java.home");
    }

    static void set(String found) {}
}
