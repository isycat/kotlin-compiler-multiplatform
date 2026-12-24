package core

// A Kotlin file that uses a Java file of the same module, which uses a Kotlin file of it.
actual fun platform(): String = Machine(Settings(bits = 64)).describe()

class Settings(val bits: Int)
