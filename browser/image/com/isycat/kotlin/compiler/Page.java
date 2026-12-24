package com.isycat.kotlin.compiler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.zip.ZipInputStream;
import org.graalvm.webimage.api.JS;
import org.graalvm.webimage.api.JSString;

/**
 * Entry point of the compiler as WebAssembly (browser/image.py): gives the page's worker `k2Answer`, which answers
 * a request of {@link KotlinSession}. The image holds the standard library unpacked, as its class library has no inflater;
 * the files it is given here are in the image's memory.
 */
public final class Page {
    /** Read as the image is built. */
    private static final Map<String, byte[]> LIBRARY = new LinkedHashMap<>();
    static {
        try (var klib = new ZipInputStream(Files.newInputStream(Path.of(System.getProperty("stdlib"))))) {
            for (var entry = klib.getNextEntry(); entry != null; entry = klib.getNextEntry()) {
                if (!entry.isDirectory()) LIBRARY.put(entry.getName(), klib.readAllBytes());
            }
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static KotlinSession session;

    @JS.Coerce
    @JS(args = "answer", value = "globalThis.k2Answer = request => answer(request)")
    private static native void give(Function<JSString, JSString> answer);

    private static JSString answer(JSString request) {
        return JSString.of(session.answer(request.asString()));
    }

    public static void main(String[] args) throws IOException {
        Path library = Path.of("/stdlib");
        for (var file : LIBRARY.entrySet()) {
            Path to = library.resolve(file.getKey());
            Files.createDirectories(to.getParent());
            Files.write(to, file.getValue());
        }
        LIBRARY.clear();
        session = new KotlinSession(List.of(library.toFile()));
        give(Page::answer);
    }
}
