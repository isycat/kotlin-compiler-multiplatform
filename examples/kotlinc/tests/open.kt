annotation class Open

@Open class Base { fun name() = "base" }
class Derived : Base() { override fun name() = "derived" }
