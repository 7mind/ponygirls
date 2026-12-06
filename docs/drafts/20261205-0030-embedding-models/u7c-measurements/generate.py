#!/usr/bin/env python3
"""Unit U7c, measurements W 1 to W 3: the synthetic sessions, at the counts of the production readings 43 to 47.

Writes one line a session: i, kind, windows, messages, chain members.
  E  published at its head, on an epoch revision   9,908 sessions, 77,708 windows, most 1,419 (readings 45, 47)
  L  published at its head, on a snapshot revision 3,115 sessions, 29,001 windows, most 911
  B  on a snapshot revision, published below a head that does not continue it (5; a walk ends before a window)
  N  never published (39: 33 with a Failed job, 6 with a Queued one)
Nothing is random: the windows are quantiles of a clipped log-normal body under a fixed top, fitted to the readings'
median, 99th percentile, greatest value and sum. A window has 26.46 messages (2,056,891 messages over 77,708
windows), a chain longer than one member is given to the epoch sessions of the most windows (assumed: reading 47
does not say whose the chains are), the longest (1,041) to the head of 1,419 windows.
"""
import math, sys
from statistics import NormalDist

def body(n, median, low, cap, total):
    z = [NormalDist().inv_cdf((j + 0.5) / n) for j in range(n)]
    def values(s): return [min(cap, max(low, round(median * math.exp(s * x)))) for x in z]
    lo, hi = 0.01, 4.0
    for _ in range(60):
        mid = (lo + hi) / 2
        if sum(values(mid)) < total: lo = mid
        else: hi = mid
    v = values(hi); d = sum(v) - total; j = len(v) - 1
    while d != 0:                      # the remainder of the fit, taken from the upper half one at a time
        step = 1 if d > 0 else -1
        if low < v[j] - step < cap + 1 and v[j] - step <= cap: v[j] -= step; d -= step
        j = j - 1 if j > n // 2 else len(v) - 1
    return v

def spaced(a, b, n): return [round(a + (b - a) * j / (n - 1)) for j in range(n)]

def windows(n, top, middle, median, cap, total):
    rest = body(n - len(top) - len(middle), median, 1, cap, total - sum(top) - sum(middle))
    return sorted(top + middle + rest, reverse=True)

epoch = windows(9908, [1419, 1050, 618] + spaced(110, 600, 28), spaced(47, 100, 68), 5, 46, 77708)
legacy = windows(3115, [911] + spaced(105, 500, 28), [95, 98], 4, 92, 29001)
chains = sorted([1041] + spaced(37, 150, 129) + body(2528, 5, 2, 36, 30053 - 1041 - sum(spaced(37, 150, 129))), reverse=True)
rows = []
for rank, w in enumerate(epoch):
    rows.append(("E", w, max(1, round(w * 26.46)), chains[rank] if rank < len(chains) else 1))
rows += [("L", w, max(1, round(w * 26.46)), 1) for w in legacy]
rows += [("B", 0, 1, 1)] * 5 + [("N", 0, 20, 1)] * 39
with open(sys.argv[1], "w") as out:
    for i, (kind, w, m, k) in enumerate(rows, 1):
        out.write(f"{i}\t{kind}\t{w}\t{m}\t{k}\n")
def q(v, p): s = sorted(v); return s[min(len(s) - 1, int(p * len(s)))]
for name, v in (("epoch", epoch), ("legacy", legacy)):
    print(name, "sessions", len(v), "windows", sum(v), "median", q(v, .5), "p99", q(v, .99), "most", max(v),
          "above100", sum(x > 100 for x in v), "above1000", sum(x > 1000 for x in v))
allc = chains + [1] * (13030 - len(chains))
print("chains", len(allc), "members", sum(allc), "of one member", sum(c == 1 for c in allc), "median", q(allc, .5),
      "p99", q(allc, .99), "longest", max(allc))
print("messages", sum(r[2] for r in rows if r[0] == "E"), "epoch;", sum(r[2] for r in rows if r[0] == "L"), "legacy")
