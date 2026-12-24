package com.isycat.kotlin.compiler;

import com.jcraft.jzlib.JZlib;
import com.oracle.svm.core.annotate.Inject;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DataFormatException;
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

/** The compiler has a second reader of jars, for where memory can't be mapped to a file. */
@TargetClass(className = "org.jetbrains.kotlin.cli.jvm.compiler.jarfs.FastJarFileSystem", innerClass = "Companion", onlyWith = Web.class)
final class NoMappedJars {
    @Substitute
    public UnmappedJars createIfUnmappingPossible() { return null; }
}

@TargetClass(className = "org.jetbrains.kotlin.cli.jvm.compiler.jarfs.FastJarFileSystem", onlyWith = Web.class)
final class UnmappedJars {}

/** And that one asks for a jar here. */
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
