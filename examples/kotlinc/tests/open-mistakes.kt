annotation class Open

class Closed { fun name() = "closed" }
class Derived : Closed() { override fun name() = "derived" }
