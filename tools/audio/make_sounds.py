# 天钉音效：公开素材（Freesound CC0，assets/audio_src/freesound/）+ 合成，混音后输出 Ogg Vorbis
# python3 -I make_sounds.py <assets/audio_src/freesound> <mod/src/main/resources/assets/celestianail/sounds> [preview_wav_dir]
#
# 音效（时间都相对于触发时刻）：
#   caller_lock   引导器锁定目标           立体声 1.8 s
#   star_appear   高空星芒出现（t=0）        立体声 6 s
#   charge        倒数积蓄（t=0 起，正好 10 s，7.2–8 s 有一段吸气式渐强）  立体声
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
    d = 1.8; b = buf(d)
    t = np.arange(secs(d)) / SR
    chime = bell([1318.5, 1975.5, 2637.0, 3951.0], [1.0, 0.7, 0.45, 0.25], d, 2.2)
    chime *= 1 + 0.08 * np.sin(2 * np.pi * 7 * t)
    place(b, chime, 0.0, 0.5)
    gong = pitch(load(169289, 0.0, 2.5, mono=True), 1.5)
    place(b, fade(gong, 0.002, 0.4), 0.0, 0.5)
    thump = sine(np.geomspace(95, 42, secs(0.35)), 0.35) * np.exp(-np.arange(secs(0.35)) / SR * 9)
    place(b, thump, 0.0, 0.9)
    save("caller_lock", reverb(b, 1.8, 0.28), peak_db=-4)

def star_appear():
    d = 6.0; b = buf(d)
    hit = pitch(load(845165, 0.0, 6.0), 0.82)
    place(b, fade(hit, 0.002, 1.0), 0.05, 0.9)
    gong = pitch(load(169289, 0.0, 3.2, mono=True), 0.5)
    place(b, fade(gong, 0.003, 1.5), 0.0, 0.55)
    shimmer = hp(load(772279, 10.0, 15.5), 2200)
    place(b, apply(shimmer, env(len(shimmer), [(0, 0), (0.25, 1), (3.5, 0.6), (5.5, 0)])), 0.1, 1.6)
    sw = bp(noise(0.5), 300, 2500)
    place(b, apply(sw, env(len(sw), [(0, 0), (0.35, 1), (0.5, 0)])), 0.0, 0.15)
    save("star_appear", reverb(b, 3.2, 0.38), peak_db=-7)

def charge():
    d = 10.0; n = secs(d); b = buf(d)
    t = np.arange(n) / SR
    f = 41.2 * (2 ** (np.clip(t / 9.6, 0, 1) ** 1.4))                       # E1 → E2
    drone = saw(f, d) + 0.6 * saw(f * 1.5, d) + 0.35 * sine(f * 0.5, d)
    dark, bright = lp(drone, 260), lp(drone, 2600)
    k = np.clip(t / 9.0, 0, 1) ** 1.6
    drone = (dark * (1 - k) + bright * k) * (0.08 + 0.92 * np.clip(t / 9.4, 0, 1) ** 2.0)
    beat = 1 + 0.18 * np.sin(2 * np.pi * (0.8 + 3.2 * k) * t)             # 越来越快的颤动
    place(b, np.stack([drone * beat, drone * (2 - beat)], 1), 0.0, 0.55)
    bowl = load(573805, 22.0, 32.0)
    place(b, apply(bowl, env(len(bowl), [(0, 0), (1.5, 0.25), (6.0, 0.4), (9.6, 0.8), (10, 0)])), 0.0, 0.7)
    air = hp(noise(d), 3000)
    place(b, apply(air, env(n, [(0, 0), (6, 0.02), (9.5, 0.08), (10, 0)])), 0.0, 1.0)
    for tp, g in ((7.0, 1.0), (8.0, 1.3), (9.0, 1.6)):                    # 最后三秒的心跳式低频脉冲
        p = sine(np.geomspace(80, 34, secs(0.7)), 0.7) * np.exp(-np.arange(secs(0.7)) / SR * 5)
        p += lp(noise(0.7, False), 300) * np.exp(-np.arange(secs(0.7)) / SR * 14) * 0.5
        place(b, p, tp, g)
    sw = hp(noise(0.8), 1200)                                                # 7.2–8.0 吸气式渐强
    place(b, apply(sw, env(len(sw), [(0, 0), (0.75, 0.6), (0.8, 0)]) ** 2), 7.2, 0.5)
    b = apply(b, env(n, [(0, 1), (9.85, 1), (10, 0)]))
    save("charge", reverb(b, 2.0, 0.25), peak_db=-3, drive=0)

def reveal():
    d = 3.0; b = buf(d)
    boom = pitch(load(118934, 0.85, 4.2), 1.15)
    place(b, fade(boom, 0.002, 0.8), 0.0, 0.8)
    flash = bell([2093, 3322, 4699, 6272, 7902], [1, 0.8, 0.6, 0.45, 0.3], d, 1.6)
    place(b, flash, 0.0, 0.35)
    tex = hp(load(772279, 30.0, 33.0), 3000)
    place(b, apply(tex, env(len(tex), [(0, 1), (2.8, 0)])), 0.0, 1.4)
    burst = hp(noise(0.25), 2500)
    place(b, apply(burst, env(len(burst), [(0, 1), (0.25, 0)]) ** 3), 0.0, 0.5)
    save("reveal", reverb(b, 2.6, 0.35), peak_db=-3)

def fall_roar():
    d = 2.05; n = secs(d); b = buf(d)
    w = pitch(load(623015, 0.0, 3.6), 1.7)
    place(b, apply(w, env(len(w), [(0, 0.2), (1.9, 1.0), (2.2, 1.0)])), 0.0, 1.0)
    jet = pitch(load(189446, 3.0, 7.0), 1.9)
    place(b, apply(jet, env(len(jet), [(0, 0.1), (2.0, 0.8)])), 0.0, 0.7)
    rum = lp(brown(d), 160)
    place(b, apply(rum, env(n, [(0, 0.2), (2.0, 1.0)])), 0.0, 0.8)
    crack = np.zeros((n, 2))                                                 # 等离子噼啪声，越来越密
    for _ in range(420):
        tt = 2.0 * np.sqrt(rng.uniform()); i = secs(tt)
        if i + 400 >= n: continue
        k = rng.integers(0, 2)
        crack[i:i + 400, k] += rng.standard_normal(400) * np.exp(-np.arange(400) / 60) * rng.uniform(0.3, 1)
    place(b, hp(crack, 2000), 0.0, 0.25)
    b = apply(b, env(n, [(0, 1), (2.0, 1), (2.05, 0)]))
    save("fall_roar", b, peak_db=-2)

def sonic_boom():
    d = 4.0; b = buf(d)
    f9 = load(668561, 1.80, 5.80)
    place(b, fade(f9, 0.002, 0.8), 0.0, 1.0)
    ac = load(437881, 2.0, 4.0)
    place(b, fade(ac, 0.002, 0.5), 0.12, 0.45)
    sub = sine(np.geomspace(60, 30, secs(1.2)), 1.2) * np.exp(-np.arange(secs(1.2)) / SR * 3)
    place(b, sub, 0.13, 0.8)
    save("sonic_boom", b, peak_db=-1)

def impact_near():
    d = 11.0; b = buf(d)
    crack = noise(0.03); crack = apply(crack, env(len(crack), [(0, 1), (0.03, 0)]))
    place(b, crack, 0.0, 0.9)
    place(b, fade(load(259300, 0.0, 11.0), 0.001, 2.0), 0.0, 1.0)
    place(b, fade(lp(load(741175, 0.0, 10.0), 4000), 0.002, 2.5), 0.02, 0.65)
    place(b, fade(load(856174, 0.6, 4.0), 0.002, 1.0), 0.0, 0.9)
    place(b, fade(load(845165, 0.0, 6.0), 0.002, 1.5), 0.0, 0.45)
    place(b, fade(load(132929, 2.2, 7.5), 0.3, 1.0), 1.4, 0.75)            # 碎石落地
    place(b, fade(load(560510, 3.3, 6.5), 0.2, 1.0), 2.0, 0.5)
    place(b, fade(load(381645, 8.8, 12.0), 0.1, 0.8), 3.2, 0.45)
    place(b, fade(load(381645, 19.8, 23.0), 0.1, 0.8), 5.6, 0.35)
    save("impact_near", b, peak_db=-0.5, drive=1.3)

def impact_far():
    d = 11.0; b = buf(d)
    place(b, fade(load(476225, 0.0, 11.0), 0.001, 2.0), 0.0, 1.0)
    place(b, fade(load(178182, 0.1, 11.1), 0.001, 2.0), 0.0, 0.8)
    place(b, fade(load(324277, 0.15, 8.0), 0.001, 1.5), 0.05, 0.5)
    b = lp(b, 2200)
    rum = lp(brown(d), 90)
    place(b, apply(rum, env(len(rum), [(0, 0), (0.2, 1), (6, 0.4), (11, 0)])), 0.0, 0.5)
    save("impact_far", b, peak_db=-2, drive=1.2)

def rise():
    d = 21.0; n = secs(d); b = buf(d, stereo=False)
    t = np.arange(n) / SR
    crk = load(222521, 0.0, 3.8, mono=True)
    place(b, apply(crk, env(len(crk), [(0, 0), (0.4, 0.6), (2.8, 1.0), (3.2, 0.5), (3.8, 0)])), 0.0, 0.55)
    grind = load(844329, 5.0, 9.0, mono=True)
    place(b, fade(grind, 0.3, 0.6), 0.3, 0.7)
    # 地底低频：只留 90 Hz 以下的闷震（原来的航天飞机轰鸣录音和音高往上滑的锯齿波嗡鸣听着像飞机起飞，已去掉）
    rum = lp(brown(12.0, stereo=False), 90)
    rum *= 1 + 0.35 * np.sin(2 * np.pi * 1.3 * np.arange(len(rum)) / SR)
    place(b, apply(rum, env(len(rum), [(0, 0), (1.0, 0.6), (3.0, 1.0), (7, 0.35), (12, 0)])), 0.0, 3.5)
    bowl = load(573805, 30.0, 51.0, mono=True)
    place(b, apply(bowl, env(len(bowl), [(0, 0), (3, 0.5), (18, 0.6), (21, 0.2)])), 0.0, 0.8)
    # 3–20 s 晶体和声：音高不动，只是一层层亮起来；用的是悬浮嗡鸣同一组音（55 Hz 低音 + 220 Hz 钟声泛音），停稳后无缝接上
    am = 0.8 + 0.2 * np.sin(2 * np.pi * t / 6.0)
    low = np.sin(2 * np.pi * 55 * t) + 0.6 * np.sin(2 * np.pi * 82.5 * t) + 0.35 * np.sin(2 * np.pi * 110 * t)
    place(b, low * am * env(n, [(0, 0), (2.5, 0), (6, 0.35), (12, 0.6), (19, 0.6), (21, 0.45)]), 0.0, 0.55)
    for (ratio, a), t_in in zip(((1.0, 1.0), (2.71, 0.45), (5.15, 0.2), (8.17, 0.08)), (4.0, 7.0, 10.0, 13.0)):
        e = env(n, [(0, 0), (t_in, 0), (t_in + 4, 1), (19, 1), (21, 0.7)])
        for base, amp in ((220.0, 0.55), (220.25, 0.45)):
            f = round(base * ratio * 12) / 12
            place(b, np.sin(2 * np.pi * f * t + rng.uniform(0, 6.28)) * e, 0.0, a * amp * 0.42)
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
    gong = pitch(load(169289, 0.0, 2.2, mono=True), 0.75)                      # 20 s 停稳
    place(b, fade(gong, 0.003, 0.6), 19.6, 0.55)
    ping = bell([1567.98, 2349.3, 3135.96], [1, 0.6, 0.35], 1.4, 2.4)
    place(b, ping, 19.65, 0.25)
    save("rise", b, stereo=False, peak_db=-1, drive=0.6)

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
            b += a * amp * np.sin(2 * np.pi * f * t) * 0.6
    b += looped(hp(load(772279, 30.0, 43.5), 2500)) * 0.6
    save("hover_loop", b, stereo=False, peak_db=-6, drive=0)

for fn in (caller_lock, star_appear, charge, reveal, fall_roar, sonic_boom, impact_near, impact_far, rise, hover_loop):
    fn()
print("done")
