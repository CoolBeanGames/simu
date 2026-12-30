"""Writes Simu's own menu sounds: calculated mallets and bells in the key of the theme (D major). No samples.

python tools/sounds.py folder      (needs numpy) makes change, select, back, trophy and update .wav; the app has them in assets/menu
"""
import sys, wave
from pathlib import Path
import numpy as np

SR = 44100
rng = np.random.default_rng(3)


def hz(m): return 440 * 2 ** ((m - 69) / 12)
def t(sec): return np.arange(int(sec * SR)) / SR


def fade(x, attack=.002, release=.02):
    a, r = int(attack * SR), int(release * SR)
    x[:a] *= np.linspace(0, 1, a); x[-r:] *= np.linspace(1, 0, r) ** 2
    return x


def wood(m, sec, decay):      # a small wooden bar with a soft knock at the start
    x, f = t(sec), hz(m)
    knock = np.convolve(rng.standard_normal(len(x)), np.ones(7) / 7, "same") * np.exp(-420 * x)
    return fade(np.sin(2 * np.pi * f * x) * np.exp(-decay * x) + .22 * np.sin(2 * np.pi * f * 3.98 * x) * np.exp(-decay * 2.6 * x) + .25 * knock)


def bell(m, sec, decay):      # the theme's electric piano, a little brighter
    x, f = t(sec), hz(m)
    return fade(np.sin(2 * np.pi * f * x + 1.4 * np.exp(-6 * x) * np.sin(4 * np.pi * f * x)) * np.exp(-decay * x), .003, .08)


def mix(sec, *parts):      # (start, volume, pan, sound)
    out = np.zeros((2, int(sec * SR)))
    for at, vol, pan, x in parts:
        i = int(at * SR); x = x[:out.shape[1] - i]
        for ch, g in ((0, np.cos((pan + 1) * np.pi / 4)), (1, np.sin((pan + 1) * np.pi / 4))): out[ch, i:i + len(x)] += x * vol * g
    return out


def echo(x, delay, gain, times=3):
    out = x.copy()
    for k in range(1, times + 1):
        d = int(delay * k * SR)
        if d < x.shape[1]: out[:, d:] += (x if k % 2 == 0 else x[::-1])[:, :-d] * gain ** k
    return out


def save(path, x, peak):
    r = int(.03 * SR); r = min(r, x.shape[1] // 3)
    x[:, -r:] *= np.linspace(1, 0, r)
    x = x / np.abs(x).max() * peak
    with wave.open(str(path), "wb") as w:
        w.setnchannels(2); w.setsampwidth(2); w.setframerate(SR)
        w.writeframes((x.T * 32767).round().astype("<i2").tobytes())


out = Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
D5, FS5, A5, B5, D6, E6, FS6, A6 = 74, 78, 81, 83, 86, 88, 90, 93
save(out / "change.wav", mix(.09, (0, 1, 0, wood(A5, .09, 55))), .5)
save(out / "select.wav", mix(.20, (0, .7, -.15, wood(D6, .12, 38)), (.055, 1, .15, wood(A6, .14, 30))), .6)
save(out / "back.wav", mix(.24, (0, .8, .15, wood(A5, .12, 36)), (.065, 1, -.15, wood(D5, .17, 24))), .6)
run = [(0, .55, -.4, bell(D5, 1.2, 4)), (.09, .6, -.2, bell(A5, 1.2, 4)), (.18, .65, .1, bell(B5, 1.2, 4)), (.27, .7, .3, bell(E6, 1.3, 3.5))]
end = [(.42, .8, 0, bell(FS6, 1.6, 2.6)), (.42, .5, -.3, bell(D6, 1.6, 2.6)), (.42, .4, .3, bell(A5, 1.6, 2.6)), (.42, .5, 0, bell(D5 - 12, 1.6, 2.4))]
save(out / "trophy.wav", echo(mix(2.0, *run, *end), .16, .28), .8)
save(out / "update.wav", echo(mix(1.4, (0, .8, -.2, bell(FS5, .9, 5)), (.17, .8, .2, bell(E6, 1.0, 4.5)), (.17, .4, 0, bell(B5, 1.0, 4.5))), .22, .3), .7)
