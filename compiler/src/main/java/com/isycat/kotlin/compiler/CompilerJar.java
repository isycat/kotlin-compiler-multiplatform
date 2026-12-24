package com.isycat.kotlin.compiler;

import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import java.io.File;

/**
 * Where a class was loaded from, by which the compiler looks for the directory it is installed in. In an image that is no jar:
 * without {@code -kotlin-home} there is none, as where the compiler is a library.
 */
@TargetClass(className = "org.jetbrains.kotlin.utils.PathUtil")
final class CompilerJar {
    @Substitute
    public static File getResourcePathForClass(Class<?> of) { return new File("").getAbsoluteFile(); }
}
