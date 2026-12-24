package com.isycat.kotlin.compiler

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a page asks the compiler, over Kotlin/Wasm's standard library, as the page's messages have it. */
class KotlinSessionTest {
    private val session = KotlinSession(listOf(File(System.getProperty("stdlib"))))
    private val api = "src/Api.kt" to "package p\n\n/** Two of it. */\nfun twice(x: Int) = x * 2\n\nclass Tree(val height: Int) { private val age = 1 }\n"

    @AfterTest
    fun close() = session.close()

    private fun ask(what: String, files: List<Pair<String, String>>, vararg numbers: Int): JsonArray {
        val request = buildJsonArray {
            add(what)
            addJsonArray { for ((path, text) in files) addJsonArray { add(path); add(text) } }
            numbers.forEach { add(it) }
        }
        return Json.parseToJsonElement(session.answer(request.toString())).jsonArray
    }

    /** The offers at `|` in [text], the second of two files. */
    private fun offers(text: String): List<JsonArray> {
        val at = text.indexOf('|')
        val start = text.substring(0, at).indexOfLast { !it.isLetterOrDigit() } + 1
        return ask("complete", listOf(api, "src/Use.kt" to text.replace("|", "")), 1, start, at).map { it.jsonArray }
    }

    private fun describe(text: String, name: String) = ask("describe", listOf(api, "src/Use.kt" to text), 1, text.indexOf(name))[0].jsonPrimitive.contentOrNull

    private fun List<JsonArray>.names() = map { it[0].jsonPrimitive.content }

    @Test
    fun offersMembersOfWhatTheCompilerResolved() {
        val members = offers("package p\nfun f(trees: List<Tree>) { trees.map { it.height }.first().toS| }")
        assertContains(members.names(), "toString")
        val own = offers("package p\nfun f(trees: List<Tree>) { trees.first().| }").names()
        assertContains(own, "height")
        assertFalse("age" in own, "a private member is offered")
        val map = offers("package p\nfun f(trees: List<Tree>) { trees.ma| }").first { it[0].jsonPrimitive.content == "map" }
        assertEquals("map {  }", map[3].jsonPrimitive.content)
    }

    @Test
    fun offersNamesOfEveryBufferAndOfWasmsDefaultImports() {
        val names = offers("package p\nfun f() { tw| }").names()
        assertEquals("twice", names.first())
        assertContains(offers("package p\nfun f() { printl| }").names(), "println")
        assertContains(offers("package p\nfun f() { JsAn| }").names(), "JsAny")
    }

    @Test
    fun describesOwnAndLibraryDeclarations() {
        val text = "package p\nval n = twice(2)\nval all = listOf(n).map { it + 1 }"
        assertEquals("fun twice(x: Int)\np · Api.kt\n\nTwo of it.", describe(text, "twice"))
        val map = describe(text, "map").orEmpty()
        assertTrue(map.startsWith("fun <") && "transform" in map, map)
        assertEquals(null, describe(text, "= listOf"))
    }

    @Test
    fun checksOneSourceAsItChecksAll() {
        val files = listOf(api.first to api.second + "val a: Int = \"\"\n", "src/Use.kt" to "package p\nval n: Int = twice(missing)\nval s: String = a\nfun cut(")
        val all = ask("check", files).map { it.jsonArray }
        for (index in files.indices) {
            val own = all.filter { it[0].jsonPrimitive.int == index }.map { it.toString() }.sorted()
            assertTrue(own.isNotEmpty())
            assertEquals(own, ask("check", files, index).map { it.toString() }.sorted())
        }
    }

    /** Offers and descriptions resolve parts of a file: a check after them still finds what the compiler finds, and nothing else. */
    @Test
    fun checksAreWholeAfterOffersAndDescriptions() {
        val good = "package p\nabstract class A { abstract fun size(): Int }\nclass B : A() { val n: Int\n init { n = twice(1) }\n override fun size() = n.coerceAtLeast(2) }"
        val bad = good.replace("twice(1)", "missing")
        describe(good, "coerceAtLeast")
        offers(good.replace("coerceAtLeast", "coerceAt|"))
        assertEquals("[]", ask("check", listOf(api, "src/Use.kt" to good)).toString())
        describe(bad, "coerceAtLeast")
        val problem = ask("check", listOf(api, "src/Use.kt" to bad)).single().jsonArray
        assertEquals(listOf("1", "UNRESOLVED_REFERENCE", "true", bad.indexOf("missing").toString()), problem.take(4).map { it.jsonPrimitive.content })
    }
}
