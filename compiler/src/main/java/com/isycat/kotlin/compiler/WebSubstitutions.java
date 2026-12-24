package com.isycat.kotlin.compiler;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import java.lang.invoke.VarHandle;
import java.util.function.BooleanSupplier;

// What GraalVM's WebAssembly backend cannot build or run, and the compiler does without there.

/** Whether the image is WebAssembly (`native-image --tool:svm-wasm`). */
final class Web implements BooleanSupplier {
    @Override
    public boolean getAsBoolean() {
        return ModuleLayer.boot().findModule("org.graalvm.extraimage.builder").isPresent();
    }
}

/** The compiler asks the JVM whether a debugger is attached; there is no JVM. */
@Substitute
@TargetClass(className = "org.jetbrains.kotlin.com.intellij.util.DebugAttachDetectorArgs", onlyWith = Web.class)
final class NoDebugger {
    @Substitute
    static boolean isDebugEnabled() { return false; }

    @Substitute
    static boolean isAttached() { return false; }
}

/** The compiler times its phases by the thread's own time where it is asked to (-Xdetailed-perf), which a page can't tell. */
@TargetClass(className = "org.jetbrains.kotlin.util.PerformanceManager", onlyWith = Web.class)
final class NoThreadTimes {
    @Alias private Thread thread;

    @Substitute
    public void initializeCurrentThread() { thread = Thread.currentThread(); }
}

// Comparing and setting a double or a float through a VarHandle fails the build; nothing here does it.

@TargetClass(className = "java.lang.invoke.VarHandleDoubles", innerClass = "Array", onlyWith = Web.class)
final class DoublesArray {
    @Substitute
    static boolean compareAndSet(VarHandle handle, Object of, int at, double expected, double value) { throw new UnsupportedOperationException(); }

    @Substitute
    static double compareAndExchange(VarHandle handle, Object of, int at, double expected, double value) { throw new UnsupportedOperationException(); }
}

@TargetClass(className = "java.lang.invoke.VarHandleDoubles", innerClass = "FieldInstanceReadWrite", onlyWith = Web.class)
final class DoublesFieldInstanceReadWrite {
    @Substitute
    static boolean compareAndSet(VarHandle handle, Object of, double expected, double value) { throw new UnsupportedOperationException(); }

    @Substitute
    static double compareAndExchange(VarHandle handle, Object of, double expected, double value) { throw new UnsupportedOperationException(); }
}

@TargetClass(className = "java.lang.invoke.VarHandleDoubles", innerClass = "FieldStaticReadWrite", onlyWith = Web.class)
final class DoublesFieldStaticReadWrite {
    @Substitute
    static boolean compareAndSet(VarHandle handle, double expected, double value) { throw new UnsupportedOperationException(); }

    @Substitute
    static double compareAndExchange(VarHandle handle, double expected, double value) { throw new UnsupportedOperationException(); }
}

@TargetClass(className = "java.lang.invoke.VarHandleFloats", innerClass = "Array", onlyWith = Web.class)
final class FloatsArray {
    @Substitute
    static boolean compareAndSet(VarHandle handle, Object of, int at, float expected, float value) { throw new UnsupportedOperationException(); }

    @Substitute
    static float compareAndExchange(VarHandle handle, Object of, int at, float expected, float value) { throw new UnsupportedOperationException(); }
}

@TargetClass(className = "java.lang.invoke.VarHandleFloats", innerClass = "FieldInstanceReadWrite", onlyWith = Web.class)
final class FloatsFieldInstanceReadWrite {
    @Substitute
    static boolean compareAndSet(VarHandle handle, Object of, float expected, float value) { throw new UnsupportedOperationException(); }

    @Substitute
    static float compareAndExchange(VarHandle handle, Object of, float expected, float value) { throw new UnsupportedOperationException(); }
}

@TargetClass(className = "java.lang.invoke.VarHandleFloats", innerClass = "FieldStaticReadWrite", onlyWith = Web.class)
final class FloatsFieldStaticReadWrite {
    @Substitute
    static boolean compareAndSet(VarHandle handle, float expected, float value) { throw new UnsupportedOperationException(); }

    @Substitute
    static float compareAndExchange(VarHandle handle, float expected, float value) { throw new UnsupportedOperationException(); }
}
