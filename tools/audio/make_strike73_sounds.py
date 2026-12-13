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
    return x * e


def noise(t, lo, hi):
    filtered = bp(rng.standard_normal(len(t)), lo, hi)
    return filtered / max(1e-8, np.std(filtered))


def burst(t, onset, attack, decay):
    age = np.maximum(t - onset, 0.0)
    return (1.0 - np.exp(-age / attack)) * np.exp(-age / decay)


def thud(t, onset, start_hz, body_hz, decay):
    age = np.maximum(t - onset, 0.0)
    glide = 0.038
    phase = body_hz * age + (start_hz - body_hz) * glide * (1.0 - np.exp(-age / glide))
    return np.sin(2.0 * np.pi * phase) * burst(t, onset, 0.005, decay)


def space(direct, decay, wet):
    # Keep the direct low frequencies in phase. Only the diffuse reflections are stereo.
    t = np.arange(secs(decay)) / SR
    out = []
    for _ in range(2):
        impulse = bp(rng.standard_normal(len(t)), 95, 1850) * np.exp(-t * 4.8 / decay)
        impulse[:secs(0.021)] = 0.0
        reflected = signal.fftconvolve(direct, impulse, mode="full")[:len(direct)]
        reflected *= np.max(np.abs(direct)) / max(1e-8, np.max(np.abs(reflected)))
        out.append(direct + wet * reflected)
    return np.stack(out, axis=1)


def write_ogg(name, audio, peak):
    audio *= peak / max(1e-8, np.max(np.abs(audio)))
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


def texture(sid, start, length, rate, lo, hi):
    """只取项目中 CC0 录音的一段，归一化后按层混入。"""
    from pathlib import Path
    path = next((Path(__file__).resolve().parents[2] / "assets/audio_src/freesound").glob(f"{sid}_*.mp3"))
    raw = subprocess.check_output(["ffmpeg", "-v", "error", "-ss", str(start), "-t", str(length * rate),
                                   "-i", str(path), "-ac", "1", "-ar", str(round(SR / rate)), "-f", "f32le", "-"])
    x = bp(np.frombuffer(raw, dtype="<f4"), lo, hi)
    return fade(x / max(np.std(x), 1e-6), 0.003, 0.08)


def layer(track, onset, x, gain):
    i = secs(onset)
    n = min(len(x), len(track) - i)
    track[i:i+n] += x[:n] * gain


# 起手：气流收紧、放出，再向云洞拉远。余辉跨过破云点。
t = np.arange(secs(1.42)) / SR
launch = noise(t, 180, 1300) * np.exp(-((t - 0.19) / 0.112) ** 2) * 0.055
launch += noise(t, 50, 190) * burst(t, 0.10, 0.024, 0.24) * 0.14
layer(launch, 0.045, texture(118934, 0.79, 1.30, 1.12, 85, 3700), 0.085)
layer(launch, 0.12, texture(772279, 6.1, 1.25, 0.71, 1100, 5100), 0.017)
write_ogg("strike73_launch", space(fade(launch), 0.88, 0.19), 0.44)

# 破云的短亮边过后留出空隙，雷声到穿云前再推近。
t = np.arange(secs(3.22)) / SR
cloud = texture(347562, 0.72, 3.22, 0.79, 40, 780)
portal = np.zeros_like(t)
layer(portal, 0.0, cloud, 0.055)
portal += 0.056 * noise(t, 32, 110) + 0.021 * noise(t, 130, 510)
portal *= np.interp(t, [0, 0.18, 0.70, 1.32, 2.53, 2.99, 3.22], [0.4, 0.8, 0.38, 0.31, 0.70, 1, 0])
portal += 0.068 * noise(t, 370, 2800) * burst(t, 0, 0.012, 0.105)
layer(portal, 0.06, texture(772279, 5.9, 0.70, 0.54, 460, 2200), 0.005)
write_ogg("strike73_portal", space(fade(portal), 1.55, 0.21), 0.37)

# 0.40 秒落程，接触前抽空高频，让首个碎裂声能听清。
t = np.arange(secs(0.46)) / SR
rush = np.interp(t, [0, 0.12, 0.29, 0.35, 0.39, 0.46], [0.03, 0.25, 0.74, 1.0, 0.12, 0])
fall = 0.18 * noise(t, 46, 168) + 0.13 * noise(t, 130, 660) + 0.055 * noise(t, 840, 4200)
layer(fall, 0, texture(118934, 0.49, 0.45, 1.22, 180, 3400), 0.10)
write_ogg("strike73_fall", space(fade(fall * rush, 0.005, 0.035), 0.32, 0.09), 0.52)

# t=0 触地，冲击帧退开后碎石散落。0.78 s 开始上冲，约 1.19 s 处低频最厚。
t = np.arange(secs(5.30)) / SR
earth = 0.29 * thud(t, 0, 96, 43, 0.24)
layer(earth, 0, texture(259300, 0, 3.6, 0.74, 39, 450), 0.087)
crush = np.zeros_like(t)
layer(crush, 0, texture(512243, 4.16, 0.85, 0.79, 185, 5600), 0.086)
layer(crush, 0.08, texture(222521, 0.38, 1.44, 0.72, 95, 1900), 0.061)
layer(crush, 0.37, texture(381645, 0.23, 3.6, 0.92, 330, 5600), 0.031)
column = np.interp(t, [0, 0.58, 0.80, 1.03, 1.19, 1.34, 1.75, 3.8, 5.30],
                   [0, 0.08, 0.44, 0.72, 1, 0.83, 0.31, 0.035, 0])
earth += column * (0.145 * noise(t, 35, 110) + 0.087 * noise(t, 94, 285))
push = texture(741175, 0.47, 1.95, 0.79, 42, 560)
layer(earth, 0.73, push * column[secs(0.73):secs(0.73) + len(push)], 0.11)
earth += 0.062 * noise(t, 40, 130) * burst(t, 0.04, 0.27, 1.66)
air = (0.067 * noise(t, 290, 1090) + 0.022 * noise(t, 1200, 4200)) * column
impact = np.tanh(1.36 * (earth + crush + air))
write_ogg("strike73_impact", space(fade(impact, 0.002, 0.55), 1.82, 0.22), 0.87)
far = lp(earth + 0.23 * crush, 430) + 0.052 * noise(t, 38, 190) * burst(t, 0.12, 0.17, 1.74)
write_ogg("strike73_impact_far", space(fade(far, 0.012, 0.80), 2.4, 0.35), 0.61)
