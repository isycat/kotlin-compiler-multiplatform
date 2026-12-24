"""Compiles the engine to WebAssembly for a page, into browser/build/page. Linux x64, 11 GB of free memory, some 4 minutes.

    ./gradlew :engine:image && ./gradlew --stop && python browser/image.py

GraalVM and Binaryen are downloaded into browser/build/tools.
"""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tarfile

here = Path(__file__).resolve().parent
engine, image = here.parent / "engine/build/image", here / "image"
out, tools, work = (here / "build" / name for name in ("page", "tools", "image"))

GRAALVM = ("https://download.oracle.com/graalvm/25/archive/graalvm-jdk-25.0.4_linux-x64_bin.tar.gz",
           "76007c309f821aaf435bce63162ea0395587fc77350801c81643fe7feea37276")
BINARYEN = ("https://github.com/WebAssembly/binaryen/releases/download/version_123/binaryen-version_123-x86_64-linux.tar.gz",
            "e959f2170af4c20c552e9de3a0253704d6a9d2766e8fdb88e4d6ac4bae9388fe")
ENTRY = "com.isycat.kotlin.compiler.Page"
# Takes a number of a class the image starts with none given (at-build-time.txt).
NUMBERED = "org.jetbrains.kotlin.fir.analysis.diagnostics.FirComposedDiagnosticRendererFactoryKt"
# GraalVM's loader reads the whole module before compiling it: replaced, so the worker compiles it as it downloads.
LOADER = ("""    const file = await runtime.fetchData(wasmPath);
    const result = await WebAssembly.instantiate(file, wasmImports);
""", """    const result = {instance: await WebAssembly.instantiate(config.wasm_module, wasmImports)};
""")


def tool(name, source):
    """The directory a pinned archive holds, unpacked once."""
    url, digest = source
    home = tools / f"{name}-{digest[:12]}"
    if not home.exists():
        tools.mkdir(parents=True, exist_ok=True)
        archive, part = tools / "download", tools / "unpacked"
        subprocess.run(["curl", "-fsSL", "--retry", "2", "-o", str(archive), url], check=True)
        with archive.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                raise SystemExit(f"{url}: digest mismatch")
        shutil.rmtree(part, ignore_errors=True)
        with tarfile.open(archive) as package:
            package.extractall(part, filter="tar")
        next(part.iterdir()).rename(home)
        part.rmdir()
        archive.unlink()
    return home


if not (engine / "stdlib.klib").is_file():
    raise SystemExit(f"{engine} has no stdlib.klib: run ./gradlew :engine:image first")
graal, binaryen = tool("graalvm", GRAALVM), tool("binaryen", BINARYEN)
environment = {**os.environ, "JAVA_HOME": str(graal), "PATH": f"{binaryen / 'bin'}{os.pathsep}{os.environ['PATH']}"}


def run(*command, **options):
    subprocess.run(list(map(str, command)), check=True, env=environment, **options)


shutil.rmtree(work, ignore_errors=True)
for directory in ("jars", "classes", "metadata"):
    (work / directory).mkdir(parents=True)
run(graal / "bin/java", image / "Unlock.java", work / "jars", *sorted(engine.glob("*.jar")))
jars = os.pathsep.join(map(str, sorted((work / "jars").iterdir())))
run(graal / "bin/javac", "-proc:none", "-nowarn", "-d", work / "classes", "--add-modules", "org.graalvm.nativeimage,org.graalvm.webimage.api",
    "-cp", f"{graal / 'lib/svm/builder/svm.jar'}{os.pathsep}{jars}", *sorted((image / "com").rglob("*.java")))
shutil.copyfile(image / "reachability-metadata.json", work / "metadata/reachability-metadata.json")
ready = [line for line in (image / "at-build-time.txt").read_text().splitlines() if not line.startswith("#")]
run(graal / "bin/native-image", "--tool:svm-wasm", "-Ob", "-cp", f"{work / 'classes'}{os.pathsep}{jars}",
    f"-Dstdlib={engine / 'stdlib.klib'}", f"--initialize-at-build-time={','.join([ENTRY, *ready])}", f"--initialize-at-run-time={NUMBERED}",
    "-H:+UnlockExperimentalVMOptions", f"-H:ConfigurationFileDirectories={work / 'metadata'}", "-H:-AutoRunVM", ENTRY, "k2", cwd=work)

shutil.rmtree(out, ignore_errors=True)
shutil.copytree(here / "licences", out / "licences")
script = (work / "k2.js").read_text()
if script.count(LOADER[0]) != 1:
    raise SystemExit("GraalVM's loader has changed: see LOADER")
(out / "k2.js").write_text(script.replace(*LOADER).replace(
    'const wasmPath = config.wasm_path || runtime.getCurrentFile() + ".wasm";\n', ""))
wasm = (work / "k2.js.wasm").read_bytes()
(out / "k2.wasm").write_bytes(wasm)
for name in ("browser.js", "worker.js"):
    (out / name).write_text((here / "page" / name).read_text().replace("K2_SIZE", str(len(wasm))))
(out / "licences/graalvm").mkdir()
# GraalVM's part in the image is under its own terms, which let it be given away free of charge only.
for name in ("LICENSE.txt", "license-information-user-manual.zip"):
    shutil.copyfile(graal / name, out / "licences/graalvm" / name)
shutil.copyfile(here.parent / "LICENSE", out / "licences/LICENSE")
shutil.rmtree(work)
print(out)
