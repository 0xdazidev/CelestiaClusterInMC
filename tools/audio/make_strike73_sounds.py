# 7.3 新打击模式配套合成音效（用标准库 wave 写 WAV，再由 ffmpeg 转 OGG Vorbis）
# /opt/homebrew/bin/python3.14 tools/audio/make_strike73_sounds.py mod/src/main/resources/assets/celestianail/sounds
import sys
import os
import wave
import tempfile
import subprocess
import numpy as np
from scipy import signal

OUT = sys.argv[1]
os.makedirs(OUT, exist_ok=True)
SR = 48000
rng = np.random.default_rng(73073)


def secs(d):
    return int(round(d * SR))


def lp(x, fc):
    sos = signal.butter(4, fc, "lowpass", fs=SR, output="sos")
    return signal.sosfilt(sos, x, axis=0)


def hp(x, fc):
    sos = signal.butter(4, fc, "highpass", fs=SR, output="sos")
    return signal.sosfilt(sos, x, axis=0)


def bp(x, lo, hi):
    sos = signal.butter(2, [lo, hi], "bandpass", fs=SR, output="sos")
    return signal.sosfilt(sos, x, axis=0)


def fade(x, fin=0.008, fout=0.08):
    n = len(x)
    e = np.ones(n)
    a, b = min(secs(fin), n), min(secs(fout), n)
    if a > 0:
        e[:a] = np.linspace(0, 1, a)
    if b > 0:
        e[n - b:] *= np.linspace(1, 0, b)
    return x * (e[:, None] if x.ndim == 2 else e)


def stereo(mono_sig, spread=0.18):
    n = len(mono_sig)
    d = max(1, int(0.002 * SR))
    r = np.roll(mono_sig, d) * (1.0 - spread * 0.1)
    return np.stack([mono_sig, r], axis=1)


def reverb(x, decay=1.8, mix=0.28):
    n = secs(decay * 1.2)
    t = np.arange(n) / SR
    ir_l = rng.standard_normal(n) * np.exp(-t * 3.5 / decay)
    ir_r = rng.standard_normal(n) * np.exp(-t * 3.5 / decay)
    ir_l = lp(ir_l, 4200)
    ir_r = lp(ir_r, 4200)
    if x.ndim == 1:
        x = np.stack([x, x], axis=1)
    y_l = signal.fftconvolve(x[:, 0], ir_l, mode="full")[:len(x)]
    y_r = signal.fftconvolve(x[:, 1], ir_r, mode="full")[:len(x)]
    y = np.stack([y_l, y_r], axis=1)
    pk = np.abs(y).max() + 1e-9
    y = y / pk * (np.abs(x).max() + 1e-9)
    return (1.0 - mix) * x + mix * y


def write_ogg(name, audio):
    pk = np.abs(audio).max()
    if pk > 0.96:
        audio = audio / pk * 0.92
    pcm = np.clip(audio * 32767.0, -32768, 32767).astype(np.int16)
    with tempfile.NamedTemporaryFile(suffix=".wav", delete=False) as tf:
        wav_path = tf.name
    try:
        with wave.open(wav_path, "wb") as wf:
            wf.setnchannels(2 if pcm.ndim == 2 else 1)
            wf.setsampwidth(2)
            wf.setframerate(SR)
            wf.writeframes(pcm.tobytes())
        out_path = os.path.join(OUT, f"{name}.ogg")
        subprocess.run(
            ["/opt/homebrew/bin/ffmpeg", "-y", "-v", "error", "-i", wav_path, "-c:a", "vorbis", "-strict", "-2", "-b:a", "192k", out_path],
            check=True,
        )
        print("wrote", out_path, os.path.getsize(out_path) // 1024, "KB")
    finally:
        if os.path.exists(wav_path):
            os.remove(wav_path)


# 1) strike73_launch (~1.4s): 手部聚光泛音 + 光矛升空破空啸 + 高空破云震爆
d1 = 1.4
t1 = np.arange(secs(d1)) / SR
chime = (
    0.35 * np.sin(2 * np.pi * 880 * t1) * np.exp(-t1 * 4.5)
    + 0.30 * np.sin(2 * np.pi * 1318.5 * t1) * np.exp(-t1 * 5.0)
    + 0.25 * np.sin(2 * np.pi * 1760 * t1) * np.exp(-t1 * 6.0)
)
f_whoosh = np.interp(t1, [0.0, 0.25, 0.85, 1.4], [260, 1400, 320, 140])
whoosh = bp(rng.standard_normal(len(t1)), 220, 2600) * np.exp(-((t1 - 0.35) / 0.28) ** 2) * 0.65
whoosh += 0.35 * np.sin(2 * np.pi * np.cumsum(f_whoosh) / SR) * np.exp(-((t1 - 0.32) / 0.24) ** 2)
# t=0.85 破云低沉爆鸣
boom = lp(rng.standard_normal(len(t1)), 240) * np.exp(-np.maximum(0, t1 - 0.82) * 5.5) * (t1 >= 0.82) * 1.1
s1 = reverb(fade(stereo(chime * 0.55 + whoosh + boom), 0.005, 0.18), decay=1.2, mix=0.25)
write_ogg("strike73_launch", s1)

# 2) strike73_portal (~3.2s): 宏大天球和弦低鸣 + 加速星盘时钟脉冲 + 末段吸气式蓄压
d2 = 3.2
t2 = np.arange(secs(d2)) / SR
drone = (
    0.30 * np.sin(2 * np.pi * 65.4 * t2)
    + 0.22 * np.sin(2 * np.pi * 98.0 * t2)
    + 0.18 * np.sin(2 * np.pi * 196.0 * t2)
    + 0.14 * np.sin(2 * np.pi * 293.7 * t2)
) * np.clip(t2 / 0.4, 0, 1) * (0.6 + 0.4 * (t2 / d2))
# 加速星盘脉冲
ticks = np.zeros_like(t2)
cur = 0.2
while cur < 2.95:
    dt_step = max(0.055, 0.28 * (1.0 - cur / 3.2))
    idx = int(cur * SR)
    dur_t = min(secs(0.08), len(t2) - idx)
    if dur_t > 0:
        tt = np.arange(dur_t) / SR
        ticks[idx:idx + dur_t] += np.sin(2 * np.pi * (1200 + 800 * cur / 3.0) * tt) * np.exp(-tt * 48.0) * 0.28
    cur += dt_step
# 末段 2.4..3.1s 吸气式蓄压上升
riser_env = np.clip((t2 - 2.2) / 0.85, 0, 1) ** 2.2 * (t2 < 3.12)
riser = bp(rng.standard_normal(len(t2)), 400, 4800) * riser_env * 0.55
s2 = reverb(fade(stereo(drone + ticks + riser), 0.03, 0.12), decay=1.8, mix=0.30)
write_ogg("strike73_portal", s2)

# 3) strike73_fall (~0.6s): 极速多普勒尖啸 + 撕裂等离子电弧爆音
d3 = 0.65
t3 = np.arange(secs(d3)) / SR
f_fall = np.interp(t3, [0.0, 0.25, 0.45, 0.65], [2200, 950, 280, 110])
shriek = 0.45 * np.sin(2 * np.pi * np.cumsum(f_fall) / SR) + 0.22 * np.sin(2 * np.pi * np.cumsum(f_fall * 1.5) / SR)
plasma = bp(rng.standard_normal(len(t3)), 600, 5200) * 0.65
env3 = np.clip(t3 / 0.04, 0, 1) * np.exp(-np.maximum(0, t3 - 0.36) * 10.0)
s3 = fade(stereo((shriek + plasma) * env3), 0.005, 0.08)
write_ogg("strike73_fall", s3)

# 4) strike73_impact (~5.5s): 沉重金属晶体砸地 + 超低音下潜 + 能量焰幕 + 光柱璀璨合鸣 + 过曝消散
d4 = 5.5
t4 = np.arange(secs(d4)) / SR
sub = np.sin(2 * np.pi * np.cumsum(np.interp(t4, [0, 0.08, 0.6, 2.0], [160, 62, 34, 24])) / SR) * np.exp(-t4 * 1.6) * 0.95
crack = hp(rng.standard_normal(len(t4)), 800) * np.exp(-t4 * 26.0) * 0.90
metal = (
    0.35 * np.sin(2 * np.pi * 412 * t4) * np.exp(-t4 * 3.8)
    + 0.28 * np.sin(2 * np.pi * 684 * t4) * np.exp(-t4 * 4.2)
    + 0.22 * np.sin(2 * np.pi * 1045 * t4) * np.exp(-t4 * 5.0)
)
rumble = lp(rng.standard_normal(len(t4)), 340) * np.exp(-t4 * 0.85) * 0.85
# 0.65..1.55s 垂直光柱合鸣升华
pillar_env = np.exp(-((t4 - 1.10) / 0.42) ** 2)
choir = (
    0.26 * np.sin(2 * np.pi * 523.25 * t4)
    + 0.22 * np.sin(2 * np.pi * 783.99 * t4)
    + 0.18 * np.sin(2 * np.pi * 1046.5 * t4)
    + 0.14 * np.sin(2 * np.pi * 1568.0 * t4)
) * pillar_env
s4_raw = sub + crack + metal + rumble + choir
s4 = reverb(fade(stereo(s4_raw), 0.003, 0.8), decay=2.4, mix=0.34)
write_ogg("strike73_impact", s4)

# 5) strike73_impact_far (~5.5s): 远处低通滤波轰鸣版
s4_far = lp(s4, 520.0) * 0.85
write_ogg("strike73_impact_far", s4_far)

print("All 7.3 sounds synthesized.")
