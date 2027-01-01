"""Makes app/src/main/assets/genres.txt.gz: which genres a game belongs to, for the trophies about genres.

    python tools/genres.py

Each line is a title as matchKey in Library.kt writes it, a space, and the genres as letters (Genres in Genres.kt). Sources: Wikidata (CC0) and
libretro-database (CC BY-SA 4.0, github.com/libretro/libretro-database). The result goes into git, so a release needs neither."""
import concurrent.futures, gzip, json, pathlib, re, time, unicodedata, urllib.parse, urllib.request

OUT = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets/genres.txt.gz"
AGENT = {"User-Agent": "simu-build/1.0"}
# PS1, PS2, PSP, GameCube, N64, NES, SNES, GB, GBC, GBA, DS, 3DS, Mega Drive, Saturn, Dreamcast, Master System, Game Gear, Mega-CD, 32X, 2600, 5200, 7800,
# Neo Geo, PC Engine, 3DO, Jaguar, arcade, MSX, C64, Amiga, ZX Spectrum, DOS, WonderSwan, Neo Geo Pocket, Virtual Boy, Lynx
PLATFORMS = ("Q10677 Q10680 Q170325 Q182172 Q184839 Q172742 Q183259 Q186437 Q203992 Q188642 Q170323 Q203597 Q10676 Q200912 Q184198 Q209868 Q751719 Q1047516 "
             "Q1063978 Q206261 Q743222 Q753657 Q1054350 Q1057377 Q229429 Q650601 Q192851 Q853547 Q99775 Q100047 Q23882 Q170434 Q1065792 Q939881 Q164651 Q752737").split()
DATS = ["Sony - PlayStation Portable", "Nintendo - Super Nintendo Entertainment System", "Nintendo - Nintendo Entertainment System", "Nintendo - Nintendo 64", "Nintendo - Game Boy",
        "Nintendo - Game Boy Color", "Nintendo - Game Boy Advance", "Sega - Mega Drive - Genesis", "Sega - Game Gear", "Sega - Master System - Mark III", "Sega - 32X", "Sega - SG-1000",
        "NEC - PC Engine - TurboGrafx 16", "Atari - 2600", "Atari - 5200", "Atari - 7800", "Atari - Lynx", "Atari - Jaguar", "Microsoft - MSX", "Coleco - ColecoVision", "Nintendo - Family Computer Disk System"]
# The letters in Genres.kt, and the words that stand for them.
WORDS = {
    "r": "role-playing|role playing|rpg|dungeon crawl|roguelike|roguelite", "p": r"platform|metroidvania|jump.n.run", "d": "racing|driving|kart", "f": "fighting|beat.?.?em up|brawler|hack and slash",
    "s": "shoot|light gun|bullet hell|rail", "z": "puzzle|tile-matching|block|maze|sokoban|escape the room", "b": "sport|football|soccer|basketball|baseball|golf|tennis|hockey|wrestling|boxing|skateboard|snowboard|fishing|bowling|billiard|pinball",
    "t": "strategy|tactic|tower defense|4x|wargame|war game|artillery", "m": "simulat|life sim|management|city-building|god game|virtual pet|vehic", "h": "horror", "u": "music|rhythm|dance|karaoke",
    "v": "adventure|visual novel|interactive fiction|point-and-click|interactive movie|detective", "a": r"\baction\b|stealth|run and gun|sandbox|open world",
}
WORDS = {k: re.compile(v) for k, v in WORDS.items()}


def letters(genre):
    g = genre.lower()
    return {k for k, v in WORDS.items() if v.search(g)}


def key(title):
    t = re.sub(r"\s*(\([^)]*\)|\[[^\]]*\])", "", title.replace("_", " ")).strip() or title
    t = re.sub(r"^(.+?), (The|A|An|Le|La|Les|Der|Die|Das|El)\b(.*)$", r"\2 \1\3", t)
    t = unicodedata.normalize("NFD", t).lower().replace("&", " and ")
    t = re.sub(r"~[^~]*~", "", re.sub(r"^(the|a|an) ", "", t))
    return "".join(c for c in t if unicodedata.category(c)[0] == "L" or unicodedata.category(c) == "Nd")


def get(url):
    for n in range(4):
        try: return urllib.request.urlopen(urllib.request.Request(url, headers=AGENT), timeout=58).read()
        except Exception as e:
            if n == 3: raise
            time.sleep(3 * n + 2)


def ask(q): return json.loads(get("https://query.wikidata.org/sparql?format=json&query=" + urllib.parse.quote(q)))["results"]["bindings"]


def wikidata(p):
    what = f'?g wdt:P400 wd:{p}; wdt:P136 ?n'
    names = ask('SELECT ?g ?l WHERE { ' + what + '. ?g rdfs:label|skos:altLabel ?l. FILTER(lang(?l) IN ("en","mul")) } GROUP BY ?g ?l')
    kinds = ask('SELECT ?g ?l WHERE { ' + what + '. ?n rdfs:label ?l. FILTER(lang(?l) IN ("en","mul")) }')
    of = {}
    for x in kinds: of.setdefault(x["g"]["value"], set()).update(letters(x["l"]["value"]))
    return [(x["l"]["value"], of.get(x["g"]["value"], set())) for x in names]


def libretro(name):
    t = get("https://raw.githubusercontent.com/libretro/libretro-database/master/metadat/genre/" + urllib.parse.quote(name) + ".dat").decode("utf-8", "replace")
    return [(a, letters(b)) for a, b in re.findall(r'comment "([^"]+)"\s+genre "([^"]+)"', t)]


if __name__ == "__main__":
    out = {}
    with concurrent.futures.ThreadPoolExecutor(3) as ex:
        for source in (ex.map(wikidata, PLATFORMS), ex.map(libretro, DATS)):
            for rows in source:
                print(len(rows), end=" ", flush=True)
                for title, g in rows:
                    k = key(title)
                    if g and len(k) > 1: out.setdefault(k, set()).update(g)
    text = "".join(f"{k} {''.join(sorted(v))}\n" for k, v in sorted(out.items()))
    OUT.write_bytes(gzip.compress(text.encode(), 9, mtime=0))
    print(f"\n{len(out)} titles, {OUT.stat().st_size // 1024} KB")
