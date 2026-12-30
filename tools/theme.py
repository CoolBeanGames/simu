"""Writes Simu's theme: an original loop, made only of calculated sounds. No samples and no borrowed melody.

python tools/theme.py out.wav      (needs numpy)
ffmpeg -i out.wav -c:a libvorbis -q:a 4 app/src/main/assets/theme.ogg
"""
import sys, wave
import numpy as np

SR, BPM, BARS = 44100, 84, 32
BEAT = 60 / BPM
N = round(BARS * 4 * BEAT * SR)
rng = np.random.default_rng(7)
dry, wet = np.zeros((2, N)), np.zeros((2, N))      # wet also goes into the echo and the room


def hz(m): return 440 * 2 ** ((m - 69) / 12)


def put(sound, beat, vol, pan=0.0, send=0.5):
    """Adds a sound at a beat. What runs past the end continues at the start, so the loop has no seam."""
    i = (round(beat * BEAT * SR) + np.arange(len(sound))) % N
    for ch, g in ((0, np.cos((pan + 1) * np.pi / 4)), (1, np.sin((pan + 1) * np.pi / 4))):
        np.add.at(dry[ch], i, sound * vol * g)
        np.add.at(wet[ch], i, sound * vol * g * send)


def t(sec): return np.arange(int(sec * SR)) / SR


def soft(x, attack, release):
    a, r = int(attack * SR), int(release * SR)
    x[:a] *= np.sin(np.linspace(0, np.pi / 2, a)) ** 2
    x[-r:] *= np.cos(np.linspace(0, np.pi / 2, r)) ** 2
    return x


def mallet(m, sec=1.8):      # a wooden bar: the tone and its fourth harmonic, which fades fast
    x, f = t(sec), hz(m)
    return soft(np.sin(2 * np.pi * f * x) * np.exp(-3.2 * x) + .28 * np.sin(2 * np.pi * f * 3.98 * x) * np.exp(-11 * x) + .06 * np.sin(2 * np.pi * f * 9.6 * x) * np.exp(-30 * x), .003, .1)


def bell(m, sec=3.2):        # electric piano: gentle frequency modulation
    x, f = t(sec), hz(m)
    return soft(np.sin(2 * np.pi * f * x + 1.1 * np.exp(-3 * x) * np.sin(2 * np.pi * f * 2 * x)) * np.exp(-1.5 * x), .006, .3)


def pad(m, sec):
    x, f, out = t(sec), hz(m), 0
    for cents in (-6, 0, 7):
        g = f * 2 ** (cents / 1200)
        for k in range(1, 6): out = out + np.sin(2 * np.pi * g * k * x + rng.uniform(0, 6.28)) / k ** 2.3
    return soft(out / 3 * (1 + .12 * np.sin(2 * np.pi * .23 * x)), 1.1, 1.3)


def bass(m, sec):
    x, f = t(sec), hz(m)
    return soft((np.sin(2 * np.pi * f * x) + .22 * np.sin(4 * np.pi * f * x)) * np.exp(-.9 * x), .012, .12)


def kick():
    x = t(.32); return soft(np.sin(2 * np.pi * (46 * x + 3.2 * (1 - np.exp(-28 * x)))) * np.exp(-11 * x), .002, .05)


def shaker(sec=.07):
    n = np.diff(rng.standard_normal(int(sec * SR) + 1)); return soft(n * np.exp(-55 * t(sec)[:len(n)]), .008, .02)


def snap():
    x = t(.16); n = np.convolve(rng.standard_normal(len(x)), np.ones(5) / 5, "same"); return soft(n * np.exp(-32 * x), .002, .04)


# Eight bars each: bass note, chord. Section A floats, section B lifts.
A = [(38, (57, 61, 64, 66)), (35, (57, 61, 62, 66)), (43, (57, 59, 62, 66)), (45, (55, 59, 61, 64))]
B = [(43, (59, 62, 66, 69)), (42, (57, 61, 64, 69)), (40, (55, 59, 62, 66)), (45, (57, 59, 62, 64))]
PLAN = (A * 2) + (A * 2) + (B * 2) + (A * 2)
# (beat within four bars, note, length does not matter): Simu's own tune, over the first, second and last section
TUNE = [(0, 78), (1.5, 76), (2.5, 73), (4.5, 74), (6, 78), (7, 81), (8, 79), (9.5, 78), (10.5, 74), (12.5, 76), (14, 73), (15, 71)]
LIFT = [(0, 83), (1, 81), (2.5, 78), (4, 81), (5.5, 80 - 1), (6.5, 76), (8, 78), (9, 79), (10.5, 83), (12, 81), (13.5, 78), (14.5, 76)]

for bar, (root, chord) in enumerate(PLAN):
    b, part = bar * 4, bar // 8
    for k, m in enumerate(chord): put(pad(m, 4 * BEAT + 1.3), b, .050, (-.6, .6, -.25, .25)[k], .7)
    for off, ln, v in ((0, 1.6, .26), (2.5, 1.0, .17)): put(bass(root, ln * BEAT + .15), b + off, v, 0, .05)
    for step in range(8):      # rolling mallets in eighths, breathing in loudness
        m = chord[(0, 2, 1, 3, 2, 1, 3, 2)[step]] + (12 if step in (3, 6) else 0)
        put(mallet(m), b + step / 2 + (.03 if step % 2 else 0), .085 * (1.2 if step in (0, 3, 6) else .8) * rng.uniform(.9, 1.1), .45 * np.sin(step * 1.3), .5)
    if part >= 1:
        for beat in (0, 2.5): put(kick(), b + beat, .30 if beat == 0 else .2, 0, .04)
        for beat in (1, 3): put(snap(), b + beat, .085, .12, .5)
        for s in range(8): put(shaker(), b + s / 2 + (.04 if s % 2 else 0), .035 if s % 2 else .018, -.35, .25)
for start, tune, v in ((0, TUNE, .10), (16, TUNE, .13), (32, TUNE, .14), (48, TUNE, .14), (64, LIFT, .14), (80, LIFT, .15), (96, TUNE, .14), (112, TUNE, .11)):
    for beat, m in tune: put(bell(m), start + beat, v * rng.uniform(.92, 1.05), .1, .8)


def around(x, kernel): return np.fft.irfft(np.fft.rfft(x) * np.fft.rfft(kernel, N), N)      # echo that also wraps around


out = dry.copy()
for ch in (0, 1):
    echo = np.zeros(N)
    for k in range(1, 6): echo[round((.75 * k + (.01 if ch else 0)) * BEAT * SR)] = .34 * .5 ** (k - 1)
    x = t(2.4); room = rng.standard_normal(len(x)) * np.exp(-2.9 * x) * np.minimum(1, x / .02)
    room = np.convolve(room, np.ones(9) / 9, "same"); room /= np.sqrt((room ** 2).sum())
    out[ch] += around(wet[ch], echo) + .42 * around(wet[ch], room)
f = np.fft.rfftfreq(N, 1 / SR)
shape = 1 / (1 + (f / 9000) ** 4) * (f / 32) ** 2 / (1 + (f / 32) ** 2)
out = np.fft.irfft(np.fft.rfft(out) * shape, N)
out *= .1 / np.sqrt((out ** 2).mean())
out = np.tanh(out * 1.05)
out *= min(1, .89 / np.abs(out).max())
with wave.open(sys.argv[1], "wb") as w:
    w.setnchannels(2); w.setsampwidth(2); w.setframerate(SR)
    w.writeframes((out.T * 32767).round().astype("<i2").tobytes())
