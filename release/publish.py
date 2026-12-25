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
    req = __import__("urllib.request").request.Request(
        d["apk_url"], headers={"User-Agent": "TVOverlay-release-bot"}
    )
    with __import__("urllib.request").request.urlopen(req, timeout=90) as resp, open(apk, "wb") as out:
        while True:
            chunk = resp.read(1024 * 1024)
            if not chunk:
                break
            out.write(chunk)
    h = hashlib.sha256(open(apk, "rb").read()).hexdigest()
    expected = str(d["sha256"]).lower()
    if h != expected:
        raise SystemExit("sha256 mismatch: got %s, expected %s" % (h, expected))
    notes = d.get("changelog", "").rstrip() + "\n\n<!-- versionCode: %s -->\n" % int(d["version_code"])
    with open("release-notes.md", "w", encoding="utf-8") as f:
        f.write(notes)
    subprocess.run(
        ["gh", "release", "create", tag, apk, "--title", d["title"], "--notes-file", "release-notes.md"],
        check=True,
    )


if __name__ == "__main__":
    main()
