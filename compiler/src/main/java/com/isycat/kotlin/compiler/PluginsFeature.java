package com.isycat.kotlin.compiler;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeReflection;

/**
 * Keeps in the image what a compiler plugin that is loaded as it runs may call: the public and protected members of the
 * compiler's own packages, and of Kotlin's and Java's libraries. An image holds only what its own program calls, and a
 * loaded class that calls anything else of a class in it ends the process. Used where the image loads classes
 * ({@code -H:+RuntimeClassLoading}).
 */
final class PluginsFeature implements Feature {
    private static final Pattern COMPILER = Pattern.compile("org/jetbrains/kotlin(/(" +
        // The frontend: declarations, types, checkers and the extensions that add to them.
        "fir|analyzer|builtins|contracts|descriptors|diagnostics|extensions|idea|lexer|mpp|name|psi|renderer|resolve|storage|types|" +
        // The backends' common tree, and what makes Java's classes and libraries of it.
        "ir|backend/common|backend/jvm|backend/konan|backend/wasm/ir2wasm|psi2ir|codegen|incremental/components|library|metadata|protobuf|serialization|" +
        // How a compilation is set up. A plugin asks which platform it is for by the other backends' settings.
        "cli|compiler/plugin|config|js/config|jvm|konan/config|konan/library|konan/target|load/java|load/kotlin|modules|platform|progress|util|utils|wasm/config|" +
        // IntelliJ's syntax trees and files, under them.
        "com/intellij/(core|lang|lexer|mock|openapi|psi|testFramework|util)" +
        ")(/.*)?)?|org/jetbrains/org/objectweb/asm(/.*)?");
    private static final Pattern KOTLIN = Pattern.compile("kotlin(/(?!reflect/jvm/internal).*)?|kotlinx/coroutines(/.*)?");
    private static final Map<String, Pattern> JAVA = Map.of(
        "java.base", Pattern.compile("java/(io|lang/annotation|math|net|nio(/channels(/spi)?|/charset|/file(/attribute|/spi)?)?|security(/spec)?|text|time(/.*)?|" +
            "util(/concurrent|/function|/jar|/random|/regex|/stream|/zip)?)|javax/crypto(/spec)?"),
        "java.logging", Pattern.compile("java/util/logging"),
        "java.management", Pattern.compile("java/lang/management"));

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        Set<String> names = new TreeSet<>();
        try {
            for (Path entry : access.getApplicationClassPath()) {
                if (!entry.toString().endsWith(".jar")) continue;
                try (var jar = new JarFile(entry.toFile())) {
                    jar.stream().map(it -> it.getName()).filter(it -> in(COMPILER, it) || in(KOTLIN, it)).forEach(names::add);
                }
            }
            for (var module : JAVA.entrySet()) {
                Path java = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("modules", module.getKey());
                try (var files = Files.walk(java)) {
                    files.map(it -> java.relativize(it).toString()).filter(it -> in(module.getValue(), it)).forEach(names::add);
                }
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        Set<Class<?>> called = called(access);
        for (String name : names) {
            Class<?> of = access.findClassByName(name.substring(0, name.length() - ".class".length()).replace('/', '.'));
            if (of == null || !visible(of.getModifiers()) || called != null && !called.contains(of)) continue;
            // A public class' members may be of a superclass that isn't.
            for (Class<?> part = of; part != null && (part == of || !visible(part.getModifiers())); part = part.getSuperclass()) keep(part);
        }
    }

    /** TRIAL: the classes that the plugins in a directory name, and those they inherit from. */
    private static Set<Class<?>> called(BeforeAnalysisAccess access) {
        String directory = System.getProperty("trial.plugins");
        if (directory == null) return null;
        Set<Class<?>> found = new java.util.HashSet<>();
        for (var file : new java.io.File(directory).listFiles()) try (var jar = new JarFile(file)) {
            for (var entry : jar.stream().filter(it -> it.getName().endsWith(".class") && !it.getName().startsWith("META-INF/")).toList()) {
                var read = new org.jetbrains.org.objectweb.asm.ClassReader(jar.getInputStream(entry).readAllBytes());
                var buffer = new char[read.getMaxStringLength()];
                for (int i = 1; i < read.getItemCount(); i++) {
                    int at = read.getItem(i);
                    if (at == 0 || read.readByte(at - 1) != 7) continue;
                    String name = read.readUTF8(at, buffer);
                    if (!name.startsWith("[")) add(found, access.findClassByName(name.replace('/', '.')));
                }
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        System.out.println("TRIAL: " + found.size() + " classes that the plugins name");
        return found;
    }

    private static void add(Set<Class<?>> found, Class<?> of) {
        if (of == null || !found.add(of)) return;
        add(found, of.getSuperclass());
        for (Class<?> part : of.getInterfaces()) add(found, part);
    }

    private static boolean in(Pattern packages, String file) {
        int end = file.lastIndexOf('/');
        return end > 0 && file.endsWith(".class") && packages.matcher(file.substring(0, end)).matches();
    }

    private static void keep(Class<?> of) {
        try {
            RuntimeReflection.register(of);
            for (var members : List.of(of.getDeclaredMethods(), of.getDeclaredConstructors())) {
                for (Executable member : members) if (visible(member.getModifiers())) RuntimeReflection.register(member);
            }
            for (Field field : of.getDeclaredFields()) if (visible(field.getModifiers())) RuntimeReflection.register(field);
        } catch (NoClassDefFoundError missing) {
            // Names a class of a library the compiler does without: no plugin can call it on a JVM either.
        }
    }

    private static boolean visible(int modifiers) { return (modifiers & (Modifier.PUBLIC | Modifier.PROTECTED)) != 0; }
}
