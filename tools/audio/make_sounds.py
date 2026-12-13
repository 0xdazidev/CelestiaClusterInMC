# 天钉音效：公开素材（Freesound CC0，assets/audio_src/freesound/）+ 合成，混音后输出 Ogg Vorbis
# python3 -I make_sounds.py <assets/audio_src/freesound> <mod/src/main/resources/assets/celestianail/sounds> [preview_wav_dir]
#
# 音效（时间都相对于触发时刻）：
#   caller_lock   引导器锁定目标           立体声 1.8 s
#   star_appear   高空星芒出现（t=0）        立体声 6 s
#   charge        倒数积蓄（t=0 起，正好 10 s，显形前风声渐强）  立体声
#   reveal        光团收缩露出天钉（t=8）    立体声 3 s
#   fall_roar     下落呼啸（t=8 起，2 s 时戛然而止，命中接上）  立体声
#   sonic_boom    音爆（按马赫锥到达时刻）    立体声 4 s
#   impact_near   近处命中（400 格内）       立体声 11 s
#   impact_far    远处命中（滤掉高频）       立体声 11 s
#   rise          升空全过程（右键起，21 s；3 s 挣脱炸开，之后晶体和声逐层亮起，20 s 停稳）  单声道（跟着天钉移动）
#   hover_loop    悬浮嗡鸣（12 s 无缝循环）   单声道
import sys, os, glob, subprocess
import numpy as np
import soundfile as sf
from scipy import signal

SRC, OUT = sys.argv[1], sys.argv[2]
PREVIEW = sys.argv[3] if len(sys.argv) > 3 else None
os.makedirs(OUT, exist_ok=True)
if PREVIEW: os.makedirs(PREVIEW, exist_ok=True)
SR = 48000
rng = np.random.default_rng(1550)

# ---------------- 基础工具 ----------------
_cache = {}
def load(sid, t0=0.0, t1=None, mono=False):
    """读 Freesound 素材（按编号），截取 [t0, t1]，返回 (n, 2) 或 (n,)"""
    if sid not in _cache:
        f = glob.glob(os.path.join(SRC, f"{sid}_*.mp3"))[0]
        raw = subprocess.run(["ffmpeg", "-v", "error", "-i", f, "-f", "f32le", "-ac", "2", "-ar", str(SR), "-"],
                             capture_output=True, check=True, stdin=subprocess.DEVNULL).stdout
        _cache[sid] = np.frombuffer(raw, dtype=np.float32).reshape(-1, 2).astype(np.float64)
    x = _cache[sid][int(t0 * SR): None if t1 is None else int(t1 * SR)].copy()
    return x.mean(1) if mono else x

def st(x):
    return np.stack([x, x], 1) if x.ndim == 1 else x

def mono(x):
    return x.mean(1) if x.ndim == 2 else x

def secs(d):
    return int(round(d * SR))

def buf(d, stereo=True):
    return np.zeros((secs(d), 2)) if stereo else np.zeros(secs(d))

def place(dst, src, t, gain=1.0):
    i = secs(t)
    if dst.ndim == 2: src = st(src)
    else: src = mono(src)
    n = min(len(src), len(dst) - i)
    if n > 0: dst[i:i + n] += src[:n] * gain
    return dst

def env(n, pts):
    """分段线性包络：pts = [(秒, 增益), ...]"""
    t = np.arange(n) / SR
    xs, ys = zip(*pts)
    return np.interp(t, xs, ys)

def apply(x, e):
    return x * (e[:, None] if x.ndim == 2 else e)

def fade(x, fin=0.005, fout=0.05):
    n = len(x); e = np.ones(n)
    a, b = min(secs(fin), n), min(secs(fout), n)
    if a: e[:a] = np.linspace(0, 1, a)
    if b: e[n - b:] *= np.linspace(1, 0, b)
    return apply(x, e)

def filt(x, kind, fc, order=4):
    sos = signal.butter(order, fc, kind, fs=SR, output="sos")
    return signal.sosfilt(sos, x, axis=0)

def lp(x, fc): return filt(x, "lowpass", fc)
def hp(x, fc): return filt(x, "highpass", fc)
def bp(x, lo, hi): return filt(x, "bandpass", [lo, hi], 2)

def pitch(x, ratio):
    """变速变调：ratio > 1 更高更短"""
    from fractions import Fraction
    fr = Fraction(1 / ratio).limit_denominator(200)
    return signal.resample_poly(x, fr.numerator, fr.denominator, axis=0)

def noise(d, stereo=True):
    n = secs(d)
    return rng.standard_normal((n, 2) if stereo else n)

def brown(d, stereo=True):
    w = noise(d, stereo)
    b = np.cumsum(w, axis=0); b = hp(b, 15)
    return b / (np.abs(b).max() + 1e-9)

def sine(freq, d, phase=0.0):
    """freq 可以是常数或逐样本数组（滑音）"""
    n = secs(d)
    f = np.full(n, float(freq)) if np.isscalar(freq) else freq[:n]
    return np.sin(2 * np.pi * np.cumsum(f) / SR + phase)

def saw(freq_arr, d, harmonics=24):
    n = secs(d); ph = 2 * np.pi * np.cumsum(freq_arr[:n]) / SR
    out = np.zeros(n)
    for k in range(1, harmonics + 1):
        mask = (freq_arr[:n] * k) < SR / 2.2
        out += mask * np.sin(k * ph) / k
    return out * 0.6

def bell(freqs, amps, d, decay):
    n = secs(d); t = np.arange(n) / SR; out = np.zeros(n)
    for f, a in zip(freqs, amps):
        out += a * np.sin(2 * np.pi * f * t + rng.uniform(0, 6.28)) * np.exp(-t * (decay * (1 + f / 4000)))
    return out

def reverb(x, decay=2.5, mix=0.3, pre=0.02):
    """合成混响：两路去相关的指数衰减噪声脉冲响应，高频衰减更快"""
    n = secs(decay * 1.2); t = np.arange(n) / SR
    out = []
    xs = st(x)
    for ch in range(2):
        ir = rng.standard_normal(n) * np.exp(-t * 6.9 / decay)
        ir = lp(ir, 6000) * 0.7 + lp(ir, 1500) * 0.3
        ir = np.concatenate([np.zeros(secs(pre)), ir]); ir /= np.sqrt((ir ** 2).sum())
        out.append(signal.fftconvolve(xs[:, ch], ir)[:len(xs)])
    wet = np.stack(out, 1)
    return xs * (1 - mix) + wet * mix * 2.0

def master(x, peak_db=-1.0, drive=1.0):
    x = np.tanh(x * drive / (np.abs(x).max() + 1e-9) * 1.4) if drive > 0 else x
    return x / (np.abs(x).max() + 1e-9) * 10 ** (peak_db / 20)

def save(name, x, stereo=True, peak_db=-1.0, drive=1.0):
    x = master(x if stereo else mono(x), peak_db, drive)
    sf.write(os.path.join(OUT, name + ".ogg"), x.astype(np.float32), SR, format="OGG", subtype="VORBIS")
    if PREVIEW: sf.write(os.path.join(PREVIEW, name + ".wav"), x.astype(np.float32), SR)
    print(f"{name:12} {len(x) / SR:5.2f}s {'stereo' if stereo else 'mono  '} peak {peak_db} dB")

# ---------------- 各个音效 ----------------
def caller_lock():
    b = buf(1.8)
    mark = bell([329.63, 494.4, 989.3, 1481.2], [0.5, 0.32, 0.18, 0.05], 1.8, 4.2)
    place(b, fade(mark, 0.008), 0)
    place(b, bp(load(118934, 0.87, 2.5), 100, 950), 0, 1.2)
    save("caller_lock", fade(reverb(b, 1.3, 0.19)), peak_db=-10)

def star_appear():
    b = buf(6)
    place(b, lp(pitch(load(118934, 0.86, 4.8), 0.76), 1750), 0.0, 1.4)
    place(b, fade(bp(load(772279, 5.6, 11.5), 700, 4100), 0.18, 2.4), 0.02, 0.59)
    place(b, fade(bp(brown(4), 70, 530), 0.08, 3.6), 0.0, 0.55)
    save("star_appear", fade(reverb(b, 2.9, 0.24)), peak_db=-9)

def charge():
    d = 10.0
    b = buf(d)
    # 平稳的低音衬底，靠风和雷声渐强，显形后给下坠让出空间。
    rumble = bp(brown(d, False), 33, 143)
    place(b, rumble + 0.045 * sine(49, d) + 0.02 * sine(73.5, d), 0)
    place(b, fade(lp(load(347562, 0.75, 8.5), 480), 0.4, 1.0), 0.22, 0.81)
    place(b, fade(bp(load(772279, 8, 17), 830, 2750), 2.4, 1.3), 0.1, 0.46)
    place(b, fade(bp(noise(1.18), 330, 1750), 1.05, 0.13), 6.8, 0.17)
    b = apply(b, env(len(b), [(0, 0), (2, 0.18), (5.8, 0.46), (7.78, 1), (8.04, 0.26), (9.85, 0)]))
    save("charge", fade(reverb(b, 1.45, 0.16)), peak_db=-8)

def reveal():
    b = buf(3)
    place(b, bp(load(118934, 0.92, 3.9), 65, 2350), 0)
    place(b, fade(bp(load(772279, 6.4, 9.1), 1500, 5000), 0.018, 1.75), 0, 0.65)
    place(b, fade(bp(noise(0.42), 440, 3600), 0.023, 0.39), 0, 0.087)
    save("reveal", fade(reverb(b, 1.84, 0.22)), peak_db=-8)

def fall_roar():
    b = buf(2.05)
    place(b, bp(brown(2.05, False), 42, 170), 0, 1.8)
    place(b, bp(noise(2.05), 140, 720), 0, 0.64)
    place(b, fade(bp(noise(0.92), 690, 3350), 0.8, 0.12), 1.06, 0.16)
    b = apply(b, env(len(b), [(0, 0), (0.25, 0.17), (1.5, 0.59), (1.91, 1), (2.02, 0)]))
    save("fall_roar", b, peak_db=-6)

def sonic_boom():
    b = buf(4)
    place(b, fade(bp(load(668561, 1.80, 5.80), 55, 1650), 0.007, 1.7), 0)
    place(b, fade(lp(load(476225, 0.08, 3.8), 340), 0.014, 2.2), 0.03, 0.4)
    save("sonic_boom", fade(b), peak_db=-9)

def impact_near():
    b = buf(11)
    place(b, fade(lp(load(259300, 0, 8), 2600), 0.002, 4.6), 0, 0.86)
    place(b, fade(bp(load(512243, 4.16, 5.32), 270, 4850), 0.002, 0.52), 0, 0.66)
    place(b, fade(lp(load(856174, 0.58, 4.0), 124), 0.026, 1.9), 0, 0.53)
    place(b, fade(bp(load(222521, 0.41, 2.9), 185, 1700), 0.05, 1.8), 0.13, 0.34)
    place(b, fade(load(381645, 0.23, 4.0), 0.05, 1.2), 0.41, 1.23)
    place(b, fade(lp(load(381645, 8.8, 12), 2100), 0.19, 1.33), 2.91, 0.55)
    place(b, fade(lp(load(347562, 0.7, 9.5), 310), 0.51, 4.4), 1.26, 0.63)
    save("impact_near", fade(b, 0.002, 1), peak_db=-1.9, drive=0.88)

def impact_far():
    b = buf(11)
    place(b, fade(load(476225, 0.05, 10.8), 0.016, 3.8), 0, 0.84)
    place(b, fade(load(347562, 0.73, 9.9), 0.22, 3.9), 0.07, 0.62)
    place(b, fade(lp(load(259300, 0, 9), 155), 0.075, 4.2), 0, 0.36)
    save("impact_far", fade(lp(b, 640), 0.014, 1.2), peak_db=-4.1)

def rise():
    d = 21.0; n = secs(d); b = buf(d, stereo=False)
    t = np.arange(n) / SR
    crk = load(222521, 0.0, 3.8, mono=True)
    place(b, apply(crk, env(len(crk), [(0, 0), (0.4, 0.6), (2.8, 1.0), (3.2, 0.5), (3.8, 0)])), 0.0, 0.55)
    grind = load(844329, 5.0, 9.0, mono=True)
    place(b, fade(grind, 0.3, 0.6), 0.3, 0.7)
    # 地底低频：只留 90 Hz 以下的闷震（原来的航天飞机轰鸣录音和音高往上滑的锯齿波嗡鸣听着像飞机起飞，已去掉）
    rum = lp(brown(12.0, stereo=False), 90)
    rum *= 1 + 0.12 * np.sin(2 * np.pi * 0.37 * np.arange(len(rum)) / SR)
    place(b, apply(rum, env(len(rum), [(0, 0), (1.0, 0.6), (3.0, 1.0), (7, 0.35), (12, 0)])), 0.0, 3.5)
    bowl = load(573805, 30.0, 51.0, mono=True)
    place(b, apply(bowl, env(len(bowl), [(0, 0), (3, 0.5), (18, 0.6), (21, 0.2)])), 0.0, 0.38)
    # 3–20 s 晶体和声：音高不动，只是一层层亮起来；用的是悬浮嗡鸣同一组音（55 Hz 低音 + 220 Hz 钟声泛音），停稳后无缝接上
    am = 0.8 + 0.2 * np.sin(2 * np.pi * t / 6.0)
    low = np.sin(2 * np.pi * 55 * t) + 0.6 * np.sin(2 * np.pi * 82.5 * t) + 0.35 * np.sin(2 * np.pi * 110 * t)
    place(b, low * am * env(n, [(0, 0), (2.5, 0), (6, 0.35), (12, 0.6), (19, 0.6), (21, 0.45)]), 0.0, 0.55)
    for (ratio, a), t_in in zip(((1.0, 1.0), (2.71, 0.45), (5.15, 0.2), (8.17, 0.08)), (4.0, 7.0, 10.0, 13.0)):
        e = env(n, [(0, 0), (t_in, 0), (t_in + 4, 1), (19, 1), (21, 0.7)])
        for base, amp in ((220.0, 0.55), (220.25, 0.45)):
            f = round(base * ratio * 12) / 12
            place(b, np.sin(2 * np.pi * f * t + rng.uniform(0, 6.28)) * e, 0.0, a * amp * 0.21)
    shimmer = hp(load(772279, 30.0, 43.0, mono=True), 2500)
    place(b, apply(shimmer, env(len(shimmer), [(0, 0), (4, 0.6), (11, 1.0), (13, 0.7)])), 8.0, 0.7)
    # 3 s 挣脱炸开
    place(b, fade(load(512243, 4.0, 5.6, mono=True), 0.002, 0.4), 3.0, 1.6)
    place(b, fade(load(560510, 0.0, 1.8, mono=True), 0.002, 0.5), 3.0, 1.3)
    place(b, fade(load(259300, 0.0, 3.0, mono=True), 0.001, 1.5), 3.0, 0.9)
    place(b, fade(load(856174, 0.6, 3.6, mono=True), 0.002, 0.8), 2.98, 1.2)
    place(b, fade(load(381645, 9.0, 12.5, mono=True), 0.1, 0.8), 3.6, 0.45)   # 碎石往下掉
    place(b, fade(load(381645, 20.0, 23.0, mono=True), 0.1, 0.8), 5.2, 0.35)
    for t0, tt, g in ((13.0, 7.4, 0.3), (25.0, 9.8, 0.22), (16.0, 12.6, 0.15)):   # 天钉越升越高，掉下来的碎石越来越远、越来越稀
        place(b, lp(fade(load(381645, t0, t0 + 2.5, mono=True), 0.1, 0.8), 2500), tt, g)
    settle = bell([110, 220, 329.63, 494.4], [1, 0.56, 0.30, 0.13], 1.4, 2.4)
    place(b, fade(settle, 0.115, 0.36), 19.6, 0.14)
    save("rise", fade(b, 0.012, 0.88), stereo=False, peak_db=-3, drive=0.54)

def hover_loop():
    d = 12.0; n = secs(d); b = np.zeros(n)
    t = np.arange(n) / SR
    am = 0.75 + 0.25 * np.sin(2 * np.pi * t / 6.0)                           # 12 s 内整周期，循环无缝
    b += (np.sin(2 * np.pi * 55 * t) + 0.6 * np.sin(2 * np.pi * 82.5 * t) + 0.35 * np.sin(2 * np.pi * 110 * t)) * am * 0.5

    def looped(x, xf=1.0):
        x = mono(x); m = secs(xf)
        body = x[:n].copy()
        body[:m] = body[:m] * np.linspace(0, 1, m) + x[n:n + m] * np.linspace(1, 0, m)
        return body
    for base, amp in ((220.0, 0.55), (220.25, 0.45)):                     # 两个略微失谐的 220 Hz → 0.25 Hz 拍频
        for ratio, a in ((1.0, 1.0), (2.71, 0.45), (5.15, 0.2), (8.17, 0.08)):
            f = round(base * ratio * 12) / 12                                    # 量化到 1/12 Hz，保证 12 s 整周期
            b += a * amp * np.sin(2 * np.pi * f * t) * 0.17
    b += looped(bp(load(772279, 30.0, 43.5), 990, 3950)) * 0.37
    save("hover_loop", b, stereo=False, peak_db=-16, drive=0)

for fn in (caller_lock, star_appear, charge, reveal, fall_roar, sonic_boom, impact_near, impact_far, rise, hover_loop):
    fn()
print("done")
