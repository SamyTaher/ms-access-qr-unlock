"""
Pure-Python zero-dependency QR Code encoder (ISO/IEC 18004).
Supports Byte mode, Versions 1..14, Error Correction Level M (and L fallback).
Outputs:
  - matrix: list[list[bool]] (True = dark module, without quiet zone)
  - BMP bytes (uncompressed 24-bit BMP, universally supported by MS Access 2007-365)
  - SVG string (for the local admin dashboard)
"""

from __future__ import annotations

import struct
from typing import List, Tuple

# Galois Field GF(2^8) with primitive polynomial 0x11D (285)
_EXP = [0] * 512
_LOG = [0] * 256
_x = 1
for _i in range(255):
    _EXP[_i] = _x
    _LOG[_x] = _i
    _x <<= 1
    if _x & 0x100:
        _x ^= 0x11D
for _i in range(255, 512):
    _EXP[_i] = _EXP[_i - 255]


def _gf_mul(a: int, b: int) -> int:
    if a == 0 or b == 0:
        return 0
    return _EXP[_LOG[a] + _LOG[b]]


def _rs_generator_poly(degree: int) -> List[int]:
    poly = [1]
    for i in range(degree):
        nxt = [0] * (len(poly) + 1)
        root = _EXP[i]
        for j, coeff in enumerate(poly):
            nxt[j] ^= coeff
            nxt[j + 1] ^= _gf_mul(coeff, root)
        poly = nxt
    return poly


def _rs_encode(data: List[int], ec_count: int) -> List[int]:
    gen = _rs_generator_poly(ec_count)
    buf = data + [0] * ec_count
    for i in range(len(data)):
        coef = buf[i]
        if coef != 0:
            for j in range(1, len(gen)):
                buf[i + j] ^= _gf_mul(gen[j], coef)
    return buf[len(data):]


# Alignment pattern center coordinates per version (ISO/IEC 18004 Annex E)
_ALIGNMENT_CENTERS = {
    1: [],
    2: [6, 18],
    3: [6, 22],
    4: [6, 26],
    5: [6, 30],
    6: [6, 34],
    7: [6, 22, 38],
    8: [6, 24, 42],
    9: [6, 26, 46],
    10: [6, 28, 50],
    11: [6, 30, 54],
    12: [6, 32, 58],
    13: [6, 34, 62],
    14: [6, 26, 46, 66],
}

# Table of (ec_codewords_per_block, group1_blocks, group1_data_cw, group2_blocks, group2_data_cw)
# For Error Correction Level M (format bits 00) and Level L (format bits 01)
_VERSION_SPECS_M = {
    1: (10, 1, 16, 0, 0),
    2: (16, 1, 28, 0, 0),
    3: (26, 1, 44, 0, 0),
    4: (18, 2, 32, 0, 0),
    5: (24, 2, 43, 0, 0),
    6: (16, 4, 27, 0, 0),
    7: (18, 4, 31, 0, 0),
    8: (22, 2, 38, 2, 39),
    9: (22, 3, 36, 2, 37),
    10: (26, 4, 43, 1, 44),
    11: (30, 1, 50, 4, 51),
    12: (22, 6, 36, 2, 37),
    13: (22, 8, 37, 1, 38),
    14: (24, 4, 40, 5, 41),
}

_VERSION_SPECS_L = {
    1: (7, 1, 19, 0, 0),
    2: (10, 1, 34, 0, 0),
    3: (15, 1, 55, 0, 0),
    4: (20, 1, 80, 0, 0),
    5: (26, 1, 108, 0, 0),
    6: (18, 2, 68, 0, 0),
    7: (20, 2, 78, 0, 0),
    8: (24, 2, 97, 0, 0),
    9: (30, 2, 116, 0, 0),
    10: (18, 2, 68, 2, 69),
    11: (20, 4, 81, 0, 0),
    12: (24, 2, 92, 2, 93),
    13: (26, 4, 107, 0, 0),
    14: (30, 3, 115, 1, 116),
}

# Remainder bits per version (ISO/IEC 18004 Table 1)
_REMAINDER_BITS = {
    1: 0, 2: 7, 3: 7, 4: 7, 5: 7, 6: 7,
    7: 0, 8: 0, 9: 0, 10: 0, 11: 0, 12: 0, 13: 0, 14: 3,
}


def _total_data_bytes(spec: Tuple[int, int, int, int, int]) -> int:
    _, g1_b, g1_d, g2_b, g2_d = spec
    return g1_b * g1_d + g2_b * g2_d


def _choose_version(byte_len: int, ecc: str = "M") -> Tuple[int, str]:
    table = _VERSION_SPECS_M if ecc == "M" else _VERSION_SPECS_L
    for v in range(1, 15):
        count_bits = 8 if v <= 9 else 16
        # Mode (4) + count + data + terminator(up to 4) <= total_data_bytes * 8
        total_bits = _total_data_bytes(table[v]) * 8
        needed_bits = 4 + count_bits + byte_len * 8
        if needed_bits <= total_bits:
            return v, ecc
    if ecc == "M":
        return _choose_version(byte_len, "L")
    raise ValueError(f"QR payload too large ({byte_len} bytes; max supported is 458 bytes at Version 14-L).")


def _encode_data_codewords(payload: bytes, version: int, spec: Tuple[int, int, int, int, int]) -> List[int]:
    total_cw = _total_data_bytes(spec)
    bits: List[int] = []

    def push(val: int, length: int) -> None:
        for i in range(length - 1, -1, -1):
            bits.append((val >> i) & 1)

    # Byte mode indicator: 0100
    push(0b0100, 4)
    count_bits = 8 if version <= 9 else 16
    push(len(payload), count_bits)
    for b in payload:
        push(b, 8)

    capacity_bits = total_cw * 8
    terminator_len = min(4, capacity_bits - len(bits))
    push(0, terminator_len)

    while len(bits) % 8 != 0:
        bits.append(0)

    cw: List[int] = []
    for i in range(0, len(bits), 8):
        val = 0
        for b in bits[i:i + 8]:
            val = (val << 1) | b
        cw.append(val)

    pad_bytes = (0xEC, 0x11)
    idx = 0
    while len(cw) < total_cw:
        cw.append(pad_bytes[idx % 2])
        idx += 1
    return cw


def _interleave_blocks(data_cw: List[int], spec: Tuple[int, int, int, int, int]) -> List[int]:
    ec_per_block, g1_b, g1_d, g2_b, g2_d = spec
    data_blocks: List[List[int]] = []
    ec_blocks: List[List[int]] = []
    offset = 0
    for _ in range(g1_b):
        blk = data_cw[offset:offset + g1_d]
        offset += g1_d
        data_blocks.append(blk)
        ec_blocks.append(_rs_encode(blk, ec_per_block))
    for _ in range(g2_b):
        blk = data_cw[offset:offset + g2_d]
        offset += g2_d
        data_blocks.append(blk)
        ec_blocks.append(_rs_encode(blk, ec_per_block))

    out: List[int] = []
    max_data = max(len(b) for b in data_blocks)
    for i in range(max_data):
        for b in data_blocks:
            if i < len(b):
                out.append(b[i])
    for i in range(ec_per_block):
        for b in ec_blocks:
            out.append(b[i])
    return out


def _draw_finder(grid: List[List[int]], is_func: List[List[bool]], row: int, col: int) -> None:
    size = len(grid)
    for dy in range(-1, 8):
        for dx in range(-1, 8):
            r, c = row + dy, col + dx
            if 0 <= r < size and 0 <= c < size:
                if 0 <= dy <= 6 and 0 <= dx <= 6:
                    dark = (
                        dy in (0, 6)
                        or dx in (0, 6)
                        or (2 <= dy <= 4 and 2 <= dx <= 4)
                    )
                    grid[r][c] = 1 if dark else 0
                else:
                    grid[r][c] = 0
                is_func[r][c] = True


def _draw_alignment(grid: List[List[int]], is_func: List[List[bool]], cy: int, cx: int) -> None:
    for dy in range(-2, 3):
        for dx in range(-2, 3):
            dark = max(abs(dy), abs(dx)) != 1
            grid[cy + dy][cx + dx] = 1 if dark else 0
            is_func[cy + dy][cx + dx] = True


def _format_bits(ecc_bits: int, mask: int) -> int:
    data = (ecc_bits << 3) | mask
    rem = data
    for _ in range(10):
        rem = (rem << 1) ^ ((rem >> 9) * 0x537)
    bits = ((data << 10) | rem) ^ 0x5412
    return bits


def _version_bits(version: int) -> int:
    rem = version
    for _ in range(12):
        rem = (rem << 1) ^ ((rem >> 11) * 0x1F25)
    return (version << 12) | rem


def _write_format_info(grid: List[List[int]], is_func: List[List[bool]], ecc: str, mask: int) -> None:
    size = len(grid)
    ecc_bits = 0b00 if ecc == "M" else 0b01
    bits = _format_bits(ecc_bits, mask)

    for i in range(15):
        bit = (bits >> i) & 1
        # First copy (around top-left finder)
        if i <= 5:
            r1, c1 = i, 8
        elif i == 6:
            r1, c1 = 7, 8
        elif i == 7:
            r1, c1 = 8, 8
        elif i == 8:
            r1, c1 = 8, 7
        else:
            r1, c1 = 8, 14 - i
        grid[r1][c1] = bit
        is_func[r1][c1] = True

        # Second copy (top-right and bottom-left)
        if i <= 7:
            r2, c2 = 8, size - 1 - i
        else:
            r2, c2 = size - 15 + i, 8
        grid[r2][c2] = bit
        is_func[r2][c2] = True


def _write_version_info(grid: List[List[int]], is_func: List[List[bool]], version: int) -> None:
    if version < 7:
        return
    size = len(grid)
    bits = _version_bits(version)
    for i in range(18):
        bit = (bits >> i) & 1
        a = size - 11 + (i % 3)
        b = i // 3
        grid[b][a] = bit
        is_func[b][a] = True
        grid[a][b] = bit
        is_func[a][b] = True


def _mask_condition(mask: int, r: int, c: int) -> bool:
    if mask == 0:
        return (r + c) % 2 == 0
    if mask == 1:
        return r % 2 == 0
    if mask == 2:
        return c % 3 == 0
    if mask == 3:
        return (r + c) % 3 == 0
    if mask == 4:
        return ((r // 2) + (c // 3)) % 2 == 0
    if mask == 5:
        return ((r * c) % 2) + ((r * c) % 3) == 0
    if mask == 6:
        return (((r * c) % 2) + ((r * c) % 3)) % 2 == 0
    if mask == 7:
        return (((r + c) % 2) + ((r * c) % 3)) % 2 == 0
    raise ValueError(mask)


def _penalty_score(grid: List[List[int]]) -> int:
    size = len(grid)
    score = 0

    # Rule 1: runs of 5+ same color in rows and columns
    for r in range(size):
        run = 1
        for c in range(1, size):
            if grid[r][c] == grid[r][c - 1]:
                run += 1
            else:
                if run >= 5:
                    score += run - 2
                run = 1
        if run >= 5:
            score += run - 2
    for c in range(size):
        run = 1
        for r in range(1, size):
            if grid[r][c] == grid[r - 1][c]:
                run += 1
            else:
                if run >= 5:
                    score += run - 2
                run = 1
        if run >= 5:
            score += run - 2

    # Rule 2: 2x2 blocks of same color
    for r in range(size - 1):
        for c in range(size - 1):
            v = grid[r][c]
            if v == grid[r][c + 1] == grid[r + 1][c] == grid[r + 1][c + 1]:
                score += 3

    # Rule 3: finder-like patterns
    pat1 = [1, 0, 1, 1, 1, 0, 1, 0, 0, 0, 0]
    pat2 = [0, 0, 0, 0, 1, 0, 1, 1, 1, 0, 1]
    for r in range(size):
        row = grid[r]
        for c in range(size - 10):
            seg = row[c:c + 11]
            if seg == pat1 or seg == pat2:
                score += 40
    for c in range(size):
        for r in range(size - 10):
            seg = [grid[r + k][c] for k in range(11)]
            if seg == pat1 or seg == pat2:
                score += 40

    # Rule 4: dark ratio balance
    dark = sum(sum(row) for row in grid)
    total = size * size
    pct = dark * 100 // total
    diff = abs(pct - 50)
    score += (diff // 5) * 10
    return score


def encode_qr_matrix(text: str, ecc: str = "M") -> List[List[bool]]:
    payload = text.encode("utf-8")
    version, ecc = _choose_version(len(payload), ecc)
    spec = _VERSION_SPECS_M[version] if ecc == "M" else _VERSION_SPECS_L[version]
    data_cw = _encode_data_codewords(payload, version, spec)
    all_cw = _interleave_blocks(data_cw, spec)

    stream_bits: List[int] = []
    for cw in all_cw:
        for i in range(7, -1, -1):
            stream_bits.append((cw >> i) & 1)
    stream_bits.extend([0] * _REMAINDER_BITS[version])

    size = 17 + 4 * version
    base = [[0] * size for _ in range(size)]
    is_func = [[False] * size for _ in range(size)]

    # Finder patterns + separators
    _draw_finder(base, is_func, 0, 0)
    _draw_finder(base, is_func, 0, size - 7)
    _draw_finder(base, is_func, size - 7, 0)

    # Timing patterns
    for i in range(8, size - 8):
        val = 1 if i % 2 == 0 else 0
        base[6][i] = val
        is_func[6][i] = True
        base[i][6] = val
        is_func[i][6] = True

    # Alignment patterns
    centers = _ALIGNMENT_CENTERS[version]
    for r in centers:
        for c in centers:
            if (r == 6 and c == 6) or (r == 6 and c == centers[-1]) or (r == centers[-1] and c == 6):
                continue
            _draw_alignment(base, is_func, r, c)

    # Dark module
    base[4 * version + 9][8] = 1
    is_func[4 * version + 9][8] = True

    # Reserve format info & version info
    _write_format_info(base, is_func, ecc, 0)
    _write_version_info(base, is_func, version)

    # Place data bits in zig-zag columns from right to left
    bit_idx = 0
    upward = True
    col = size - 1
    while col > 0:
        if col == 6:
            col -= 1
        rows = range(size - 1, -1, -1) if upward else range(size)
        for r in rows:
            for dx in (0, -1):
                c = col + dx
                if not is_func[r][c]:
                    if bit_idx < len(stream_bits):
                        base[r][c] = stream_bits[bit_idx]
                        bit_idx += 1
        upward = not upward
        col -= 2

    # Try all 8 masks and pick the lowest penalty
    best_mask = 0
    best_score = 10**18
    best_grid: List[List[int]] = []
    for mask in range(8):
        cand = [row[:] for row in base]
        for r in range(size):
            for c in range(size):
                if not is_func[r][c] and _mask_condition(mask, r, c):
                    cand[r][c] ^= 1
        _write_format_info(cand, [[False] * size for _ in range(size)], ecc, mask)
        s = _penalty_score(cand)
        if s < best_score:
            best_score = s
            best_mask = mask
            best_grid = cand

    return [[bool(cell) for cell in row] for row in best_grid]


def qr_to_bmp_bytes(text: str, scale: int = 8, border: int = 4, ecc: str = "M") -> bytes:
    """Render QR code as uncompressed 24-bit BMP bytes (works natively in MS Access Image control)."""
    matrix = encode_qr_matrix(text, ecc=ecc)
    mod_count = len(matrix)
    dim = (mod_count + 2 * border) * scale
    row_bytes_raw = dim * 3
    padding = (4 - (row_bytes_raw % 4)) % 4
    stride = row_bytes_raw + padding
    pixel_array_size = stride * dim

    # Palette: near-black foreground (#111827 -> BGR 0x27, 0x18, 0x11) on pure white background
    fg = bytes((0x27, 0x18, 0x11))
    bg = bytes((0xFF, 0xFF, 0xFF))
    pad_bytes = b"\x00" * padding

    # Pre-build white row and pixel rows bottom-up (BMP standard)
    white_row = bg * dim + pad_bytes
    rows: List[bytes] = []

    def render_module_row(y_mod: int) -> bytes:
        line = bytearray()
        line.extend(bg * (border * scale))
        row_data = matrix[y_mod]
        for cell in row_data:
            line.extend((fg if cell else bg) * scale)
        line.extend(bg * (border * scale))
        line.extend(pad_bytes)
        return bytes(line)

    # Bottom border
    for _ in range(border * scale):
        rows.append(white_row)
    # Matrix rows bottom-to-top
    for y_mod in range(mod_count - 1, -1, -1):
        rendered = render_module_row(y_mod)
        for _ in range(scale):
            rows.append(rendered)
    # Top border
    for _ in range(border * scale):
        rows.append(white_row)

    pixel_data = b"".join(rows)
    file_size = 14 + 40 + pixel_array_size

    bmp_header = struct.pack("<2sIHHI", b"BM", file_size, 0, 0, 54)
    dib_header = struct.pack(
        "<IIIHHIIIIII",
        40,
        dim,
        dim,
        1,
        24,
        0,
        pixel_array_size,
        2835,
        2835,
        0,
        0,
    )
    return bmp_header + dib_header + pixel_data


def qr_to_svg(text: str, scale: int = 8, border: int = 4, ecc: str = "M") -> str:
    """Render QR code as crisp inline SVG string."""
    matrix = encode_qr_matrix(text, ecc=ecc)
    mod_count = len(matrix)
    dim = (mod_count + 2 * border) * scale
    rects: List[str] = []
    for r, row in enumerate(matrix):
        c = 0
        while c < mod_count:
            if row[c]:
                start = c
                while c < mod_count and row[c]:
                    c += 1
                width = c - start
                x = (start + border) * scale
                y = (r + border) * scale
                rects.append(f'<rect x="{x}" y="{y}" width="{width * scale}" height="{scale}"/>')
            else:
                c += 1
    body = "".join(rects)
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {dim} {dim}" '
        f'width="{dim}" height="{dim}" shape-rendering="crispEdges">'
        f'<rect width="100%" height="100%" fill="#FFFFFF"/>'
        f'<g fill="#111827">{body}</g></svg>'
    )
