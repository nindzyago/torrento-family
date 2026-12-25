"""Torrento Family brand: the ring of 12 pieces (9 done) of the Torrento apps with a house with a heart, in lilac.

Writes art/brand/*.svg and the vector drawables of the app, all text as outlines. Needs nothing but Python 3:
a small reader of variable TrueType fonts stands in for fontTools. The font is Space Grotesk (OFL 1.1), not kept here:
  python3 art/brand/generate.py . path/to/SpaceGrotesk-Variable.ttf
The banner has to be a PNG for some launchers. Render torrento-family-banner.svg at 320x180, 480x270 and 640x360 into
app/src/main/res/drawable-{xhdpi,xxhdpi,xxxhdpi}/banner.png, for example with a headless Chrome.
"""
import math
import os
import struct
import sys

BG, FG, DIM, DIM_LIGHT, LILAC = '#0B0C10', '#F2F3F5', '#2A2E38', '#C9CDD4', '#C29BFF'
LILAC_LIGHT = '#8347CF'  # on white the light lilac would be unreadable
NAME = 'Torrento Family'
HOUSE = ('M-2.6 -17.4Q0 -19.4 2.6 -17.4L16.2 -6.9Q18 -5.5 18 -3.2V13.5Q18 17 14.5 17H-14.5Q-18 17 -18 13.5V-3.2'
         'Q-18 -5.5 -16.2 -6.9ZM0 11.37L7.04 4.33A4.98 4.98 0 0 0 0 -2.71A4.98 4.98 0 0 0 -7.04 4.33Z')


def round_half_up(v):
    return math.floor(v + 0.5)


class Font:
    """Outlines of a variable TrueType font with one axis (weight): cmap 4, simple glyphs, gvar, avar."""

    def __init__(self, path, weight):
        self.d = d = open(path, 'rb').read()
        self.t = {}
        for i in range(self.u16(4)):
            tag, _, off, _ = struct.unpack('>4sIII', d[12 + 16 * i:28 + 16 * i])
            self.t[tag.decode()] = off
        self.upm = self.u16(self.t['head'] + 18)
        self.long_loca = self.u16(self.t['head'] + 50)
        self.metrics = self.u16(self.t['hhea'] + 34)
        self.coord = self.normalize(weight)
        self.cmap = self.read_cmap()

    def u16(self, o): return struct.unpack_from('>H', self.d, o)[0]
    def i16(self, o): return struct.unpack_from('>h', self.d, o)[0]
    def u32(self, o): return struct.unpack_from('>I', self.d, o)[0]

    def normalize(self, weight):
        o = self.t['fvar'] + self.u16(self.t['fvar'] + 4)
        lo, mid, hi = (struct.unpack_from('>i', self.d, o + 4 + 4 * i)[0] / 65536 for i in range(3))
        v = (weight - mid) / (hi - mid) if weight >= mid else (weight - mid) / (mid - lo)
        if 'avar' in self.t:
            a = self.t['avar']
            pairs = [(self.i16(a + 10 + 4 * i) / 16384, self.i16(a + 12 + 4 * i) / 16384) for i in range(self.u16(a + 8))]
            for (x0, y0), (x1, y1) in zip(pairs, pairs[1:]):
                if x0 <= v <= x1:
                    v = y0 + (y1 - y0) * (v - x0) / (x1 - x0)
                    break
        return round_half_up(v * 16384) / 16384

    def read_cmap(self):
        base = self.t['cmap']
        for i in range(self.u16(base + 2)):
            o = base + self.u32(base + 8 + 8 * i)
            if self.u16(o) != 4:
                continue
            n = self.u16(o + 6) // 2
            end, start, delta, rng = o + 14, o + 16 + 2 * n, o + 16 + 4 * n, o + 16 + 6 * n
            out = {}
            for s in range(n):
                for c in range(self.u16(start + 2 * s), self.u16(end + 2 * s) + 1):
                    r = self.u16(rng + 2 * s)
                    g = c if r == 0 else self.u16(rng + 2 * s + r + 2 * (c - self.u16(start + 2 * s)))
                    if g and c != 0xFFFF:
                        out[c] = (g + self.u16(delta + 2 * s)) & 0xFFFF
            return out
        raise ValueError('no cmap of format 4')

    def glyph(self, char):
        """Contours [[(x, y, on curve)]] in font units and the advance width."""
        return self.glyph_by_id(self.cmap[ord(char)])

    def glyph_by_id(self, gid):
        loca, glyf = self.t['loca'], self.t['glyf']
        at = (lambda i: self.u32(loca + 4 * i)) if self.long_loca else (lambda i: 2 * self.u16(loca + 2 * i))
        o = glyf + at(gid)
        advance = self.u16(self.t['hmtx'] + 4 * min(gid, self.metrics - 1))
        count = self.i16(o)
        if count < 0:
            return self.composite(gid, o + 10, advance)
        ends = [self.u16(o + 10 + 2 * i) for i in range(count)]
        p = o + 10 + 2 * count
        p += 2 + self.u16(p)
        total = ends[-1] + 1
        flags = []
        while len(flags) < total:
            f = self.d[p]; p += 1
            flags.append(f)
            if f & 8:
                flags += [f] * self.d[p]; p += 1
        axes = []
        for short, same in ((2, 16), (4, 32)):
            v, out = 0, []
            for f in flags:
                if f & short:
                    v += self.d[p] if f & same else -self.d[p]; p += 1
                elif not f & same:
                    v += self.i16(p); p += 2
                out.append(v)
            axes.append(out)
        pts = list(zip(*axes)) + [(0, 0), (advance, 0), (0, 0), (0, 0)]
        dx, dy = self.deltas(gid, pts, ends)
        moved = [(round_half_up(x + a), round_half_up(y + b)) for (x, y), a, b in zip(pts, dx, dy)]
        contours, first = [], 0
        for e in ends:
            contours.append([(*moved[i], flags[i] & 1) for i in range(first, e + 1)])
            first = e + 1
        return contours, moved[total + 1][0] - moved[total][0]

    def composite(self, gid, p, advance):
        """Parts that are only shifted, which is all this font uses for its letters."""
        parts = []
        while True:
            flags, part = self.u16(p), self.u16(p + 2); p += 4
            if flags & (8 | 64 | 128) or not flags & 2:
                raise ValueError('scaled or anchored parts are not supported')
            parts.append((part, *(struct.unpack_from('>hh' if flags & 1 else '>bb', self.d, p)))); p += 4 if flags & 1 else 2
            if not flags & 32:
                break
        pts = [(x, y) for _, x, y in parts] + [(0, 0), (advance, 0), (0, 0), (0, 0)]
        dx, dy = self.deltas(gid, pts, None)
        out = []
        for i, (part, x, y) in enumerate(parts):
            sx, sy = round_half_up(x + dx[i]), round_half_up(y + dy[i])
            out += [[(a + sx, b + sy, on) for a, b, on in c] for c in self.glyph_by_id(part)[0]]
        n = len(parts)
        return out, round_half_up(pts[n + 1][0] + dx[n + 1]) - round_half_up(dx[n])

    def deltas(self, gid, pts, ends):
        g, n = self.t['gvar'], len(pts)
        dx, dy = [0.0] * n, [0.0] * n
        shared = g + self.u32(g + 8)
        long_offsets = self.u16(g + 14) & 1
        at = (lambda i: self.u32(g + 20 + 4 * i)) if long_offsets else (lambda i: 2 * self.u16(g + 20 + 2 * i))
        o = g + self.u32(g + 16) + at(gid)
        if at(gid + 1) == at(gid):
            return dx, dy
        count, data = self.u16(o), o + self.u16(o + 2)
        header = o + 4
        common = None
        if count & 0x8000:
            common, data = self.packed_points(data)
        for _ in range(count & 0x0FFF):
            size, index = self.u16(header), self.u16(header + 2); header += 4
            if index & 0x8000:
                peak = self.i16(header) / 16384; header += 2
            else:
                peak = self.i16(shared + 2 * (index & 0x0FFF)) / 16384
            lo, hi = min(peak, 0), max(peak, 0)
            if index & 0x4000:
                lo, hi = self.i16(header) / 16384, self.i16(header + 2) / 16384; header += 4
            scale = self.scalar(lo, peak, hi)
            p, data = data, data + size
            if not scale:
                continue
            chosen = common
            if index & 0x2000:
                chosen, p = self.packed_points(p)
            k = n if chosen is None else len(chosen)
            xs, p = self.packed_deltas(p, k)
            ys, p = self.packed_deltas(p, k)
            for values, total, axis in ((xs, dx, 0), (ys, dy, 1)):
                full = values if chosen is None else self.interpolate(dict(zip(chosen, values)), pts, ends, axis)
                for i in range(n):
                    total[i] += scale * full[i]
        return dx, dy

    def scalar(self, lo, peak, hi):
        v = self.coord
        if peak == 0 or v == peak:
            return 1.0
        if v <= lo or v >= hi:
            return 0.0
        return (v - lo) / (peak - lo) if v < peak else (hi - v) / (hi - peak)

    def packed_points(self, p):
        n = self.d[p]; p += 1
        if n & 128:
            n = (n & 127) << 8 | self.d[p]; p += 1
        if n == 0:
            return None, p
        out, v = [], 0
        while len(out) < n:
            c = self.d[p]; p += 1
            for _ in range((c & 127) + 1):
                if c & 128:
                    v += self.u16(p); p += 2
                else:
                    v += self.d[p]; p += 1
                out.append(v)
        return out, p

    def packed_deltas(self, p, n):
        out = []
        while len(out) < n:
            c = self.d[p]; p += 1
            for _ in range((c & 63) + 1):
                if c & 128:
                    out.append(0)
                elif c & 64:
                    out.append(self.i16(p)); p += 2
                else:
                    out.append(struct.unpack_from('>b', self.d, p)[0]); p += 1
        return out, p

    @staticmethod
    def interpolate(known, pts, ends, axis):
        """Points without an own delta follow their neighbours on the contour (the IUP rule of TrueType)."""
        full = [known.get(i, 0) for i in range(len(pts))]
        first = 0
        for e in ends or []:
            touched = [i for i in range(first, e + 1) if i in known]
            for a, b in zip(touched, touched[1:] + touched[:1]):
                i = a
                while touched:
                    i = first if i == e else i + 1
                    if i == b:
                        break
                    ca, cb, c = pts[a][axis], pts[b][axis], pts[i][axis]
                    da, db = known[a], known[b]
                    if ca == cb:
                        full[i] = da if da == db else 0
                    elif c <= min(ca, cb):
                        full[i] = da if ca < cb else db
                    elif c >= max(ca, cb):
                        full[i] = da if ca > cb else db
                    else:
                        full[i] = da + (db - da) * (c - ca) / (cb - ca)
            first = e + 1
        return full


def text_path(font, text, size, x, y, tracking=0.0):
    """Outline of a text with the baseline at (x, y); returns the path and the width."""
    k, out, cx = size / font.upm, [], x
    for char in text:
        contours, advance = font.glyph(char)
        at = lambda p: f'{cx + p[0] * k:.2f} {y - p[1] * k:.2f}'
        for c in contours:
            start = next(i for i, p in enumerate(c) if p[2])
            c = c[start:] + c[:start + 1]
            out.append('M' + at(c[0]))
            off = []
            for p in c[1:]:
                if not p[2]:
                    off.append(p)
                    continue
                if not off:
                    out.append('L' + at(p))
                for i, q in enumerate(off):
                    end = p if i == len(off) - 1 else ((q[0] + off[i + 1][0]) / 2, (q[1] + off[i + 1][1]) / 2)
                    out.append(f'Q{at(q)} {at(end)}')
                off = []
            out.append('Z')
        cx += advance * k + tracking
    return ''.join(out), cx - x - tracking


def ring(R=46, r=31, n=12, gap=4.5):
    """Paths of the pieces in a 100x100 box, clockwise from the top."""
    out = []
    for i in range(n):
        a0, a1 = (math.radians(v) for v in (i * 360 / n - 90 + gap / 2, (i + 1) * 360 / n - 90 - gap / 2))
        p = lambda rad, a: f'{50 + rad * math.cos(a):.2f} {50 + rad * math.sin(a):.2f}'
        out.append(f'M{p(R, a0)}A{R} {R} 0 0 1 {p(R, a1)}L{p(r, a1)}A{r} {r} 0 0 0 {p(r, a0)}Z')
    return out


def pieces():
    parts = ring()
    return ''.join(parts[:9]), ''.join(parts[9:])


def mark(light=False):
    done, rest = pieces()
    return (f'<path d="{done}" fill="{LILAC_LIGHT if light else LILAC}"/><path d="{rest}" fill="{DIM_LIGHT if light else DIM}"/>'
            f'<path transform="translate(50 50)" d="{HOUSE}" fill="{BG if light else FG}"/>')


def svg(w, h, body):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" width="{w}" height="{h}">'
            f'<title>{NAME}</title>{body}</svg>\n')


def words(bold, regular):
    """The wordmark next to a mark of 100x100: two paths and the full width."""
    size, gap = 56, 22
    y = 50 + size * 0.36
    first, w1 = text_path(bold, 'torrento', size, 100 + gap, y, -size * 0.01)
    x = 100 + gap + w1 + size * 0.26
    second, w2 = text_path(regular, 'family', size, x, y)
    return first, second, round(x + w2 + 2)


def lockup(w, light=False):
    first, second, width = w
    return svg(width, 100, mark(light) + f'<path d="{first}" fill="{BG if light else FG}"/>'
                                         f'<path d="{second}" fill="{LILAC_LIGHT if light else LILAC}"/>')


def banner(bold, regular):
    m, x0 = 92, 30
    y0 = (180 - m) / 2
    first, _ = text_path(bold, 'torrento', 40, x0 + m + 20, 86, -0.4)
    second, _ = text_path(regular, 'family', 32, x0 + m + 21, 120)
    return svg(320, 180,
               f'<defs><radialGradient id="g" cx=".22" cy=".5" r=".6"><stop offset="0" stop-color="{LILAC}" stop-opacity=".20"/>'
               f'<stop offset="1" stop-color="{LILAC}" stop-opacity="0"/></radialGradient></defs>'
               f'<rect width="320" height="180" fill="{BG}"/><rect width="320" height="180" fill="url(#g)"/>'
               f'<g transform="translate({x0} {y0}) scale({m / 100})">{mark()}</g>'
               f'<path d="{first}" fill="{FG}"/><path d="{second}" fill="{LILAC}"/>')


def vector(comment, dp, box, body):
    return ('<?xml version="1.0" encoding="utf-8"?>\n'
            f'<!-- {comment} Made by art/brand/generate.py. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            f'    android:width="{dp[0]:g}dp"\n    android:height="{dp[1]:g}dp"\n'
            f'    android:viewportWidth="{box[0]:g}"\n    android:viewportHeight="{box[1]:g}">\n{body}</vector>\n')


def vpath(d, color):
    return f'    <path\n        android:fillColor="{color}"\n        android:pathData="{d}" />\n'


def vmark(x=0.0, y=0.0, scale=1.0):
    done, rest = pieces()
    group = lambda tx, ty, s, body: (f'    <group\n        android:scaleX="{s:g}"\n        android:scaleY="{s:g}"\n'
                                     f'        android:translateX="{tx:g}"\n        android:translateY="{ty:g}">\n{body}    </group>\n')
    return (group(x, y, scale, vpath(done, LILAC) + vpath(rest, DIM)) +
            group(x + 50 * scale, y + 50 * scale, scale, vpath(HOUSE, FG)))


def main(root, font_path):
    bold, regular = Font(font_path, 700), Font(font_path, 400)
    w = words(bold, regular)
    art, res = os.path.join(root, 'art/brand'), os.path.join(root, 'app/src/main/res/drawable')
    icon = svg(512, 512, f'<rect width="512" height="512" rx="112" fill="{BG}"/><g transform="translate(56 56) scale(4)">{mark()}</g>')
    files = {
        f'{art}/torrento-family-mark.svg': svg(100, 100, mark()),
        f'{art}/torrento-family-mark-light.svg': svg(100, 100, mark(True)),
        f'{art}/torrento-family-icon.svg': icon,
        f'{art}/torrento-family-lockup.svg': lockup(w),
        f'{art}/torrento-family-lockup-light.svg': lockup(w, True),
        f'{art}/torrento-family-banner.svg': banner(bold, regular),
        f'{res}/logo_lockup.xml': vector('The sign and the name in one line.', (w[2] * 0.32, 32), (w[2], 100),
                                         vmark() + vpath(w[0], FG) + vpath(w[1], LILAC)),
        # the launcher may cut everything outside a circle of 66 of 108
        f'{res}/ic_launcher_foreground.xml': vector('The sign inside the safe zone of an adaptive icon.', (108, 108), (108, 108),
                                                    vmark(54 - 34, 54 - 34, 0.68)),
    }
    for name, text in files.items():
        with open(name, 'w') as f:
            f.write(text)
        print(name, len(text))


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
