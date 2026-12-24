"""Summarise the G (GSR) lines of a bench log: continuity, timing, value range."""
import statistics
import sys
from collections import Counter

rows = []
for line in open(sys.argv[1], encoding="utf-8"):
    if line.startswith("G,"):
        _, seq, t_us, raw, mv = line.strip().split(",")
        rows.append((int(seq), int(t_us), int(raw), float(mv)))
seqs = [r[0] for r in rows]
gaps = sum(1 for a, b in zip(seqs, seqs[1:]) if b != a + 1)
dts = [(b[1] - a[1]) / 1000 for a, b in zip(rows, rows[1:])]
raws = [r[2] for r in rows]
print(f"samples {len(rows)}, seq {seqs[0]}..{seqs[-1]}, seq gaps {gaps}")
print(f"interval ms: median {statistics.median(dts):.3f}, min {min(dts):.3f}, max {max(dts):.3f}"
      f" -> {1000 / statistics.median(dts):.1f} samples/s")
mvs = [r[3] for r in rows]
print(f"span {(rows[-1][1] - rows[0][1]) / 1e6:.3f} s")
print(f"raw counts: min {min(raws)}, max {max(raws)}, mean {statistics.mean(raws):.3f}, "
      f"stdev {statistics.pstdev(raws):.3f}")
print(f"mV: min {min(mvs):.4f}, max {max(mvs):.4f}, mean {statistics.mean(mvs):.4f}, "
      f"stdev {statistics.pstdev(mvs):.4f}")
print("raw value histogram:", dict(sorted(Counter(raws).items())))
stats_lines = [l.strip() for l in open(sys.argv[1], encoding="utf-8") if l.startswith("S,")]
if stats_lines:
    print("last S line:", stats_lines[-1])
