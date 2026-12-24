package com.isycat.kotlin.compiler;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.InjectAccessors;
import com.oracle.svm.core.annotate.TargetClass;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Where the class library's reader of a JDK's modules finds them: in the JDK that `java.home` names as the library runs.
 * GraalVM would keep the paths of the JDK that compiled the library, which is on no other machine.
 */
@TargetClass(className = "jdk.internal.jrtfs.SystemImage")
final class GivenJdk {
    @Alias @InjectAccessors(Home.class) static String RUNTIME_HOME;
    @Alias @InjectAccessors(Modules.class) static Path moduleImageFile;
    @Alias @InjectAccessors(ModulesExist.class) static boolean modulesImageExists;
    @Alias @InjectAccessors(Exploded.class) static Path explodedModulesDir;

    static final class Home {
        static String get() { return System.getProperty("java.home"); }
    }

    static final class Modules {
        static Path get() { return Path.of(Home.get(), "lib", "modules"); }
    }

    static final class ModulesExist {
        static boolean get() { return Files.isRegularFile(Modules.get()); }
    }

    static final class Exploded {
        static Path get() { return Path.of(Home.get(), "modules"); }
    }
}
