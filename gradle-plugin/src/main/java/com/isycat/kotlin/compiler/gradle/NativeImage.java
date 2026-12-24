package com.isycat.kotlin.compiler.gradle;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

/** An executable or a library for the system the build runs on, which needs that system's C compiler and 8 GB of free memory. */
@DisableCachingByDefault(because = "The image is as large as what a cache would save")
public abstract class NativeImage extends ImageTask {
    /** Whether to make a library, of the program's `@CEntryPoint` functions, in place of an executable. */
    @Input public abstract Property<Boolean> getSharedLibrary();

    /** What the program does most, recorded by an image made with `--pgo-instrument`: a fifth faster with it. */
    @InputFile @Optional @PathSensitive(PathSensitivity.NONE) public abstract RegularFileProperty getProfile();

    /**
     * The profile with its counts of calls and branches, and without the stacks it sampled: the compiler's are hundreds of calls deep, and
     * GraalVM 25 inlines along them for longer than the rest of the build takes.
     */
    private static Path withoutStacks(File profile, Path work) throws IOException {
        byte[] read = Files.readAllBytes(profile.toPath());
        // As text: read as JSON, it takes more memory than Gradle has.
        var stacks = Pattern.compile("\"samplingProfiles\"\\s*:\\s*\\[").matcher(new String(read, StandardCharsets.ISO_8859_1));
        Path file = Files.createDirectories(work.resolve("given")).resolve("profile.iprof");
        try (var out = Files.newOutputStream(file)) {
            int from = stacks.find() ? stacks.end() : read.length, to = from;
            boolean quoted = false;
            for (int depth = 1; to < read.length; to++) {
                byte at = read[to];
                if (quoted && at == '\\') to++;
                else if (at == '"') quoted = !quoted;
                else if (!quoted && at == '[') depth++;
                else if (!quoted && at == ']' && --depth == 0) break;
            }
            out.write(read, 0, from);
            out.write(read, to, read.length - to);
        }
        return file;
    }

    @Override
    void image(Path graalvm, Path work, Path output) throws IOException {
        // The compiler makes much and drops it soon: with room for it, the memory is cleaned up a third as often.
        List<String> arguments = new ArrayList<>(List.of("-O2", "-march=compatibility", "-R:MinHeapSize=1g", "-R:MaxNewSize=256m", "-cp", jars(getClasspath())));
        if (getProfile().isPresent()) arguments.add("--pgo=" + withoutStacks(getProfile().get().getAsFile(), work));
        if (getSharedLibrary().get()) arguments.add("--shared");
        arguments.addAll(getArguments().get());
        if (!getSharedLibrary().get()) arguments.add(getMainClass().get());
        arguments.addAll(List.of("-o", getImageName().get()));
        nativeImage(graalvm, work, arguments, Map.of());
        try (var made = Files.list(work)) {
            for (Path file : made.filter(Files::isRegularFile).toList()) keep(file, output.resolve(file.getFileName()));
        }
    }
}
