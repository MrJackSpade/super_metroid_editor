"""Writes the tables `rebirth` exports by: what Super Metroid: Rebirth has for each block of the original's rooms.

Pairs every level of the original with the layout Rebirth made of it, block by block.
Usage: make_tables.py <Rebirth checkout with its assets extracted and the ROM> <SMEDIT checkout>
"""
import json, sys, os, glob, collections
repo, fork = sys.argv[1], sys.argv[2]
rom = open(os.path.join(repo, 'Super Metroid.smc'), 'rb').read()
if len(rom) % 1024 == 512: rom = rom[512:]
pc = lambda a: ((a >> 16) & 0x7F) * 0x8000 + (a & 0x7FFF)
u8 = lambda p: rom[p]
u16 = lambda p: rom[p] | rom[p+1] << 8
u24 = lambda p: u16(p) | rom[p+2] << 16
def lz(p):
    o = bytearray()
    while True:
        c = rom[p]; p += 1
        if c == 0xFF: return bytes(o)
        k = c >> 5; n = (c & 31) + 1
        if k == 7:
            k = (c >> 2) & 7; n = ((c & 3) << 8 | rom[p]) + 1; p += 1
        if k == 0: o += rom[p:p+n]; p += n
        elif k == 1: o += bytes([rom[p]]) * n; p += 1
        elif k == 2:
            a, b = rom[p], rom[p+1]; p += 2
            o += bytes((a, b)[i & 1] for i in range(n))
        elif k == 3:
            v = rom[p]; p += 1
            o += bytes((v + i) & 255 for i in range(n))
        elif k in (4, 5):
            s = u16(p); p += 2; x = 255 if k == 5 else 0
            for i in range(n): o.append(o[s+i] ^ x)
        else:
            s = len(o) - rom[p]; p += 1; x = 255 if k == 7 else 0
            for i in range(n): o.append(o[s+i] ^ x)
AREAS = ['crateria','brinstar','norfair','wrecked_ship','maridia','tourian','ceres','debug']
SIZES = {0xE5EB:4,0xE612:3,0xE629:3}
def states(r):
    p = pc(0x8F0000|r) + 11; res = []
    while True:
        c = u16(p)
        if c == 0xE5E6: res.append(p+2); return res
        n = SIZES.get(c, 2)
        res.append(pc(0x8F0000|u16(p+n))); p += n + 2
resources = os.path.join(fork, 'shared/src/commonMain/resources')
ids = sorted({int(v['id'], 16) for v in json.load(open(os.path.join(resources, 'room_mapping_complete.json'), encoding='utf-8'))['rooms'].values()})
rooms = {}
for f in glob.glob(os.path.join(repo, 'Game/game/world/rooms/**/*.room'), recursive=True):
    d = json.load(open(f, encoding='utf-8'))
    if 'map_cell' in d:
        rooms.setdefault((d['area'], *d['map_cell']), []).append(('rooms/' + os.path.relpath(f, os.path.join(repo, 'Game/game/world/rooms')).replace(os.sep, '/'), d))
whole = collections.defaultdict(collections.Counter)    # tileset, block word, BTS, area -> the tile entire
rules = collections.defaultdict(collections.Counter)    # block type, BTS, area -> the tile without its looks
pictures = collections.defaultdict(collections.Counter) # tileset, block word -> its picture
out = {}
made = []
for r in ids:
    h = pc(0x8F0000|r); area = u8(h+1); w, t = u8(h+4), u8(h+5)
    for name, d in rooms.get((AREAS[area], u8(h+2), u8(h+3)+1), []):
        layouts = {}
        for file in sorted({v['layout_file'] for v in d['versions'].values()}):
            lay = json.load(open(os.path.join(repo, 'Game/assets', file), encoding='utf-8'))
            if len(lay['rows'][0]) != w*16 or len(lay['rows']) != t*16: continue
            cells = [lay['tiles'][c] for row in lay['rows'] for c in row]
            best = None
            for s in states(r):
                ts, L = u8(s+3), lz(pc(u24(s)))
                words = [L[2+2*i] | L[3+2*i] << 8 for i in range(w*t*256)]
                score = sum(((v >> 12) == 8) == (k['kind'] == 'solid') and (k.get('picture') or '/').split('/')[-1].split('.')[0].split('_')[0] == str(v & 0x3FF)
                            for v, k in zip(words, cells))
                if best is None or score > best[0]: best = (score, ts, L, words, u24(s))
            _, ts, L, words, level = best
            bts = L[2 + (L[0] | L[1] << 8):]
            for i, (v, k) in enumerate(zip(words, cells)):
                whole[f'{ts}:{v}:{bts[i]}:{area}'][json.dumps(k, sort_keys=True)] += 1
                rules[f'{v >> 12}:{bts[i]}:{area}'][json.dumps({a: b for a, b in k.items() if a not in ('picture', 'seen', 'pictures', 'updates', 'lights')}, sort_keys=True)] += 1
                pictures[f'{ts}:{v & 0xFFF}'][k.get('picture') or ''] += 1
            made.append((r, name, file, ts, area, words, bts, cells))
            layouts[file] = {'level': level, 'tileset': ts, 'graphics': lay['graphics'], 'backdrop': lay.get('backdrop'),
                             'patches': {n: {**p, 'rows': [[json.dumps(lay['tiles'][c], sort_keys=True) for c in row] for row in p['rows']]} for n, p in (lay.get('patches') or {}).items()}, 'versions': [v for v, s in d['versions'].items() if s['layout_file'] == file]}
        if layouts: out[f'{r:04X}'] = {'room': name, 'layouts': layouts}
usual = lambda table: {k: c.most_common(1)[0][0] for k, c in table.items()}
tiles = {}
number = lambda text: tiles.setdefault(text, len(tiles))
# Where Rebirth's room is not what its blocks say (rock filled in, a doorway put): kept wherever an edit leaves the block alone.
whole_usual = usual(whole)
for r, name, file, ts, area, words, bts, cells in made:
    out[f'{r:04X}']['layouts'][file]['own'] = {str(i): number(text) for i, (v, k) in enumerate(zip(words, cells))
        if (text := json.dumps(k, sort_keys=True)) != whole_usual[f'{ts}:{v}:{bts[i]}:{area}']}
for o in out.values():
    for l in o['layouts'].values():
        for p in l['patches'].values(): p['rows'] = [[number(t) for t in row] for row in p['rows']]
data = {
    'rooms': out,
    'whole': {k: number(v) for k, v in usual(whole).items()},
    'rules': {k: number(v) for k, v in usual(rules).items()},
    'pictures': usual(pictures),
    'held': sorted(p for p in json.load(open(os.path.join(repo, 'Game/assets/pictures.json'), encoding='utf-8'))['pictures']
                   if p.startswith('tiles/') and p.split('/')[-1][0].isdigit() and p.count('/') == 2 and '^' not in p),
}
data['tiles'] = [json.loads(t) for t in tiles]
json.dump(data, open(os.path.join(resources, 'rebirth/tables.json'), 'w', encoding='utf-8', newline='\n'), sort_keys=True, separators=(',', ':'))
print(sum(len(l['own']) for o in out.values() for l in o['layouts'].values()), 'cells of its own;', len(out), 'rooms;', len(whole), 'whole tiles;', len(rules), 'rules;', len(tiles), 'different tiles')
