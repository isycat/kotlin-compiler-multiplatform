import androidx.compose.runtime.Composable

@Composable fun Label(text: String) { println(text) }
fun outside() { Label("no") }
@Composable fun guarded() { try { Label("no") } finally {} }
fun each() { listOf("a").forEach { Label(it) }; val later = { Label("no") }; later() }
