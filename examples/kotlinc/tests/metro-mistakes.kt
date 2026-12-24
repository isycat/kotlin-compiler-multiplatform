import dev.zacsweers.metro.*

@DependencyGraph class Wrong
@Inject abstract class Abstract
interface Missing
@Inject class Needs(val missing: Missing)
@DependencyGraph interface Graph { val needs: Needs }
val graph: Int = createGraph<Graph>()
