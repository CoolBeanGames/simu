"""Prints what failed in the last test run, without the noise."""
import glob, xml.etree.ElementTree as E
for f in glob.glob("app/build/test-results/testDebugUnitTest/*.xml"):
    r = E.parse(f).getroot()
    print(r.get("name"), r.get("tests"), "tests", r.get("failures"), "failed", r.get("skipped"), "skipped", r.get("time"), "s")
    for c in r.iter("testcase"):
        for x in c.findall("failure"):
            t = x.text.splitlines()
            print("##", c.get("name"), *t[:4], *[l for l in t[4:] if "com.simu" in l or "Caused" in l][:7], sep="\n  ")
