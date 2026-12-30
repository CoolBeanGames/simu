"""Writes app/src/main/assets/arcade.tsv: arcade set names (mslug) and their titles (Metal Slug), from FinalBurn Neo's own list.

python tools/arcade.py
"""
import re, urllib.request
from pathlib import Path
from xml.sax.saxutils import unescape

URL = "https://raw.githubusercontent.com/libretro/FBNeo/master/dats/FinalBurn%20Neo%20(ClrMame%20Pro%20XML%2C%20Arcade%20only).dat"
text = urllib.request.urlopen(URL, timeout=60).read().decode("utf8", "replace")
rows = re.findall(r'<game name="([^"]+)"[^>]*>\s*<description>([^<]+)</description>', text)
out = Path(__file__).resolve().parent.parent / "app/src/main/assets/arcade.tsv"
out.write_text("".join(f"{n}\t{unescape(t)}\n" for n, t in sorted(rows)), encoding="utf8", newline="\n")
print(len(rows), "names", out.stat().st_size, "bytes")
