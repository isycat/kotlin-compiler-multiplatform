package com.isycat.kotlin.compiler.gradle;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;
import org.gradle.work.DisableCachingByDefault;

/** Runs GraalVM's native-image over a program's jars. */
@DisableCachingByDefault(because = "The image is as large as what a cache would save")
public abstract class ImageTask extends DefaultTask {
    @Classpath public abstract ConfigurableFileCollection getClasspath();

    @Input @Optional public abstract Property<String> getMainClass();

    /** The files' name, without an ending. */
    @Input public abstract Property<String> getImageName();

    /** More of native-image's own arguments, after the plugin's. */
    @Input public abstract ListProperty<String> getArguments();

    @OutputDirectory public abstract DirectoryProperty getOutput();

    /** Where GraalVM is unpacked, once for every project. */
    @Internal public abstract DirectoryProperty getTools();

    @Inject protected abstract ExecOperations getProcesses();

    @Inject protected abstract FileSystemOperations getFiles();

    /** The GraalVM that makes the image. */
    Tools.Tool graalvm() { return Tools.GRAALVM; }

    /** Makes the image in {@code work}, an empty directory, and what is to be kept of it in {@code output}, another. */
    abstract void image(Path graalvm, Path work, Path output) throws IOException;

    @TaskAction
    public void make() throws IOException {
        Path output = getOutput().get().getAsFile().toPath(), work = getTemporaryDir().toPath();
        getFiles().delete(it -> it.delete(output, work));
        Files.createDirectories(output);
        Files.createDirectories(work);
        Path archive = tools().archive(graalvm());
        Path graalvm = Tools.MAC ? archive.resolve("Contents/Home") : archive;
        image(graalvm, work, output);
        // An image holds parts of GraalVM, whose terms go with it.
        Path terms = Files.createDirectories(output.resolve("licences/graalvm"));
        for (String name : List.of("LICENSE.txt", "license-information-user-manual.zip")) keep(graalvm.resolve(name), terms.resolve(name));
        getFiles().delete(it -> it.delete(work));
    }

    Tools tools() { return new Tools(getTools().get().getAsFile().toPath(), getProcesses()); }

    String jars(Iterable<File> files) {
        var joined = new StringBuilder();
        for (File file : files) if (file.exists()) joined.append(joined.isEmpty() ? "" : File.pathSeparator).append(file);
        return joined.toString();
    }

    /** Runs one of GraalVM's programs, in {@code work}. */
    void run(Path graalvm, Path work, String program, List<String> arguments, Map<String, String> environment) {
        String ending = !Tools.WINDOWS ? "" : program.equals("native-image") ? ".cmd" : ".exe";
        getProcesses().exec(it -> {
            it.setWorkingDir(work.toFile());
            it.setExecutable(graalvm.resolve("bin").resolve(program + ending).toString());
            it.setArgs(arguments);
            it.environment("JAVA_HOME", graalvm.toString());
            it.environment(environment);
        });
    }

    /** Runs native-image in {@code work}. Its arguments go in a file, as Windows allows a .cmd 8,191 characters. */
    void nativeImage(Path graalvm, Path work, List<String> arguments, Map<String, String> environment) throws IOException {
        var lines = new StringBuilder();
        for (String argument : arguments) lines.append('"').append(argument.replace("\\", "\\\\").replace("\"", "\\\"")).append("\"\n");
        Path file = Files.writeString(Files.createDirectories(work.resolve("given")).resolve("arguments"), lines);
        run(graalvm, work, "native-image", List.of("@" + file), environment);
    }

    static void keep(Path from, Path to) throws IOException { Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING); }
}
