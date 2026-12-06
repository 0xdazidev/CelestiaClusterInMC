#!/usr/bin/env python3
"""
汇总校准日志（DevAutoTest machinecalib 场景）：每台机器在 "AUTOTEST calib begin/end 名字" 之间的 "Attention calib:" 行，
去掉第一行（贴投影 / 搭机器时的方块变化），按时长加权平均，算出机器分数 M 和按现在的数值多久招来天钉。

用法：python3 -I tools/calib_report.py run/autotest_calib.log [更多日志 ...]
"""
import re
import sys

LINE = re.compile(r"Attention calib: cell (-?\d+),(-?\d+) over ([\d.]+) s: M=([\d.]+) parts=([\d.]+) coef=([\d.]+) act=([\d.]+)/min kills=([\d.]+)/min output=([\d.]+)/min([^|]*)")
BEGIN = re.compile(r"AUTOTEST calib begin (\S+)")
END = re.compile(r"AUTOTEST calib end (\S+)")
TICKSPEED = re.compile(r"AUTOTEST calib tickspeed (\d+)")
TPS = re.compile(r"Can't keep up! Is the server overloaded\? Running (\d+)ms or (\d+) ticks behind")

TOLERANCE, DOSE = 150.0, 32000.0


def minutes_to_strike(M, tol=TOLERANCE, dose=DOSE):
    if M <= tol: return None
    return dose / (M - tol)


def parse(paths):
    out = {}
    order = []
    for path in paths:
        cur = None
        rows = []
        lag = 0
        ts = 3
        for line in open(path, encoding="utf-8", errors="replace"):
            m = BEGIN.search(line)
            if m:
                cur, rows, lag, ts = m.group(1), [], 0, 3
                continue
            if cur is None: continue
            m = TICKSPEED.search(line)
            if m: ts = int(m.group(1)); continue
            m = TPS.search(line)
            if m: lag += int(m.group(1))
            m = LINE.search(line)
            if m:
                rows.append(dict(sec=float(m.group(3)), M=float(m.group(4)), S=float(m.group(5)), c=float(m.group(6)), act=float(m.group(7)),
                                 kills=float(m.group(8)), out=float(m.group(9)), parts=m.group(10).strip()))
                continue
            m = END.search(line)
            if m and m.group(1) == cur:
                if cur not in out: order.append(cur)
                out[cur] = dict(rows=rows, lag=lag, ts=ts)
                cur = None
    return order, out


def summary(rows, ts=3):
    """按时长加权平均（去掉第一行）；随机刻开了 ts 倍的，把运转、击杀、产出折回 3。"""
    use = rows[1:] if len(rows) > 1 else rows
    use = [r for r in use if r["sec"] >= 5] or use          # 自动评估刚好碰上手动评估时会有 1 秒的一行，不算
    tot = sum(r["sec"] for r in use) or 1
    k = 3.0 / ts
    avg = {key: sum(r[key] * r["sec"] for r in use) / tot for key in ("S", "act", "kills", "out")}
    avg["act"] *= k; avg["kills"] *= k; avg["out"] *= k
    avg["sec"] = tot
    avg["parts"] = use[-1]["parts"] if use else ""
    return avg


# ---- 现在的公式（AttentionServer 2026-11-19 第一版） ----
def score_v1(S, act, kills, out):
    c = 0.2 + 1.3 * min(1.0, act / max(S, 1) / 4.0)
    return S * c + 2 * kills + out, c


def minutes_v1(M):
    return None if M <= 150 else 32000 / (M - 150)


# ---- 校准后的公式（和 AttentionServer 保持一致，改一处就要改另一处） ----
V2 = dict(C_MAX=1.5, ACT_FULL=4.0, KILL=2.0, TOL=150.0, T_MIN=20.0, K=1800.0)


def score_v2(S, act, kills, out):
    r = min(1.0, act / max(S, 1) / V2["ACT_FULL"])
    c = V2["C_MAX"] * r ** 0.5
    return S * c + V2["KILL"] * kills + out, c


def minutes_v2(M):
    x = M - V2["TOL"]
    if x <= 0: return None
    rate = (1.0 / V2["T_MIN"]) * x / (x + V2["K"])
    return 1.0 / rate


def fmt_min(t):
    if t is None: return "永不"
    if t >= 600: return f"{t / 60:.0f} 小时"
    return f"{t:.0f} 分"


def main(paths):
    order, data = parse(paths)
    print(f"{'机器':18s} {'时长s':>6s} {'规模S':>8s} {'运转/分':>9s} {'击杀/分':>7s} {'产出/分':>7s} | {'旧c':>5s} {'旧M':>7s} {'旧:多久':>8s} | {'新c':>5s} {'新M':>7s} {'新:多久':>8s}  零件")
    for key in order:
        rows = data[key]["rows"]
        if not rows:
            print(f"{key:18s} （没有分数行）"); continue
        a = summary(rows, data[key]["ts"])
        m1, c1 = score_v1(a["S"], a["act"], a["kills"], a["out"])
        m2, c2 = score_v2(a["S"], a["act"], a["kills"], a["out"])
        note = f"  [随机刻 ×{data[key]['ts'] / 3:.0f}，已折回]" if data[key]["ts"] != 3 else ""
        print(f"{key:18s} {a['sec']:6.0f} {a['S']:8.1f} {a['act']:9.1f} {a['kills']:7.2f} {a['out']:7.2f} | {c1:5.2f} {m1:7.0f} {fmt_min(minutes_v1(m1)):>8s} | "
              f"{c2:5.2f} {m2:7.0f} {fmt_min(minutes_v2(m2)):>8s}  {a['parts'][:80]}{note}")


if __name__ == "__main__":
    main(sys.argv[1:])
