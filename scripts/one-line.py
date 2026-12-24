"""Checks that a program written on Kotlin's own compiler stays one: `python scripts/one-line.py <stage> <version>`.

Builds and runs examples/modules on a JVM three times, each a copy that differs by one line of its Gradle build: as it is, with
this repository's plugin; without the plugin, so that nothing of this repository is in it; and that with this repository's
compiler package in place of JetBrains'. All must say and make the same.
"""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

root = Path(__file__).resolve().parents[1]
stage, version = Path(sys.argv[1]).resolve(), sys.argv[2]
gradlew = str(root / ("gradlew.bat" if sys.platform == "win32" else "gradlew"))
PLUGIN = '    id("com.isycat.kotlin-compiler-multiplatform")\n'
COMPILER = '"org.jetbrains.kotlin:kotlin-compiler-embeddable:2.5.0"'


def run(name, change):
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as directory:
        copy = Path(directory) / "modules"
        shutil.copytree(root / "examples/modules", copy, ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin"))
        build = copy / "build.gradle.kts"
        text = build.read_text(encoding="utf-8")
        changed = change(text)
        lines = len(set(text.splitlines()) ^ set(changed.splitlines()))
        print(f"{name}: {lines} line(s) of the build differ", flush=True)
        build.write_text(changed, encoding="utf-8")
        ran = subprocess.run([gradlew, "-q", "-p", str(copy), "run", f"-Prepository={stage}", f"-Pcompiler={version}"],
                             stdout=subprocess.PIPE, encoding="utf-8")
        if ran.returncode:
            raise SystemExit(f"{name}: failed\n{ran.stdout}")
        return ran.stdout


def without_plugin(text):
    assert text.count(PLUGIN) == 1
    return text.replace(PLUGIN, "")


def with_package(text):
    assert text.count(COMPILER) == 1
    return without_plugin(text).replace(COMPILER, f'"com.isycat:kotlin-compiler-multiplatform:{version}"')


official = run("JetBrains' compiler alone", without_plugin)
assert "core for Java: OK" in official and "mistakes for WebAssembly: COMPILATION_ERROR" in official, official
for name, change in (("with this repository's plugin", lambda text: text), ("this repository's package in its place", with_package)):
    if run(name, change) != official:
        raise SystemExit(f"{name}: the program says or makes something else than with JetBrains' compiler alone")
print("The program is the same with JetBrains' compiler and with this repository's")
