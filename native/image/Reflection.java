import java.lang.classfile.Annotation;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;

/**
 * Lists what the compiler's own code reflects on, for GraalVM:
 * {@code java Reflection.java <metadata> <compiler jar> <other jars>...}. An
 * agent's list, made by running the compiler, has only what the code it was given needed; this one is read from the jar:
 * the classes IntelliJ's container may make (named in code as a class, or marked as a service), the fields looked up by name
 * as a class is made ready, the arrays of syntax elements and of what plugins extend, and `kotlinc`'s arguments. Of the
 * compiler's plugins among the other jars, the classes they offer as services, which the compiler's loader makes by name.
 */
final class Reflection {
    /** Methods given a field's name, and the class it is in where not the caller's. */
    private static final Set<String> LOOK_UPS = Set.of("getDeclaredField", "objectFieldOffset", "newUpdater", "forFieldOfType", "forIntFieldIn", "forLongFieldIn", "getFactory");
    private static final List<String> PLUGIN_SERVICES = List.of("org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar", "org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor");
    private static final String INTELLIJ = "org/jetbrains/kotlin/com/intellij/";

    public static void main(String[] arguments) throws Exception {
        Map<String, ClassModel> classes = new HashMap<>();
        try (var jar = new JarFile(arguments[1])) {
            for (var entry : jar.stream().filter(it -> it.getName().endsWith(".class") && it.getName().startsWith("org/jetbrains/kotlin/")
                && !it.getName().startsWith("org/jetbrains/kotlin/backend/")).toList()) {
                var model = ClassFile.of().parse(jar.getInputStream(entry).readAllBytes());
                classes.put(model.thisClass().asInternalName(), model);
            }
        }
        Set<String> made = new TreeSet<>();
        Map<String, Set<String>> fields = new TreeMap<>();
        Set<String> arrays = new TreeSet<>();
        for (var model : classes.values()) {
            String name = model.thisClass().asInternalName();
            if (model.findAttribute(Attributes.runtimeInvisibleAnnotations()).stream().flatMap(it -> it.annotations().stream()).anyMatch(Reflection::isService)
                || model.findAttribute(Attributes.runtimeVisibleAnnotations()).stream().flatMap(it -> it.annotations().stream()).anyMatch(Reflection::isService)) made.add(name);
            if (name.startsWith("org/jetbrains/kotlin/psi/Kt") || name.startsWith(INTELLIJ + "psi/Psi")) arrays.add(name);
            if (model.superclass().map(it -> it.asInternalName().equals("org/jetbrains/kotlin/extensions/ProjectExtensionDescriptor")).orElse(false)) {
                for (var method : model.methods()) method.code().ifPresent(code -> code.forEach(element -> {
                    if (element instanceof ConstantInstruction constant && constant.constantValue() instanceof ClassDesc of && of.isClassOrInterface()) arrays.add(internal(of));
                }));
            }
            boolean environment = name.startsWith("org/jetbrains/kotlin/cli/") || name.startsWith(INTELLIJ + "core/") || name.startsWith(INTELLIJ + "mock/");
            for (var method : model.methods()) {
                var code = method.code().orElse(null);
                if (code == null) continue;
                Set<String> named = new HashSet<>(), texts = new HashSet<>();
                boolean looksUp = false;
                for (CodeElement element : code) {
                    if (element instanceof ConstantInstruction constant) {
                        if (constant.constantValue() instanceof ClassDesc of && of.isClassOrInterface()) named.add(internal(of));
                        if (constant.constantValue() instanceof String text) texts.add(text);
                    }
                    if (element instanceof InvokeInstruction call) {
                        String called = call.name().stringValue();
                        looksUp |= LOOK_UPS.contains(called);
                    }
                }
                if (environment) made.addAll(named);
                if (looksUp) {
                    named.add(name);
                    for (String of : named) {
                        var owner = classes.get(of);
                        if (owner == null) continue;
                        for (var field : owner.fields()) if (texts.contains(field.fieldName().stringValue())) fields.computeIfAbsent(of, it -> new TreeSet<>()).add(field.fieldName().stringValue());
                    }
                }
            }
        }
        made.removeIf(name -> {
            var model = classes.get(name);
            return model == null || model.flags().has(AccessFlag.ABSTRACT) || model.flags().has(AccessFlag.INTERFACE);
        });
        // Made by the class each syntax element type names.
        for (String name : classes.keySet()) if (name.startsWith("org/jetbrains/kotlin/kdoc/psi/impl/")) made.add(name);
        var entries = new StringJoiner(",\n", "{\"reflection\": [\n", "\n]}\n");
        for (String name : made) entries.add("{\"type\": \"" + dotted(name) + "\", \"allDeclaredConstructors\": true}");
        for (var owner : fields.entrySet()) {
            var names = new StringJoiner(", ");
            for (String field : owner.getValue()) names.add("{\"name\": \"" + field + "\"}");
            entries.add("{\"type\": \"" + dotted(owner.getKey()) + "\", \"fields\": [" + names + "]}");
        }
        // The arguments' properties, which the reader of a command line sets by their names.
        for (String name : classes.keySet().stream().sorted().toList()) {
            if (name.startsWith("org/jetbrains/kotlin/cli/common/arguments/") && name.endsWith("Arguments")) {
                entries.add("{\"type\": \"" + dotted(name) + "\", \"allDeclaredConstructors\": true, \"allDeclaredMethods\": true, \"allDeclaredFields\": true}");
            }
        }
        for (int i = 2; i < arguments.length; i++) {
            try (var jar = new JarFile(arguments[i])) {
                for (String service : PLUGIN_SERVICES) {
                    var listed = jar.getEntry("META-INF/services/" + service);
                    if (listed == null) continue;
                    for (String name : new String(jar.getInputStream(listed).readAllBytes(), StandardCharsets.UTF_8).lines().map(it -> it.replaceFirst("#.*", "").strip()).filter(it -> !it.isEmpty()).toList()) {
                        entries.add("{\"type\": \"" + name + "\", \"allDeclaredConstructors\": true}");
                    }
                }
            }
        }
        for (String name : arrays) entries.add("{\"type\": \"" + dotted(name) + "[]\"}");
        Files.writeString(Path.of(arguments[0]), entries.toString());
        System.out.println(made.size() + " classes made, " + fields.size() + " with fields looked up, " + arrays.size() + " arrays");
    }

    private static boolean isService(Annotation annotation) {
        return annotation.className().stringValue().endsWith("/openapi/components/Service;");
    }

    private static String internal(ClassDesc of) {
        String descriptor = of.descriptorString();
        return descriptor.substring(1, descriptor.length() - 1);
    }

    private static String dotted(String name) {
        return name.replace('/', '.');
    }
}
