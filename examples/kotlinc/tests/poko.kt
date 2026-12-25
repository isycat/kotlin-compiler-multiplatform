import dev.drewhamilton.poko.Poko

@Poko class Point(val x: Int, val y: Long, val names: List<String>?)
@Poko class Box<T : Any>(val value: T, @Poko.ReadArrayContent val bytes: ByteArray)
