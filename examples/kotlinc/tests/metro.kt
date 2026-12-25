import dev.zacsweers.metro.*

interface Store
@ContributesBinding(AppScope::class) @Inject @SingleIn(AppScope::class) class DiskStore(val path: String) : Store
@Inject class Service(val store: Store, val later: () -> Store, val size: Int)
@AssistedInject class Page(@Assisted val id: String, val service: Service) {
    @AssistedFactory interface Factory { fun make(id: String): Page }
}

@DependencyGraph(AppScope::class) interface AppGraph {
    val service: Service
    val pages: Page.Factory
    @Provides fun size(): Int = 3
    @DependencyGraph.Factory interface Factory { fun create(@Provides path: String): AppGraph }
}

fun main() = println(createGraphFactory<AppGraph.Factory>().create("disk").pages.make("one").service.size)
