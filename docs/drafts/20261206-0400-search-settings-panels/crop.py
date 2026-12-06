#!/usr/bin/env python3
"""Cut the rows of one pane out of a rendered capture.

usage: crop.py IN.png IN.txt OUT.png

IN.png is what ansi2png.py (skill tui-visual-review) made of a capture, IN.txt the plain capture of the same screen.
The pane is the rows from its title rule (a rule that begins with two dashes, a blank and a letter) to the row before
the rule of Pi's editor border that follows it. The cut is made after the conversion, as the skill asks: a styled
capture does not restate the attributes in force on each line.
"""
import re
import sys
from PIL import Image

SIZE = 15           # ansi2png.py's font size
ROW = int(SIZE * 1.3)
MARGIN = 8          # ansi2png.py's margin


def main() -> None:
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    lines = open(sys.argv[2], encoding="utf-8").read().split("\n")
    first = next((index for index, line in enumerate(lines) if re.match(r"── [A-Za-z]", line)), None)
    if first is None:
        sys.exit(f"crop: no pane title in {sys.argv[2]}")
    last = next((index for index in range(first + 1, len(lines)) if lines[index].startswith("──  ")), len(lines))
    image = Image.open(sys.argv[1])
    top, bottom = MARGIN + first * ROW, MARGIN + last * ROW
    pane = Image.new("RGB", (image.width, bottom - top + 2 * MARGIN), image.getpixel((0, 0)))
    pane.paste(image.crop((0, top, image.width, bottom)), (0, MARGIN))
    pane.save(sys.argv[3])


if __name__ == "__main__":
    main()
