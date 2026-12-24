package com.isycat.kotlin.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Code for a JVM: over a JDK's classes and a class path's, compiled as `kotlinc`'s arguments say. */
class JvmTargetTest {
    private val jars = System.getProperty("java.class.path").split(File.pathSeparator).filter { "kotlin-stdlib" in it }.map(::File)

    private fun problems(text: String, vararg arguments: String) = KotlinSession(Target.Jvm(File(System.getProperty("java.home")), jars, arguments.asList())).use { session ->
        Regex("\"([A-Z_]{5,})\"").findAll(session.answer("""["check", [["Main.kt", "${text.replace("\"", "\\\"").replace("\n", "\\n")}"]]]""")).map { it.groupValues[1] }.toList()
    }

    @Test
    fun resolvesTheJdksModulesAndTheClassPath() {
        assertEquals(emptyList(), problems("fun f(m: java.util.concurrent.ConcurrentHashMap<String, Int>) = m.computeIfAbsent(\"a\") { it.length }\nval c = java.net.http.HttpClient.newHttpClient()"))
        assertEquals(listOf("INITIALIZER_TYPE_MISMATCH"), problems("val s: String = listOf(1).first()"))
        assertEquals(listOf("UNRESOLVED_REFERENCE"), problems("val a: JsAny? = null"))
    }

    @Test
    fun compilesAsTheArgumentsSay() {
        val record = "@JvmRecord data class A(val x: Int)"
        assertEquals(listOf("JVM_RECORDS_ILLEGAL_BYTECODE_TARGET"), problems(record, "-jvm-target", "11"))
        assertEquals(emptyList(), problems(record, "-jvm-target", "17"))
    }
}
