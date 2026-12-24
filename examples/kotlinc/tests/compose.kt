import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

class Item(val name: String, var count: Int)

@Composable fun Label(text: String, size: Int = 12, onClick: () -> Unit = {}) { if (size > 3) onClick() else println(text) }

@Composable fun Column(items: List<Item>, content: @Composable (Item) -> Unit) { for (item in items) content(item) }

@Composable fun Screen(items: List<Item>) {
    var chosen by remember { mutableStateOf<Item?>(null) }
    Column(items) { item -> Label(item.name + item.count, onClick = { chosen = item }) }
    chosen?.let { Label("Chosen: ${it.name}") }
}
