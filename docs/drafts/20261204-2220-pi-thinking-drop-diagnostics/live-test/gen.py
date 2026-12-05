#!/usr/bin/env python3
"""Synthetic work files for the live test: 400 lines of invented words with a weight each. No real data."""
import random, sys, os
words = "amber birch cedar delta ember fjord grove harbor inlet juniper kelp lagoon meadow nectar orchid pebble quartz ripple summit thistle umber valley willow xenon yarrow zephyr".split()
out, count = sys.argv[1], int(sys.argv[2])
os.makedirs(out, exist_ok=True)
for n in range(1, count + 1):
    rng = random.Random(1000 + n)
    lines = []
    for i in range(1, 401):
        lines.append(f"entry {i:03d}: {' '.join(rng.choice(words) for _ in range(5))} | weight {rng.randint(10, 99)}")
    open(os.path.join(out, f"notes-{n:02d}.txt"), "w").write("\n".join(lines) + "\n")
