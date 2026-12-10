#!/usr/bin/env python3
"""Generate the 16x16 pixel-art textures for Starlight Armada.

Usage:  python3 tools/generate_textures.py
"""

import os

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEX = os.path.join(ROOT, "src", "main", "resources", "assets", "starlightarmada", "textures")

SIZE = 16

# Palette
O = (11, 32, 54, 255)       # outline
D = (31, 111, 168, 255)     # deep cyan
B = (69, 188, 234, 255)     # cyan
L = (165, 232, 255, 255)    # light cyan
H = (242, 251, 255, 255)    # highlight
S = (120, 120, 128, 255)    # steel
s = (90, 90, 98, 255)       # dark steel
G = (255, 210, 90, 255)     # gold (lever)

PAL = {".": None, "O": O, "D": D, "B": B, "L": L, "H": H, "S": S, "s": s, "G": G}

# Physics Assembler: a device with a glowing core and a gold lever
ASSEMBLER = [
    "................",
    ".....OO..OO.....",
    "....OSSOOSSO....",
    "....OSSSSSSO....",
    "...OSsSSSSsSO...",
    "...OSSLLSSSSO...",
    "...OSLLLLSSSO...",
    "...OSLLLLSSSO...",
    "...OSSLLSSSSO...",
    "...OSsSSSSsSO...",
    "....OSSSSSSO....",
    "....OSSSSSSO....",
    "...OSsSSSSsSO...",
    "..OSSSSSSSSSSO..",
    "..OOOOOOOOOOOO..",
    "................",
]


def draw_map(img, rows):
    for y, row in enumerate(rows):
        for x, ch in enumerate(row):
            color = PAL[ch]
            if color is not None:
                img.putpixel((x, y), color)


def make_assembler():
    img = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    draw_map(img, ASSEMBLER)
    # lever (gold) rising to the upper right
    for x, y in [(10, 2), (11, 3), (12, 2), (11, 1), (12, 1), (10, 1)]:
        img.putpixel((x, y), G)
    img.putpixel((12, 1), (255, 235, 150, 255))
    # glowing core sparkle
    img.putpixel((6, 5), H)
    img.putpixel((6, 6), H)
    return img


def main():
    outputs = {
        os.path.join(TEX, "item", "physics_assembler.png"): make_assembler(),
    }
    for path, img in outputs.items():
        os.makedirs(os.path.dirname(path), exist_ok=True)
        img.save(path)
        print("wrote", os.path.relpath(path, ROOT))


if __name__ == "__main__":
    main()
