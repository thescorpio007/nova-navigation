#!/usr/bin/env python3
"""Nova Routing Pack builder (build 177).
Reads an OpenStreetMap extract (.osm.pbf or .osm) and writes one SQLite file (.novapack):
  meta(k,v)                 id, name, bbox, cell size, built date, counts
  cells(cx,cy,l,d)          road pieces per 0.1 degree cell and level (0 main, 1 secondary, 2 streets), zlib blob
  rest(cx,cy,d)             turn restrictions per cell, zlib blob
  names(k,n,ne,na,t,lat,lon,c)  places, streets, house numbers and named places for offline search
Road piece blob: varint count, string table, then per piece: class, flags, maxspeed, name, ref, points (first absolute e6, then deltas, zigzag varints).
Usage: buildpack.py input.osm.pbf out.novapack ID "Name" west south east north
"""
import sys, zlib, sqlite3, struct, time, math, re, unicodedata
import osmium

CELL = 0.1
CLS = {'motorway': 0, 'trunk': 1, 'primary': 2, 'secondary': 3, 'tertiary': 4, 'unclassified': 5,
       'residential': 6, 'living_street': 7, 'service': 8, 'road': 9}
LEVEL = {0: 0, 1: 0, 2: 0, 3: 0, 4: 1, 5: 1, 6: 2, 7: 2, 8: 2, 9: 2}
F_FWD, F_BWD, F_ROUND, F_LINK, F_TUNNEL, F_TOLL, F_BRIDGE = 1, 2, 4, 8, 16, 32, 64


def zz(v):
    return (v << 1) ^ (v >> 63) if v < 0 else (v << 1)


def varint(out, v):
    while v >= 0x80:
        out.append((v & 0x7f) | 0x80)
        v >>= 7
    out.append(v)


def e6(x):
    return int(round(x * 1e6))


def cellof(lon, lat):
    return (int(math.floor(lon / CELL)), int(math.floor(lat / CELL)))


def maxspeed(s):
    if not s:
        return 0
    m = re.match(r'\s*(\d+)\s*(mph)?', s)
    if not m:
        return 0
    v = int(m.group(1))
    if m.group(2):
        v = int(v * 1.609)
    return v if 5 <= v <= 200 else 0


class Strings:
    def __init__(self):
        self.l = []
        self.d = {}

    def idx(self, s):
        if not s:
            return 0
        i = self.d.get(s)
        if i is None:
            self.l.append(s)
            i = len(self.l)
            self.d[s] = i
        return i


def encode_pieces(pieces):
    st = Strings()
    body = bytearray()
    for (cls, flags, ms, name, ref, pts) in pieces:
        body.append(cls)
        body.append(flags)
        body.append(ms)
        varint(body, st.idx(name))
        varint(body, st.idx(ref))
        varint(body, len(pts))
        px = py = 0
        for (lo, la) in pts:
            varint(body, zz(lo - px))
            varint(body, zz(la - py))
            px, py = lo, la
    head = bytearray()
    varint(head, len(pieces))
    varint(head, len(st.l))
    for s in st.l:
        b = s.encode('utf-8')
        varint(head, len(b))
        head += b
    return zlib.compress(bytes(head + body), 6)


class Pass1(osmium.SimpleHandler):
    """turn restrictions"""
    def __init__(self):
        super().__init__()
        self.rest = []
        self.ways = set()

    def relation(self, r):
        t = r.tags
        if t.get('type') != 'restriction':
            return
        v = t.get('restriction') or t.get('restriction:motorcar') or ''
        if not v or 'motorcar' in (t.get('except') or '') or 'motor_vehicle' in (t.get('except') or ''):
            return
        kind = 0 if v.startswith('no_') else 1 if v.startswith('only_') else -1
        if kind < 0:
            return
        fr = to = via = None
        for m in r.members:
            if m.role == 'from' and m.type == 'w':
                fr = m.ref
            elif m.role == 'to' and m.type == 'w':
                to = m.ref
            elif m.role == 'via' and m.type == 'n':
                via = m.ref
        if fr and to and via:
            self.rest.append((kind, fr, via, to))
            self.ways.add(fr)
            self.ways.add(to)


class Pass2(osmium.SimpleHandler):
    def __init__(self, bbox, need):
        super().__init__()
        self.bbox = bbox
        self.need = need
        self.buckets = {}       # (level,cx,cy) -> list of pieces
        self.keep = {}          # way id -> (node ids, coords)
        self.names = []         # search rows
        self.streets = {}       # (name, gridx, gridy) -> row
        self.roads = 0
        self.pieces = 0

    def inside(self, lon, lat):
        w, s, e, n = self.bbox
        return w <= lon <= e and s <= lat <= n

    def node(self, n):
        tg = n.tags
        if not len(tg) or not n.location.valid():
            return
        nm = tg.get('name')
        lon, lat = n.location.lon, n.location.lat
        if not self.inside(lon, lat):
            return
        hn = tg.get('addr:housenumber')
        st = tg.get('addr:street')
        if hn and st:
            self.names.append((f"{hn} {st}", '', '', 3, lat, lon, tg.get('addr:city') or tg.get('addr:suburb') or ''))
        if not nm:
            return
        pl = tg.get('place')
        if pl:
            self.names.append((nm, tg.get('name:en', ''), tg.get('name:ar', ''), 0, lat, lon, pl))
            return
        for k in ('amenity', 'shop', 'tourism', 'leisure', 'historic', 'office', 'aeroway', 'railway', 'craft', 'healthcare'):
            if tg.get(k):
                self.names.append((nm, tg.get('name:en', ''), tg.get('name:ar', ''), 2, lat, lon, k + '=' + tg.get(k)))
                return

    def way(self, w):
        tg = w.tags
        hw = tg.get('highway')
        nm = tg.get('name', '')
        if hw is None:
            if nm and w.is_closed() and len(w.nodes) > 3:
                for k in ('amenity', 'shop', 'tourism', 'leisure', 'historic', 'aeroway', 'healthcare'):
                    if tg.get(k):
                        try:
                            p = w.nodes[len(w.nodes) // 2].location
                            if p.valid() and self.inside(p.lon, p.lat):
                                self.names.append((nm, tg.get('name:en', ''), tg.get('name:ar', ''), 2, p.lat, p.lon, k + '=' + tg.get(k)))
                        except Exception:
                            pass
                        break
            return
        link = hw.endswith('_link')
        base = hw[:-5] if link else hw
        if base not in CLS:
            return
        if tg.get('access') in ('no', 'private') and tg.get('motor_vehicle') not in ('yes', 'destination'):
            return
        if tg.get('motor_vehicle') == 'no' or tg.get('motorcar') == 'no':
            return
        if base == 'service' and tg.get('service') == 'driveway':
            return
        try:
            pts = [(e6(n.lon), e6(n.lat)) for n in w.nodes]
            ids = [n.ref for n in w.nodes]
        except osmium.InvalidLocationError:
            return
        if len(pts) < 2:
            return
        ow = tg.get('oneway', '')
        rb = tg.get('junction') == 'roundabout' or tg.get('junction') == 'circular'
        flags = 0
        if ow in ('yes', 'true', '1') or rb or (ow == '' and base == 'motorway'):
            flags |= F_FWD
        elif ow == '-1':
            flags |= F_BWD
        if rb:
            flags |= F_ROUND
        if link:
            flags |= F_LINK
        if tg.get('tunnel') in ('yes', 'building_passage'):
            flags |= F_TUNNEL
        if tg.get('bridge') in ('yes', 'viaduct'):
            flags |= F_BRIDGE
        if tg.get('toll') == 'yes':
            flags |= F_TOLL
        cls = CLS[base]
        ms = maxspeed(tg.get('maxspeed'))
        ref = tg.get('ref', '')
        lvl = LEVEL[cls]
        if w.id in self.need:
            self.keep[w.id] = (ids, pts)
        self.roads += 1
        if nm and base in ('motorway', 'trunk', 'primary', 'secondary', 'tertiary', 'unclassified', 'residential', 'living_street'):
            mid = pts[len(pts) // 2]
            key = (nm, int(mid[0] / 1e6 / 0.05), int(mid[1] / 1e6 / 0.05))
            if key not in self.streets:
                self.streets[key] = (nm, tg.get('name:en', ''), tg.get('name:ar', ''), 1, mid[1] / 1e6, mid[0] / 1e6, hw)
        # cut at cell borders: a run of points in one cell plus the next point
        run = [pts[0]]
        c0 = cellof(pts[0][0] / 1e6, pts[0][1] / 1e6)
        for p in pts[1:]:
            c = cellof(p[0] / 1e6, p[1] / 1e6)
            if c == c0:
                run.append(p)
            else:
                run.append(p)
                self.add(lvl, c0, (cls, flags, ms, nm, ref, run))
                run = [p]
                c0 = c
        if len(run) >= 2:
            self.add(lvl, c0, (cls, flags, ms, nm, ref, run))

    def add(self, lvl, c, piece):
        w, s, e, n = self.bbox
        lo, la = piece[5][0]
        if not (w - 0.2 <= lo / 1e6 <= e + 0.2 and s - 0.2 <= la / 1e6 <= n + 0.2):
            return
        self.buckets.setdefault((lvl, c[0], c[1]), []).append(piece)
        self.pieces += 1


def main():
    src, out, pid, pname, w, s, e, n = sys.argv[1:9]
    auto = (w == 'auto')
    bbox = (-180.0, -90.0, 180.0, 90.0) if auto else (float(w), float(s), float(e), float(n))
    t0 = time.time()
    p1 = Pass1()
    p1.apply_file(src)
    print('restrictions', len(p1.rest), round(time.time() - t0), 's', flush=True)
    p2 = Pass2(bbox, p1.ways)
    p2.apply_file(src, locations=True)
    print('roads', p2.roads, 'pieces', p2.pieces, 'cells', len(p2.buckets), round(time.time() - t0), 's', flush=True)
    # restrictions -> via + neighbour points
    rests = {}
    nr = 0
    for kind, fr, via, to in p1.rest:
        a = p2.keep.get(fr)
        b = p2.keep.get(to)
        if not a or not b:
            continue
        def neigh(wy, arriving):
            ids, pts = wy
            if via not in ids:
                return None
            if arriving:
                if ids[-1] == via and len(ids) >= 2:
                    return pts[-1], pts[-2]
                if ids[0] == via and len(ids) >= 2:
                    return pts[0], pts[1]
            else:
                if ids[0] == via and len(ids) >= 2:
                    return pts[0], pts[1]
                if ids[-1] == via and len(ids) >= 2:
                    return pts[-1], pts[-2]
            return None
        fa = neigh(a, True)
        tb = neigh(b, False)
        if not fa or not tb:
            continue
        v = fa[0]
        fp = fa[1]
        tn = tb[1]
        rec = bytearray()
        rec.append(kind)
        varint(rec, zz(v[0])); varint(rec, zz(v[1]))
        varint(rec, zz(fp[0] - v[0])); varint(rec, zz(fp[1] - v[1]))
        varint(rec, zz(tn[0] - v[0])); varint(rec, zz(tn[1] - v[1]))
        c = cellof(v[0] / 1e6, v[1] / 1e6)
        rests.setdefault(c, []).append(bytes(rec))
        nr += 1
    db = sqlite3.connect(out)
    db.executescript('drop table if exists meta; drop table if exists cells; drop table if exists rest; drop table if exists names;'
                     'create table meta(k text primary key, v text); create table cells(cx int, cy int, l int, d blob, primary key(cx,cy,l));'
                     'create table rest(cx int, cy int, d blob, primary key(cx,cy)); create table names(k text, n text, ne text, na text, t int, lat real, lon real, c text);')
    for (lvl, cx, cy), pcs in p2.buckets.items():
        db.execute('insert into cells values(?,?,?,?)', (cx, cy, lvl, encode_pieces(pcs)))
    for (cx, cy), recs in rests.items():
        body = bytearray()
        varint(body, len(recs))
        for r in recs:
            body += r
        db.execute('insert into rest values(?,?,?)', (cx, cy, zlib.compress(bytes(body), 6)))
    rows = p2.names + list(p2.streets.values())
    for (nm, ne, na, t, lat, lon, c) in rows:
        k = ''.join(ch for ch in unicodedata.normalize('NFD', (nm + ' ' + ne + ' ' + na).lower()) if unicodedata.category(ch) != 'Mn').strip()
        db.execute('insert into names values(?,?,?,?,?,?,?,?)', (k, nm, ne, na, t, round(lat, 6), round(lon, 6), c))
    db.execute('create index names_k on names(t)')
    if auto:
        xs = []; ys = []
        for (lvl, cx, cy) in p2.buckets:
            xs.append(cx); ys.append(cy)
        w, e = str(round(min(xs) * CELL, 3)), str(round((max(xs) + 1) * CELL, 3))
        s, n = str(round(min(ys) * CELL, 3)), str(round((max(ys) + 1) * CELL, 3))
    meta = {'id': pid, 'name': pname, 'w': w, 's': s, 'e': e, 'n': n, 'cell': str(CELL), 'version': '1',
            'built': time.strftime('%Y-%m-%d'), 'pieces': str(p2.pieces), 'restrictions': str(nr), 'names': str(len(rows))}
    for k, v in meta.items():
        db.execute('insert into meta values(?,?)', (k, v))
    db.commit()
    db.execute('vacuum')
    db.close()
    print('done', len(rows), 'names', nr, 'restrictions', round(time.time() - t0), 's', flush=True)


if __name__ == '__main__':
    main()
