package com.isycat.kotlin.compiler;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Inject;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.zip.ZipException;

// java.util.zip.ZipFile in a page, with which the compiler finds a plugin in its jar, and plugins read libraries' jars. The class
// library looks for the file past a page's own, and reads it with RandomAccessFile, which GraalVM can't open there: here a channel does.

@TargetClass(className = "java.util.zip.ZipFile", innerClass = "Source", onlyWith = Web.class)
final class WebZipSource {
    @Alias private WebZipKey key;
    @Alias private int refs;
    @Alias private int manifestPos;
    @Alias private boolean startsWithLoc;
    @Alias private byte[] comment;
    @Inject @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.Reset) private SeekableByteChannel channel;

    @Substitute
    static WebZipSource get(File file, boolean toDelete, WebZipCoder coder) throws IOException {
        if (toDelete) throw new UnsupportedOperationException("ZipFile.OPEN_DELETE");
        return new WebZipSource(new WebZipKey(file, Files.readAttributes(file.toPath(), BasicFileAttributes.class), coder.charset()), false, coder);
    }

    @Substitute
    private WebZipSource(WebZipKey key, boolean toDelete, WebZipCoder coder) throws IOException {
        this.key = key;
        refs = 1;
        manifestPos = -1;
        channel = Files.newByteChannel(key.file.toPath());
        try {
            initCEN(-1, coder);
            startsWithLoc = ReadAt.all(channel, 0, 4).getInt() == 0x04034b50;
        } catch (IOException failure) {
            channel.close();
            throw failure;
        }
    }

    @Alias
    private native void initCEN(int known, WebZipCoder coder) throws IOException;

    /** The end of a zip says where its list of entries is. A comment of up to 65,535 bytes may follow it. */
    @Substitute
    private WebZipEnd findEND() throws IOException {
        long size = channel.size();
        if (size < 22) throw new ZipException(size == 0 ? "zip file is empty" : "zip END header not found");
        int length = (int) Math.min(size, 22 + 0xffff);
        ByteBuffer last = ReadAt.all(channel, size - length, length);
        for (int at = length - 22; at >= 0; at--) {
            if (last.getInt(at) != 0x06054b50) continue;
            WebZipEnd end = new WebZipEnd();
            end.centot = Short.toUnsignedInt(last.getShort(at + 10));
            end.cenlen = Integer.toUnsignedLong(last.getInt(at + 12));
            end.cenoff = Integer.toUnsignedLong(last.getInt(at + 16));
            end.endpos = size - length + at;
            // A zip of more entries than 65,535 has a second end before this one, and what stands before that tells where.
            if (end.endpos >= 20) {
                ByteBuffer second = ReadAt.all(channel, end.endpos - 20, 20);
                if (second.getInt(0) == 0x07064b50) end.endpos = second.getLong(8);
            }
            long list = end.endpos - end.cenlen;
            if (end.cenlen > 0 && (list < 0 || ReadAt.all(channel, list, 4).getInt() != 0x02014b50)) continue;
            int said = Math.min(Short.toUnsignedInt(last.getShort(at + 20)), length - at - 22);
            if (said > 0) last.get(at + 22, comment = new byte[said]);
            return end;
        }
        throw new ZipException("zip END header not found");
    }

    @Substitute
    private int readFullyAt(byte[] into, int from, int length, long at) throws IOException { return ReadAt.all(channel, into, from, length, at); }

    @Substitute
    private int readAt(byte[] into, int from, int length, long at) throws IOException { return ReadAt.some(channel, into, from, length, at); }

    @Substitute
    private void close() throws IOException { channel.close(); }
}

@TargetClass(className = "java.util.zip.ZipFile", innerClass = {"Source", "Key"}, onlyWith = Web.class)
final class WebZipKey {
    @Alias File file;

    @Alias
    WebZipKey(File file, BasicFileAttributes attributes, Charset charset) {}
}

@TargetClass(className = "java.util.zip.ZipFile", innerClass = {"Source", "End"}, onlyWith = Web.class)
final class WebZipEnd {
    @Alias long centot;
    @Alias long cenlen;
    @Alias long cenoff;
    @Alias long endpos;

    @Alias
    WebZipEnd() {}
}

@TargetClass(className = "java.util.zip.ZipCoder", onlyWith = Web.class)
final class WebZipCoder {
    @Alias
    native Charset charset();
}

/** Reads a channel at a place in it. */
final class ReadAt {
    static int some(SeekableByteChannel channel, byte[] into, int from, int length, long at) throws IOException {
        channel.position(at);
        return channel.read(ByteBuffer.wrap(into, from, length));
    }

    static int all(SeekableByteChannel channel, byte[] into, int from, int length, long at) throws IOException {
        for (int done = 0; done < length;) {
            int count = some(channel, into, from + done, length - done, at + done);
            if (count < 0) throw new EOFException();
            done += count;
        }
        return length;
    }

    static ByteBuffer all(SeekableByteChannel channel, long at, int length) throws IOException {
        byte[] bytes = new byte[length];
        all(channel, bytes, 0, length, at);
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }
}
