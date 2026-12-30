"""Checks the CHD files ChdTest made with MAME's own chdman: they must verify, unpack to the originals, and describe the disc the same way.

python tools/chd.py path/to/chdman.exe      after python tools/test.py
"""
import re, subprocess, sys, tempfile
from pathlib import Path

man, dir = sys.argv[1], Path(__file__).resolve().parent.parent / "app/build/chd"
bad = 0


def run(*a):
    r = subprocess.run([man, *map(str, a)], capture_output=True, text=True, timeout=30)
    return r.returncode, r.stdout + r.stderr


def info(f):
    t = run("info", "-i", f)[1]
    return re.findall(r"(TRACK:.*?)\s*\.?$|(Tag='DVD ')|((?:Logical size|SHA1|Data SHA1|Hunk Size|Unit Size):.*)", t, re.M)


with tempfile.TemporaryDirectory() as tmp:
    tmp = Path(tmp)
    for chd in sorted(dir.glob("*.chd")):
        src = next(p for p in (chd.with_suffix(".cue"), chd.with_suffix(".iso"), chd.with_suffix(".bin")) if p.exists())
        dvd = src.stem in ("umd", "dvd")
        code, text = run("verify", "-i", chd)
        ok = code == 0 and "Overall SHA1 verification successful" in text
        ref = tmp / (chd.stem + ".ref.chd")
        sheet = src
        if src.suffix == ".bin":      # chdman hangs on a .bin without a sheet
            sheet = tmp / "raw.cue"
            sheet.write_text(f'FILE "{src.name}" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\n')
            (tmp / src.name).write_bytes(src.read_bytes())
        run("createdvd" if dvd else "createcd", "-i", sheet, "-o", ref, "-c", "zlib" if dvd else "cdzl", *(["-hs", "2048"] if src.stem == "umd" else []))
        same = ref.exists() and info(chd) == info(ref)
        if src.suffix == ".cue":
            run("extractcd", "-i", chd, "-o", tmp / "out.cue", "-ob", tmp / "out.bin", "-f")
            whole = b"".join(p.read_bytes() for p in sorted(dir.glob(src.stem + "*.bin")))
        else:
            run(*(["extractdvd", "-i", chd, "-o", tmp / "out.bin", "-f"] if dvd else ["extractcd", "-i", chd, "-o", tmp / "out.cue", "-ob", tmp / "out.bin", "-f"]))
            whole = src.read_bytes()
        back = (tmp / "out.bin").exists() and (tmp / "out.bin").read_bytes() == whole
        (tmp / "out.bin").unlink(missing_ok=True)
        print(f"{chd.name:12} verifies {ok}  same as chdman's {same}  unpacks to the original {back}  {chd.stat().st_size} bytes, chdman {ref.stat().st_size if ref.exists() else '-'}")
        if not (ok and same and back):
            bad += 1; print(text[-400:]); print(info(chd)); print(info(ref))
sys.exit(bad > 0)
