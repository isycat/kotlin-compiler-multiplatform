"""Compiles tests/ with compiler plugins that the native `kotlinc` wasn't built with, on a JVM and natively: `python examples/kotlinc/test.py`.

Both must say the same and make the same files. Needs `installDist nativeImage testFiles`.
"""
import hashlib
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path

example = Path(__file__).resolve().parent
files = example / "build/testFiles"
ending = ".bat" if sys.platform == "win32" else ""
PROGRAMS = {
    "JVM": [str(example / f"build/install/kotlinc/bin/kotlinc{ending}")],
    "native": [str(example / f"build/nativeImage/kotlinc{'.exe' if ending else ''}"), f"-Djava.home={os.environ['JAVA_HOME']}"],
}
OPTIONS = {
    "open": ["plugin:org.jetbrains.kotlin.allopen:annotation=Open"],
    "poko": ["plugin:dev.drewhamilton.poko:enabled=true", "plugin:dev.drewhamilton.poko:pokoAnnotation=dev/drewhamilton/poko/Poko"],
    "metro": ["plugin:dev.zacsweers.metro.compiler:enabled=true"],
}
JARS = {"open": "kotlin-allopen", "compose": "kotlin-compose", "serialization": "kotlin-serialization", "poko": "poko", "metro": "compiler-"}


def compiled(program, source, plugin):
    """What `program` said, and the digest of each file it made."""
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as made:
        jar, = (files / "plugins").glob(JARS[plugin] + "*.jar")
        arguments = [str(source), "-d", made, "-jdk-home", os.environ["JAVA_HOME"], "-no-stdlib", "-no-reflect", "-Xdisable-default-scripting-plugin",
                     "-jvm-target", "21", "-module-name", "test", "-cp", os.pathsep.join(map(str, sorted((files / "libraries").iterdir()))), f"-Xplugin={jar}"]
        for option in OPTIONS.get(plugin, []):
            arguments += ["-P", option]
        started = time.time()
        ran = subprocess.run(PROGRAMS[program] + arguments, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, encoding="utf-8", errors="replace")
        took = time.time() - started
        digests = {file.relative_to(made).as_posix(): hashlib.sha256(file.read_bytes()).hexdigest()[:16] for file in sorted(Path(made).rglob("*")) if file.is_file()}
        return (ran.returncode, re.sub(r"[^\s]*[\\/]tests[\\/]", "", ran.stdout), digests), took


wrong = 0
for source in sorted((example / "tests").glob("*.kt")):
    plugin = source.stem.split("-")[0]
    (java, on_java), (native, natively) = (compiled(program, source, plugin) for program in PROGRAMS)
    expected = 1 if "mistakes" in source.stem else 0
    same = java == native and java[0] == expected and bool(java[2]) != bool(expected)
    print(f"{source.name}: {'the same' if same else 'DIFFERS'}, {len(java[2])} files, exit code {java[0]}, JVM {on_java:.1f} s, native {natively:.1f} s", flush=True)
    if not same:
        wrong += 1
        print("  JVM:", str(java)[:1500], "\n  native:", str(native)[:1500])
sys.exit(1 if wrong else 0)
