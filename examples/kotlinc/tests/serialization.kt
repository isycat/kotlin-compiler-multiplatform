import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable enum class Kind { @SerialName("a") A, B }
@Serializable sealed interface Shape { val kind: Kind }
@Serializable data class Circle(override val kind: Kind, val radius: Double = 1.0) : Shape
@Serializable data class Group<T>(override val kind: Kind, val parts: List<T>, val names: Map<String, T?> = emptyMap()) : Shape

fun describe() = Group.serializer(Circle.serializer()).descriptor.serialName + Shape.serializer().descriptor.kind
