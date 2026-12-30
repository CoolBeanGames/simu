"""Test, build the signed APK and publish it in the public releases repo, which Simu updates itself from.

python tools/release.py "What is new"      commit first: the current commit is tagged and pushed to the private code repo
"""
import re, shutil, subprocess, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def out(*cmd):
    return subprocess.run(cmd, cwd=ROOT, check=True, capture_output=True, text=True, encoding="utf8").stdout.strip()


if len(sys.argv) != 2:
    raise SystemExit(__doc__)
if out("git", "status", "--porcelain"):
    raise SystemExit("commit your changes first")
gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf8")
version, repo = re.search(r'versionName = "(.+?)"', gradle)[1], re.search(r'"REPO", "\\"(.+?)\\""', gradle)[1]
if out("git", "ls-remote", f"https://github.com/{repo}.git", f"refs/tags/v{version}"):
    raise SystemExit(f"v{version} is already released: raise versionCode and versionName")
if not (ROOT / "keystore.properties").exists():
    raise SystemExit("keystore.properties is missing: the APK would be unsigned")
subprocess.run([sys.executable, str(ROOT / "tools/test.py"), "assembleRelease"], cwd=ROOT, check=True)      # side by side; fails if either does
apk = ROOT / f"app/build/outputs/Simu-{version}.apk"
shutil.copyfile(ROOT / "app/build/outputs/apk/release/app-release.apk", apk)
subprocess.run(["git", "tag", "-f", f"v{version}"], cwd=ROOT, check=True)      # -f: an earlier attempt may have stopped before the push
subprocess.run(["git", "push", "--atomic", "origin", "HEAD", f"refs/tags/v{version}"], cwd=ROOT, check=True)
subprocess.run(["gh", "release", "create", f"v{version}", str(apk), "--repo", repo, "--title", f"Simu {version}", "--notes", sys.argv[1]], cwd=ROOT, check=True)
print("Released", apk.name, apk.stat().st_size, "bytes")
