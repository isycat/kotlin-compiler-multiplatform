package com.isycat.kotlin.compiler.gradle;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.gradle.api.GradleException;
import org.gradle.process.ExecOperations;

/** The pinned tools an image is built with, each downloaded and unpacked once into {@code directory}. */
record Tools(Path directory, ExecOperations processes) {
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows"), MAC = System.getProperty("os.name").startsWith("Mac");

    /** A tool's archive for each system, and its SHA-256. */
    record Tool(String name, String url, String linux, String linuxDigest, String windows, String windowsDigest, String mac, String macDigest) {}

    static final Tool GRAALVM = new Tool("graalvm", "https://download.oracle.com/graalvm/25/archive/graalvm-jdk-25.0.4_",
        "linux-x64_bin.tar.gz", "76007c309f821aaf435bce63162ea0395587fc77350801c81643fe7feea37276",
        "windows-x64_bin.zip", "5198b29a6448cb72b9a3cef10866723e2d1e2ec4799561a344e032bb7c61e555",
        "macos-aarch64_bin.tar.gz", "0b79e23c133facbad2f7aa55a3b76d17bd59d2fa15e2735bb63391ace223fd13");
    /** For an image that loads classes as it runs: 25.0.4 can't load one that names a nested class. This one can't make the compiler's page. */
    static final Tool GRAALVM_LOADING = new Tool("graalvm-loading", "https://gds.oracle.com/download/graal/25i6/archive/graalvm-jdk-25i6-25.0.5.1_",
        "linux-x64_bin.tar.gz", "c258365739c022ee2189bc83dac72c3627f34cb0b02668e4bd3969380ed54b69",
        "windows-x64_bin.zip", "df911e6099eed9242d305f7ca31ec7f14ed9168f313c4953523b4e73a63c86f0",
        "macos-aarch64_bin.tar.gz", "5c0182f80bff02da9266a9928606e65ea2ac53a8cdb195fb3680972378e4e192");
    static final Tool BINARYEN = new Tool("binaryen", "https://github.com/WebAssembly/binaryen/releases/download/version_123/binaryen-version_123-",
        "x86_64-linux.tar.gz", "e959f2170af4c20c552e9de3a0253704d6a9d2766e8fdb88e4d6ac4bae9388fe",
        "x86_64-windows.tar.gz", "7b3568424a0f871a52865d5c78177db646b1832a8c487321e27703103f936880",
        "arm64-macos.tar.gz", "74428be348c1a09863e7b642a1fa948cabf8ec9561052233d8288e941951725b");

    /** The directory that {@code tool}'s archive holds. */
    Path archive(Tool tool) throws IOException {
        String system = System.getProperty("os.arch").equals("aarch64") ? "arm64" : "x64";
        if (!system.equals(MAC ? "arm64" : "x64")) throw new GradleException("No " + tool.name + " is pinned for this system: Linux x64, Windows x64 and macOS Arm64 are");
        String name = WINDOWS ? tool.windows : MAC ? tool.mac : tool.linux, digest = WINDOWS ? tool.windowsDigest : MAC ? tool.macDigest : tool.linuxDigest;
        Path home = directory.resolve(tool.name + "-" + digest.substring(0, 12));
        Files.createDirectories(directory);
        // Another build may be downloading it.
        try (var channel = FileChannel.open(directory.resolve(tool.name + ".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE); var lock = channel.lock()) {
            if (Files.exists(home)) return home;
            Path unpacked = Files.createTempDirectory(directory, tool.name), archive = unpacked.resolve("archive");
            download(tool.url + name, digest, archive);
            // Windows' own unpacks zips too; another on the path may take a drive's letter for a computer's name.
            String tar = WINDOWS ? System.getenv("SystemRoot") + "\\System32\\tar.exe" : "tar";
            processes.exec(it -> it.commandLine(tar, "-xf", archive.toString(), "-C", unpacked.toString()));
            Files.delete(archive);
            Path only;
            try (var held = Files.list(unpacked)) { only = held.findFirst().orElseThrow(); }
            Files.move(only, home);
            Files.delete(unpacked);
            return home;
        }
    }

    private static void download(String url, String digest, Path to) throws IOException {
        MessageDigest read;
        try { read = MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        try (InputStream from = new DigestInputStream(URI.create(url).toURL().openStream(), read); OutputStream file = Files.newOutputStream(to)) {
            from.transferTo(file);
        }
        String found = HexFormat.of().formatHex(read.digest());
        if (!found.equals(digest)) throw new GradleException(url + ": digest mismatch, " + found);
    }
}
