"""Compares the library in native/build/library with the engine on a JVM: `python native/test.py`. Every answer must be the same.

The JDK whose classes the code uses is JAVA_HOME's, and the one that compiled the library is out of reach meanwhile, as on
every other machine."""
import contextlib
import ctypes
import json
import os
from pathlib import Path
import platform
import re
import subprocess
import sys
import time

here = Path(__file__).resolve().parent
sys.path.append(str(here.parent / "scripts"))
from graalvm import graalvm
import cases

engine, graal = here.parent / "engine/build/image", graalvm()
file = here / "build/library" / ("kotlin-compiler" + {"Windows": ".dll", "Darwin": ".dylib"}.get(platform.system(), ".so"))

if platform.system() == "Linux":
    newest = max(int(minor) for minor in re.findall(rb"GLIBC_2\.(\d+)", file.read_bytes()))
    print(f"Needs glibc 2.{newest}")
    if "--glibc" in sys.argv and newest > 28:
        raise SystemExit("It must load on glibc 2.28")

library = ctypes.CDLL(str(file))
pointer, text = ctypes.c_void_p, ctypes.c_char_p
for name, result, *arguments in [
    ("graal_create_isolate", ctypes.c_int, pointer, pointer, pointer), ("graal_tear_down_isolate", ctypes.c_int, pointer),
    ("kotlin_open", pointer, pointer, text), ("kotlin_answer", pointer, pointer, pointer, text),
    ("kotlin_free", None, pointer, pointer), ("kotlin_close", None, pointer, pointer),
]:
    getattr(library, name).restype, getattr(library, name).argtypes = result, arguments


def on_jvm(arguments, requests):
    java = graal / "bin" / ("java.exe" if platform.system() == "Windows" else "java")
    ran = subprocess.run([java, "-cp", str(engine / "*"), "com.isycat.kotlin.compiler.KotlinSession", *arguments],
                         input="\n".join(requests).encode(), stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True)
    return ran.stdout.decode().splitlines()


def in_library(arguments, requests):
    isolate, thread = pointer(), pointer()
    start = time.perf_counter()
    assert library.graal_create_isolate(None, ctypes.byref(isolate), ctypes.byref(thread)) == 0
    session = library.kotlin_open(thread, "\n".join(arguments).encode())
    assert session, "kotlin_open made no session"
    answers, times = [], []
    for request in requests:
        answer = library.kotlin_answer(thread, session, request.encode())
        answers.append(ctypes.string_at(answer).decode())
        library.kotlin_free(thread, answer)
        times.append(time.perf_counter() - start)
        start = time.perf_counter()
    library.kotlin_close(thread, session)
    assert library.graal_tear_down_isolate(thread) == 0
    print(f"{len(answers)} answers, the first after {times[0] * 1000:.0f} ms, all in {sum(times):.1f} s")
    return answers


@contextlib.contextmanager
def without_the_compiling_jdk():
    modules = graal / "lib/modules"
    away = modules.rename(modules.with_name("modules.away"))
    try:
        yield
    finally:
        away.rename(modules)


jdk = Path(os.environ["JAVA_HOME"])
assert jdk.resolve() != graal.resolve(), "JAVA_HOME must be another JDK than GraalVM"
# A class that GraalVM's JDK has and Java 21 has not: an answer that knows it was read from the wrong JDK.
newer = json.dumps(["check", [["Newer.kt", "val newer = java.lang.IO::class"]]])
failed = False
for arguments, requests in (([str(engine / "stdlib.klib")], cases.WEB), (cases.jvm(engine, jdk), [*cases.requests(), newer]), (cases.plugins(engine, jdk), cases.plugged())):
    expected = on_jvm(arguments, requests)
    with without_the_compiling_jdk():
        answers = in_library(arguments, requests)
    assert len(expected) == len(requests)
    # A failure's name is an answer too, and the same on both: none may be one.
    for request, wanted, answer in zip(requests, expected, answers):
        if answer != wanted or answer.startswith('"'):
            failed = True
            print(f"{json.loads(request)[0]} {json.loads(request)[2:]}:\n  JVM     {wanted[:300]}\n  library {answer[:300]}")
if failed:
    raise SystemExit("The library's answers are not the engine's")
print("Every answer is the engine's on a JVM")
