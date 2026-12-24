"""What the library is profiled and tested with: the engine's own sources, checked, edited, completed and described."""
import json
import os
from pathlib import Path
import re

sources = Path(__file__).resolve().parents[1] / "engine/src/main/kotlin"


def jvm(engine, jdk):
    """The arguments of a session for the engine's own code: over the JDK [jdk] and the jars in [engine]."""
    jars = os.pathsep.join(str(jar) for jar in sorted(engine.glob("*.jar")) if not jar.name.startswith("engine") and "multiplatform" not in jar.name)
    return ["-jdk", str(jdk), "-classpath", jars, "-jvm-target", "21"]


def requests():
    files = [[path.name, path.read_text(encoding="utf-8").replace("\r\n", "\n")] for path in sorted(sources.rglob("*.kt"))]
    asked = [["check", files]]
    for index, (name, text) in enumerate(files):
        def edited(added):
            return [*files[:index], [name, text + added], *files[index + 1:]]
        asked.append(["check", files, index])
        asked.append(["check", edited("\nval wrong: Int = missing\n"), index])
        completed = text + '\nval all = listOf("a").fi'
        # Offsets are in UTF-16 units.
        end = len(completed.encode("utf-16-le")) // 2
        asked.append(["complete", edited(completed[len(text):]), index, end - 2, end])
        for call in list(re.finditer(r"\.(\w{4,})\(", text))[::7]:
            asked.append(["describe", files, index, len(text[:call.start(1)].encode("utf-16-le")) // 2])
    return [json.dumps(request) for request in asked]


# Code for a web page: a mistake, a completion and a description.
WEB = [json.dumps(request) for request in [
    ["check", [["Api.kt", "package p\nfun twice(x: Int) = x * 2"], ["Use.kt", "package p\n// \U0001f333\nval n: Int = twice(missing)"]]],
    ["check", [["Main.kt", "import kotlinx.browser.window\nval all: List<String> = listOf(1, 2).map { it.toString() }"]]],
    ["complete", [["Main.kt", "val all = listOf(1).fi"]], 0, 20, 22],
    ["describe", [["Main.kt", "val all = listOf(1)"]], 0, 11],
]]


def plugins(engine, jdk):
    """The arguments of a session with every compiler plugin that is on hand, named as a build names them."""
    libraries = os.pathsep.join(str(jar) for name in ("kotlin-stdlib-2", "kotlinx-serialization-") for jar in sorted(engine.glob(name + "*.jar")))
    named = ",".join(str(jar) for jar in sorted(engine.glob("kotlin-*-compiler-*embeddable-*.jar")))
    return ["-jdk", str(jdk), "-classpath", libraries, "-Xplugin=" + named,
            "-P", "plugin:org.jetbrains.kotlin.samWithReceiver:annotation=p.Receiver",
            "-P", "plugin:org.jetbrains.kotlin.assignment:annotation=p.Assigned"]


# Code that means what it does by the plugins alone, and what each finds wrong in it.
COMPOSE = """package androidx.compose.runtime
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE, AnnotationTarget.TYPE_PARAMETER, AnnotationTarget.PROPERTY_GETTER)
annotation class Composable"""
PLUGGED = """package p
import androidx.compose.runtime.Composable
import kotlinx.serialization.Serializable

@Composable fun Text(text: String) {}
@Composable fun Column(content: @Composable () -> Unit) = content()
@Composable fun right() = Column { Text("a") }
fun wrong() { Text("a") }

@Serializable data class Point(val x: Int)
@Serializable class Unknown(val thread: Thread)
val descriptor = Point.serializer().descriptor

annotation class Receiver
@Receiver fun interface Action<T> { fun run(on: T) }
fun <T> T.with(action: Action<T>) = action.run(this)
val length = StringBuilder().with { append("a") }

annotation class Assigned
@Assigned class Property(var value: String)
fun Property.assign(to: String) { value = to }
class Task(val name: Property)
fun name(task: Task) { task.name = "a"; task.name = 1 }
"""


def plugged():
    files = [["Composable.kt", COMPOSE], ["Main.kt", PLUGGED]]
    completed = PLUGGED + "val all = Point.serial"
    return [json.dumps(request) for request in [
        ["check", files],
        ["complete", [files[0], ["Main.kt", completed]], 1, len(completed) - 6, len(completed)],
        ["describe", files, 1, PLUGGED.index("serializer()")],
        ["describe", files, 1, PLUGGED.index("append(")],
    ]]
