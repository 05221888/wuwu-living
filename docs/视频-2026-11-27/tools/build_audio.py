#!/usr/bin/env python3
# 五五客厅 · 纯净版 介绍片音轨
# 7 句旁白定点 + 程序化氛围 BGM / 音效 + 两遍 loudnorm 到 -14 LUFS
import os, sys, json, subprocess
import numpy as np
import soundfile as sf
from scipy.signal import resample_poly, butter, sosfilt

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
VO_DIR = os.path.join(ROOT, 'audio', 'vo')
OUT_WAV = os.path.join(ROOT, 'audio', 'mix.wav')
ENV_JS = os.path.join(ROOT, 'film', 'envelope.js')
LINES_JSON = os.path.join(ROOT, 'audio', 'lines.json')

SR = 48000
FPS = 30
DUR = 38.0
N = int(SR * DUR)

STARTS = {
    'l01': 0.46,
    'l02': 5.10,
    'l03': 10.06,
    'l04': 16.74,
    'l05': 24.48,
    'l06': 28.96,
    'l07': 33.54,
}
SCENE_CUTS = [4.80, 9.80, 16.40, 21.00, 24.20, 28.60, 33.10]

dur = json.load(open(os.path.join(VO_DIR, 'dur.json'), encoding='utf-8'))
texts = {x['id']: x['text'] for x in json.load(open(LINES_JSON, encoding='utf-8'))}

def load_vo(fid):
    a, sr = sf.read(os.path.join(VO_DIR, fid + '.wav'), dtype='float32')
    if sr != SR:
        a = resample_poly(a, SR, sr).astype('float32')
    f = int(SR * 0.015)
    a[:f] *= np.linspace(0, 1, f, dtype='float32')
    a[-f:] *= np.linspace(1, 0, f, dtype='float32')
    return a

vo = np.zeros(N, dtype='float32')
subs = []
for fid, st in STARTS.items():
    a = load_vo(fid)
    i = int(st * SR)
    j = min(N, i + len(a))
    vo[i:j] += a[:j - i]
    end = st + dur[fid] + 0.42
    if fid == 'l04': end = 23.85   # 让这句字幕覆盖条目详情镜
    subs.append({'id': fid, 'text': texts[fid], 'start': round(st - 0.10, 2), 'end': round(end, 2)})

# ---------- 氛围 BGM：D 小调 / 降 B / F / D 小调 ----------
t = np.arange(N, dtype='float32') / SR
rng = np.random.default_rng(20261127)

CHORDS = [
    (0.0, 9.5, [73.42, 110.00, 174.61, 220.00], 'Dm'),
    (9.5, 19.0, [58.27, 87.31, 146.83, 220.00], 'Bb'),
    (19.0, 28.5, [87.31, 130.81, 220.00, 329.63], 'F'),
    (28.5, 38.0, [73.42, 110.00, 174.61, 261.63], 'Dm'),
]
pad = np.zeros(N, dtype='float32')
for a0, b0, freqs, name in CHORDS:
    i, j = int(a0 * SR), min(N, int(b0 * SR))
    lt = np.arange(j - i, dtype='float32') / SR
    env = np.minimum(1, lt / 1.4) * np.minimum(1, (b0 - a0 - lt) / 1.8)
    env = np.clip(env, 0, 1)
    seg = np.zeros(j - i, dtype='float32')
    for k, f in enumerate(freqs):
        det = 0.035 if k % 2 == 0 else -0.028
        amp = [0.30, 0.22, 0.15, 0.08][k]
        lfo = 1 + 0.16 * np.sin(2 * np.pi * (0.045 + 0.012 * k) * t[:j - i] + k)
        seg += (amp * lfo * np.sin(2 * np.pi * (f + det) * lt)).astype('float32')
    pad[i:j] += seg * env

# D1 低频持续音，像房间的底噪
low = (0.10 * (1 + 0.25 * np.sin(2 * np.pi * 0.035 * t)) * np.sin(2 * np.pi * 36.71 * t)).astype('float32')
pad += low

# 空气层
noise = rng.standard_normal(N).astype('float32')
sos = butter(2, 700 / (SR / 2), btype='low', output='sos')
air = sosfilt(sos, noise).astype('float32')
air /= max(1e-6, np.abs(air).max())
pad += 0.075 * air

# 稀疏拨弦：D 小调五声
PENT = [146.83, 174.61, 220.00, 261.63, 293.66, 349.23, 440.00]
PLUCKS = [0.55, 4.6, 9.7, 13.4, 16.5, 20.7, 24.1, 28.4, 31.0, 33.2, 36.3]
pluck = np.zeros(N, dtype='float32')
for k, at in enumerate(PLUCKS):
    f = PENT[(k * 2 + 1) % len(PENT)]
    i = int(at * SR); L = int(SR * 2.4); j = min(N, i + L)
    lt = np.arange(j - i, dtype='float32') / SR
    env = np.exp(-lt * 2.6) * (1 - np.exp(-lt * 70))
    s = (np.sin(2 * np.pi * f * lt) + 0.32 * np.sin(2 * np.pi * 2 * f * lt)
         + 0.13 * np.sin(2 * np.pi * 3.01 * f * lt)) * env
    pluck[i:j] += (0.062 * s).astype('float32')

pulse = np.zeros(N, dtype='float32')
for at in np.arange(1.0, DUR - 1, 2.1):
    i = int(at * SR); L = int(SR * 0.45); j = min(N, i + L)
    lt = np.arange(j - i) / SR
    s = np.sin(2 * np.pi * (58 - 16 * lt / 0.45) * lt) * np.exp(-lt * 12)
    pulse[i:j] += (0.040 * s).astype('float32')

bgm = pad * 0.15 + pluck + pulse

# ---------- 人声包络 → BGM 闪避 ----------
hop = SR // 200
env_fast = np.sqrt(np.convolve(vo ** 2, np.ones(hop) / hop, mode='same'))
act = np.clip(env_fast / max(1e-5, np.percentile(env_fast[env_fast > 1e-5], 92)), 0, 1)
act = np.convolve(act, np.ones(4001) / 4001, mode='same')
act = np.clip(act * 1.28, 0, 1)
bgm *= (1 - 0.74 * act)

# ---------- 音效 ----------
sfx = np.zeros(N, dtype='float32')
def add(buf, at, gain=1.0):
    i = int(at * SR); j = min(N, i + len(buf))
    if i < N: sfx[i:j] += (gain * buf[:j - i]).astype('float32')

def click(dur_s=.032, amp=.11):
    L = int(SR * dur_s); lt = np.arange(L) / SR
    n = rng.standard_normal(L).astype('float32')
    return (n * np.exp(-lt * 170) * amp).astype('float32')

def whoosh(dur_s=.50, amp=.075):
    L = int(SR * dur_s); lt = np.arange(L) / SR
    n = rng.standard_normal(L).astype('float32')
    out = np.zeros(L, dtype='float32'); prev = 0.0; seg = max(1, L // 24)
    for s in range(24):
        al = 0.02 + 0.17 * (s / 24)
        chunk = n[s * seg:(s + 1) * seg]
        y = np.empty_like(chunk); p = prev
        for m, x in enumerate(chunk):
            p += al * (x - p); y[m] = p
        out[s * seg:(s + 1) * seg] = y; prev = p
    out /= max(1e-6, np.abs(out).max())
    env = np.sin(np.pi * np.clip(lt / dur_s, 0, 1)) ** 1.4
    return (out * env * amp).astype('float32')

def sweep(dur_s=.85, amp=.07):
    L = int(SR * dur_s); lt = np.arange(L) / SR
    f = 80 + 520 * (lt / dur_s) ** 1.7
    ph = 2 * np.pi * np.cumsum(f) / SR
    e = np.sin(np.pi * lt / dur_s) ** 1.2
    return (np.sin(ph) * e * amp).astype('float32')

def ding(dur_s=2.2, amp=.085):
    L = int(SR * dur_s); lt = np.arange(L) / SR
    s = (np.sin(2 * np.pi * 659.25 * lt) * np.exp(-lt * 2.8)
         + 0.45 * np.sin(2 * np.pi * 987.77 * lt) * np.exp(-lt * 4.0)
         + 0.22 * np.sin(2 * np.pi * 1318.51 * lt) * np.exp(-lt * 5.6))
    return (s * amp).astype('float32')

add(sweep(.9, .07), 0.06)
for at in SCENE_CUTS:
    add(whoosh(.5, .060), at - 0.08)
    add(click(.03, .055), at + 0.02)
for at in [4.70, 9.70, 16.30, 20.92, 24.10, 28.50]:
    add(whoosh(.4, .036), at)
add(ding(2.4, .075), 33.35)
add(click(.04, .05), 37.70)

# ---------- 合成 ----------
mix = vo * 0.96 + bgm + sfx
fi = int(SR * 0.35); fo = int(SR * 1.4)
mix[:fi] *= np.linspace(0, 1, fi, dtype='float32')
mix[-fo:] *= np.linspace(1, 0, fo, dtype='float32')

spread = (bgm + sfx) * 0.11
stereo = np.stack([mix + spread * 0.5, mix - spread * 0.5], axis=1)
peak = np.abs(stereo).max()
if peak > 0.95: stereo *= 0.95 / peak

raw = os.path.join(ROOT, 'audio', '_raw-mix.wav')
sf.write(raw, stereo, SR, subtype='PCM_16')

def ff(args):
    return subprocess.run(['ffmpeg', '-hide_banner', '-loglevel', 'error'] + args,
                          capture_output=True, text=True)

p1 = subprocess.run(['ffmpeg', '-hide_banner', '-nostats', '-i', raw,
                     '-af', 'loudnorm=I=-14:TP=-1.2:LRA=11:print_format=json', '-f', 'null', '-'],
                    capture_output=True, text=True)
s = p1.stderr; obj = json.loads(s[s.rfind('{'):s.rfind('}') + 1])
filt = ('loudnorm=I=-14:TP=-1.2:LRA=11:measured_I={input_i}:measured_TP={input_tp}:'
        'measured_LRA={input_lra}:measured_thresh={input_thresh}:offset={target_offset}:'
        'linear=true:print_format=summary').format(**obj)
r = ff(['-y', '-i', raw, '-af', filt, '-ar', str(SR), '-ac', '2', OUT_WAV])
if r.returncode: sys.exit('loudnorm 第二遍失败: ' + r.stderr[-800:])
os.remove(raw)

# ---------- 逐帧包络 / 字幕 ----------
NF = int(DUR * FPS)
env = np.zeros(NF, dtype='float32')
w = SR // FPS
for k in range(NF):
    seg = vo[k * w:(k + 1) * w]
    env[k] = float(np.sqrt(np.mean(seg ** 2))) if len(seg) else 0
env = np.convolve(env, np.array([.15, .2, .3, .2, .15]), mode='same')
env = np.clip(env / max(1e-6, np.percentile(env[env > 1e-6], 97)), 0, 1)
env = np.clip(env * 1.15, 0, 1)
with open(ENV_JS, 'w', encoding='utf-8') as f:
    f.write('// 由 tools/build_audio.py 从真实 VO 音轨逐帧测得\n')
    f.write('window.ENV = ' + json.dumps([round(float(x), 4) for x in env]) + ';\n')

with open(os.path.join(ROOT, 'film', 'subtitles.js'), 'w', encoding='utf-8') as f:
    f.write('// 由 tools/build_audio.py 生成；start/end 与真实 VO 时长对齐\n')
    f.write('window.SUBS = ' + json.dumps(subs, ensure_ascii=False) + ';\n')
with open(os.path.join(ROOT, 'film', 'subtitles.json'), 'w', encoding='utf-8') as f:
    json.dump(subs, f, ensure_ascii=False, indent=1)

def ts(x):
    h = int(x // 3600); m = int(x % 3600 // 60); s = x % 60
    return f'{h:02d}:{m:02d}:{int(s):02d},{int((s % 1) * 1000):03d}'

with open(os.path.join(ROOT, 'dist', '字幕.srt'), 'w', encoding='utf-8') as f:
    for i, x in enumerate(subs, 1):
        f.write(f"{i}\n{ts(x['start'])} --> {ts(x['end'])}\n{x['text']}\n\n")

print('mix.wav:', round(os.path.getsize(OUT_WAV) / 1024 / 1024, 2), 'MB')
print('measured:', {k: obj[k] for k in ('input_i', 'input_tp', 'input_lra')})
print('envelope:', NF, 'frames, max', round(float(env.max()), 3), 'nonzero', int((env > .02).sum()))
print('subtitles:', len(subs))
