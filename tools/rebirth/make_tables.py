"""Writes the tables the Rebirth export goes by: what Super Metroid: Rebirth has for the blocks, pictures and rooms of the original.

Pairs every level of the original with the layout Rebirth made of it, block by block, and finds each tile among Rebirth's pictures.
Usage: make_tables.py <Rebirth checkout with its assets extracted and the ROM> <SMEDIT checkout>    (needs Pillow and numpy)
"""
import collections, glob, hashlib, json, os, re, sys
import numpy as np
from PIL import Image

repo, fork = sys.argv[1], sys.argv[2]
rom = open(os.path.join(repo, 'Super Metroid.smc'), 'rb').read()
if len(rom) % 1024 == 512: rom = rom[512:]
resources = os.path.join(fork, 'shared/src/commonMain/resources')
pc = lambda a: ((a >> 16) & 0x7F) * 0x8000 + (a & 0x7FFF)
u8 = lambda p: rom[p]
u16 = lambda p: rom[p] | rom[p+1] << 8
u24 = lambda p: u16(p) | rom[p+2] << 16
AREAS = ['crateria', 'brinstar', 'norfair', 'wrecked_ship', 'maridia', 'tourian', 'ceres', 'debug']
# The original's tilesets, by number, as Rebirth names their graphics. The second is used by no room and has none.
SETS = ['upper_crateria', None, 'lower_crateria', 'old_tourian', 'wrecked_ship_power_on', 'wrecked_ship_power_off', 'green_blue_brinstar',
        'red_brinstar_kraid', 'statues_hall', 'heated_norfair', 'unheated_norfair', 'sandless_maridia', 'sandy_maridia', 'tourian', 'mother_brain',
        'blue_ceres', 'white_ceres', 'blue_ceres_elevator', 'white_ceres_elevator', 'blue_ceres_ridley', 'white_ceres_ridley', 'map_statues',
        'wrecked_ship_map_power_off', 'blue_refill', 'yellow_refill', 'save_station', 'kraid', 'crocomire', 'draygon']

def lz(p):
    o = bytearray()
    while True:
        c = rom[p]; p += 1
        if c == 0xFF: return bytes(o)
        k, n = c >> 5, (c & 31) + 1
        if k == 7: k, n, p = (c >> 2) & 7, ((c & 3) << 8 | rom[p]) + 1, p + 1
        if k == 0: o += rom[p:p+n]; p += n
        elif k == 1: o += bytes([rom[p]]) * n; p += 1
        elif k == 2: o += bytes(rom[p + (i & 1)] for i in range(n)); p += 2
        elif k == 3: o += bytes((rom[p] + i) & 255 for i in range(n)); p += 1
        else:
            if k < 6: s = u16(p); p += 2
            else: s = len(o) - rom[p]; p += 1
            for i in range(n): o.append(o[s+i] ^ (255 if k & 1 else 0))

def states(r):
    p, found = pc(0x8F0000 | r) + 11, []
    while u16(p) != 0xE5E6:
        n = {0xE5EB: 4, 0xE612: 3, 0xE629: 3}.get(u16(p), 2)
        found.append(pc(0x8F0000 | u16(p+n))); p += n + 2
    return found + [p + 2]

read = lambda path: json.load(open(os.path.join(repo, path), encoding='utf-8'))
text = lambda value: json.dumps(value, sort_keys=True, ensure_ascii=False)
names = read('Game/assets/pictures.json')['pictures']
ids = sorted({int(v['id'], 16) for v in json.load(open(os.path.join(resources, 'room_mapping_complete.json'), encoding='utf-8'))['rooms'].values()})
own_rooms = {}
for f in glob.glob(os.path.join(repo, 'Game/game/world/rooms/**/*.room'), recursive=True):
    d = json.load(open(f, encoding='utf-8'))
    if 'map_cell' in d:
        own_rooms.setdefault((d['area'], *d['map_cell']), []).append(('rooms/' + os.path.relpath(f, os.path.join(repo, 'Game/game/world/rooms')).replace(os.sep, '/'), d))

whole = collections.defaultdict(collections.Counter)     # tileset, block word, BTS, area -> the tile entire
rules = collections.defaultdict(collections.Counter)     # block type, BTS, area -> the tile without its looks
pictures = collections.defaultdict(collections.Counter)  # tileset, block word -> its picture
rooms, made, sets, level_backdrops, music = {}, [], {}, {}, collections.defaultdict(collections.Counter)
library, looks, layouts_of = {}, collections.defaultdict(collections.Counter), {}
LOOKS = ('picture', 'seen', 'pictures', 'updates', 'lights')
for r in ids:
    h = pc(0x8F0000 | r); area, w, t = u8(h+1), u8(h+4), u8(h+5)
    for name, d in own_rooms.get((AREAS[area], u8(h+2), u8(h+3)+1), []):
        layouts = {}
        for file in sorted({v['layout_file'] for v in d['versions'].values()}):
            lay = read('Game/assets/' + file)
            if len(lay['rows'][0]) != w*16 or len(lay['rows']) != t*16: continue
            cells = [lay['tiles'][c] for row in lay['rows'] for c in row]
            best = None
            for s in states(r):
                if SETS[u8(s+3)] != lay['graphics']: continue
                L = lz(pc(u24(s))); words = [L[2+2*i] | L[3+2*i] << 8 for i in range(w*t*256)]
                score = sum(((v >> 12) == 8) == (k['kind'] == 'solid') and (k.get('picture') or '/').split('/')[-1].split('.')[0].split('_')[0] == str(v & 0x3FF)
                            for v, k in zip(words, cells))
                if best is None or score > best[0]: best = (score, u8(s+3), L, words, u24(s))
            if best is None: raise ValueError(f'{name}: no state is drawn with the graphics of {file}')
            _, ts, L, words, level = best
            sets[ts] = {'graphics': lay['graphics'], 'backdrop': lay.get('backdrop')}
            bts = L[2 + (L[0] | L[1] << 8):]
            for i, (v, k) in enumerate(zip(words, cells)):
                whole[f'{ts}:{v}:{bts[i]}:{area}'][text(k)] += 1
                rules[f'{v >> 12}:{bts[i]}:{area}'][text({a: b for a, b in k.items() if a not in LOOKS})] += 1
                pictures[f'{ts}:{v & 0xFFF}'][k.get('picture') or ''] += 1
            layouts[file] = {'level': level, 'tileset': ts, 'versions': [v for v, s in d['versions'].items() if s['layout_file'] == file],
                             'patches': {n: {**p, 'rows': [[text(lay['tiles'][c]) for c in row] for row in p['rows']]} for n, p in (lay.get('patches') or {}).items()}}
            made.append((layouts[file], ts, area, words, bts, cells))
            layouts_of[file] = (ts, words, w*16)
        if not layouts: continue
        rooms[f'{r:04X}'] = {'room': name, 'layouts': layouts, 'versions': [[n, v] for n, v in d['versions'].items()], 'things': d['things'], 'map_cells': d['map_cells']}
        last = states(r)[-1]; other = d['versions']['otherwise']; ts = u8(last+3)
        for s, v in zip(states(r), d['versions'].values()) if len(states(r)) == len(d['versions']) else [(last, other)]:
            if 'music_is_theme' not in v: music[f'{u8(s+4)}:{u8(s+5)}'][text({k: v[k] for k in ('music', 'music_set', 'keeps_music') if k in v})] += 1
        shown = [x['picture'].split('/')[-1] for x in d['things'].values() if x.get('kind') == 'backdrop' and '/{graphics}/' in x.get('picture', '')]
        if shown:
            if u16(last+22): library[f'{u16(last+22):04X}'] = shown[0]
            else:
                L = lz(pc(u24(last))); at = 2 + w*t*768
                if len(L) >= at + w*t*512: level_backdrops[hashlib.sha1(bytes([ts, w, t]) + L[at:at + w*t*512]).hexdigest()] = shown[0]
        for s in states(r):
            p = pc(0xA10000 | u16(s+8))
            while u16(p) != 0xFFFF:
                for x in d['things'].values():
                    if 'definition' in x and 'look' in x and x.get('at') == [(v ^ 0x8000) - 0x8000 for v in (u16(p+2), u16(p+4))]: 
                        for of in (f'{u16(p)}:{u8(s+3)}', str(u16(p))): looks[of][x['look']] += 1
                p += 16

usual = lambda table: {k: c.most_common(1)[0][0] for k, c in table.items()}
tiles = {}
number = lambda tile: tiles.setdefault(tile, len(tiles))
whole_usual, pictures_usual = usual(whole), usual(pictures)
# Where Rebirth's room is not what its blocks say (rock filled in, a doorway put): kept wherever an edit leaves the block alone.
for layout, ts, area, words, bts, cells in made:
    layout['own'] = {str(i): number(text(k)) for i, (v, k) in enumerate(zip(words, cells)) if text(k) != whole_usual[f'{ts}:{v}:{bts[i]}:{area}']}
    for p in layout['patches'].values(): p['rows'] = [[number(t) for t in row] for row in p['rows']]
# Common blocks Rebirth draws as another block in every set, as a door's cap is drawn as the doorway behind it.
stands = collections.defaultdict(set)
for k, shown in pictures_usual.items():
    if int(k.split(':')[1]) & 0x3FF < 256: stands[k.split(':')[1]].add(shown.split('/')[-1])
own_name = lambda w: f"{w & 0x3FF}{'_h' if w & 0x400 else ''}{'_v' if w & 0x800 else ''}.png"
stands = {w: next(iter(s)) for w, s in stands.items() if len(s) == 1 and next(iter(s)) not in (own_name(int(w)), '')}

# Every tile no room of the original uses, laid from pieces of Rebirth's own pictures where they hold it.
def turned(a, turn):
    if turn & 1: a = a[:, ::-1]
    return a[::-1] if turn & 2 else a
stored = {}
for name, about in names.items():
    if about.get('turn', 0) == 0 and '.' not in name.split('/')[-1][:-4]: stored.setdefault(about['id'], name)
found = {16: {}, 8: {}}
for key, name in sorted(stored.items(), key=lambda kv: (not kv[1].startswith('tiles/'), kv[1])):
    image = Image.open(os.path.join(repo, 'Game/assets/pictures', key[:2], key + '.png')).convert('RGBA')
    p = np.asarray(image).astype(np.int32)
    q = np.where(p[..., 3] == 0, -1, (p[..., 0] >> 3) | (p[..., 1] >> 3) << 5 | (p[..., 2] >> 3) << 10).astype(np.int16)
    for size in (16, 8):
        if min(q.shape) < size: continue
        view = np.lib.stride_tricks.sliding_window_view(q, (size, size))[::8, ::8]
        for y in range(view.shape[0]):
            for x in range(view.shape[1]):
                found[size].setdefault(np.ascontiguousarray(view[y, x]).tobytes(), (name, x*8, y*8))
def place(a):
    for turn in range(4):
        at = found[a.shape[0]].get(np.ascontiguousarray(turned(a, turn)).tobytes())
        if at: return at, turn
common_table, common_tiles = lz(pc(0xB9A09D)), lz(pc(0xB98000))
pieces = {}
for ts, graphics in enumerate(SETS):
    if graphics is None or ts in (17, 18, 19, 20): continue
    e = pc(0x8FE6A2) + 9*ts
    table, sheet, palette = lz(pc(u24(e))), lz(pc(u24(e+3))), lz(pc(u24(e+6)))
    if len(table) < 0x2000: table = common_table.ljust(0x800, b'\0')[:0x800] + table
    if len(sheet) < 0x8000: sheet = sheet.ljust(0x5000, b'\0')[:0x5000] + common_tiles
    colours = [(palette[i] | palette[i+1] << 8) & 0x7FFF for i in range(0, len(palette) - 1, 2)]
    def character(word):
        d = sheet[(word & 0x3FF)*32:(word & 0x3FF)*32 + 32].ljust(32, b'\0'); a = np.full((8, 8), -1, np.int16)
        for y in range(8):
            for x in range(8):
                v = sum((d[at + y*2 + side] >> (7-x) & 1) << bit for bit, (at, side) in enumerate(((0, 0), (0, 1), (16, 0), (16, 1))))
                if v: a[y, x] = colours[(word >> 10 & 7)*16 + v]
        return turned(a, word >> 14 & 3)
    for m in range(min(1024, len(table) // 8)):
        if f'tiles/{graphics}/{m}.png' in names: continue
        quarters = [character(table[m*8 + k*2] | table[m*8 + k*2 + 1] << 8) for k in range(4)]
        tile = np.vstack([np.hstack(quarters[:2]), np.hstack(quarters[2:])])
        if (tile == -1).all(): continue
        at = place(tile)
        laid = [[at[0][0], at[0][1], at[0][2], 16, 0, 0, at[1]]] if at else []
        if not at:
            for k, quarter in enumerate(quarters):
                if (quarter == -1).all(): continue
                at = place(quarter)
                if not at: laid = None; break
                laid.append([at[0][0], at[0][1], at[0][2], 8, k % 2 * 8, k // 2 * 8, at[1]])
        if laid: pieces[f'{ts}:{m}'] = laid

# The colours of each set of graphics that glow with a moving colour, by their places in its palettes: those every glow map of the
# original's rooms has wherever the room's tiles show them.
def places_of(ts, m, cache={}):
    if (ts, m) not in cache:
        e = pc(0x8FE6A2) + 9*ts
        if ts not in cache:
            table, sheet = lz(pc(u24(e))), lz(pc(u24(e+3)))
            if len(table) < 0x2000: table = common_table.ljust(0x800, b'\0')[:0x800] + table
            if len(sheet) < 0x8000: sheet = sheet.ljust(0x5000, b'\0')[:0x5000] + common_tiles
            cache[ts] = table, np.frombuffer(sheet.ljust(0x8000, b'\0')[:0x8000], np.uint8)
        table, sheet = cache[ts]; quarters = []
        for k in range(4):
            word = table[m*8 + k*2] | table[m*8 + k*2 + 1] << 8; d = sheet[(word & 0x3FF)*32:(word & 0x3FF)*32 + 32]
            bits = [np.unpackbits(d[at:at+16:2][:, None], axis=1) for at in (0, 1, 16, 17)]
            v = bits[0] + 2*bits[1] + 4*bits[2] + 8*bits[3].astype(np.int16)
            quarters.append(turned(np.where(v == 0, -1, v + (word >> 10 & 7)*16), word >> 14 & 3))
        cache[ts, m] = np.vstack([np.hstack(quarters[:2]), np.hstack(quarters[2:])])
    return cache[ts, m]
glowing, dark, glows = collections.defaultdict(collections.Counter), collections.defaultdict(collections.Counter), {}
for file, (ts, words, across) in layouts_of.items():
    if ts in (17, 18, 19, 20): continue
    for name in [n for n in names if n.startswith(file[:-5] + '.') and n.endswith('.glow.png')]:
        shown = None
        for one in (name, name.replace('.glow.', '.glow_front.')):
            about = names[one]
            a = np.asarray(Image.open(os.path.join(repo, 'Game/assets/pictures', about['id'][:2], about['id'] + '.png')).convert('RGBA'))[..., 3] > 0
            if about['turn'] & 4: a = a.T
            a = turned(a, about['turn'] & 3); shown = a if shown is None else shown | a
        at = np.vstack([np.hstack([turned(places_of(ts, v & 0x3FF), v >> 10 & 3) for v in words[y:y+across]]) for y in range(0, len(words), across)])
        key = SETS[ts], name.split('.')[-3]
        shown = shown[:at.shape[0], :at.shape[1]]  # a level may hold more than its room shows
        glowing[key].update(dict(zip(*np.unique(at[shown], return_counts=True)))); dark[key].update(dict(zip(*np.unique(at[~shown], return_counts=True))))
right = wrong = 0
for key in glowing:
    chosen = [int(p) for p in glowing[key] if p >= 0 and glowing[key][p] > dark[key][p]]
    right += sum(glowing[key][p] for p in chosen); wrong += sum(dark[key][p] for p in chosen) + sum(n for p, n in glowing[key].items() if p not in chosen)
    glows.setdefault(key[0], {})[key[1]] = sorted(chosen)

# What the original shows with one set of graphics alone, as a colour of door or a kind of water: a set that lacks one shows another set's.
families, borrowed = {}, {}
for name in names:
    parts = name.split('/')
    for at, part in enumerate(parts[:-1]):
        if part in SETS and parts[0] in ('items', 'objects', 'effects', 'liquids'): families.setdefault('/'.join(parts[:at] + ['*'] + parts[at+1:]), []).append(part)
for graphics in {g for g in SETS if g}:
    borrowed[graphics] = {f.replace('*', graphics): [f.replace('*', sets_of[0]), *names[f.replace('*', sets_of[0])]['size']]
                          for f, sets_of in families.items() if graphics not in sets_of}

area_cells = {}
for area in AREAS[:7]:
    a = read(f'Game/assets/areas/{area}.json'); area_cells[area] = {'cells': a['cells'], 'tiles': sorted(a['tiles'])}
data = {
    'rom': hashlib.sha1(rom).hexdigest(), 'rooms': rooms, 'sets': {str(k): v for k, v in sorted(sets.items())}, 'stands': stands, 'pieces': pieces, 'music': {k: json.loads(v) for k, v in usual(music).items()},
    'block_tiles': {f'blocks/{os.path.basename(f)}': sorted({int(n) for n in re.findall(r'tiles/\{graphics\}/(\d+)', open(f, encoding='utf-8').read())})
                    for f in glob.glob(os.path.join(repo, 'Game/assets/blocks/*.json'))},
    'borrowed': borrowed, 'glows': glows, 'library': library, 'level_backdrops': level_backdrops, 'looks': usual(looks), 'maps': area_cells,
    'whole': {k: number(v) for k, v in whole_usual.items()}, 'rules': {k: number(v) for k, v in usual(rules).items()}, 'pictures': pictures_usual,
    'held': sorted(p for p in names if p.startswith(('tiles/', 'backdrops/')) and '.' not in p.split('/')[-1][:-4]),
    'colours': sorted(os.path.relpath(f, os.path.join(repo, 'Game/assets')).replace(os.sep, '/') for f in glob.glob(os.path.join(repo, 'Game/assets/colours/*/*.json'))),
}
data['tiles'] = [json.loads(t) for t in tiles]
json.dump(data, open(os.path.join(resources, 'rebirth/tables.json'), 'w', encoding='utf-8', newline='\n'), sort_keys=True, separators=(',', ':'), ensure_ascii=False)
clash = sum(sum(c.values()) - c.most_common(1)[0][1] for c in rules.values())
print(len(rooms), 'rooms;', len(whole), 'whole tiles;', len(rules), 'rules, not agreeing on', clash, 'of', sum(sum(c.values()) for c in rules.values()), 'blocks;',
      len(pieces), 'unused tiles laid from pieces;', len(stands), 'stand-ins;', sorted(stands.items())[:4], len(library), 'library and', len(level_backdrops), 'level backdrops; glowing pixels drawn right', right, 'and wrong', wrong)
