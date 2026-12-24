package answers;

import java.nio.charset.StandardCharsets;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.ObjectHandle;
import org.graalvm.nativeimage.ObjectHandles;
import org.graalvm.nativeimage.UnmanagedMemory;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CTypeConversion;
import org.graalvm.word.WordFactory;

/**
 * The compiler's C functions: sessions of {@link KotlinSession}, held by handles. Texts are UTF-8 and end
 * with a 0. One thread at a time asks a session.
 */
final class Library {
    private Library() {}

    /** A session for [arguments], a line each, as `KotlinSession.main` takes them; 0 where they name none that can be made. */
    @CEntryPoint(name = "kotlin_open")
    static ObjectHandle open(IsolateThread thread, CCharPointer arguments) {
        try {
            return ObjectHandles.getGlobal().create(KotlinSession.of(text(arguments).split("\n")));
        } catch (Throwable failure) {
            return WordFactory.zero();
        }
    }

    /** What [session] answers [request] with, which `kotlin_free` frees. */
    @CEntryPoint(name = "kotlin_answer")
    static CCharPointer answer(IsolateThread thread, ObjectHandle session, CCharPointer request) {
        byte[] answer = ObjectHandles.getGlobal().<KotlinSession>get(session).answer(text(request)).getBytes(StandardCharsets.UTF_8);
        CCharPointer copy = UnmanagedMemory.malloc(WordFactory.unsigned(answer.length + 1));
        CTypeConversion.asByteBuffer(copy, answer.length).put(answer);
        copy.write(answer.length, (byte) 0);
        return copy;
    }

    @CEntryPoint(name = "kotlin_free")
    static void free(IsolateThread thread, CCharPointer answer) {
        UnmanagedMemory.free(answer);
    }

    @CEntryPoint(name = "kotlin_close")
    static void close(IsolateThread thread, ObjectHandle session) {
        ObjectHandles.getGlobal().<KotlinSession>get(session).close();
        ObjectHandles.getGlobal().destroy(session);
    }

    private static String text(CCharPointer of) {
        int length = 0;
        while (of.read(length) != 0) length++;
        byte[] bytes = new byte[length];
        CTypeConversion.asByteBuffer(of, length).get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
