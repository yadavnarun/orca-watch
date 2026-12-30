"""Paints wear/src/main/res/drawable-nodpi/strands.png, the fur seen from above.

Red is how high a strand stands, green how bright it is, blue and alpha which way each tuft leans.
Run: python3 tools/fur-texture.py
"""
import math, random, struct, zlib
from pathlib import Path

SIZE, CELLS = 256, 52
r = random.Random(7)
n = CELLS * CELLS
across = [0.5 + (r.random() - 0.5) * 0.8 for _ in range(n)]
down = [0.5 + (r.random() - 0.5) * 0.8 for _ in range(n)]
tall = [0.55 + 0.45 * r.random() for _ in range(n)]
light = [r.random() for _ in range(n)]
# A few waves that repeat over the picture, so tufts have no seams.
waves = [(r.randint(1, 5), r.randint(-5, 5), r.random() * 6.28) for _ in range(12)]


def wave(u, v, some):
    total = sum(math.sin(math.tau * (a * u + b * v) + c) for a, b, c in some)
    return min(1, max(0.02, total / 6 * 1.4 + 0.5))


rows = bytearray()
for y in range(SIZE):
    rows.append(0)
    v = y * CELLS / SIZE
    for x in range(SIZE):
        u = x * CELLS / SIZE
        best, shade = 0.0, 0.5
        for cy in range(int(v) - 1, int(v) + 2):
            for cx in range(int(u) - 1, int(u) + 2):
                i = cy % CELLS * CELLS + cx % CELLS
                high = tall[i] * (1 - math.hypot(u - cx - across[i], v - cy - down[i]) / 0.95)
                if high > best:
                    best, shade = high, light[i]
        pixel = (min(1, best * 1.15), shade, wave(x / SIZE, y / SIZE, waves[:6]), wave(x / SIZE, y / SIZE, waves[6:]))
        rows += bytes(int(c * 255) for c in pixel)


def chunk(kind, data):
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))


png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", SIZE, SIZE, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(bytes(rows), 9)) + chunk(b"IEND", b"")
(Path(__file__).parent.parent / "wear/src/main/res/drawable-nodpi/strands.png").write_bytes(png)
