#!/usr/bin/env python3
# Copyright Dzakri Phalosa Nugroho. AGPL-3.0-only (fork modification; see LICENSING.md).
"""Tinydroid QA checks. Stdlib only.
Visual diff (PNG decode/encode, masks, threshold), hierarchy a11y,
log redaction scan, APK allowlist, discrepancy property parse.
"""
import argparse, json, re, struct, subprocess, sys, zlib
from pathlib import Path
import xml.etree.ElementTree as ET

# ---------- PNG (8-bit, color types 0/2/4/6, non-interlaced) ----------
def png_read(path):
    d = Path(path).read_bytes()
    assert d[:8] == b'\x89PNG\r\n\x1a\n', 'not png'
    pos, idat, w, h, ct = 8, b'', 0, 0, 6
    while pos < len(d):
        ln, typ = struct.unpack('>I4s', d[pos:pos+8]); chunk = d[pos+8:pos+8+ln]; pos += 12 + ln
        if typ == b'IHDR':
            w, h, bd, ct, _, _, inter = struct.unpack('>IIBBBBB', chunk)
            assert bd == 8 and inter == 0, f'unsupported png bd={bd} interlace={inter}'
        elif typ == b'IDAT':
            idat += chunk
        elif typ == b'IEND':
            break
    ch = {0: 1, 2: 3, 4: 2, 6: 4}[ct]
    raw, stride = zlib.decompress(idat), w * ch
    out = bytearray(h * stride); prev = bytearray(stride); p = 0
    for y in range(h):
        f, line = raw[p], bytearray(raw[p+1:p+1+stride]); p += 1 + stride
        for i in range(stride):
            a = line[i-ch] if i >= ch else 0
            b = prev[i]
            c = prev[i-ch] if i >= ch else 0
            if f == 1: line[i] = (line[i] + a) & 255
            elif f == 2: line[i] = (line[i] + b) & 255
            elif f == 3: line[i] = (line[i] + (a + b) // 2) & 255
            elif f == 4:
                pa, pb, pc = abs(b-c), abs(a-c), abs(a+b-2*c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 255
        out[y*stride:(y+1)*stride] = line; prev = line
    return w, h, ch, bytes(out)

def png_write(path, w, h, ch, px):
    ct = {1: 0, 3: 2, 4: 6}[ch]; stride = w * ch
    raw = b''.join(b'\x00' + px[y*stride:(y+1)*stride] for y in range(h))
    def chunk(typ, data):
        c = typ + data
        return struct.pack('>I', len(data)) + c + struct.pack('>I', zlib.crc32(c) & 0xffffffff)
    Path(path).write_bytes(b'\x89PNG\r\n\x1a\n'
        + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, ct, 0, 0, 0))
        + chunk(b'IDAT', zlib.compress(raw, 6)) + chunk(b'IEND', b''))

def visual_diff(base, cur, masks=(), tol=16, diff_out=None):
    """masks: list of [x1,y1,x2,y2] ignored rectangles (dynamic content)."""
    w1, h1, c1, p1 = png_read(base); w2, h2, c2, p2 = png_read(cur)
    if (w1, h1) != (w2, h2):
        return {'same_size': False, 'baseline': [w1, h1], 'current': [w2, h2], 'changed_pct': 100.0}
    def rgb(p, c, i):
        o = i * c
        if c == 1: return (p[o], p[o], p[o], 255)
        if c == 2: return (p[o], p[o], p[o], p[o+1])
        if c == 3: return (p[o], p[o+1], p[o+2], 255)
        return (p[o], p[o+1], p[o+2], p[o+3])
    changed = total = 0; bbox = None; diff = bytearray(w1*h1*3)
    for y in range(h1):
        if not masks and p1[y*w1*c1:(y+1)*w1*c1] == p2[y*w1*c2:(y+1)*w1*c2] and c1 == c2:
            total += w1
            for x in range(w1):
                a = rgb(p1, c1, y*w1+x); g = (a[0]+a[1]+a[2]) // 6
                o = (y*w1+x) * 3; diff[o:o+3] = bytes((g, g, g))
            continue
        for x in range(w1):
            if any(m[0] <= x < m[2] and m[1] <= y < m[3] for m in masks):
                continue
            total += 1; i = y*w1 + x
            a, b = rgb(p1, c1, i), rgb(p2, c2, i)
            d = max(abs(a[k]-b[k]) for k in range(4))
            o = i * 3
            if d > tol:
                changed += 1; diff[o:o+3] = b'\xff\x00\x00'
                bbox = [x, y, x, y] if bbox is None else [min(bbox[0], x), min(bbox[1], y), max(bbox[2], x), max(bbox[3], y)]
            else:
                g = (a[0]+a[1]+a[2]) // 6
                diff[o:o+3] = bytes((g, g, g))
    if diff_out:
        png_write(diff_out, w1, h1, 3, bytes(diff))
    return {'same_size': True, 'size': [w1, h1], 'changed_px': changed, 'compared_px': total,
            'changed_pct': round(100.0*changed/total, 4) if total else 100.0, 'bbox': bbox, 'tol': tol, 'masks': list(masks)}

# ---------- Accessibility from hierarchy ----------
def a11y(xml_text, min_target_px=96):
    """min_target_px: 48dp at density 2.0 (720px-wide Tinydroid surface ~xhdpi).
    Report px honestly; density is a stated assumption, not measured dp."""
    root = ET.fromstring(xml_text)
    issues, stats = [], {'nodes': 0, 'clickable': 0, 'text_nodes': 0}
    seen_desc = {}
    for n in root.iter('node'):
        a = n.attrib; stats['nodes'] += 1
        text, desc = a.get('text', '').strip(), a.get('content-desc', '').strip()
        if text: stats['text_nodes'] += 1
        m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', a.get('bounds', ''))
        w = h = 0
        if m:
            x1, y1, x2, y2 = map(int, m.groups()); w, h = x2-x1, y2-y1
        if a.get('clickable') == 'true' and a.get('enabled', 'true') == 'true' and w > 0:
            stats['clickable'] += 1
            # Compose: label usually lives in a descendant node, not the clickable parent
            if not text and not desc:
                text = next((k.attrib.get('text', '').strip() or k.attrib.get('content-desc', '').strip()
                             for k in n.iter('node') if k is not n
                             and (k.attrib.get('text', '').strip() or k.attrib.get('content-desc', '').strip())), '')
            if not text and not desc:
                issues.append({'type': 'clickable_no_label', 'severity': 'high', 'class': a.get('class'), 'bounds': a.get('bounds')})
            if w < min_target_px or h < min_target_px:
                issues.append({'type': 'small_touch_target', 'severity': 'medium', 'label': text or desc, 'w_px': w, 'h_px': h,
                               'min_px': min_target_px, 'bounds': a.get('bounds')})
        if desc:
            if desc in seen_desc and a.get('clickable') == 'true':
                issues.append({'type': 'duplicate_clickable_desc', 'severity': 'low', 'desc': desc})
            seen_desc[desc] = seen_desc.get(desc, 0) + 1
    return {'stats': stats, 'issues': issues,
            'note': 'Hierarchy only; contrast/FLAG_SECURE not capturable this way.'}

# ---------- Redaction scan ----------
SECRET_RES = [
    ('email', re.compile(r'[\w.+-]+@[\w-]+\.[\w.]+')),
    ('bearer', re.compile(r'(?i)bearer\s+[A-Za-z0-9._-]{12,}')),
    ('jwt', re.compile(r'eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{6,}')),
    ('api_keyish', re.compile(r'(?i)(api[_-]?key|secret|password|token)\s*[:=]\s*\S{8,}')),
    ('google_oauth', re.compile(r'\d{6,}-[a-z0-9]{20,}\.apps\.googleusercontent\.com')),
]
def redact_scan(root):
    hits = []
    for f in sorted(Path(root).rglob('*')):
        if not f.is_file() or f.suffix.lower() in ('.png', '.apk', '.dex', '.xz'):
            continue
        try: text = f.read_text('utf-8', 'replace')
        except OSError: continue
        for name, rx in SECRET_RES:
            for m in rx.finditer(text):
                hits.append({'file': str(f), 'kind': name, 'match_redacted': m.group(0)[:4] + '***'})
    return hits

# ---------- APK allowlist ----------
def apk_package(apk, aapt2):
    r = subprocess.run([aapt2, 'dump', 'badging', apk], capture_output=True, text=True, timeout=60)
    m = re.search(r"package: name='([^']+)' versionCode='([^']*)' versionName='([^']*)'", r.stdout)
    deb = 'application-debuggable' in r.stdout
    return {'package': m.group(1) if m else None, 'version': m.group(3) if m else None, 'debuggable': deb}

def allowlist_check(apk, aapt2, allow):
    info = apk_package(apk, aapt2)
    ok = info['package'] in allow.get('packages', []) and (info['debuggable'] or allow.get('allow_release'))
    return {'apk': apk, **info, 'allowed': bool(ok),
            'reason': 'allowlisted' if ok else 'package not allowlisted or non-debuggable without allow_release'}

# ---------- Discrepancy ----------
WANT_PROPS = ['ro.build.version.sdk', 'ro.build.version.release', 'ro.product.model',
              'ro.product.cpu.abilist', 'ro.product.cpu.abi', 'ro.build.fingerprint',
              'ro.build.type', 'ro.debuggable', 'persist.sys.timezone']
def discrepancy(getprop_text):
    props = dict(re.findall(r'\[([^\]]+)\]: \[([^\]]*)\]', getprop_text))
    return {k: props.get(k) for k in WANT_PROPS}

def main():
    ap = argparse.ArgumentParser(); sub = ap.add_subparsers(dest='cmd', required=True)
    d = sub.add_parser('diff'); d.add_argument('baseline'); d.add_argument('current')
    d.add_argument('--mask', action='append', default=[], help='x1,y1,x2,y2')
    d.add_argument('--tol', type=int, default=16); d.add_argument('--diff-out')
    d.add_argument('--max-pct', type=float, default=0.5)
    a = sub.add_parser('a11y'); a.add_argument('hierarchy')
    r = sub.add_parser('redact-scan'); r.add_argument('root')
    al = sub.add_parser('allowlist'); al.add_argument('apk'); al.add_argument('--aapt2', required=True)
    al.add_argument('--allow', required=True, help='allowlist json')
    dp = sub.add_parser('discrepancy'); dp.add_argument('getprop_file')
    args = ap.parse_args()
    if args.cmd == 'diff':
        masks = [[int(v) for v in m.split(',')] for m in args.mask]
        res = visual_diff(args.baseline, args.current, masks, args.tol, args.diff_out)
        res['pass'] = res['changed_pct'] <= args.max_pct; res['max_pct'] = args.max_pct
        print(json.dumps(res, indent=1)); return 0 if res['pass'] else 1
    if args.cmd == 'a11y':
        print(json.dumps(a11y(Path(args.hierarchy).read_text()), indent=1)); return 0
    if args.cmd == 'redact-scan':
        hits = redact_scan(args.root)
        print(json.dumps({'hits': hits, 'clean': not hits}, indent=1)); return 0 if not hits else 1
    if args.cmd == 'allowlist':
        res = allowlist_check(args.apk, args.aapt2, json.loads(Path(args.allow).read_text()))
        print(json.dumps(res, indent=1)); return 0 if res['allowed'] else 1
    if args.cmd == 'discrepancy':
        print(json.dumps(discrepancy(Path(args.getprop_file).read_text()), indent=1)); return 0

if __name__ == '__main__':
    sys.exit(main())
