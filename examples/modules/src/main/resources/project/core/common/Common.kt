package core

/** Each platform's own. */
expect fun platform(): String

internal fun hidden() = "core's own"

fun greeting() = "Hello from ${platform()}, by ${hidden()}"
