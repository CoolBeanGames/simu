"""Test, build the signed APK and publish it in the public releases repo, which Simu updates itself from.

python tools/release.py "What is new"      commit first: the current commit is tagged and pushed to the private code repo
"""
import os, re, shutil, subprocess, sys, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
env = {**os.environ, "JAVA_HOME": r"C:\Program Files\Android\openjdk\jdk-21.0.8"}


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
subprocess.run([sys.executable, str(ROOT / "tools/test.py")], cwd=ROOT, check=True)
subprocess.run([str(ROOT / "gradlew.bat"), "--console=plain", "-q", "assembleRelease"], cwd=ROOT, env=env, check=True)      # after the tests: together they are slower
apk = ROOT / f"app/build/outputs/Simu-{version}.apk"
shutil.copyfile(ROOT / "app/build/outputs/apk/release/app-release.apk", apk)
if any(n == "assets/music" or n.startswith("assets/sounds/") for n in zipfile.ZipFile(apk).namelist()):
    raise SystemExit("this APK has personal music or sounds in it: it must not be published")
subprocess.run(["git", "tag", "-f", f"v{version}"], cwd=ROOT, check=True)      # -f: an earlier attempt may have stopped before the push
subprocess.run(["git", "push", "--atomic", "origin", "HEAD", f"refs/tags/v{version}"], cwd=ROOT, check=True)
subprocess.run(["gh", "release", "create", f"v{version}", str(apk), "--repo", repo, "--title", f"Simu {version}", "--notes", sys.argv[1]], cwd=ROOT, check=True)
print("Released", apk.name, apk.stat().st_size, "bytes")
