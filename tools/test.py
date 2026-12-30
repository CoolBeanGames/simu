"""Every test at once: the app's tests (three processes), the account tests and the rules checks, on the local Firebase emulator. Never touches the real projects.

python tools/test.py [more Gradle tasks]      Firebase's tools come through npx and need Java 25: Android Studio's own. Gradle needs 21
"""
import os, shutil, subprocess, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JDK = r"C:\Program Files\Android\openjdk\jdk-21.0.8"
JBR = r"C:\Program Files\Android\Android Studio\jbr"
env = {**os.environ, "JAVA_HOME": JDK}
if sys.argv[1:2] == ["inside"]:       # inside the emulator
    rules = subprocess.Popen(["node", str(ROOT / "tools/firebase/rules-test.mjs")])
    app = subprocess.run([str(ROOT / "gradlew.bat"), "--console=plain", "-q", "testDebugUnitTest", *sys.argv[2:]], cwd=ROOT, env=env).returncode
    sys.exit(rules.wait() or app)
cmd = [shutil.which("npx"), "-y", "firebase-tools@16.0.1", "emulators:exec", "--config", "test.json", "--only", "auth,firestore", "--project", "demo-accounts", f'python "{Path(__file__).resolve()}" inside {" ".join(sys.argv[1:])}']
sys.exit(subprocess.run(cmd, cwd=ROOT / "tools/firebase", env={**env, "JAVA_HOME": JBR, "PATH": JBR + r"\bin;" + os.environ["PATH"]}).returncode)
