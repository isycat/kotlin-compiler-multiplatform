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
