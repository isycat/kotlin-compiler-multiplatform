package com.isycat.kotlin.compiler;

import com.jcraft.jzlib.JZlib;
import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Inject;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DataFormatException;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.jetbrains.kotlin.cli.jvm.compiler.jarfs.FastJarFileSystem;
import org.jetbrains.kotlin.cli.jvm.compiler.jarfs.FastJarHandler;
import org.jetbrains.kotlin.cli.jvm.compiler.jarfs.FastJarVirtualFile;
import org.jetbrains.kotlin.cli.jvm.compiler.jarfs.ZipEntryDescription;
import org.jetbrains.kotlin.com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.kotlin.com.intellij.openapi.vfs.impl.GenericZipFile;

// Jars and klibs in a page. GraalVM's class library there has neither an inflater, nor files read at any place in them other than
// by a channel: the inflater is jzlib's, and the compiler's jars are opened as file systems.

@TargetClass(className = "java.util.zip.Inflater", onlyWith = Web.class)
final class WebInflater {
    @Inject @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.Reset) private com.jcraft.jzlib.Inflater stream;
    @Inject @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.Reset) private boolean plain;
    @Inject @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.Reset) private boolean ended;
    @Inject @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.Reset) private ByteBuffer given;

    @Substitute
    WebInflater(boolean nowrap) {
        plain = nowrap;
        reset();
    }

    @Substitute
    public void reset() {
        stream = new com.jcraft.jzlib.Inflater();
        stream.init(plain);
        ended = false;
        given = null;
    }

    @Substitute
    public void setInput(byte[] input, int from, int length) {
        given = null;
        stream.setInput(input, from, length, false);
    }

    @Substitute
    public void setInput(ByteBuffer input) {
        byte[] bytes = new byte[input.remaining()];
        input.duplicate().get(bytes);
        setInput(bytes, 0, bytes.length);
        given = input;
    }

    @Substitute
    public int getRemaining() { return stream.avail_in; }

    @Substitute
    public boolean needsInput() { return stream.avail_in <= 0; }

    @Substitute
    public boolean needsDictionary() { return false; }

    @Substitute
    public boolean finished() { return ended; }

    @Substitute
    boolean hasPendingOutput() { return false; }

    @Substitute
    public int inflate(byte[] output, int from, int length) throws DataFormatException {
        if (ended || length == 0) return 0;
        int before = stream.avail_in;
        stream.setOutput(output, from, length);
        int result = stream.inflate(JZlib.Z_SYNC_FLUSH);
        if (given != null) given.position(given.position() + before - stream.avail_in);
        // A buffer error says that there is no more to read or no more room.
        if (result == JZlib.Z_STREAM_END) ended = true;
        else if (result != JZlib.Z_OK && result != JZlib.Z_BUF_ERROR) throw new DataFormatException(stream.msg);
        return length - stream.avail_out;
    }

    @Substitute
    public int inflate(ByteBuffer output) throws DataFormatException {
        byte[] bytes = new byte[output.remaining()];
        int count = inflate(bytes, 0, bytes.length);
        output.put(bytes, 0, count);
        return count;
    }

    @Substitute
    public long getBytesRead() { return stream.total_in; }

    @Substitute
    public long getBytesWritten() { return stream.total_out; }

    @Substitute
    public void end() { given = null; }
}

/** The compiler's reader of jars maps them to memory, and its jars' files are made of what it finds there: here of {@link WebJar}'s. */
@TargetClass(className = "org.jetbrains.kotlin.cli.jvm.compiler.jarfs.FastJarHandler", onlyWith = Web.class)
final class UnmappedJar {
    @Alias private final FastJarFileSystem fileSystem;
    @Alias private final File file;
    @Alias private final VirtualFile myRoot;
    @Alias private final byte[] cachedManifest;
    @Inject private final WebJar jar;

    @Substitute
    UnmappedJar(FastJarFileSystem system, String path) throws IOException {
        var handler = (FastJarHandler) (Object) this;
        fileSystem = system;
        file = new File(path);
        cachedManifest = null;
        jar = new WebJar(file.toPath());
        var root = new FastJarVirtualFile(handler, "", -1, null, null);
        myRoot = root;
        Map<String, FastJarVirtualFile> directories = new HashMap<>();
        directories.put("", root);
        for (var entry : jar.getEntries()) {
            String name = entry.getName();
            if (entry.isDirectory()) {
                getOrCreateDirectory(name.substring(0, name.length() - 1), directories);
                continue;
            }
            int slash = name.lastIndexOf('/');
            new FastJarVirtualFile(handler, name.substring(slash + 1), entry.getSize(), getOrCreateDirectory(name.substring(0, Math.max(slash, 0)), directories),
                new ZipEntryDescription(name, entry.getSize(), entry.getSize(), 0, ZipEntryDescription.CompressionKind.PLAIN, name.length()));
        }
        for (var directory : directories.values()) directory.initChildrenArrayFromList();
    }

    @Alias
    private native FastJarVirtualFile getOrCreateDirectory(CharSequence name, Map<String, FastJarVirtualFile> directories);

    @Substitute
    public byte[] contentsToByteArray(ZipEntryDescription entry) throws IOException {
        try (var from = jar.getEntry(entry.getRelativePath().toString()).getInputStream()) { return from.readAllBytes(); }
    }
}

/** The compiler asks whether it can unmap a jar, and where not, warns that it will be slower. */
@TargetClass(className = "org.jetbrains.kotlin.cli.jvm.compiler.jarfs.FastJarFileSystem", innerClass = "Companion", onlyWith = Web.class)
final class NothingMapped {
    @Substitute
    public FastJarFileSystem createIfUnmappingPossible() { return (FastJarFileSystem) (Object) new UnmappedJars(null); }
}

@TargetClass(className = "org.jetbrains.kotlin.cli.jvm.compiler.jarfs.FastJarFileSystem", onlyWith = Web.class)
final class UnmappedJars {
    @Alias
    UnmappedJars(Function1<? super MappedByteBuffer, Unit> unmap) {}
}

/** IntelliJ's own reader of jars, which the compiler uses for some. */
@TargetClass(className = "org.jetbrains.kotlin.com.intellij.openapi.vfs.impl.ZipHandlerBase", onlyWith = Web.class)
final class OpenJar {
    @Substitute
    public static GenericZipFile getZipFileWrapper(Path jar) throws IOException { return new WebJar(jar); }
}

final class WebJar implements GenericZipFile {
    private final FileSystem files;
    private final Map<String, GenericZipEntry> entries = new LinkedHashMap<>();

    WebJar(Path jar) throws IOException {
        files = FileSystems.newFileSystem(jar);
        Path root = files.getPath("/");
        try (var all = Files.walk(root)) {
            for (Path path : (Iterable<Path>) all.filter(it -> !it.equals(root))::iterator) {
                boolean directory = Files.isDirectory(path);
                String name = path.toString().substring(1);
                if (directory && !name.endsWith("/")) name += "/";
                entries.put(name, new Entry(path, name, directory, directory ? 0 : Files.size(path)));
            }
        }
    }

    @Override
    public GenericZipEntry getEntry(String name) { return entries.get(name); }

    @Override
    public List<GenericZipEntry> getEntries() { return List.copyOf(entries.values()); }

    @Override
    public void close() throws IOException { files.close(); }

    private record Entry(Path path, String name, boolean directory, long size) implements GenericZipEntry {
        @Override public long getSize() { return size; }
        @Override public String getName() { return name; }
        @Override public long getCrc() { return 0; }
        @Override public boolean isDirectory() { return directory; }
        @Override public InputStream getInputStream() throws IOException { return Files.newInputStream(path); }
    }
}
