# Simu

Read HANDOFF.md before starting ("Where things stand" has what is open), and keep it current in the same change as your work.
Gradle needs JAVA_HOME=C:\Program Files\Android\openjdk\jdk-21.0.8 (the scripts in tools/ set it).
Run `python tools/test.py` before every commit, and look at `app/build/screens` after a UI change.
Every finished change is committed and released: `python tools/release.py "What is new"`.
