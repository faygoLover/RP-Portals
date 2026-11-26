"""Шаблон GameTest «hall» (24×6×12, каменный пол): строй с транспортом через пару порталов в одном зале.

python scripts/make_hall.py — пишет src/main/resources/data/rpportals/structures/hall.nbt
"""
import gzip
import struct
from pathlib import Path

W, H, D = 24, 6, 12
OUT = Path(__file__).resolve().parent.parent / 'src/main/resources/data/rpportals/structures/hall.nbt'


def name(s):
    b = s.encode('utf-8')
    return struct.pack('>H', len(b)) + b


def tag_int(n, v):
    return b'\x03' + name(n) + struct.pack('>i', v)


def tag_str(n, v):
    return b'\x08' + name(n) + name(v)


def list_int(n, vals):
    return b'\x09' + name(n) + b'\x03' + struct.pack('>i', len(vals)) + b''.join(struct.pack('>i', v) for v in vals)


def list_comp(n, items):
    t = b'\x0a' if items else b'\x00'
    return b'\x09' + name(n) + t + struct.pack('>i', len(items)) + b''.join(i + b'\x00' for i in items)


blocks = [list_int('pos', [x, 0, z]) + tag_int('state', 0) for x in range(W) for z in range(D)]
root = (b'\x0a' + name('')
        + list_int('size', [W, H, D])
        + list_comp('entities', [])
        + list_comp('blocks', blocks)
        + list_comp('palette', [tag_str('Name', 'minecraft:stone')])
        + tag_int('DataVersion', 3465)
        + b'\x00')
OUT.write_bytes(gzip.compress(root))
print(OUT, len(blocks), 'blocks')
