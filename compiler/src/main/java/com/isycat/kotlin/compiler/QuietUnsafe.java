package com.isycat.kotlin.compiler;

import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;

/** The compiler closes jars' maps by a method the class library warns of on the program's own output, as its launcher tells a JVM not to. */
@TargetClass(className = "sun.misc.Unsafe")
final class QuietUnsafe {
    @Substitute
    private static void beforeMemoryAccess() {}
}
