import hashlib
import json
import subprocess


def main():
    with open("release/RELEASE.json", encoding="utf-8") as f:
        d = json.load(f)
    version = str(d["version"])
    tag = "v" + version
    probe = subprocess.run(["gh", "release", "view", tag], capture_output=True, text=True)
    if probe.returncode == 0:
        print("Release", tag, "already exists; nothing to do.")
        return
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
    notes = d.get("changelog", "").rstrip() + "\n\n<!-- versionCode: %s -->\n" % int(d["version_code"])
    with open("release-notes.md", "w", encoding="utf-8") as f:
        f.write(notes)
    subprocess.run(
        ["gh", "release", "create", tag, apk, "--title", d["title"], "--notes-file", "release-notes.md"],
        check=True,
    )


if __name__ == "__main__":
    main()
