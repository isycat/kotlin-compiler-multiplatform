#!/usr/bin/env python3
"""publication-check.py against a repository of its own on this machine, which refuses a second upload of a file as
repo.isycat.com does. Run: python3 scripts/test_publication_check.py. Standard library only."""
import contextlib, hashlib, importlib.util, io, json, os, shutil, sys, tempfile, threading, unittest, zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("publication_check", os.path.join(HERE, "publication-check.py"))
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)
check.time.sleep = lambda seconds: None  # the pauses between tries of a busy repository


class Repository(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def answer(self, status, body=b""):
        self.send_response(status)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path = self.path.lstrip("/")
        status = self.server.broken_reads.get(path)
        if status:
            return self.answer(status)
        files = self.server.files
        if path.endswith("/"):
            names = [f[len(path):] for f in files if f.startswith(path) and "/" not in f[len(path):]]
            return self.answer(200, "".join(f'<a href="{n}">{n}</a>' for n in names).encode()) if names else self.answer(404)
        self.answer(200, files[path]) if path in files else self.answer(404)

    def do_PUT(self):
        path = self.path.lstrip("/")
        body = self.rfile.read(int(self.headers["Content-Length"]))
        server = self.server
        with server.lock:
            server.puts.append(path)
            if path in server.refused:
                return self.answer(400)
            if path in server.files and "maven-metadata.xml" not in path and "-SNAPSHOT/" not in path:
                return self.answer(409)
            server.files[path] = body
            if path in server.lost_answers:  # stored, but the client is told the server failed
                server.lost_answers.remove(path)
                return self.answer(502)
        self.answer(201)


def jar(text):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as z:
        z.writestr("a/A.class", text)
    return out.getvalue()


ROOT = "com.isycat:lib:1.0.0"
JVM = "com.isycat:lib-jvm:1.0.0"
ROOT_DIR = "com/isycat/lib/1.0.0"
JVM_DIR = "com/isycat/lib-jvm/1.0.0"


class PublicationTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.directory)
        self.stage = os.path.join(self.directory, "stage")
        self.manifest = os.path.join(self.directory, "manifest.txt")
        self.allowed = self.write(os.path.join(self.directory, "allowed.txt"), "")
        self.write(self.manifest, f"{ROOT}\n{JVM}\n")
        self.publication()
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Repository)
        self.server.files, self.server.puts, self.server.broken_reads = {}, [], {}
        self.server.refused, self.server.lost_answers = set(), set()
        self.server.lock = threading.Lock()
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.repo = f"http://127.0.0.1:{self.server.server_address[1]}"
        os.environ["ISYCAT_REPO_MASTER_TOKEN"] = "test"

    def write(self, path, content):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f:
            f.write(content.encode() if isinstance(content, str) else content)
        return path

    def publication(self, dependency=None):
        """A multiplatform library: a root that redirects to its JVM artifact, as Gradle stages one."""
        content = jar("jvm")
        named = {"url": "lib-jvm-1.0.0.jar", "sha256": hashlib.sha256(content).hexdigest()}
        dependencies = [{"group": "com.isycat", "module": dependency, "version": {"requires": "1.0.0"}}] if dependency else []
        root = {"variants": [{"name": "jvm", "available-at": {"group": "com.isycat", "module": "lib-jvm", "version": "1.0.0"}},
                             {"name": "common", "files": [{"url": "lib-1.0.0.jar"}]}]}
        self.write(f"{self.stage}/{ROOT_DIR}/lib-1.0.0.jar", jar("common"))
        self.write(f"{self.stage}/{ROOT_DIR}/lib-1.0.0.pom", "<project/>")
        self.write(f"{self.stage}/{ROOT_DIR}/lib-1.0.0.module", json.dumps(root))
        self.write(f"{self.stage}/{JVM_DIR}/lib-jvm-1.0.0.jar", content)
        self.write(f"{self.stage}/{JVM_DIR}/lib-jvm-1.0.0.pom", "<project/>")
        self.write(f"{self.stage}/{JVM_DIR}/lib-jvm-1.0.0.module",
                   json.dumps({"variants": [{"name": "jvm", "files": [named], "dependencies": dependencies}]}))
        for artifact in ("lib", "lib-jvm"):
            self.write(f"{self.stage}/com/isycat/{artifact}/maven-metadata.xml",
                       "<metadata><versioning><versions><version>1.0.0</version></versions></versioning></metadata>")

    def run_check(self, name, *args):
        """(passed, output) of one command."""
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            try:
                getattr(check, name)(*args)
            except SystemExit as e:
                return False, out.getvalue() + str(e)
        return True, out.getvalue()

    def assert_passes(self, name, *args):
        passed, out = self.run_check(name, *args)
        self.assertTrue(passed, out)
        return out

    def assert_fails(self, text, name, *args):
        passed, out = self.run_check(name, *args)
        self.assertFalse(passed, out)
        self.assertIn(text, out)

    def publish(self):
        self.assert_passes("stage", self.manifest, self.stage)
        self.assert_passes("absent", self.manifest, self.stage, self.repo)
        self.assert_passes("upload", self.manifest, self.stage, self.repo)
        self.assert_passes("remote", self.manifest, self.stage, self.repo)

    def test_publishes_everything_files_first_and_the_redirecting_root_after_what_it_leads_to(self):
        self.publish()
        order = self.server.puts
        jvm_jar = order.index(f"{JVM_DIR}/lib-jvm-1.0.0.jar")
        root_jar = order.index(f"{ROOT_DIR}/lib-1.0.0.jar")
        jvm_module = order.index(f"{JVM_DIR}/lib-jvm-1.0.0.module")
        root_module = order.index(f"{ROOT_DIR}/lib-1.0.0.module")
        self.assertLess(max(jvm_jar, root_jar), jvm_module)
        self.assertLess(jvm_module, root_module)
        self.assertLess(root_module, order.index("com/isycat/lib/maven-metadata.xml"))

    def test_a_failed_upload_leaves_nothing_usable_and_running_it_again_completes_it(self):
        self.server.refused.add(f"{JVM_DIR}/lib-jvm-1.0.0.jar")
        self.assert_fails("not stored", "upload", self.manifest, self.stage, self.repo)
        self.assertEqual([], [f for f in self.server.files if f.endswith((".pom", ".module", ".xml"))])
        self.server.refused.clear()
        out = self.assert_passes("absent", self.manifest, self.stage, self.repo)
        self.assertIn("completes them", out)
        self.publish()

    def test_a_version_half_there_with_other_bytes_is_refused_before_any_upload(self):
        self.server.files[f"{JVM_DIR}/lib-jvm-1.0.0.jar"] = jar("another build")
        self.assert_fails("other bytes", "absent", self.manifest, self.stage, self.repo)
        self.assertEqual([], self.server.puts)

    def test_a_stored_file_whose_answer_was_lost_is_stored(self):
        self.server.lost_answers.add(f"{JVM_DIR}/lib-jvm-1.0.0.jar")
        self.publish()

    def test_a_file_larger_than_the_repository_takes_is_refused_before_any_upload(self):
        largest = check.LARGEST
        self.addCleanup(setattr, check, "LARGEST", largest)
        check.LARGEST = os.path.getsize(f"{self.stage}/{JVM_DIR}/lib-jvm-1.0.0.jar") - 1
        self.assert_fails("takes at most", "stage", self.manifest, self.stage)

    def test_an_artifact_needed_at_the_version_and_not_published_is_refused(self):
        self.publication(dependency="lib-extra")
        self.assert_fails("lib-extra", "stage", self.manifest, self.stage)

    def test_a_redirect_to_an_artifact_not_published_is_refused_unless_only_a_mac_builds_it(self):
        self.write(self.manifest, f"{ROOT}\n")
        self.assert_fails("lib-jvm", "stage", self.manifest, self.stage)
        off_mac = self.write(os.path.join(self.directory, "off-mac.txt"), "lib-jvm  # a Mac alone\n")
        self.assert_passes("stage", self.manifest, self.stage, off_mac)

    def test_a_snapshot_is_staged_under_plain_names_and_published_over_itself(self):
        version = "2.0.0-SNAPSHOT"
        base = f"{self.stage}/com/isycat/solo/{version}"
        self.write(self.manifest, f"com.isycat:solo:{version}\n")
        for build in ("1", "2"):
            shutil.rmtree(self.stage)
            content = jar(build)
            stamped = f"{base}/solo-2.0.0-20261222.101010-1"
            self.write(f"{stamped}.jar", content)
            self.write(f"{stamped}.pom", "<project/>")
            self.write(f"{stamped}.module", json.dumps({"variants": [{"name": "jvm", "files": [{"url": f"solo-{version}.jar"}]}]}))
            self.write(f"{base}/maven-metadata.xml", "<metadata><versioning><snapshot><buildNumber>1</buildNumber></snapshot></versioning></metadata>")
            self.write(f"{self.stage}/com/isycat/solo/maven-metadata.xml",
                       f"<metadata><versioning><versions><version>{version}</version></versions></versioning></metadata>")
            self.publish()
            self.assertEqual(content, self.server.files[f"com/isycat/solo/{version}/solo-{version}.jar"])
        self.assertNotIn(b"buildNumber", self.server.files[f"com/isycat/solo/{version}/maven-metadata.xml"])

    def test_releases_and_snapshots_are_listed_apart(self):
        held = b"<metadata><versioning><release>1.0.0</release><versions><version>1.0.0</version><version>1.1.0-SNAPSHOT</version></versions></versioning></metadata>"
        for version, listed, left in (("1.1.0", "1.0.0", "1.1.0-SNAPSHOT"), ("1.2.0-SNAPSHOT", "1.1.0-SNAPSHOT", "1.0.0")):
            merged = check.merged_metadata(held, held, version).decode()
            self.assertIn(f"<version>{version}</version>", merged)
            self.assertIn(f"<version>{listed}</version>", merged)
            self.assertNotIn(f"<version>{left}</version>", merged)

    def test_a_fix_of_an_older_version_is_not_named_the_newest(self):
        def held(latest, release):
            return f"<metadata><versioning><latest>{latest}</latest><release>{release}</release><versions><version>{release}</version></versions></versioning></metadata>".encode()
        for latest, release, version, newest, newest_release in (
            ("1.2.0-SNAPSHOT", "1.1.0", "1.1.1", "1.2.0-SNAPSHOT", "1.1.1"),
            ("1.2.0", "1.2.0", "1.1.1", "1.2.0", "1.2.0"),
            ("1.2.0-SNAPSHOT", "1.1.1", "1.2.0", "1.2.0", "1.2.0"),
            ("1.9.0", "1.9.0", "1.10.0", "1.10.0", "1.10.0"),
        ):
            merged = check.merged_metadata(held(latest, release), held(latest, release), version).decode()
            self.assertIn(f"<version>{version}</version>", merged)
            self.assertIn(f"<latest>{newest}</latest>", merged)
            self.assertIn(f"<release>{newest_release}</release>", merged)

    def test_the_file_moves_past_a_release_and_a_released_number_has_no_snapshot(self):
        properties = self.write(os.path.join(self.directory, "gradle.properties"), "a=b\nversion=1.2.0-SNAPSHOT\n")
        self.assert_passes("next_version", properties, "1.1.3")
        self.assertIn("version=1.2.0-SNAPSHOT", open(properties).read())
        self.assert_passes("next_version", properties, "1.2.0")
        self.assertIn("a=b\nversion=1.3.0-SNAPSHOT\n", open(properties).read())
        out = self.assert_passes("snapshot", properties, self.repo)
        self.assertEqual("1.3.0-SNAPSHOT", out.strip())

    def test_what_earlier_releases_offered_is_not_taken_as_nothing_when_the_repository_fails(self):
        self.server.broken_reads["com/isycat/lib/maven-metadata.xml"] = 500
        self.assert_fails("not known", "keeps", self.manifest, self.stage, self.repo, self.allowed)


if __name__ == "__main__":
    unittest.main(warnings="ignore")
