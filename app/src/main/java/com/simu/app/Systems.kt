package com.simu.app

/**
 * One console. thumbs: its folders on thumbnails.libretro.com. ra, ss, tgdb, igdb: its number at RetroAchievements, ScreenScraper,
 * TheGamesDB and IGDB, 0 when it has none there or it isn't known. cores: RetroArch cores that play it, the best first.
 */
class GameSystem(
    val id: String, val name: String, val short: String, val color: Long, exts: String, cores: String, folders: String,
    val thumbs: List<String> = emptyList(), val ra: Int = 0, val ss: Int = 0, val tgdb: Int = 0, val igdb: Int = 0,
) {
    val exts = exts.split(' ').toSet()
    val cores = cores.split(' ').filter { it.isNotEmpty() }
    private val folders = (folders.split(' ') + id + name + thumbs).map(::plainName).toSet()
    fun matches(folder: String) = plainName(folder) in folders
    val isArcade get() = id == "arcade" || id == "neogeo"
}

/** Only letters and digits, lowercase: "Sega - Mega Drive" and "sega_megadrive" are the same folder. */
fun plainName(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

private const val ZIP = "zip 7z"
private const val DISC = "m3u cue chd iso ccd"

object Systems {
    val all = listOf(
        GameSystem("nes", "Nintendo Entertainment System", "NES", 0xFFC8102E, "nes unf unif $ZIP", "mesen nestopia fceumm quicknes", "famicom fc nintendo", listOf("Nintendo - Nintendo Entertainment System"), 7, 3, 7, 18),
        GameSystem("fds", "Famicom Disk System", "FDS", 0xFFB0452C, "fds m3u $ZIP", "mesen nestopia fceumm", "famicomdisksystem", listOf("Nintendo - Family Computer Disk System"), 81, 106, 4936, 51),
        GameSystem("snes", "Super Nintendo", "SNES", 0xFF6A5ACD, "sfc smc fig swc bs $ZIP", "snes9x bsnes snes9x2010 snes9x2005_plus", "superfamicom sfc supernintendo snesna supernintendoentertainmentsystem", listOf("Nintendo - Super Nintendo Entertainment System"), 3, 4, 6, 19),
        GameSystem("n64", "Nintendo 64", "N64", 0xFF1E8E3E, "n64 z64 v64 $ZIP", "mupen64plus_next_gles3 parallel_n64 mupen64plus_next_gles2", "nintendo64", listOf("Nintendo - Nintendo 64"), 2, 14, 3, 4),
        GameSystem("gc", "GameCube", "GC", 0xFF5B4B9A, "iso gcm rvz gcz ciso wbfs m3u", "dolphin", "gcn gamecube ngc nintendogamecube", listOf("Nintendo - GameCube"), 16, 13, 2, 21),
        GameSystem("wii", "Wii", "WII", 0xFF35A7D6, "iso rvz wbfs wad gcz ciso m3u", "dolphin", "nintendowii", listOf("Nintendo - Wii"), 19, 16, 9, 5),
        GameSystem("gb", "Game Boy", "GB", 0xFF7A8B2F, "gb $ZIP", "gambatte sameboy mgba gearboy", "gameboy", listOf("Nintendo - Game Boy"), 4, 9, 4, 33),
        GameSystem("gbc", "Game Boy Color", "GBC", 0xFF7B2FA0, "gbc gb $ZIP", "gambatte sameboy mgba gearboy", "gameboycolor gameboycolour", listOf("Nintendo - Game Boy Color"), 6, 10, 41, 22),
        GameSystem("gba", "Game Boy Advance", "GBA", 0xFF4338A8, "gba srl $ZIP", "mgba gpsp vbam vba_next", "gameboyadvance", listOf("Nintendo - Game Boy Advance"), 5, 12, 5, 24),
        GameSystem("nds", "Nintendo DS", "DS", 0xFF8A8F98, "nds dsi $ZIP", "melondsds melonds desmume", "ds nintendods", listOf("Nintendo - Nintendo DS"), 18, 15, 8, 20),
        GameSystem("3ds", "Nintendo 3DS", "3DS", 0xFFD12B2B, "3ds cci cxi app 3dsx", "citra panda3ds", "n3ds nintendo3ds", listOf("Nintendo - Nintendo 3DS"), 0, 17, 4912, 37),
        GameSystem("vb", "Virtual Boy", "VB", 0xFFB3001B, "vb vboy $ZIP", "mednafen_vb", "virtualboy", listOf("Nintendo - Virtual Boy"), 28, 11, 4918, 87),
        GameSystem("pokemini", "Pokémon Mini", "MINI", 0xFFE0B100, "min $ZIP", "pokemini", "pokemonmini", listOf("Nintendo - Pokemon Mini"), 24),
        GameSystem("sg1000", "SG-1000", "SG", 0xFF2F6DB5, "sg $ZIP", "genesis_plus_gx gearsystem bluemsx", "sega1000", listOf("Sega - SG-1000"), 33, 109, 4949, 84),
        GameSystem("sms", "Master System", "SMS", 0xFFC62828, "sms $ZIP", "genesis_plus_gx gearsystem picodrive smsplus", "mastersystem segamastersystem markiii", listOf("Sega - Master System - Mark III"), 11, 2, 35, 64),
        GameSystem("genesis", "Genesis / Mega Drive", "GEN", 0xFF1B1F2A, "md gen smd bin $ZIP", "genesis_plus_gx picodrive blastem", "megadrive md segagenesis segamegadrive gen", listOf("Sega - Mega Drive - Genesis"), 1, 1, 18, 29),
        GameSystem("segacd", "Sega CD / Mega-CD", "CD", 0xFF24476B, "$DISC bin", "genesis_plus_gx picodrive", "megacd scd mcd", listOf("Sega - Mega-CD - Sega CD"), 9, 20, 21, 78),
        GameSystem("32x", "Sega 32X", "32X", 0xFF3B3B3B, "32x bin $ZIP", "picodrive", "sega32x", listOf("Sega - 32X"), 10, 19, 33, 30),
        GameSystem("saturn", "Saturn", "SAT", 0xFF3E5C9A, "$DISC bin mds zip", "mednafen_saturn yabasanshiro yabause", "segasaturn ss", listOf("Sega - Saturn"), 39, 22, 17, 32),
        GameSystem("dreamcast", "Dreamcast", "DC", 0xFFE8731A, "m3u cdi gdi chd cue", "flycast", "dc segadreamcast", listOf("Sega - Dreamcast"), 40, 23, 16, 23),
        GameSystem("gg", "Game Gear", "GG", 0xFF16697A, "gg $ZIP", "genesis_plus_gx gearsystem smsplus", "gamegear segagamegear", listOf("Sega - Game Gear"), 15, 21, 20, 35),
        GameSystem("psx", "PlayStation", "PS1", 0xFF7D8794, "$DISC pbp img bin ecm", "swanstation mednafen_psx_hw pcsx_rearmed mednafen_psx", "ps1 ps playstation1 sonyplaystation psone", listOf("Sony - PlayStation"), 12, 57, 10, 7),
        GameSystem("ps2", "PlayStation 2", "PS2", 0xFF1F3C88, "iso chd cso zso m3u cue bin", "armsx2 pcsx2 play", "playstation2 sonyplaystation2", listOf("Sony - PlayStation 2"), 21, 58, 11, 8),
        GameSystem("psp", "PlayStation Portable", "PSP", 0xFF2B2B33, "iso cso chd pbp elf prx", "ppsspp", "playstationportable sonypsp", listOf("Sony - PlayStation Portable"), 41, 61, 13, 38),
        GameSystem("arcade", "Arcade", "ARC", 0xFFD4A017, ZIP, "fbneo mame2003_plus mame2010 mame", "mame fbneo fba finalburnneo mame2003 mame2003plus cps1 cps2 cps3 cps", listOf("FBNeo - Arcade Games", "MAME"), 27, 75, 23, 52),
        GameSystem("neogeo", "Neo Geo", "NEO", 0xFFBFA14A, "neo $ZIP", "fbneo geolith", "aes mvs snkneogeo", listOf("SNK - Neo Geo", "FBNeo - Arcade Games"), 27, 142, 24, 80),
        GameSystem("neocd", "Neo Geo CD", "NCD", 0xFF9A7B2C, "m3u cue chd", "neocd fbneo", "neogeocd", listOf("SNK - Neo Geo CD"), 56, 70, 4956, 136),
        GameSystem("ngp", "Neo Geo Pocket", "NGP", 0xFF507D9A, "ngp ngc $ZIP", "mednafen_ngp race", "ngpc neogeopocket neogeopocketcolor", listOf("SNK - Neo Geo Pocket Color", "SNK - Neo Geo Pocket"), 14, 25, 4922, 120),
        GameSystem("pce", "TurboGrafx-16 / PC Engine", "PCE", 0xFFDD5E1C, "pce sgx $ZIP", "mednafen_pce_fast mednafen_pce mednafen_supergrafx geargrafx", "pcengine tg16 turbografx16 turbografx supergrafx", listOf("NEC - PC Engine - TurboGrafx 16", "NEC - PC Engine SuperGrafx"), 8, 31, 34, 86),
        GameSystem("pcecd", "TurboGrafx-CD / PC Engine CD", "PCD", 0xFFB3471A, "m3u cue chd ccd", "mednafen_pce mednafen_pce_fast geargrafx", "pcenginecd tgcd tg16cd turbografxcd", listOf("NEC - PC Engine CD - TurboGrafx-CD"), 76, 114, 4955, 150),
        GameSystem("pcfx", "PC-FX", "PCFX", 0xFF6B5E8C, "m3u cue chd ccd", "mednafen_pcfx", "", listOf("NEC - PC-FX"), 49, 72, 4930, 274),
        GameSystem("wswan", "WonderSwan", "WS", 0xFF2C8C99, "ws wsc $ZIP", "mednafen_wswan", "wonderswan wonderswancolor ws wsc wswanc", listOf("Bandai - WonderSwan Color", "Bandai - WonderSwan"), 53, 45, 4925, 57),
        GameSystem("atari2600", "Atari 2600", "2600", 0xFF8C4A1F, "a26 bin $ZIP", "stella stella2014", "2600 a2600 vcs", listOf("Atari - 2600"), 25, 26, 22, 59),
        GameSystem("atari5200", "Atari 5200", "5200", 0xFF6E5A46, "a52 bin $ZIP", "a5200 atari800", "5200 a5200", listOf("Atari - 5200"), 50, 40, 26, 66),
        GameSystem("atari7800", "Atari 7800", "7800", 0xFF9C2F2F, "a78 bin $ZIP", "prosystem", "7800 a7800", listOf("Atari - 7800"), 51, 41, 27, 60),
        GameSystem("lynx", "Atari Lynx", "LYNX", 0xFFC98A12, "lnx o $ZIP", "handy mednafen_lynx holani", "atarilynx", listOf("Atari - Lynx"), 13, 28, 4924, 61),
        GameSystem("jaguar", "Atari Jaguar", "JAG", 0xFFA31515, "j64 jag rom abs cof bin $ZIP", "virtualjaguar", "atarijaguar", listOf("Atari - Jaguar"), 17, 27, 28, 62),
        GameSystem("3do", "3DO", "3DO", 0xFF8F1D3F, "$DISC bin", "opera", "3dointeractivemultiplayer", listOf("The 3DO Company - 3DO"), 43, 29, 25, 50),
        GameSystem("coleco", "ColecoVision", "COL", 0xFF3D5A80, "col rom bin $ZIP", "gearcoleco bluemsx", "colecovision", listOf("Coleco - ColecoVision"), 44, 48, 31, 68),
        GameSystem("intv", "Intellivision", "INTV", 0xFF6F4518, "int bin rom $ZIP", "freeintv", "intellivision", listOf("Mattel - Intellivision"), 45, 115, 32, 67),
        GameSystem("vectrex", "Vectrex", "VEC", 0xFF22313F, "vec bin $ZIP", "vecx", "", listOf("GCE - Vectrex"), 46, 102, 4939, 70),
        GameSystem("msx", "MSX", "MSX", 0xFF2E5FA3, "rom mx1 mx2 dsk cas m3u $ZIP", "bluemsx fmsx", "msx1 msx2", listOf("Microsoft - MSX", "Microsoft - MSX2"), 29, 113, 4929, 27),
        GameSystem("c64", "Commodore 64", "C64", 0xFF6C5EB5, "d64 t64 tap crt prg g64 m3u $ZIP", "vice_x64sc vice_x64 frodo", "commodore64", listOf("Commodore - 64"), 0, 66, 40, 15),
        GameSystem("amiga", "Amiga", "AMI", 0xFFB3322B, "adf adz dms ipf hdf lha m3u zip", "puae puae2021", "amiga500 amiga1200 commodoreamiga", listOf("Commodore - Amiga"), 0, 64, 4911, 16),
        GameSystem("zx", "ZX Spectrum", "ZX", 0xFF1D1D1D, "tzx tap z80 sna rzx scl trd dsk $ZIP", "fuse", "zxspectrum spectrum", listOf("Sinclair - ZX Spectrum"), 0, 76, 4913, 26),
        GameSystem("dos", "DOS", "DOS", 0xFF23424A, "exe com bat conf m3u zip dosz", "dosbox_pure dosbox_core", "pc msdos", listOf("DOS"), 0, 135, 1, 13),
        GameSystem("scummvm", "ScummVM", "SVM", 0xFF2F7D4F, "scummvm svm", "scummvm", "", listOf("ScummVM"), 0, 123, 0, 0),
        GameSystem("ports", "Ports", "PORT", 0xFF515B66, "wad pak pk3 love lua pico p8 tic exe", "prboom tyrquake vitaquake2 retro8 tic80 nxengine", "doom quake pico8 tic80", listOf("DOOM"), 0),
    )
    private val byId = all.associateBy { it.id }
    operator fun get(id: String) = byId[id]
    fun forFolder(folder: String) = all.firstOrNull { it.matches(folder) }
}
