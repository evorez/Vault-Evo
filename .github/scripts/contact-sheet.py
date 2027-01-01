#!/usr/bin/env python3
"""Build contact sheets from the NIMBUS screenshots.

The sandbox that wrote this repo cannot reach the GitHub artifact blob store,
so the rendered screenshots are published into the repository's own docs tree
by CI: a `docs/design/screens/` folder with the PNGs, plus contact sheets so a
reviewer sees every captured screen at a glance on GitHub.

Pure standard library: PNG decoding/encoding is done here (no Pillow) so the
script runs on any runner.
"""
import os
import struct
import sys
import zlib


def read_png(path):
    """Decode an 8-bit RGB/RGBA PNG into (width, height, rows of RGBA)."""
    data = open(path, "rb").read()
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("not a PNG: " + path)
    pos = 8
    idat = b""
    width = height = bit_depth = color_type = 0
    palette = None
    while pos < len(data):
        (length,) = struct.unpack(">I", data[pos:pos + 4])
        ctype = data[pos + 4:pos + 8]
        chunk = data[pos + 8:pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type, _, _, interlace = struct.unpack(">IIBBBBB", chunk)
            if bit_depth != 8 or interlace != 0:
                raise ValueError("unsupported PNG format (depth %d, interlace %d)" % (bit_depth, interlace))
        elif ctype == b"PLTE":
            palette = chunk
        elif ctype == b"IDAT":
            idat += chunk
        elif ctype == b"IEND":
            break
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[color_type]
    raw = zlib.decompress(idat)
    stride = width * channels
    rows = []
    prev = bytearray(stride)
    i = 0
    for _ in range(height):
        filt = raw[i]
        i += 1
        line = bytearray(raw[i:i + stride])
        i += stride
        if filt == 1:
            for x in range(channels, stride):
                line[x] = (line[x] + line[x - channels]) & 0xFF
        elif filt == 2:
            for x in range(stride):
                line[x] = (line[x] + prev[x]) & 0xFF
        elif filt == 3:
            for x in range(stride):
                left = line[x - channels] if x >= channels else 0
                line[x] = (line[x] + ((left + prev[x]) >> 1)) & 0xFF
        elif filt == 4:
            for x in range(stride):
                a = line[x - channels] if x >= channels else 0
                b = prev[x]
                c = prev[x - channels] if x >= channels else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[x] = (line[x] + pr) & 0xFF
        rows.append(line)
        prev = line
    # normalise every pixel to RGBA bytes
    out = []
    for line in rows:
        if color_type == 6:
            out.append(bytes(line))
        elif color_type == 2:
            r = bytearray(width * 4)
            for x in range(width):
                r[x * 4:x * 4 + 3] = line[x * 3:x * 3 + 3]
                r[x * 4 + 3] = 255
            out.append(bytes(r))
        elif color_type == 0:
            r = bytearray(width * 4)
            for x in range(width):
                g = line[x]
                r[x * 4] = r[x * 4 + 1] = r[x * 4 + 2] = g
                r[x * 4 + 3] = 255
            out.append(bytes(r))
        elif color_type == 3:
            r = bytearray(width * 4)
            for x in range(width):
                idx = line[x] * 3
                r[x * 4:x * 4 + 3] = palette[idx:idx + 3]
                r[x * 4 + 3] = 255
            out.append(bytes(r))
        else:
            raise ValueError("unsupported colour type %d" % color_type)
    return width, height, out


def write_png(path, width, height, rows):
    def chunk(tag, payload):
        return (struct.pack(">I", len(payload)) + tag + payload +
                struct.pack(">I", zlib.crc32(tag + payload) & 0xFFFFFFFF))
    raw = b"".join(b"\x00" + bytes(r) for r in rows)
    data = (b"\x89PNG\r\n\x1a\n" +
            chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)) +
            chunk(b"IDAT", zlib.compress(raw, 6)) +
            chunk(b"IEND", b""))
    open(path, "wb").write(data)


def downscale(width, height, rows, factor):
    """Nearest-neighbour box average by factor (keeps contact sheets small)."""
    w = width // factor
    h = height // factor
    out = []
    for y in range(h):
        line = bytearray(w * 4)
        for x in range(w):
            r = g = b = a = 0
            for dy in range(factor):
                src = rows[y * factor + dy]
                for dx in range(factor):
                    o = (x * factor + dx) * 4
                    r += src[o]; g += src[o + 1]; b += src[o + 2]; a += src[o + 3]
            n = factor * factor
            o2 = x * 4
            line[o2] = r // n; line[o2 + 1] = g // n; line[o2 + 2] = b // n; line[o2 + 3] = a // n
        out.append(bytes(line))
    return w, h, out


def contact_sheet(files, out_path, columns, factor, gap=12, bg=(18, 20, 30, 255)):
    tiles = []
    for f in files:
        w, h, rows = read_png(f)
        tiles.append(downscale(w, h, rows, factor))
    if not tiles:
        return
    tw = max(t[0] for t in tiles)
    th = max(t[1] for t in tiles)
    rows_count = (len(tiles) + columns - 1) // columns
    W = columns * tw + (columns + 1) * gap
    H = rows_count * th + (rows_count + 1) * gap
    bg_row = bytes(bg) * W
    canvas = [bytearray(bg_row) for _ in range(H)]
    for i, (w, h, rows) in enumerate(tiles):
        cx = gap + (i % columns) * (tw + gap)
        cy = gap + (i // columns) * (th + gap)
        for y in range(min(h, th)):
            line = canvas[cy + y]
            src = rows[y]
            line[cx * 4:(cx + w) * 4] = src
    write_png(out_path, W, H, [bytes(r) for r in canvas])


def main():
    src_dir = sys.argv[1] if len(sys.argv) > 1 else "nimbus-artifacts"
    out_dir = sys.argv[2] if len(sys.argv) > 2 else "docs/design/screens"
    os.makedirs(out_dir, exist_ok=True)

    pngs = sorted(f for f in os.listdir(src_dir) if f.endswith(".png"))
    if not pngs:
        print("[contact-sheet] no PNGs in", src_dir)
        return 0

    # Copy the full-resolution captures into the docs tree (bounded: they are
    # ~50-120 KB each, and the list is fixed by the capture suite).
    for name in pngs:
        a = open(os.path.join(src_dir, name), "rb").read()
        open(os.path.join(out_dir, name), "wb").write(a)

    # Three contact sheets: themes (dark/light/amoled), screens (everything),
    # and the optical tiers.
    themes = [n for n in pngs if any(t in n for t in ("-dark", "-light", "-amoled")) and n[:2] in ("02", "03")]
    tiers = [n for n in pngs if "tier" in n]
    sheets = [
        ("contact-themes.png", themes, 3, 3),
        ("contact-tiers.png", tiers, 3, 3),
        ("contact-screens.png", [n for n in pngs if n not in themes and n not in tiers], 4, 3),
    ]
    for name, files, cols, factor in sheets:
        files = [os.path.join(src_dir, f) for f in files][:24]
        if not files:
            continue
        contact_sheet(files, os.path.join(out_dir, name), cols, factor)
        print("[contact-sheet] wrote", name, "from", len(files), "images")
    print("[contact-sheet] copied", len(pngs), "screenshots into", out_dir)
    return 0


if __name__ == "__main__":
    sys.exit(main())
