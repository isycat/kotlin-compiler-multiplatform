package notes

import kotlinx.serialization.Serializable

// Each found by one of the plugins.
fun show(notes: List<Note>) = Notes(notes) { _, _ -> }

class Plain

@Serializable
class Holder(val plain: Plain)
