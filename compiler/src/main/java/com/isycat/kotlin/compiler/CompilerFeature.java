package com.isycat.kotlin.compiler;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Array;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.jetbrains.org.objectweb.asm.ClassReader;
import org.jetbrains.org.objectweb.asm.Type;
import org.jetbrains.org.objectweb.asm.tree.AnnotationNode;
import org.jetbrains.org.objectweb.asm.tree.ClassNode;
import org.jetbrains.org.objectweb.asm.tree.LdcInsnNode;
import org.jetbrains.org.objectweb.asm.tree.MethodInsnNode;

/**
 * Tells GraalVM what the compiler reflects on, read from the compiler's own classes as the image is built: the classes
 * IntelliJ's container may make (named in code as a class, or marked as a service), the fields looked up by name as a class is
 * made ready, the arrays of syntax elements, objects whose properties are listed, and `kotlinc`'s arguments. An agent's list,
 * made by running the compiler, has only what the code it was given needed; what this can't see is in reachability-metadata.json.
 */
final class CompilerFeature implements Feature {
    /** Methods given a field's name, and the class it is in where not the caller's. */
    private static final Set<String> LOOK_UPS = Set.of("getDeclaredField", "objectFieldOffset", "newUpdater", "forFieldOfType", "forIntFieldIn", "forLongFieldIn", "getFactory");
    private static final String KOTLIN = "org/jetbrains/kotlin/", INTELLIJ = KOTLIN + "com/intellij/";

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        // Holds text encodings that an image has only where they are made ready as it is built.
        RuntimeClassInitialization.initializeAtBuildTime("org.jetbrains.kotlin.com.intellij.openapi.vfs.CharsetToolkit");
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        Map<String, ClassNode> classes = new HashMap<>();
        Set<String> plugins = new TreeSet<>();
        for (Path entry : access.getApplicationClassPath()) {
            if (!entry.toString().endsWith(".jar")) continue;
            try (var jar = new JarFile(entry.toFile())) {
                for (var file : jar.stream().filter(it -> it.getName().endsWith(".class") && !it.getName().startsWith("META-INF/")).toList()) {
                    var read = new ClassNode();
                    new ClassReader(jar.getInputStream(file).readAllBytes()).accept(read, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                    classes.put(read.name, read);
                }
                // The compiler makes a plugin's classes by the names its jar lists (kotlinc -Xplugin).
                for (var file : jar.stream().filter(it -> it.getName().startsWith("META-INF/services/org.jetbrains.kotlin.compiler.plugin.")).toList()) {
                    new String(jar.getInputStream(file).readAllBytes(), StandardCharsets.UTF_8).lines()
                        .map(line -> line.replaceFirst("#.*", "").strip().replace('.', '/')).filter(line -> !line.isEmpty()).forEach(plugins::add);
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        if (!classes.containsKey(KOTLIN + "cli/common/CLICompiler")) throw new IllegalStateException("The Kotlin compiler is not in a jar on the image's class path");
        read(access, classes, plugins);
    }

    private static void read(BeforeAnalysisAccess access, Map<String, ClassNode> classes, Set<String> plugins) {
        Set<String> made = new TreeSet<>(plugins), arrays = new TreeSet<>(), listed = new TreeSet<>();
        Map<String, Set<String>> fields = new TreeMap<>();
        for (var read : classes.values()) {
            if (isService(read.visibleAnnotations) || isService(read.invisibleAnnotations)) made.add(read.name);
            if (read.name.startsWith(KOTLIN + "psi/Kt") || read.name.startsWith(INTELLIJ + "psi/Psi")) arrays.add(read.name);
            boolean environment = read.name.startsWith(KOTLIN + "cli/") || read.name.startsWith(INTELLIJ + "core/") || read.name.startsWith(INTELLIJ + "mock/");
            for (var method : read.methods) {
                Set<String> named = new HashSet<>(), texts = new HashSet<>();
                boolean looksUp = false, extendable = false, lists = false;
                for (var instruction : method.instructions) {
                    if (instruction instanceof LdcInsnNode constant) {
                        if (constant.cst instanceof Type of && of.getSort() == Type.OBJECT) named.add(of.getInternalName());
                        if (constant.cst instanceof String text) texts.add(text);
                    }
                    if (instruction instanceof MethodInsnNode call) {
                        lists |= call.owner.equals("kotlin/reflect/full/KClasses") && call.name.equals("getDeclaredMemberProperties");
                        looksUp |= LOOK_UPS.contains(call.name);
                        extendable |= call.name.equals("registerExtensionPoint") || call.name.equals("<init>") && call.owner.equals(KOTLIN + "extensions/ProjectExtensionDescriptor");
                    }
                }
                if (environment) made.addAll(named);
                // An extension point keeps what plugins add to it in an array of its class.
                if (extendable) arrays.addAll(named);
                // The kinds of declarations and statements a klib names are read from the properties of the objects that hold them.
                if (lists) listed.addAll(named);
                if (!looksUp) continue;
                named.add(read.name);
                for (String of : named) {
                    var owner = classes.get(of);
                    if (owner != null) for (var field : owner.fields) if (texts.contains(field.name)) fields.computeIfAbsent(of, it -> new TreeSet<>()).add(field.name);
                }
            }
            // Made by the class each syntax element's type names.
            if (read.name.startsWith(KOTLIN + "kdoc/psi/impl/")) made.add(read.name);
            // Its properties are set by their names, as a command line is read.
            if (read.name.startsWith(KOTLIN + "cli/common/arguments/") && read.name.endsWith("Arguments")) {
                Class<?> arguments = access.findClassByName(dotted(read.name));
                RuntimeReflection.register(arguments);
                RuntimeReflection.registerAllDeclaredFields(arguments);
                RuntimeReflection.registerAllDeclaredMethods(arguments);
                RuntimeReflection.register(arguments.getDeclaredMethods());
                constructors(arguments);
            }
        }
        for (String name : made) {
            var read = classes.get(name);
            Class<?> of = read == null || (read.access & (Modifier.ABSTRACT | Modifier.INTERFACE)) != 0 ? null : access.findClassByName(dotted(name));
            if (of == null) continue;
            RuntimeReflection.register(of);
            constructors(of);
        }
        for (String name : listed) {
            Class<?> of = access.findClassByName(dotted(name));
            RuntimeReflection.register(of, of.getEnclosingClass());
            RuntimeReflection.registerAllDeclaredFields(of);
            RuntimeReflection.registerAllDeclaredMethods(of);
            RuntimeReflection.register(of.getDeclaredMethods());
        }
        fields.forEach((name, looked) -> {
            Class<?> of = access.findClassByName(dotted(name));
            if (of == null) return;
            RuntimeReflection.register(of);
            for (String field : looked) RuntimeReflection.registerFieldLookup(of, field);
        });
        for (String name : arrays) {
            Class<?> of = access.findClassByName(dotted(name));
            if (of != null) RuntimeReflection.register(Array.newInstance(of, 0).getClass());
        }
    }

    /** Registered one by one: registering all of a class only lets them be found, not called. */
    private static void constructors(Class<?> of) {
        RuntimeReflection.registerAllDeclaredConstructors(of);
        try {
            RuntimeReflection.register(of.getDeclaredConstructors());
        } catch (NoClassDefFoundError missing) {
            // Takes a class of a library the compiler does without: nothing can make it on a JVM either.
        }
    }

    private static boolean isService(List<AnnotationNode> annotations) {
        return annotations != null && annotations.stream().anyMatch(it -> it.desc.endsWith("/openapi/components/Service;"));
    }

    private static String dotted(String name) { return name.replace('/', '.'); }
}
