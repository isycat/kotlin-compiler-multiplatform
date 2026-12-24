import java.io.IOException;
import java.lang.classfile.AccessFlags;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeModel;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.constant.ConstantDescs;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Copies jars into a directory without their locks. The image runs on one thread, and GraalVM's WebAssembly backend
 * doesn't build the compiler's as its shrinker left them. A copy's name starts with its place among them. `java Unlock.java <directory> <jar>...`
 */
public class Unlock {
    private static ClassFile files;

    public static void main(String[] args) throws IOException {
        var jars = new URL[args.length - 1];
        for (int i = 1; i < args.length; i++) jars[i - 1] = Path.of(args[i]).toUri().toURL();
        // The jars' own classes, asked for as a changed method's frames are worked out again.
        var classes = new URLClassLoader(jars, ClassLoader.getPlatformClassLoader());
        files = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(classes)
            // Of a library the jars can do without, only names are known: its classes aren't loaded.
            .orElse(name -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object))));
        for (int i = 1; i < args.length; i++) {
            Path jar = Path.of(args[i]);
            try (var from = new ZipFile(jar.toFile());
                 var to = new ZipOutputStream(Files.newOutputStream(Path.of(args[0]).resolve("%03d-%s".formatted(i, jar.getFileName()))))) {
                for (ZipEntry entry : Collections.list(from.entries())) {
                    byte[] bytes = from.getInputStream(entry).readAllBytes();
                    if (entry.getName().endsWith(".class") && !entry.getName().startsWith("META-INF/")) bytes = unlocked(bytes);
                    to.putNextEntry(new ZipEntry(entry.getName()));
                    to.write(bytes);
                    to.closeEntry();
                }
            }
        }
    }

    private static byte[] unlocked(byte[] bytes) {
        ClassModel read = files.parse(bytes);
        boolean locks = read.methods().stream().anyMatch(method -> (method.flags().flagsMask() & ClassFile.ACC_SYNCHRONIZED) != 0 ||
            method.code().stream().flatMap(CodeModel::elementStream).anyMatch(MonitorInstruction.class::isInstance));
        if (!locks) return bytes;
        return files.transformClass(read, ClassTransform.transformingMethods((method, element) -> {
            switch (element) {
                case AccessFlags flags -> method.withFlags(flags.flagsMask() & ~ClassFile.ACC_SYNCHRONIZED);
                case CodeModel code -> method.transformCode(code, (to, instruction) -> {
                    if (instruction instanceof MonitorInstruction) to.pop(); else to.with(instruction);
                });
                default -> method.with(element);
            }
        }));
    }
}
