import hashlib
import json
import subprocess


def main():
    with open("release/RELEASE.json", encoding="utf-8") as f:
        d = json.load(f)
    version = str(d["version"])
    tag = "v" + version
    apk = "TVOverlay-%s.apk" % version
    cmd = [
        "curl", "-fL", "--retry", "2", "--retry-delay", "2",
        "--connect-timeout", "20", "--max-time", "150",
        "-A", "TVOverlay-release-bot", "-o", apk, d["apk_url"],
    ]
    r = subprocess.run(cmd)
    if r.returncode != 0:
        print("curl download failed with exit code %s" % r.returncode)
        raise SystemExit(r.returncode)
    h = hashlib.sha256(open(apk, "rb").read()).hexdigest()
    expected = str(d["sha256"]).lower()
    if h != expected:
        print("sha256 mismatch: got %s, expected %s" % (h, expected))
        raise SystemExit(1)
    meta = "\n\n<!-- versionCode: %s -->\n" % int(d["version_code"])
    mirror = d.get("apk_mirror", "").strip()
    if mirror:
        meta += "<!-- apkMirror: %s -->\n" % mirror
    notes = d.get("changelog", "").rstrip() + meta
    with open("release-notes.md", "w", encoding="utf-8") as f:
        f.write(notes)
    probe = subprocess.run(["gh", "release", "view", tag], capture_output=True, text=True)
    if probe.returncode == 0:
        subprocess.run(["gh", "release", "upload", tag, apk, "--clobber"], check=True)
        subprocess.run(
            ["gh", "release", "edit", tag, "--title", d["title"], "--notes-file", "release-notes.md"],
            check=True,
        )
        print("Updated existing release", tag)
    else:
        subprocess.run(
            ["gh", "release", "create", tag, apk, "--title", d["title"], "--notes-file", "release-notes.md"],
            check=True,
        )
        print("Created release", tag)


if __name__ == "__main__":
    main()
