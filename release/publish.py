import hashlib
import json
import subprocess


def download(url, name, expected_sha256):
    cmd = [
        "curl", "-fL", "--retry", "2", "--retry-delay", "2",
        "--connect-timeout", "20", "--max-time", "150",
        "-A", "TVOverlay-release-bot", "-o", name, url,
    ]
    r = subprocess.run(cmd)
    if r.returncode != 0:
        print("curl download failed with exit code %s" % r.returncode)
        raise SystemExit(r.returncode)
    h = hashlib.sha256(open(name, "rb").read()).hexdigest()
    expected = str(expected_sha256).lower()
    if h != expected:
        print("sha256 mismatch (%s): got %s, expected %s" % (name, h, expected))
        raise SystemExit(1)


def main():
    with open("release/RELEASE.json", encoding="utf-8") as f:
        d = json.load(f)
    version = str(d["version"])
    tag = "v" + version
    apk = "TVOverlay-%s.apk" % version
    download(d["apk_url"], apk, d["sha256"])
    assets = [apk]
    android4_url = d.get("android4_apk_url", "").strip()
    if android4_url:
        android4 = "TVOverlay-%s-android4.apk" % version
        download(android4_url, android4, d["android4_sha256"])
        assets.append(android4)
    meta = "\n\n<!-- versionCode: %s -->\n" % int(d["version_code"])
    mirror = d.get("apk_mirror", "").strip()
    if mirror:
        meta += "<!-- apkMirror: %s -->\n" % mirror
    notes = d.get("changelog", "").rstrip() + meta
    with open("release-notes.md", "w", encoding="utf-8") as f:
        f.write(notes)
    probe = subprocess.run(["gh", "release", "view", tag], capture_output=True, text=True)
    if probe.returncode == 0:
        subprocess.run(["gh", "release", "upload", tag, *assets, "--clobber"], check=True)
        subprocess.run(
            ["gh", "release", "edit", tag, "--title", d["title"], "--notes-file", "release-notes.md"],
            check=True,
        )
        print("Updated existing release", tag)
    else:
        subprocess.run(
            ["gh", "release", "create", tag, *assets, "--title", d["title"], "--notes-file", "release-notes.md"],
            check=True,
        )
        print("Created release", tag)


if __name__ == "__main__":
    main()
