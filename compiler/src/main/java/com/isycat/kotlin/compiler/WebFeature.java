package com.isycat.kotlin.compiler;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;

/**
 * Makes the compiler's kinds of problems ready as a WebAssembly image is built, which took a second of a page's every start:
 * the classes and packages at-build-time.txt names.
 */
final class WebFeature implements Feature {
    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) { return new Web().getAsBoolean(); }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        try (var list = WebFeature.class.getResourceAsStream("at-build-time.txt")) {
            RuntimeClassInitialization.initializeAtBuildTime(new String(list.readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> !line.startsWith("#")).toArray(String[]::new));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        // Takes a number of a class the image starts with none given.
        RuntimeClassInitialization.initializeAtRunTime("org.jetbrains.kotlin.fir.analysis.diagnostics.FirComposedDiagnosticRendererFactoryKt");
    }
}
