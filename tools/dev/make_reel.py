# 把 DevRecorder 录的各个镜头（mod/run/recordings/*.mp4 + *.sounds.txt）剪成一条展示视频：
# 每段开头一张标题卡（用这段第一个镜头的画面虚化做底），镜头左上角用一行短字标出在展示什么，按声音日志混出音轨，最后整条统一响度。
#   python3.14 -P make_reel.py <recordings 目录> <输出.mp4> [工作目录]
import sys, os, subprocess, json
from PIL import Image, ImageDraw, ImageFont, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
REC, OUT = sys.argv[1], sys.argv[2]
WORK = sys.argv[3] if len(sys.argv) > 3 else os.path.join(os.path.dirname(os.path.abspath(OUT)), "reel_work")
os.makedirs(WORK, exist_ok=True)
W, H, FPS = 1920, 1080, 30
FONT = "/System/Library/Fonts/Hiragino Sans GB.ttc"
# 鬼打墙镜头（d12_wrap）从第几秒开始倒退着走（DevAutoTest.reelRift：w+32 开录，w+180 按后退键）
WRAP_SPLIT = (180 - 32) / 20.0
# 倒退出雾以后再走一会儿就退到试验路的尽头、撞进林子里了，第 14.5 秒剪掉
WRAP_END = 14.5

# 段落：(标题, 副标题, [(镜头名, 左上角标注, 裁掉开头秒, 最长秒)])
# 左上角只标"现在展示的是什么"，一行短字（2026-11-15 用户：不要写那么详细）；段落名和说明放在每段开头的标题卡上
SECTIONS = [
    ("天钉降落", "1550 米高空释放，10 秒落地", [
        ("a01_horizon", "1.8 公里外看降落", 0, None),
        ("a02_spyglass", "望远镜里", 0.3, None),
        ("a03_track", "跟拍下落", 0, None),
        ("a04_impact", "命中", 0, None),
        ("a05_aftermath", "余波", 0, None),
        ("a06_crater", "插在坑里的天钉", 0, None),
    ]),
    ("灾变一：龙卷风 + 沙尘暴", "天钉落地一天后出现，固定以天钉为中心", [
        ("b01_clouds", "乌云聚集", 0, None),
        ("b02_funnel", "漏斗云下伸", 0, None),
        ("b03_far", "龙卷风 · 远景", 0, None),
        ("b04_near", "龙卷风 · 近景", 0, None),
        ("b05_sandstorm", "沙尘暴里", 0, None),
        ("b06_eye", "风眼里往上看", 0, None),
        ("b07_day3", "沙漠化 · 第 3 天", 0, None),
        ("b08_day3_map", "沙漠化 · 第 3 天俯视", 0, None),
        ("b09_day6", "沙漠化 · 第 6 天", 0, None),
        ("b10_wall", "风墙会把人卷起来", 0, None),
        ("b11_small_fire", "小火点不着", 0, None),
        ("b12_big_fire", "大火点成火龙卷", 0, None),
        ("b13_fire", "火龙卷", 0, None),
        ("b14_fire_night", "火龙卷 · 夜里", 0, None),
    ]),
    ("灾变二：暴风雪", "积雪最深 3 格，树草逐渐枯萎，湖面结冰", [
        ("c01_start", "开始下雪", 0, None),
        ("c02_day1", "第 1 天", 0, None),
        ("c03_day2_lake", "第 2 天 · 湖面结冰", 0, None),
        ("c04_day3", "第 3 天", 0, None),
        ("c05_day3_close", "第 3 天 · 积雪", 0, None),
        ("c06_day3_far", "第 3 天 · 远景", 0, None),
        ("c07_freeze", "露天会冻僵", 0, None),
        # c08_day6_lake（第 6 天湖面整片冻住）镜头被几块砸出来的石头挡住，不用
    ]),
    ("灾变三：大雾 + 时空错乱", "雾里的时间碎成一块一块，走进去才会变", [
        ("d01_far", "雾海 · 远景", 0, None),
        ("d02_mid", "雾海 · 中景", 0, None),
        ("d03_eye_race", "风眼：时间飞转", 0, None),
        ("d04_opposite_out", "黑夜碎片 · 外面看", 0, None),
        ("d05_opposite_in", "黑夜碎片 · 走进去", 0, None),
        ("d06_dusk_out", "黄昏碎片 · 外面看", 0, None),
        ("d07_dusk_in", "黄昏碎片 · 走进去", 0, None),
        ("d08_storm_out", "雷雨碎片 · 外面看", 0, None),
        ("d09_storm_in", "雷雨碎片 · 走进去", 0, None),
        ("d10_race_out", "飞逝碎片 · 外面看", 0, None),
        ("d11_race_in", "飞逝碎片 · 走进去", 0, None),
        ("d12_wrap", "鬼打墙", 0, WRAP_SPLIT),
        ("d12_wrap", "倒退着走出去", WRAP_SPLIT, WRAP_END - WRAP_SPLIT),
    ]),
    ("圣土化", "天钉异象之后，圣土块一片片冒出来并慢慢长大", [
        ("e01_overview", "圣土块分布", 0, None),
        ("e02_grow15s", "刚冒出来", 0, None),
        ("e03_grow5m", "5 分钟", 0, None),
        ("e04_grow20m", "20 分钟", 0, None),
        ("e05_grow1h", "1 小时（长足）", 0, None),
        ("e06_inside", "走进圣土里", 0, None),
        ("e07_night_far", "夜里远看", 0, None),
        ("e08_night_inside", "夜里站在里面", 0, None),
    ]),
]
# 第二条（2026-11-21）：天钉是怎么被招来的——大型生电机器 / 读《日月前事》/ 在聊天里念。REEL_SET=summon 时用这张表。
# f06 / g02 / h02 是一整段连续的镜头（降临 → 下落），按时间窗分成几句标注；窗口秒数见 docs/DEV.md「录像」。
SUMMON_SECTIONS = [
    ("大型生电机器", "机器日夜运转，天穹会注意到这里（演示里直接调高注视值，真实的甘蔗塔要连续运转一个多小时）", [
        ("f01_machine", "运转中的甘蔗塔（1000 个活塞）", 0, None),
        ("f02_close", "活塞不停地把长高的甘蔗推断", 0, None),
        ("f03_notice", "注视 30%：天穹注意到了这里", 0, None),
        ("f04_star_night", "注视 30–70%：夜里工地上空一颗淡星", 0, None),
        ("f05_star_day", "注视 70% 以上：白天也看得见，伴着嗡鸣", 0, None),
        ("f06_flash", "注视满了：星越闪越亮、越闪越快", 0, None),
        ("f07_fall", "注视满了：星越闪越亮、越闪越快", 0.5, 4.5),
        ("f07_fall", "天钉从星里落下，砸在机器上", 10.0, None),
        ("f08_aftermath", "余波", 0, None),
        ("f09_crater", "机器没了，天钉插在坑里", 0, None),
    ]),
    ("读《日月前事》", "读完有很小的概率招来天钉：从头读到尾也只有 2.5%（演示里强制命中）", [
        ("g01_read", "读石板", 0, None),
        ("g02_sky", "头顶亮起星芒，越闪越快", 0, 8.5),
        ("g02_sky", "天钉落下来", 14.0, None),
        ("g03_impact", "落在读石板的人身边", 0, None),
        ("g04_crater", "坑", 0, None),
    ]),
    ("在聊天里念", "念得越多越全越容易招来，完整念一遍累计也只有约 10%（演示里第 4 句强制命中）", [
        ("h01_chat", "在聊天里念《日月前事》", 0, None),
        ("h02_sky", "头顶亮起星芒，越闪越快", 0, 8.5),
        ("h02_sky", "天钉落下来", 12.5, None),
        ("h03_impact", "落在念的人身边", 0, None),
        ("h04_crater", "坑", 0, None),
    ]),
]
SUMMON_TITLE = ("天钉是怎么被招来的", "大型生电机器　·　读《日月前事》　·　在聊天里念")
if os.environ.get("REEL_SET") == "summon":
    SECTIONS, TITLE = SUMMON_SECTIONS, SUMMON_TITLE
else:
    TITLE = None
# 个别镜头裁掉一角再放大回 1920×1080（湖边镜头右上角有一块砸出来的石头）：x0, y0, 宽度（占原画面的比例，高按 16:9）
CROP = {"c03_day2_lake": (0.0, 0.25, 0.75)}
if TITLE is None:
    TITLE = ("天钉模组 · 效果展示", "Minecraft 1.20.1 Forge　｜　远景：Distant Horizons 3.3.3")


def font(sz): return ImageFont.truetype(FONT, sz)


def run(args):
    r = subprocess.run(args, capture_output=True, text=True, stdin=subprocess.DEVNULL)
    if r.returncode != 0:
        print(" ".join(args)); print(r.stderr[-3000:]); sys.exit(1)
    return r.stdout


def duration(p):
    return float(run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", p]).strip())


def label_png(text, path):
    """左上角的标注：一行短字，半透明深色圆角底，左边一道浅蓝竖线。"""
    im = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    f = font(40)
    bb = d.textbbox((0, 0), text, font=f)
    padx, pady = 24, 16
    bw, bh = bb[2] - bb[0] + padx * 2 + 8, bb[3] - bb[1] + pady * 2
    x0, y0 = 50, 44              # 左上角（左下角会压到生存模式的血条和快捷栏）
    box = Image.new("RGBA", (bw, bh), (0, 0, 0, 0))
    ImageDraw.Draw(box).rounded_rectangle((0, 0, bw - 1, bh - 1), radius=12, fill=(8, 12, 20, 140))
    im.alpha_composite(box, (x0, y0))
    d.rectangle((x0, y0 + 12, x0 + 4, y0 + bh - 12), fill=(150, 205, 255, 230))
    d.text((x0 + padx + 8 - bb[0], y0 + pady - bb[1]), text, font=f, fill=(255, 255, 255, 255))
    im.save(path)


def card_png(bg_frame, title, sub, path, big=False):
    if bg_frame and os.path.exists(bg_frame):
        bg = Image.open(bg_frame).convert("RGB").resize((W, H)).filter(ImageFilter.GaussianBlur(18))
        bg = Image.blend(bg, Image.new("RGB", (W, H), (6, 10, 18)), 0.55)
    else:
        bg = Image.new("RGB", (W, H), (6, 10, 18))
    d = ImageDraw.Draw(bg)
    ft, fs = font(110 if big else 92), font(40)
    bt = d.textbbox((0, 0), title, font=ft); bs = d.textbbox((0, 0), sub, font=fs)
    th, sh = bt[3] - bt[1], bs[3] - bs[1]
    y = (H - th - sh - 40) // 2
    d.text(((W - bt[2]) // 2, y - bt[1]), title, font=ft, fill=(255, 255, 255))
    lw = min(W - 400, max(bt[2], bs[2]) + 80)
    d.rectangle(((W - lw) // 2, y + th + 18, (W + lw) // 2, y + th + 20), fill=(150, 205, 255))
    d.text(((W - bs[2]) // 2, y + th + 40 - bs[1]), sub, font=fs, fill=(205, 222, 240))
    bg.save(path)


ENC = ["-c:v", "libx264", "-preset", "medium", "-crf", "17", "-pix_fmt", "yuv420p", "-r", str(FPS),
       "-c:a", "aac", "-b:a", "192k", "-ar", "48000", "-ac", "2"]


def make_card(png, out, dur=2.6):
    run(["ffmpeg", "-v", "error", "-y", "-loop", "1", "-framerate", str(FPS), "-t", str(dur), "-i", png,
         "-f", "lavfi", "-t", str(dur), "-i", "anullsrc=r=48000:cl=stereo",
         "-vf", f"fade=t=in:st=0:d=0.5,fade=t=out:st={dur - 0.5}:d=0.5,format=yuv420p", "-shortest"] + ENC + [out])


def make_clip(name, stage, skip, maxlen, fade_label, idx, last_in_section):
    src = os.path.join(REC, name + ".mp4")
    if not os.path.exists(src):
        print("  !! missing", name); return None
    dur = duration(src) - skip
    if maxlen: dur = min(dur, maxlen)
    if dur < 0.5: print("  !! too short", name); return None
    wav = os.path.join(WORK, f"{idx:03d}_{name}.wav")
    snd = os.path.join(REC, name + ".sounds.txt")
    if os.path.exists(snd):
        r = subprocess.run([sys.executable, "-P", os.path.join(HERE, "mix_reel_audio.py"), snd, wav, str(skip + dur + 0.1)],
                           capture_output=True, text=True)
        print("   ", (r.stdout.strip() or r.stderr.strip()[-300:]).replace("\n", " | "))
    if not os.path.exists(wav):
        run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-t", str(skip + dur + 0.1), "-i", "anullsrc=r=48000:cl=stereo", wav])
    png = os.path.join(WORK, f"{idx:03d}_{name}.label.png")
    label_png(stage, png)
    out = os.path.join(WORK, f"{idx:03d}_{name}.mp4")
    la = "fade=t=in:st=0:d=0.35:alpha=1," if fade_label else ""
    cx = CROP.get(name)
    crop = f"crop=iw*{cx[2]}:ih*{cx[2]}:iw*{cx[0]}:ih*{cx[1]}," if cx else ""
    vfade = f",fade=t=out:st={dur - 0.35:.3f}:d=0.35" if last_in_section else ""
    afade = f"afade=t=in:st=0:d=0.08,afade=t=out:st={dur - 0.25:.3f}:d=0.25"
    run(["ffmpeg", "-v", "error", "-y", "-ss", f"{skip:.3f}", "-t", f"{dur:.3f}", "-i", src,
         "-ss", f"{skip:.3f}", "-t", f"{dur:.3f}", "-i", wav,
         "-loop", "1", "-framerate", str(FPS), "-t", f"{dur:.3f}", "-i", png,
         "-filter_complex", f"[2:v]format=rgba,{la}null[l];[0:v]{crop}scale={W}:{H}:flags=lanczos,fps={FPS}[v];[v][l]overlay=0:0:format=auto{vfade},format=yuv420p[o];[1:a]{afade}[a]",
         "-map", "[o]", "-map", "[a]", "-t", f"{dur:.3f}"] + ENC + [out])
    return out


parts = []
first_frames = {}
for sec, sub, clips in SECTIONS:
    for name, *_ in clips:
        p = os.path.join(REC, name + ".mp4")
        if os.path.exists(p):
            fr = os.path.join(WORK, f"{name}.first.png")
            run(["ffmpeg", "-v", "error", "-y", "-ss", "1.0", "-i", p, "-frames:v", "1", fr])
            first_frames[sec] = fr
            break

idx = 0
t_png = os.path.join(WORK, "title.png")
card_png(first_frames.get(SECTIONS[0][0]), TITLE[0], TITLE[1], t_png, big=True)
make_card(t_png, os.path.join(WORK, "000_title.mp4"), 3.2)
parts.append(os.path.join(WORK, "000_title.mp4"))
for si, (sec, sub, clips) in enumerate(SECTIONS):
    print(f"== {sec}")
    idx += 1
    cp = os.path.join(WORK, f"card_{si}.png")
    card_png(first_frames.get(sec), sec, sub, cp)
    co = os.path.join(WORK, f"{idx:03d}_card.mp4")
    make_card(cp, co)
    parts.append(co)
    prev = None
    avail = [c for c in clips if os.path.exists(os.path.join(REC, c[0] + ".mp4"))]
    for ci, (name, stage, skip, maxlen) in enumerate(avail):
        idx += 1
        print(f"  {name}: {stage}")
        o = make_clip(name, stage, skip, maxlen, stage != prev, idx, ci == len(avail) - 1)
        if o: parts.append(o)
        prev = stage

lst = os.path.join(WORK, "list.txt")
with open(lst, "w") as f:
    for p in parts: f.write(f"file '{p}'\n")
joined = os.path.join(WORK, "joined.mp4")
run(["ffmpeg", "-v", "error", "-y", "-f", "concat", "-safe", "0", "-i", lst, "-c", "copy", joined])
# 整条统一响度（-16 LUFS），视频直接拷贝
run(["ffmpeg", "-v", "error", "-y", "-i", joined, "-c:v", "copy", "-af", "loudnorm=I=-16:TP=-1.5:LRA=11", "-c:a", "aac", "-b:a", "192k",
     "-ar", "48000", "-movflags", "+faststart", OUT])
print("wrote", OUT, f"{duration(OUT):.1f}s")
