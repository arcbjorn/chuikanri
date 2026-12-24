#!/usr/bin/env python3
"""Checks a packaged APK against what this app promises.

Usage: scripts/check_apk.py APK [APK ...]

Everything is an allowlist. A new permission, exported component or library from a dependency fails the
build until somebody has looked at it. The check reads the APK itself, not the sources. It cannot prove
that native code never opens a socket, but without the INTERNET permission Android refuses to give it one.
"""
import os, re, struct, subprocess, sys, tempfile, zipfile

APP = "io.github.arcbjorn.chuikanri"
PERMISSIONS = {
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.USE_BIOMETRIC",
    "android.permission.USE_FINGERPRINT",  # Biometric library, older devices
    "android.permission.WAKE_LOCK",  # WorkManager
    "android.permission.RECEIVE_BOOT_COMPLETED",  # WorkManager
}
# Exported components and the permission that a caller needs. None means anybody may start it.
EXPORTED = {
    f"{APP}.ui.MainActivity": None,
    "androidx.glance.appwidget.GlanceRemoteViewsService": "android.permission.BIND_REMOTEVIEWS",
    "androidx.work.impl.background.systemjob.SystemJobService": "android.permission.BIND_JOB_SERVICE",
}
PROVIDERS = {"androidx.startup.InitializationProvider"}
LIBRARIES = {"libLiteRt.so", "libLiteRtClGlAccelerator.so", "liblitert_jni.so", "liblitertlm_jni.so", "libsqlcipher.so", "libandroidx.graphics.path.so"}
# Code that has no business in an offline app.
BANNED = [
    "Lokhttp3/", "Lretrofit2/", "Lio/ktor/", "Lorg/chromium/net/", "Lcom/android/volley/", "Lcom/google/firebase/", "Lcom/google/android/gms/",
    "Lcom/google/android/datatransport/", "Lio/sentry/", "Lcom/bugsnag/", "Lcom/crashlytics/", "Lcom/slack/",
]
# LiteRT-LM contains an optional model updater that uses HTTP. It does nothing unless an app calls it, and
# without INTERNET it could not connect. This app must never call it, whatever a later version adds.
UPDATER = "Lcom/google/ai/edge/litertlm/ModelSync"
PAGE = 16384


def tool(name):
    sdk = os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Library/Android/sdk")
    tools = os.path.join(sdk, "build-tools")
    return os.path.join(tools, sorted(v for v in os.listdir(tools) if "-" not in v)[-1], name)


def elements(apk):
    """Yields (path, attributes) for every manifest element, from the outside in."""
    out = subprocess.run([tool("aapt2"), "dump", "xmltree", "--file", "AndroidManifest.xml", apk], capture_output=True, text=True, check=True).stdout
    stack, found = [], []
    for line in out.splitlines():
        depth = len(line) - len(line.lstrip())
        if m := re.match(r"\s*E: (\S+)", line):
            while stack and stack[-1][0] >= depth:
                stack.pop()
            attributes = {}
            stack.append((depth, m[1], attributes))
            found.append(("/".join(s[1] for s in stack), attributes))
        elif (m := re.match(r'\s*A: (?:\S*:)?([\w.]+)(?:\(0x[0-9a-f]+\))?=(?:"([^"]*)"|(\S+))', line)) and stack:
            stack[-1][2][m[1]] = m[2] if m[2] is not None else m[3]
    return found


def alignment(data):
    """Smallest alignment of the loadable segments of a 64-bit ELF file."""
    offset, = struct.unpack_from("<Q", data, 32)
    size, count = struct.unpack_from("<HH", data, 54)
    return min(struct.unpack_from("<Q", data, offset + i * size + 48)[0] for i in range(count) if struct.unpack_from("<I", data, offset + i * size)[0] == 1)


def updater_callers(z):
    """Classes outside LiteRT-LM whose code refers to its model updater."""
    callers = set()
    for name in (n for n in z.namelist() if n.endswith(".dex")):
        data = z.read(name)
        if UPDATER.encode() not in data:
            continue
        with tempfile.NamedTemporaryFile(suffix=".dex") as f:
            f.write(data)
            f.flush()
            with subprocess.Popen([tool("dexdump"), "-d", f.name], stdout=subprocess.PIPE) as dump:
                current = b""
                for line in dump.stdout:
                    if b"Class descriptor" in line:
                        current = line.split(b"'")[1]
                    elif UPDATER.encode() in line and not current.startswith(b"Lcom/google/ai/edge/litertlm/"):
                        callers.add(current.decode())
    return sorted(callers)


def check(path):
    problems, manifest = [], elements(path)
    root = next(a for p, a in manifest if p == "manifest")
    application = next(a for p, a in manifest if p == "manifest/application")
    package, debug = root["package"], application.get("debuggable") == "true"
    allowed = PERMISSIONS | {f"{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"}
    seen = {a["name"] for p, a in manifest if p.startswith("manifest/uses-permission")}
    problems += [f"permission {p}" for p in sorted(seen - allowed)]
    if debug != package.endswith(".debug"):
        problems.append(f"{package} has debuggable={debug}")
    if application.get("allowBackup") != "false":
        problems.append("backup is allowed")
    if "dataExtractionRules" not in application:
        problems.append("no data extraction rules")
    for p, a in manifest:
        kind = p.split("/")[-1]
        if kind == "uses-feature" and a.get("required") != "false":
            problems.append(f"feature {a.get('name')} is mandatory")
        if kind == "package" and "queries" in p and a["name"] != "com.Slack" and not (debug and a["name"] == f"{APP}.publisher"):
            problems.append(f"can see package {a['name']}")
        if p.count("/") != 2 or kind not in ("activity", "activity-alias", "service", "receiver", "provider"):
            continue
        if kind == "provider" and a["name"] not in PROVIDERS:
            problems.append(f"provider {a['name']}")
        if a.get("exported") == "true" and (a["name"] not in EXPORTED or EXPORTED[a["name"]] != a.get("permission")):
            problems.append(f"exported {kind} {a['name']} with permission {a.get('permission')}")
    with zipfile.ZipFile(path) as z, open(path, "rb") as raw:
        libraries = [i for i in z.infolist() if i.filename.endswith(".so")]
        names = {os.path.basename(i.filename) for i in libraries}
        problems += [f"library {n}" for n in sorted(names - LIBRARIES)] + [f"missing library {n}" for n in sorted(LIBRARIES - names)]
        for i in libraries:
            raw.seek(i.header_offset + 26)
            start = i.header_offset + 30 + sum(struct.unpack("<HH", raw.read(4)))
            if i.compress_type != zipfile.ZIP_STORED or start % PAGE:
                problems.append(f"{i.filename} is compressed or not on a 16 KB boundary")
            if alignment(z.read(i)) % PAGE:
                problems.append(f"{i.filename} has segments that are not aligned to 16 KB")
        code = b"".join(z.read(n) for n in z.namelist() if n.endswith(".dex"))
        problems += [f"code from {b}" for b in BANNED if b.encode() in code]
        problems += [f"{c} uses the LiteRT-LM model updater" for c in updater_callers(z)]
        if not debug and f"{APP}.publisher".encode() in code:
            problems.append("release code knows the synthetic publisher")
        if not debug and b"FakeModelService" in code:
            problems.append("release code contains the stand-in for the model")
        problems += [f"model file {n}" for n in z.namelist() if n.endswith((".litertlm", ".tflite", ".task"))]
    print(f"{path}\n  {package}, {'debug' if debug else 'release'}, {len(seen)} permissions, {len(libraries)} native libraries")
    for p in problems:
        print(f"  PROBLEM {p}")
    print("  ok" if not problems else f"  {len(problems)} problems")
    return not problems


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    sys.exit(0 if all([check(p) for p in sys.argv[1:]]) else 1)
