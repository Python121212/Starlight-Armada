#!/usr/bin/env python3
"""Generate the 16x16 pixel-art textures for Starlight Armada.

Usage:  python3 tools/generate_textures.py

Outputs (relative to the repository root):
  src/main/resources/assets/starlightarmada/textures/item/starlight_shard.png
  src/main/resources/assets/starlightarmada/textures/block/starlight_ore.png
  src/main/resources/assets/starlightarmada/textures/block/starlight_block.png
"""

import os
import random

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEX = os.path.join(ROOT, "src", "main", "resources", "assets", "starlightarmada", "textures")

SIZE = 16

# Shared starlight palette
C_OUTLINE = (11, 32, 54, 255)      # dark navy
C_DARK = (31, 111, 168, 255)       # deep cyan
C_BODY = (69, 188, 234, 255)       # main cyan
C_LIGHT = (165, 232, 255, 255)     # light cyan
C_HIGHLIGHT = (242, 251, 255, 255) # near white
C_GLOW = (95, 201, 242, 110)       # translucent glow

PAL = {
    ".": None,
    "O": C_OUTLINE,
    "D": C_DARK,
    "B": C_BODY,
    "L": C_LIGHT,
    "H": C_HIGHLIGHT,
    "G": C_GLOW,
}


def draw_map(img, rows, ox=0, oy=0):
    for y, row in enumerate(rows):
        for x, ch in enumerate(row):
            color = PAL[ch]
            if color is not None:
                img.putpixel((x + ox, y + oy), color)


# 16x16 crystal shard (item)
SHARD = [
    "................",
    "......OOOO......",
    ".....OHBBBO.....",
    "....OHBBBBBO....",
    "...OHBBBBBBBO...",
    "..OHBBBBBBBBBO..",
    "..ODBBBBBBBBDO..",
    "..ODBBBBBBBBDO..",
    "...ODBBBBBBDO...",
    "....ODBBBBDO....",
    ".....ODBBDO.....",
    "......ODDO......",
    ".......OO.......",
    "................",
    "................",
    "................",
]

# small crystal cluster motif for the ore texture
CLUSTER = [
    ".OO.",
    "OLBO",
    "OLBBO",
    ".OO.",
]


def make_shard():
    img = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    draw_map(img, SHARD)
    # soft glow around the shard
    solid = {
        (x, y)
        for y in range(SIZE)
        for x in range(SIZE)
        if img.getpixel((x, y))[3] == 255
    }
    for y in range(SIZE):
        for x in range(SIZE):
            if (x, y) in solid:
                continue
            if any((x + dx, y + dy) in solid for dx in (-1, 0, 1) for dy in (-1, 0, 1)):
                img.putpixel((x, y), C_GLOW)
    # sparkle
    for x, y in [(5, 4), (4, 5), (5, 5), (6, 5), (5, 6)]:
        if img.getpixel((x, y))[3] == 255:
            img.putpixel((x, y), C_HIGHLIGHT)
    return img


def make_ore():
    rng = random.Random(20261210)
    img = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    greys = [(106, 106, 106, 255), (118, 118, 118, 255), (130, 130, 130, 255), (142, 142, 142, 255)]
    for y in range(SIZE):
        for x in range(SIZE):
            img.putpixel((x, y), rng.choice(greys))
    # dark speckles
    for _ in range(18):
        x, y = rng.randrange(SIZE), rng.randrange(SIZE)
        img.putpixel((x, y), (91, 91, 91, 255))
    # crystal clusters
    draw_map(img, CLUSTER, 2, 3)
    draw_map(img, CLUSTER, 9, 9)
    draw_map(img, [".O.", "OBO", ".O."], 11, 2)
    draw_map(img, [".O.", "OBO", ".O."], 3, 11)
    return img


def make_block():
    img = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    edge = (14, 53, 87, 255)          # border
    bevel_light = (168, 232, 250, 255)
    bevel_dark = (27, 106, 158, 255)
    top = (127, 220, 244, 255)        # gradient start (light)
    bottom = (44, 143, 196, 255)      # gradient end (dark)
    for y in range(SIZE):
        for x in range(SIZE):
            if x in (0, SIZE - 1) or y in (0, SIZE - 1):
                img.putpixel((x, y), edge)
            else:
                t = (x + y) / (2 * (SIZE - 1))
                col = tuple(round(top[i] + (bottom[i] - top[i]) * t) for i in range(4))
                img.putpixel((x, y), col)
    # bevel
    for i in range(1, SIZE - 1):
        img.putpixel((i, 1), bevel_light)
        img.putpixel((1, i), bevel_light)
        img.putpixel((i, SIZE - 2), bevel_dark)
        img.putpixel((SIZE - 2, i), bevel_dark)
    # star sparkles (plus shapes)
    for cx, cy in [(4, 5), (11, 10)]:
        for dx, dy in [(-1, 0), (0, 0), (1, 0), (0, -1), (0, 1)]:
            img.putpixel((cx + dx, cy + dy), (201, 242, 255, 255))
        img.putpixel((cx, cy), (255, 255, 255, 255))
    return img


def main():
    outputs = {
        os.path.join(TEX, "item", "starlight_shard.png"): make_shard(),
        os.path.join(TEX, "block", "starlight_ore.png"): make_ore(),
        os.path.join(TEX, "block", "starlight_block.png"): make_block(),
    }
    for path, img in outputs.items():
        os.makedirs(os.path.dirname(path), exist_ok=True)
        img.save(path)
        print("wrote", os.path.relpath(path, ROOT))


if __name__ == "__main__":
    main()
