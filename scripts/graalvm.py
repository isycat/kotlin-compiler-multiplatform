"""The pinned tools an image is built with, downloaded into build/tools once."""
import hashlib
from pathlib import Path
import platform
import shutil
import subprocess
import tarfile
import zipfile

tools = Path(__file__).resolve().parents[1] / "build/tools"

GRAALVM = "https://download.oracle.com/graalvm/25/archive/graalvm-jdk-25.0.4_"
GRAALVMS = {
    ("Linux", "x86_64"): ("linux-x64_bin.tar.gz", "76007c309f821aaf435bce63162ea0395587fc77350801c81643fe7feea37276"),
    ("Windows", "AMD64"): ("windows-x64_bin.zip", "5198b29a6448cb72b9a3cef10866723e2d1e2ec4799561a344e032bb7c61e555"),
    ("Darwin", "arm64"): ("macos-aarch64_bin.tar.gz", "0b79e23c133facbad2f7aa55a3b76d17bd59d2fa15e2735bb63391ace223fd13"),
}


def tool(name, url, digest):
    """The directory a pinned archive holds, unpacked once."""
    home = tools / f"{name}-{digest[:12]}"
    if not home.exists():
        tools.mkdir(parents=True, exist_ok=True)
        archive, part = tools / "download", tools / "unpacked"
        subprocess.run(["curl", "-fsSL", "--retry", "2", "-o", str(archive), url], check=True)
        with archive.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                raise SystemExit(f"{url}: digest mismatch")
        shutil.rmtree(part, ignore_errors=True)
        if url.endswith(".zip"):
            with zipfile.ZipFile(archive) as package:
                package.extractall(part)
        else:
            with tarfile.open(archive) as package:
                package.extractall(part, filter="tar")
        next(part.iterdir()).rename(home)
        part.rmdir()
        archive.unlink()
    return home


def graalvm():
    """GraalVM's home, for the system this runs on."""
    system = platform.system(), platform.machine()
    if system not in GRAALVMS:
        raise SystemExit(f"No GraalVM is pinned for {system}")
    name, digest = GRAALVMS[system]
    home = tool("graalvm", GRAALVM + name, digest)
    return home / "Contents/Home" if system[0] == "Darwin" else home
