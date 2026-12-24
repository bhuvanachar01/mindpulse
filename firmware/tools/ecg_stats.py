"""Summarise the E (ADS1292R) and S lines of a bench log.

Reports frame continuity, DRDY timing, status headers, and - for the internal
test signal - the two square-wave levels and the switching rate of each
channel, next to the datasheet expectation +/-(VREF/2400) at the channel gain.
"""
import statistics
import sys

VREF = 2.42                      # CONFIG2 VREF_4V = 0 (datasheet)
FULL_SCALE = 8388607             # 2^23 - 1
TEST_AMPLITUDE_V = VREF / 2400   # datasheet: test signal +/-(VREFP - VREFN)/2400
GAINS = {"ch1": 4, "ch2": 12}    # CH1SET 0x40 -> gain 4, CH2SET 0x60 -> gain 12


def square_wave(t_us, x):
    mid = (max(x) + min(x)) / 2
    hi = [v for v in x if v > mid]
    lo = [v for v in x if v <= mid]
    rising = [t_us[i] for i in range(1, len(x)) if x[i - 1] <= mid < x[i]]
    periods = [(b - a) / 1e6 for a, b in zip(rising, rising[1:])]
    return {
        "high_median": statistics.median(hi) if hi else None,
        "low_median": statistics.median(lo) if lo else None,
        "rising_edges": len(rising),
        "period_s_median": statistics.median(periods) if periods else None,
    }


def main(path):
    e, s = [], []
    for line in open(path, encoding="utf-8"):
        if line.startswith("E,"):
            f = line.strip().split(",")
            e.append((int(f[1]), int(f[2]), int(f[3]), int(f[4], 16), int(f[5]), int(f[6])))
        elif line.startswith("S,"):
            s.append(line.strip())
    if not e:
        print("no E lines")
        return
    seq = [r[0] for r in e]
    idx = [r[2] for r in e]
    t = [r[1] for r in e]
    dt = [b - a for a, b in zip(t, t[1:])]
    print(f"frames {len(e)}, seq {seq[0]}..{seq[-1]}, seq gaps {sum(1 for a, b in zip(seq, seq[1:]) if b != a + 1)}")
    print(f"drdy_index steps != 1: {sum(1 for a, b in zip(idx, idx[1:]) if b - a != 1)}")
    print(f"drdy interval us: median {statistics.median(dt)}, min {min(dt)}, max {max(dt)}"
          f" -> {1e6 / statistics.median(dt):.2f} frames/s; span {(t[-1] - t[0]) / 1e6:.3f} s")
    status = sorted({r[3] for r in e})
    bad = sum(1 for r in e if (r[3] >> 20) != 0xC)
    print(f"status words seen: {[f'{v:06X}' for v in status]}, bad header {bad}")
    for name, col in (("ch1", 4), ("ch2", 5)):
        x = [r[col] for r in e]
        sq = square_wave(t, x)
        expected = TEST_AMPLITUDE_V * GAINS[name] / VREF * FULL_SCALE
        half_pp = (sq["high_median"] - sq["low_median"]) / 2
        offset = (sq["high_median"] + sq["low_median"]) / 2
        print(f"{name}: min {min(x)}, max {max(x)}, high level {sq['high_median']}, low level {sq['low_median']}, "
              f"half peak-to-peak {half_pp:.0f} (expected {expected:.0f}, ratio {half_pp / expected:.3f}), "
              f"offset {offset:.0f}, rising edges {sq['rising_edges']}, median period {sq['period_s_median']} s")
    if s:
        print("first S:", s[0])
        print("last S: ", s[-1])


if __name__ == "__main__":
    main(sys.argv[1])
