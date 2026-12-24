package app

import core.greeting
import core.hidden

// Another module's `internal`, and a wrong type.
val seen = hidden()
val length: Int = greeting()
