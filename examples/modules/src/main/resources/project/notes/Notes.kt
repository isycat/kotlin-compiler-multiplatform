package notes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.serialization.Serializable

// Two compiler plugins at work: `serializer()` is written by serialization's, and Compose's rewrites what is @Composable.
@Serializable
data class Note(val title: String, val done: Boolean = false, val parts: List<Note> = emptyList())

val shape = Note.serializer().descriptor

@Composable
fun Notes(notes: List<Note>, line: @Composable (Note, () -> Unit) -> Unit) {
    val opened = remember { mutableStateOf<Note?>(null) }
    for (note in notes) line(note) { opened.value = note }
}
