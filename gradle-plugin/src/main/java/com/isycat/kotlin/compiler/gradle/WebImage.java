package com.isycat.kotlin.compiler.gradle;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.gradle.api.GradleException;
import org.gradle.work.DisableCachingByDefault;

/**
 * WebAssembly and the script that loads it, for a web page or its worker, which starts the program by
 * `GraalVM.run([arguments], new GraalVM.Config())`. Needs 11 GB of free memory.
 */
@DisableCachingByDefault(because = "The image is as large as what a cache would save")
public abstract class WebImage extends ImageTask {
    /** GraalVM's loader reads the whole module before compiling it. A page may give it one that was compiled as it downloaded. */
    private static final String LOADS = """
            const file = await runtime.fetchData(wasmPath);
            const result = await WebAssembly.instantiate(file, wasmImports);
        """.stripTrailing(), TAKES = """
            const result = config.wasm_module
                ? {instance: await WebAssembly.instantiate(config.wasm_module, wasmImports)}
                : await WebAssembly.instantiate(await runtime.fetchData(wasmPath), wasmImports);
        """.stripTrailing();

    @Override
    void image(Path graalvm, Path work, Path output) throws IOException {
        String path = tools().archive(Tools.BINARYEN).resolve("bin") + File.pathSeparator + System.getenv("PATH");
        Path unlock = work.resolve("Unlock.java"), jars = Files.createDirectory(work.resolve("jars"));
        try (var source = WebImage.class.getResourceAsStream("Unlock.java")) { Files.copy(source, unlock); }
        List<String> unlocked = new ArrayList<>(List.of(unlock.toString(), jars.toString()));
        for (File file : getClasspath()) if (file.getName().endsWith(".jar")) unlocked.add(file.toString());
        run(graalvm, work, "java", unlocked, Map.of());
        List<File> given;
        try (var copies = Files.list(jars)) { given = copies.sorted().map(Path::toFile).toList(); }

        String name = getImageName().get();
        List<String> arguments = new ArrayList<>(List.of("--tool:svm-wasm", "-Ob", "-H:+UnlockExperimentalVMOptions", "-H:-AutoRunVM", "-cp", jars(given)));
        arguments.addAll(getArguments().get());
        arguments.addAll(List.of(getMainClass().get(), "-o", name));
        run(graalvm, work, "native-image", arguments, Map.of("PATH", path));

        String loader = Files.readString(work.resolve(name + ".js"));
        if (!loader.contains(LOADS)) throw new GradleException("GraalVM's loader has changed: see WebImage.LOADS");
        Files.writeString(output.resolve(name + ".js"), loader.replace(LOADS, TAKES));
        keep(work.resolve(name + ".js.wasm"), output.resolve(name + ".js.wasm"));
    }
}
