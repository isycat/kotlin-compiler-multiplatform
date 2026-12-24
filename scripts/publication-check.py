#!/usr/bin/env python3
"""All-or-nothing publishing: the checks ci.yml runs around the upload.

  expected <expected-file> <manifest> [<off-mac-file>]     the build's publications are exactly the ones the repository promises
  absent   <manifest> <stage-dir> <repo>  no promised artifact has the version yet (the repository refuses a second upload):
                                          nothing of it is on the repository, or only files identical to the staged ones,
                                          which an upload of this stage that failed left there and this one completes
  stage    <manifest> <stage-dir> [<off-mac-file>]
                                          every promised artifact is staged, whole, with every file its metadata names, all
                                          at one version, and every artifact it redirects to or depends on at that version
                                          is promised too
  keeps    <manifest> <stage-dir> <repo> <allowed>
                                          nothing the last releases offered is gone: no capability (test fixtures), file kind
                                          (sources) or target, unless <allowed> names it with its reason: "artifact feature"
                                          for a loss on purpose, "artifact feature moved-to other" for what now is the other
                                          artifact (which must be staged and, for a file, hold every class the old one held)
  upload   <manifest> <stage-dir> <repo>  puts the checked stage on the repository as it is, 32 files at a time: the files
                                          first, then the .pom and .module files that make a version usable (the ones that
                                          redirect to the others last), then each artifact's maven-metadata.xml with the
                                          version added to the list the repository holds, as Gradle's upload would. A file
                                          already there with the same bytes is stored: a failed upload is run again as is
  remote   <manifest> <stage-dir> <repo>  the repository serves every artifact at the version, byte for byte as staged

A -SNAPSHOT version is published over itself: `stage` gives its files the plain -SNAPSHOT names the repository keeps them
under, `absent` lets them be there, and the rest is checked the same. `keeps` compares with releases only.

  snapshot <gradle.properties> <repo>     prints the version a commit's snapshot has, from the file's `version=`; fails
                                          where that version is already released
  next     <gradle.properties> <released> moves the file's version past a release it has not passed (the next minor)

The manifest is written by `./gradlew publicationManifest` (group:artifact:version per publication) and the stage by
`./gradlew publishAllPublicationsToStageRepository`: nothing is uploaded before `expected` and `stage` have passed.
Any failure exits 1 with every problem listed. Standard library only.
"""
import hashlib, json, os, re, sys, time, urllib.error, urllib.request, zipfile

LARGEST = 32 << 20  # What repo.isycat.com takes in one request: more is refused with 413.
ARCHIVES = (".jar", ".klib", ".aar", ".zip")


def read_manifest(path):
    return sorted({l.strip() for l in open(path, encoding="utf-8") if l.strip()})


def each(function, items, threads=16):
    """function over items on sixteen threads (the checks make hundreds of requests), the results in order."""
    from concurrent.futures import ThreadPoolExecutor
    with ThreadPoolExecutor(threads) as pool:
        return list(pool.map(function, items))


def split(coord):
    group, artifact, version = coord.split(":")
    return group, artifact, version


def finish(problems, ok):
    if problems:
        print(f"FAILED: {len(problems)} problem(s), nothing may be published:")
        for p in problems:
            print("  - " + p)
        sys.exit(1)
    print(ok)


def names_in(path):
    """The names a list file holds, one to a line, each with its reason after a #."""
    with open(path, encoding="utf-8") as f:
        return {name for name in (line.split("#")[0].strip() for line in f) if name}


def expected(expected_file, manifest, off_mac_file=None):
    want = names_in(expected_file)
    if off_mac_file:  # artifacts only a Mac builds, left out of a release built where there is none (each with its reason in the file)
        want -= names_in(off_mac_file)
    have = {split(c)[1] for c in read_manifest(manifest)}
    problems = [f"promised but not built: {a}" for a in sorted(want - have)]
    problems += [f"built but not promised (add it to {expected_file}): {a}" for a in sorted(have - want)]
    finish(problems, f"expected: all {len(want)} promised artifacts are built")


def directory(coord):
    group, artifact, version = split(coord)
    return f"{group.replace('.', '/')}/{artifact}/{version}"


def fetch(url, token, tries=1):
    for attempt in range(tries):
        req = urllib.request.Request(url)
        if token:
            req.add_header("Authorization", "Bearer " + token)
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.status, r.read()
        except urllib.error.HTTPError as e:
            status = e.code
            if status == 404:
                break
        except OSError:
            status = 0
        if attempt + 1 < tries:
            time.sleep(10)
    return status, b""


def absent(manifest, stage_dir, repo):
    token = os.environ.get("ISYCAT_REPO_MASTER_TOKEN", "")
    coords = read_manifest(manifest)

    def listed(coord):
        group, artifact, version = split(coord)
        status, body = fetch(f"{repo}/{group.replace('.', '/')}/{artifact}/maven-metadata.xml", token, 3)
        if status not in (200, 404):
            return coord, False, [f"{coord}: the repository answered {status} for its metadata"]
        return coord, status == 200 and f"<version>{version}</version>" in body.decode("utf-8", "replace"), []

    def there(path):
        """(present, problem) for one staged file: absent is fine, identical is left from an upload of these bytes."""
        status, served = fetch(f"{repo}/{path}", token, 3)
        if status == 404:
            return False, None
        if status != 200:
            return False, f"{path}: the repository answered {status}"
        if hashlib.sha256(served).hexdigest() != sha256(os.path.join(stage_dir, path)):
            return True, f"{path}: already on the repository with other bytes, which refuses a second upload: take a new version"
        return True, None

    releases = [coord for coord in coords if not split(coord)[2].endswith(SNAPSHOT)]  # a SNAPSHOT is replaced
    problems, files = [], []
    for coord, is_listed, found in each(listed, releases):
        problems += found
        files += [f"{directory(coord)}/{name}" for name in payload_names(stage_dir, coord)]
    answers = each(there, files)
    problems += [problem for _, problem in answers if problem]
    held = sum(1 for present, problem in answers if present and not problem)
    note = f"; {held} files are there already as staged, and the upload completes them" if held else ""
    finish(problems, f"absent: nothing else of the version is on the repository ({repo}){note}")


def payload_names(stage_dir, coord):
    """The files of coord's staged version directory, without the checksums Gradle wrote beside them and the metadata."""
    base = os.path.join(stage_dir, directory(coord))
    return sorted(n for n in os.listdir(base) if not n.endswith(tuple(CHECKSUMS)) and not n.startswith("maven-metadata.xml"))


def real_entries(path):
    """Entries of an archive other than directories and META-INF."""
    with zipfile.ZipFile(path) as z:
        return [n for n in z.namelist() if not n.endswith("/") and not n.startswith("META-INF/")]


def check_file(path, label, problems):
    if not os.path.isfile(path):
        problems.append(f"{label}: missing")
        return False
    if os.path.getsize(path) == 0:
        problems.append(f"{label}: empty")
        return False
    if os.path.getsize(path) > LARGEST:
        problems.append(f"{label}: {os.path.getsize(path)} bytes, and the repository takes at most {LARGEST}")
        return False
    name = os.path.basename(path)
    # A -metadata.jar is Kotlin's placeholder for an Apple target's shared sources: empty where it has none (0.7.1 too).
    if name.endswith(ARCHIVES) and not name.endswith(("-sources.jar", "-javadoc.jar", "-metadata.jar")):
        try:
            if not real_entries(path):
                problems.append(f"{label}: an archive with nothing in it")
                return False
        except zipfile.BadZipFile:
            problems.append(f"{label}: not a readable archive")
            return False
    return True


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def staged_files(stage, coord):
    """The files the module metadata names (the module's own directory, or a redirect's), checked on the way."""
    problems = []
    _, artifact, version = split(coord)
    base = os.path.join(stage, directory(coord))
    pom = os.path.join(base, f"{artifact}-{version}.pom")
    module = os.path.join(base, f"{artifact}-{version}.module")
    check_file(pom, f"{coord} pom", problems)
    # A Gradle plugin's marker (<id>.gradle.plugin) is its pom alone, as every release of it has been.
    if artifact.endswith(".gradle.plugin"):
        return problems, []
    named = []
    if check_file(module, f"{coord} module metadata", problems):
        meta = json.load(open(module, encoding="utf-8"))
        redirect = False
        for variant in meta.get("variants", []):
            if variant.get("available-at"):
                redirect = True
            for f in variant.get("files", []):
                named.append(f)
        if not redirect and not any("-sources" not in f["url"] and "-javadoc" not in f["url"] for f in named):
            problems.append(f"{coord}: its metadata names no file to use")
        named = list({f["url"]: f for f in named}.values())
        for f in named:
            path = os.path.normpath(os.path.join(base, f["url"]))
            if check_file(path, f"{coord} {f['url']}", problems) and sha256(path) != f.get("sha256", sha256(path)):
                problems.append(f"{coord} {f['url']}: differs from the checksum its metadata names")
    return problems, named


def read_module(stage_dir, coord):
    """The staged Gradle module metadata of coord, or None where it has none or it cannot be read."""
    _, artifact, version = split(coord)
    try:
        with open(os.path.join(stage_dir, directory(coord), f"{artifact}-{version}.module"), encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return None


def redirects(meta):
    return [v["available-at"] for v in (meta or {}).get("variants", []) if v.get("available-at")]


def references(meta):
    """(group, artifact, version) of every module the metadata redirects to or depends on."""
    for at in redirects(meta):
        yield at["group"], at["module"], at["version"]
    for variant in (meta or {}).get("variants", []):
        for dependency in variant.get("dependencies", []):
            required = dependency.get("version", {})
            version = required.get("requires") or required.get("strictly") or required.get("prefers")
            yield dependency.get("group"), dependency.get("module"), version


SNAPSHOT = "-SNAPSHOT"
TIMESTAMPED = re.compile(r"-\d{8}\.\d{6}-\d+")


def plain_snapshot(stage_dir, coord):
    """Gradle stages a SNAPSHOT under timestamped names, the repository keeps it under plain ones (which its .module
    names): the staged files are renamed, and the version's maven-metadata.xml no longer names the timestamps."""
    base = os.path.join(stage_dir, directory(coord))
    if not os.path.isdir(base):
        return
    for name in os.listdir(base):
        if not name.startswith("maven-metadata.xml") and TIMESTAMPED.search(name):
            os.replace(os.path.join(base, name), os.path.join(base, TIMESTAMPED.sub(SNAPSHOT, name)))
    metadata = os.path.join(base, "maven-metadata.xml")
    if os.path.isfile(metadata):
        with open(metadata, "rb") as f:
            body = f.read()
        body = re.sub(rb"\s*<(snapshot|snapshotVersions)>.*?</\1>", b"", body, flags=re.S)
        with open(metadata, "wb") as f:
            f.write(body)
        for ext, digest in CHECKSUMS.items():
            if os.path.isfile(metadata + ext):
                with open(metadata + ext, "w") as f:
                    f.write(digest(body).hexdigest())


def stage(manifest, stage_dir, off_mac_file=None):
    coords = read_manifest(manifest)
    for coord in coords:
        if split(coord)[2].endswith(SNAPSHOT):
            plain_snapshot(stage_dir, coord)
    problems, count = [], 0
    versions = sorted({split(c)[2] for c in coords})
    if len(versions) != 1:
        problems.append(f"one publish has one version, the manifest has {', '.join(versions) or 'none'}")
    promised = {split(c)[:2] for c in coords}
    off_mac = names_in(off_mac_file) if off_mac_file else set()
    ours = {group for group, _ in promised}
    for coord in coords:
        p, named = staged_files(stage_dir, coord)
        problems += p
        count += len(named)
        for group, artifact, version in references(read_module(stage_dir, coord)):
            if group in ours and version in versions and (group, artifact) not in promised and artifact not in off_mac:
                problems.append(f"{coord}: needs {group}:{artifact}:{version}, which this publish does not upload")
    finish(sorted(set(problems)), f"stage: {len(coords)} artifacts staged whole, {count} files named by their metadata all present")


RELEASES_COMPARED = 4


def version_key(v):
    return tuple(int(p) if p.isdigit() else -1 for p in re.split(r"[.\-]", v))


def features(load, names, artifact, version):
    """What a release offers its users, by name and independent of how its modules are split: each capability (test
    fixtures), each kind of file (sources, test fixtures, klib) and each target of the module and of the modules its
    metadata redirects to."""
    found = set()

    def visit(art):
        # Every file the version holds, whether its metadata names it or not (the JDK parameter names are a plain classifier).
        for n in names(art):
            if n.startswith(f"{art}-{version}") and not n.endswith((".md5", ".sha1", ".sha256", ".sha512", ".pom", ".module")):
                found.add("file:" + n.removeprefix(f"{art}-{version}"))
        meta = load(art)
        if meta is None:
            return
        for variant in meta.get("variants", []):
            for cap in variant.get("capabilities", []):
                if cap["name"] != art:
                    found.add("capability:" + cap["name"].removeprefix(art))
            for f in variant.get("files", []):
                found.add("file:" + f["url"].removeprefix(f"{art}-{version}"))
            for at in [variant["available-at"]] if variant.get("available-at") else []:
                found.add("target:" + at["module"].removeprefix(artifact))
                visit(at["module"])

    visit(artifact)
    return found


def moved_checks(artifact, gone, old, target, staged, version, stage_dir, path, repo, token):
    """A feature that moved to another artifact: that artifact is staged and, for a file, holds every class the old file held."""
    if target not in staged:
        return [f"{artifact}: {old} had {gone}, which moved to {target}, and {target} is not among the artifacts built"]
    if not gone.startswith("file:"):
        return []
    import io
    status, body = fetch(f"{repo}/{path}/{artifact}/{old}/{artifact}-{old}{gone[5:]}", token, 3)
    if status == 404:
        return []
    if status != 200:
        return [f"{artifact}: {old}'s {gone[5:]}: the repository answered {status}, so what moved cannot be checked"]
    with zipfile.ZipFile(io.BytesIO(body)) as z:
        before = {n for n in z.namelist() if not n.endswith("/") and not n.startswith("META-INF/")}
    jar = os.path.join(stage_dir, path, target, version, f"{target}-{version}.jar")
    if not os.path.isfile(jar):
        return [f"{target}: {version} has no jar to hold what {artifact} {old} had as {gone[5:]}"]
    with zipfile.ZipFile(jar) as z:
        now = set(z.namelist())
    lost = sorted(before - now)
    return [f"{target}: lacks {len(lost)} of the {len(before)} files {artifact} {old} had as {gone[5:]}, among them {', '.join(lost[:5])}"] if lost else []


def keeps(manifest, stage_dir, repo, allowed_file):
    token = os.environ.get("ISYCAT_REPO_MASTER_TOKEN", "")
    allowed, moved = set(), {}
    for line in open(allowed_file, encoding="utf-8"):
        line = line.split("#")[0].split()
        if len(line) == 2:
            allowed.add(tuple(line))
        elif len(line) == 4 and line[2] == "moved-to":
            moved[(line[0], line[1])] = line[3]
        elif line:
            sys.exit(f"{allowed_file}: not 'artifact feature' or 'artifact feature moved-to other': {' '.join(line)}")
    staged = {split(c)[1] for c in read_manifest(manifest)}
    def one(coord):
        problems = []
        group, artifact, version = split(coord)
        path = f"{group.replace('.', '/')}"
        def read(url):
            """The file's bytes, or None where there is none. Any other answer leaves the question open: a failure."""
            status, body = fetch(url, token, 3)
            if status == 404:
                return None
            if status != 200:
                problems.append(f"{url}: the repository answered {status}, so what it offers is not known")
                return None
            return body
        body = read(f"{repo}/{path}/{artifact}/maven-metadata.xml")
        if body is None:
            return problems
        older = sorted((v for v in re.findall(r"<version>([^<]+)</version>", body.decode("utf-8", "replace")) if not v.endswith(SNAPSHOT) and version_key(v) < version_key(version.removesuffix(SNAPSHOT))), key=version_key)
        def ours_load(art):
            module = os.path.join(stage_dir, path, art, version, f"{art}-{version}.module")
            return json.load(open(module, encoding="utf-8")) if os.path.isfile(module) else None
        def staged_names(art):
            d = os.path.join(stage_dir, path, art, version)
            return os.listdir(d) if os.path.isdir(d) else []
        ours = features(ours_load, staged_names, artifact, version)
        for old in older[-RELEASES_COMPARED:]:
            def load(art, old=old):
                text = read(f"{repo}/{path}/{art}/{old}/{art}-{old}.module")
                return None if text is None else json.loads(text)
            def old_names(art, old=old):
                page = read(f"{repo}/{path}/{art}/{old}/")
                return [] if page is None else re.findall(r'href="([^"/][^"]*)"', page.decode("utf-8", "replace"))
            for gone in sorted(features(load, old_names, artifact, old) - ours):
                if (artifact, gone) in moved:
                    problems += moved_checks(artifact, gone, old, moved[(artifact, gone)], staged, version, stage_dir, path, repo, token)
                elif (artifact, gone) not in allowed:
                    problems.append(f"{artifact}: {old} had {gone}, {version} has not (if intended, name it in {allowed_file} with the reason)")
        return problems

    problems = [p for found in each(one, read_manifest(manifest)) for p in found]
    finish(sorted(set(problems)), f"keeps: nothing the last {RELEASES_COMPARED} releases offered is lost, but what {allowed_file} allows")


CHECKSUMS = {".md5": hashlib.md5, ".sha1": hashlib.sha1, ".sha256": hashlib.sha256, ".sha512": hashlib.sha512}


def put(url, body, token):
    """PUT body to url; None when stored, else the problem. A refusal (4xx) of a file the repository already serves with
    these bytes is stored: an earlier upload, or a try whose answer was lost, put it there. Any other refusal is final; a
    failure of the network or the server (5xx, 429) is tried again, four times in all, as a busy router or registry
    answers so for a moment."""
    for attempt in range(4):
        req = urllib.request.Request(url, data=body, method="PUT")
        req.add_header("Authorization", "Bearer " + token)
        req.add_header("Content-Type", "application/octet-stream")
        try:
            with urllib.request.urlopen(req, timeout=120) as r:
                r.read()
                return None
        except urllib.error.HTTPError as e:
            status = e.code
            if 400 <= status < 500 and status != 429:
                held, served = fetch(url, token, 3)
                return None if held == 200 and served == body else f"{url}: refused ({status})"
        except OSError as e:
            status = str(e)
        time.sleep(2 << attempt)
    return f"{url}: failed four times (last: {status})"


def merged_metadata(held, staged, version):
    """The artifact's maven-metadata.xml as the repository holds it (None where it holds none), with the staged version
    added and made the latest (and the release, for a release), as Gradle's upload writes it, unless what is named there
    is newer: a fix of an older version does not take the newest one's place. It lists releases alone
    for a release and SNAPSHOTs alone for a SNAPSHOT: the repository keeps the two apart and replaces the list of each
    kind it is sent, so a snapshot's upload never writes over the releases a release's upload is adding."""
    import xml.etree.ElementTree as ET
    new = ET.fromstring(staged)
    if held is None:
        return staged
    root = ET.fromstring(held)
    versioning = root.find("versioning")
    if versioning is None:
        versioning = ET.SubElement(root, "versioning")
    versions = versioning.find("versions")
    if versions is None:
        versions = ET.SubElement(versioning, "versions")
    for other in versions.findall("version"):
        if other.text.endswith(SNAPSHOT) != version.endswith(SNAPSHOT):
            versions.remove(other)
    release = versioning.find("release")
    if release is not None and version.endswith(SNAPSHOT):
        versioning.remove(release)
    if version not in [v.text for v in versions.findall("version")]:
        ET.SubElement(versions, "version").text = version
    def age(v):
        return version_key(v.removesuffix(SNAPSHOT)), not v.endswith(SNAPSHOT)
    def set_field(name, value):
        node = versioning.find(name)
        if node is None:
            node = ET.Element(name)
            versioning.insert(0, node)
        if not node.text or age(value) > age(node.text):
            node.text = value
    if not version.endswith("-SNAPSHOT"):
        set_field("release", version)
    set_field("latest", version)
    updated = versioning.find("lastUpdated")
    if updated is None:
        updated = ET.SubElement(versioning, "lastUpdated")
    updated.text = new.findtext("versioning/lastUpdated") or time.strftime("%Y%m%d%H%M%S", time.gmtime())
    ET.indent(root, "  ")
    return b'<?xml version="1.0" encoding="UTF-8"?>\n' + ET.tostring(root, encoding="utf-8") + b"\n"


def upload(manifest, stage_dir, repo):
    token = os.environ.get("ISYCAT_REPO_MASTER_TOKEN", "")
    if not token:
        sys.exit("upload: ISYCAT_REPO_MASTER_TOKEN is not set")
    coords = read_manifest(manifest)
    started = time.time()
    # Nothing can use a version before its .pom or .module is there, and an artifact that redirects (a multiplatform
    # root, a plugin's marker) leads to the others: so the files go up first, then those, then the ones that redirect,
    # then a SNAPSHOT's own maven-metadata.xml, and last the artifacts' metadata, which lists the version.
    files, descriptors, roots, version_metadata = [], [], [], []
    for coord in coords:
        leads = bool(redirects(read_module(stage_dir, coord))) or split(coord)[1].endswith(".gradle.plugin")
        for name in sorted(os.listdir(os.path.join(stage_dir, directory(coord)))):
            path = f"{directory(coord)}/{name}"
            if name.startswith("maven-metadata.xml"):
                version_metadata.append(path)
            elif re.search(r"\.(pom|module)(\.|$)", name):
                (roots if leads else descriptors).append(path)
            else:
                files.append(path)
    def send(path):
        with open(os.path.join(stage_dir, path), "rb") as f:
            return put(f"{repo}/{path}", f.read(), token)
    for batch in (files, descriptors, roots, version_metadata):
        problems = [p for p in each(send, batch, 32) if p]
        if problems:
            print(f"FAILED: {len(problems)} file(s) not stored; stopped before any maven-metadata.xml lists the version. Run upload again on this stage:")
            for p in problems:
                print("  - " + p)
            sys.exit(1)
    count = len(files) + len(descriptors) + len(roots) + len(version_metadata)
    def metadata(coord):
        group, artifact, version = split(coord)
        path = f"{group.replace('.', '/')}/{artifact}/maven-metadata.xml"
        status, held = fetch(f"{repo}/{path}", token, 3)
        if status not in (200, 404):
            return [f"{coord}: the repository answered {status} for its metadata"]
        with open(os.path.join(stage_dir, path), "rb") as f:
            body = merged_metadata(held if status == 200 else None, f.read(), version)
        sent = [put(f"{repo}/{path}", body, token)]
        sent += [put(f"{repo}/{path}{ext}", digest(body).hexdigest().encode(), token) for ext, digest in CHECKSUMS.items()]
        return [p for p in sent if p]
    problems = [p for found in each(metadata, coords, 32) for p in found]
    finish(problems, f"upload: {count} files of {len(coords)} artifacts and their metadata stored in {time.time() - started:.0f} s ({repo})")


def remote(manifest, stage_dir, repo):
    # A public release is read as anyone reads it: the token would also show what is only in the private repository.
    token = os.environ.get("ISYCAT_REPO_MASTER_TOKEN", "") if repo.rstrip("/").endswith("/private") else ""
    def one(coord):
        problems = []
        group, artifact, version = split(coord)
        status, body = fetch(f"{repo}/{group.replace('.', '/')}/{artifact}/maven-metadata.xml", token, 9)
        if status != 200 or f"<version>{version}</version>" not in body.decode("utf-8", "replace"):
            problems.append(f"{coord}: maven-metadata.xml on {repo} does not list {version} (answered {status})")
            return problems
        base = os.path.join(stage_dir, directory(coord))
        for name in sorted(os.listdir(base)):
            if name.endswith((".md5", ".sha1", ".sha256", ".sha512")) or name == "maven-metadata.xml":
                continue
            status, served = fetch(f"{repo}/{directory(coord)}/{name}", token, 9)
            if status != 200:
                problems.append(f"{coord} {name}: the repository answered {status}")
            elif hashlib.sha256(served).hexdigest() != sha256(os.path.join(base, name)):
                problems.append(f"{coord} {name}: the repository serves other bytes than were staged")
        return problems

    problems = [p for found in each(one, read_manifest(manifest)) for p in found]
    finish(problems, f"remote: the repository serves all {len(read_manifest(manifest))} artifacts at their version, byte for byte as staged ({repo})")


def file_version(properties):
    with open(properties, encoding="utf-8") as f:
        found = re.search(r"(?m)^version=(\d+\.\d+\.\d+)(-SNAPSHOT)?\s*$", f.read())
    if not found:
        sys.exit(f"{properties}: no line version=<major>.<minor>.<patch>")
    return found.group(1)


def snapshot(properties, repo):
    base = file_version(properties)
    with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "published-artifacts.txt"), encoding="utf-8") as f:
        artifact = next(line.split()[0] for line in f if line.strip() and not line.startswith("#"))
    status, body = fetch(f"{repo}/com/isycat/{artifact}/maven-metadata.xml", "", 3)
    if status not in (200, 404):
        sys.exit(f"{repo} answered {status}: whether {base} is released is not known")
    if f"<version>{base}</version>" in body.decode("utf-8", "replace"):
        sys.exit(f"{base} is already released, so {base}-SNAPSHOT would be older than it: raise version= in {properties}")
    print(base + SNAPSHOT)


def next_version(properties, released):
    base = file_version(properties)
    if version_key(base) > version_key(released):
        print(f"next: {properties} already says {base}, past {released}")
        return
    major, minor, _ = version_key(released)[:3]
    with open(properties, encoding="utf-8") as f:
        text = f.read()
    with open(properties, "w", encoding="utf-8") as f:
        f.write(re.sub(r"(?m)^version=.*$", f"version={major}.{minor + 1}.0{SNAPSHOT}", text))
    print(f"next: {properties} says {major}.{minor + 1}.0{SNAPSHOT}")


if __name__ == "__main__":
    commands = {"expected": (expected, 2), "absent": (absent, 3), "stage": (stage, 2), "upload": (upload, 3), "remote": (remote, 3), "keeps": (keeps, 4),
                "snapshot": (snapshot, 2), "next": (next_version, 2)}
    optional = {"expected", "stage"}  # each takes the off-Mac list as well
    given = len(sys.argv) - 2
    if len(sys.argv) < 2 or sys.argv[1] not in commands or given - commands[sys.argv[1]][1] not in ((0, 1) if sys.argv[1] in optional else (0,)):
        sys.exit(__doc__)
    commands[sys.argv[1]][0](*sys.argv[2:])
