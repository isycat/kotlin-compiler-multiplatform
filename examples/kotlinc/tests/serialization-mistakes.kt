import kotlinx.serialization.Serializable

class Plain
@Serializable class Holds(val plain: Plain)
@Serializable class Parameter(size: Int)
val serializer: Int = Holds.serializer()
