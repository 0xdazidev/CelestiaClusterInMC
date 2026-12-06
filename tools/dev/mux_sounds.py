# 给录屏配音轨：用命中时的黑白冲击帧对齐时间，按游戏日志里记录的音效（名字、音量、gameTime）混音
# python3 -I mux_sounds.py <录屏.mov> <游戏日志> <sounds 目录(.ogg)> <输出.mp4> [起始秒|auto|imp±秒] [时长秒] [输出宽度=1280]
import sys, re, subprocess
import numpy as np
# 音频的读写都交给 ffmpeg（不依赖 soundfile）


def read_audio(path, sr):
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-f", "f32le", "-ac", "2", "-ar", str(sr), "-"],
                         capture_output=True, check=True, stdin=subprocess.DEVNULL).stdout
    return np.frombuffer(raw, np.float32).reshape(-1, 2).astype(np.float64)


def write_wav(path, x, sr):
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ac", "2", "-ar", str(sr), "-i", "-", path],
                   input=x.astype(np.float32).tobytes(), check=True)
mov, log, sdir, out = sys.argv[1:5]
t_start_arg = sys.argv[5] if len(sys.argv) > 5 else "auto"   # auto：从召唤前 1 秒开始
t_len = float(sys.argv[6]) if len(sys.argv) > 6 and sys.argv[6] != "-" else None
out_w = int(sys.argv[7]) if len(sys.argv) > 7 else 1280
SR = 48000

# 1) 找黑白反相的爆裂帧（大片纯白 + 大片纯黑），它出现在命中后 0.1–0.2 s
W, H = 160, 90
raw = subprocess.run(["ffmpeg", "-v", "error", "-i", mov, "-vf", f"scale={W}:{H},format=gray", "-f", "rawvideo", "-"],
                     capture_output=True, check=True, stdin=subprocess.DEVNULL).stdout
fr = np.frombuffer(raw, np.uint8).reshape(-1, H, W) / 255.0
fps = float(eval(subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=r_frame_rate",
                                 "-of", "csv=p=0", mov], capture_output=True, text=True).stdout.strip()))
white = (fr > 0.94).mean((1, 2)); black = (fr < 0.06).mean((1, 2))
cand = np.nonzero((white > 0.45) & (black > 0.15))[0]
if len(cand) == 0: sys.exit("burst frame not found")
impact_v = cand[0] / fps - 0.1
print(f"impact at video {impact_v:.3f}s (burst frame {cand[0]})")
if t_start_arg == "auto": t_start = max(0.0, impact_v - 11.0)
elif t_start_arg.startswith("imp"): t_start = max(0.0, impact_v + float(t_start_arg[3:]))   # 例如 imp+4.5：命中后 4.5 秒
else: t_start = float(t_start_arg)

# 2) 日志里的音效
ev = [(m.group(1), float(m.group(2)), int(m.group(3))) for m in re.finditer(r"AUTOTEST sound (\S+) ([\d.]+) (\d+)", open(log, errors="ignore").read())]
marker = [g for n, v, g in ev if n == "impactfx_marker"]
if not marker: sys.exit("no impact marker in log")
g0 = marker[0]
dur = len(fr) / fps
mix = np.zeros((int(dur * SR) + SR, 2))
for name, vol, g in ev:
    if name == "impactfx_marker" or vol <= 0: continue
    x = read_audio(f"{sdir}/{name}.ogg", SR)
    if name == "hover_loop": x = np.tile(x, (6, 1))
    t = impact_v + (g - g0) / 20.0
    i = int(t * SR)
    if i < 0: x = x[-i:]; i = 0
    n = min(len(x), len(mix) - i)
    mix[i:i + n] += x[:n] * vol
    print(f"  {name:12} vol {vol:.2f} at {t:6.2f}s")
mix = np.tanh(mix * 1.1) * 0.95
write_wav(out + ".wav", mix, SR)
args = ["ffmpeg", "-v", "error", "-y", "-ss", str(t_start), "-i", mov, "-ss", str(t_start), "-i", out + ".wav"]
if t_len: args += ["-t", str(t_len)]
args += ["-vf", f"scale={out_w}:-2:flags=lanczos,fps=30,format=yuv420p", "-c:v", "libx264", "-crf", "20" if out_w > 1280 else "22", "-preset", "medium",
         "-c:a", "aac", "-b:a", "192k", "-shortest", "-movflags", "+faststart", out]
subprocess.run(args, check=True, stdin=subprocess.DEVNULL)
import os; os.remove(out + ".wav")
print("wrote", out)
