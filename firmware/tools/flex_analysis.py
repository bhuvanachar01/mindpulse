"""Attribute ADS1292R frame errors to the wire being flexed (log from tools/flex_test.ps1).

Usage: python flex_analysis.py <flex log>

Each frame belongs to the window named by the last ">>> host ... WINDOW <name>"
annotation before it. Per window it reports:
  - frames, and frames with a bad status header (top nibble not 0xC);
  - "implausible" frames: valid header but values the internal test signal cannot
    produce (ch2 outside the square wave's two levels, or ch1 far from its baseline);
  - DRDY index steps other than 1 (frames the firmware missed) and the longest DRDY interval;
  - whether the test signal was still present (both square-wave levels seen).
The baseline windows say what "clean" looks like on this rig.
"""
import statistics
import sys
from collections import OrderedDict


def main():
    windows = OrderedDict()
    cur = "before"
    order = []
    rows = []
    regs_after = []
    for line in open(sys.argv[1], encoding="utf-8", errors="replace"):
        line = line.strip()
        if line.startswith(">>>") and "WINDOW " in line:
            cur = line.split("WINDOW ", 1)[1]
            if cur == "rest":
                cur = f"rest after {order[-1]}" if order else "rest"
            order.append(cur)
            continue
        if line.startswith("# REG"):
            regs_after.append(line[2:])
        f = line.split(",")
        if f[0] == "E" and len(f) == 7:
            try:
                rows.append((cur, int(f[2]), int(f[3]), int(f[4], 16), int(f[5]), int(f[6])))
            except ValueError:
                pass
    good = [r for r in rows if (r[3] >> 20) == 0xC]
    base = [r for r in good if r[0].startswith("baseline")] or good
    ch2 = sorted(r[5] for r in base)
    mid = (ch2[len(ch2) // 20] + ch2[-len(ch2) // 20 - 1]) / 2   # 5th/95th percentiles: robust to outliers
    hi = statistics.median([v for v in ch2 if v > mid])
    lo = statistics.median([v for v in ch2 if v <= mid])
    ch1_med = statistics.median(r[4] for r in base)
    tol = 0.05 * (hi - lo)
    print(f"test signal from the baseline windows: ch2 levels {lo:.0f} / {hi:.0f}, ch1 median {ch1_med:.0f}; "
          f"a valid frame is 'implausible' if ch2 is more than {tol:.0f} counts outside both levels' band "
          f"or ch1 is more than 3000 counts from its median")
    print(f"{'window':34s} {'frames':>6s} {'bad hdr':>7s} {'implaus':>7s} {'missed':>6s} {'max dt us':>9s} {'square':>6s}")
    prev = None
    flagged = []
    for name in OrderedDict.fromkeys(r[0] for r in rows):
        w = [r for r in rows if r[0] == name]
        bad = sum(1 for r in w if (r[3] >> 20) != 0xC)
        implausible = sum(1 for r in w if (r[3] >> 20) == 0xC and (
            not (lo - tol <= r[5] <= hi + tol) or abs(r[4] - ch1_med) > 3000))
        missed = 0
        max_dt = 0
        for r in w:
            if prev is not None:
                missed += max(0, r[2] - prev[2] - 1)
                max_dt = max(max_dt, r[1] - prev[1])
            prev = r
        v = [r[5] for r in w if (r[3] >> 20) == 0xC]
        square = "yes" if v and min(v) < lo + tol and max(v) > hi - tol else "NO"
        print(f"{name:34s} {len(w):6d} {bad:7d} {implausible:7d} {missed:6d} {max_dt:9d} {square:>6s}")
        if (bad or implausible or missed) and not name.startswith("before"):
            flagged.append((name, bad, implausible, missed))
    print()
    if regs_after:
        print("register readbacks at the end (first = before re-init, second = after):")
        for r in regs_after:
            print("  " + r)
    print()
    if flagged:
        print("windows with errors:")
        for name, bad, imp, missed in flagged:
            print(f"  {name}: {bad} bad headers, {imp} implausible, {missed} missed")
    else:
        print("no errors in any window")


if __name__ == "__main__":
    main()
