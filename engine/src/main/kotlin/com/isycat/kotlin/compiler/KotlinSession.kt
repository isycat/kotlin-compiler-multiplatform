package com.isycat.kotlin.compiler

import java.io.File
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Kotlin's compiler kept running, over [libraries] (Kotlin/Wasm's klibs for JavaScript). It answers requests, each a line of
 * JSON, one at a time: `[what, sources, ...]`, where a source is `[path, text]` and `what` is
 * `check`: every source's problems, or with a source's index that one's alone, each
 * `[source, kind, whether it is an error, start, end, message]`;
 * `complete`, with a source's index and the typed word's start and end: the offers for it, each
 * `[name, kind, detail, what is put in, where the caret goes in that]`;
 * `describe`, with a source's index and an offset: `[what the name there stands for]`, or `[null]`.
 * Offsets are in UTF-16 units. What fails is answered with the failure's name, a string.
 */
class KotlinSession(libraries: List<File>) : AutoCloseable {
    private val analysis = Analysis(libraries)

    fun answer(line: String): String = try {
        val request = Json.parseToJsonElement(line).jsonArray
        val files = request[1].jsonArray.map { it.jsonArray[0].jsonPrimitive.content to it.jsonArray[1].jsonPrimitive.content }
        fun number(at: Int) = request[at].jsonPrimitive.int
        when (val what = request[0].jsonPrimitive.content) {
            "check" -> if (request.size > 2) check(files, number(2)) else check(files)
            "complete" -> complete(files, number(2), number(3), number(4))
            "describe" -> buildJsonArray { add(describe(files, number(2), number(3))?.let(::JsonPrimitive) ?: JsonNull) }
            else -> error("No request $what")
        }.toString()
    } catch (failure: Throwable) {
        // Code nested deeper than the stack too: what was left half resolved is not kept.
        analysis.release()
        JsonPrimitive(failure.javaClass.name).toString()
    }

    override fun close() = analysis.close()

    // Named by their place: two sources may have one file name.
    private fun source(index: Int, text: String) = Source("Buffer$index.kt", text)

    private fun others(files: List<Pair<String, String>>, index: Int) = files.indices.filter { it != index }.map { source(it, files[it].second) }

    private fun check(files: List<Pair<String, String>>) =
        told(analysis.check(files.mapIndexed { index, (_, text) -> source(index, text) }).withIndex())

    private fun check(files: List<Pair<String, String>>, index: Int) =
        told(listOf(IndexedValue(index, analysis.check(source(index, files[index].second), others(files, index)))))

    private fun told(found: Iterable<IndexedValue<List<Problem>>>) = buildJsonArray {
        for ((index, problems) in found) for (problem in problems) addJsonArray {
            add(index)
            add(problem.name)
            add(problem.error)
            add(problem.start)
            add(problem.end)
            add(problem.message)
        }
    }

    private fun complete(files: List<Pair<String, String>>, index: Int, start: Int, end: Int) = buildJsonArray {
        val text = files[index].second
        val placed = source(index, text.substring(0, start) + Completions.PLACEHOLDER + text.substring(end))
        for (offer in Completions.at(analysis.resolvePassing(placed, others(files, index), start), start, text.substring(start, end))) addJsonArray {
            add(offer.text)
            add(offer.kind.name)
            add(offer.detail)
            add(offer.insert)
            add(offer.caretAt)
        }
    }

    private fun describe(files: List<Pair<String, String>>, index: Int, offset: Int): String? {
        val resolved = analysis.resolve(files.mapIndexed { i, (_, text) -> source(i, text) }, index)
        return Description.at(resolved, offset) { name -> files[name.removePrefix("Buffer").removeSuffix(".kt").toInt()].first.substringAfterLast('/').substringAfterLast('\\') }
    }

    companion object {
        /** Answers standard input's requests, a line each, on standard output, over the klibs [libraries] names. */
        @JvmStatic
        fun main(libraries: Array<String>) = KotlinSession(libraries.map(::File)).use { session ->
            val input = System.`in`.bufferedReader(Charsets.UTF_8)
            val output = System.out.bufferedWriter(Charsets.UTF_8)
            while (true) {
                output.appendLine(session.answer(input.readLine() ?: break))
                output.flush()
            }
        }
    }
}
