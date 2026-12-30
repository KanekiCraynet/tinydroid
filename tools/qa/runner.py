#!/usr/bin/env python3
# Copyright Dzakri Phalosa Nugroho. AGPL-3.0-only (fork modification; see LICENSING.md).
"""Tinydroid agentic QA runner. Stdlib only.
Runs on InstaBox: starts pinned Tinydroid localhost-only, drives own debug APK
via adb pinned -s localhost:5555, hierarchy-selector steps, evidence bundle.
Scenarios: JSON (no PyYAML on InstaBox; authoring format documented in README).
"""
import argparse, hashlib, html, json, os, re, shlex, subprocess, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import checks as qa_checks
import xml.etree.ElementTree as ET
from pathlib import Path

ADB = None  # set in main

def sh(cmd, timeout=60, binary=False):
    r = subprocess.run(cmd, capture_output=True, timeout=timeout)
    return r.returncode, (r.stdout if binary else r.stdout.decode('utf-8', 'replace')), r.stderr.decode('utf-8', 'replace')

def adb(*args, timeout=60, binary=False):
    return sh([ADB, '-s', 'localhost:5555', *args], timeout, binary)

def hierarchy():
    adb('shell', 'rm', '-f', '/sdcard/window_dump.xml', timeout=30)
    rc, _, err = adb('shell', 'uiautomator', 'dump', '/sdcard/window_dump.xml', timeout=30)
    if rc != 0:
        raise RuntimeError(f'uiautomator dump failed rc={rc}: {err.strip()}')
    rc, out, err = adb('shell', 'cat', '/sdcard/window_dump.xml', timeout=30)
    if rc != 0 or '<hierarchy' not in out:
        raise RuntimeError(f'hierarchy read failed rc={rc}: {err.strip()}')
    return out

def nodes(xml):
    try:
        root = ET.fromstring(xml)
    except ET.ParseError:
        return []
    return [n.attrib for n in root.iter('node')]

def find(xml, text=None, desc=None, contains=False, resource_id=None, regex=False):
    wanted = [(k, v) for k, v in (('resource-id', resource_id), ('content-desc', desc), ('text', text)) if v is not None]
    if not wanted:
        return None
    for a in nodes(xml):
        def hit(key, want):
            got = a.get(key, '')
            return bool(re.search(want, got)) if regex else ((want in got) if contains else (got == want))
        if all(hit(k, v) for k, v in wanted):
            m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', a.get('bounds', ''))
            if m:
                x1, y1, x2, y2 = map(int, m.groups())
                return (x1 + x2) // 2, (y1 + y2) // 2, a
    return None

def wait_for(text=None, desc=None, contains=False, timeout=20, resource_id=None, regex=False):
    deadline = time.time() + timeout
    xml = ''
    while time.time() < deadline:
        xml = hierarchy()
        hit = find(xml, text, desc, contains, resource_id, regex)
        if hit:
            return hit, xml
        time.sleep(1)
    return None, xml

def screenshot(path):
    rc, data, err = adb('exec-out', 'screencap', '-p', timeout=30, binary=True)
    if rc != 0 or not data.startswith(b'\x89PNG'):
        raise RuntimeError(f'screencap failed rc={rc} bytes={len(data)}: {err.strip()}')
    Path(path).write_bytes(data)
    return len(data)

def safe_name(name):
    if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._-]*', name or '') or '..' in name:
        raise ValueError(f'unsafe scenario name: {name!r}')
    return name

def sel(step):
    return dict(text=step.get('text'), desc=step.get('desc'), contains=step.get('contains', False),
                resource_id=step.get('resource_id'), regex=step.get('regex', False))

def load_flow(path, stack):
    path = str(Path(path).resolve())
    if path in stack:
        raise ValueError('run_flow cycle: ' + ' -> '.join(stack + [path]))
    if len(stack) >= 3:
        raise ValueError('run_flow depth limit 3 exceeded')
    return json.loads(Path(path).read_text()), path

def run_scenario(sc, evdir, base_dir='.', stack=(), a11y_strict=False):
    evdir.mkdir(parents=True, exist_ok=True)
    steps_out, ok = [], True
    if sc.get('clear_state') and sc.get('package'):
        rc, out, err = adb('shell', 'pm', 'clear', sc['package'], timeout=30)
        cleared = rc == 0 and 'Success' in out
        steps_out.append({'step': 'clear_state', 'action': 'clear_state', 'passed': cleared,
                          'detail': sc['package'] if cleared else f'pm clear rc={rc}: {(out + err).strip()}', 'sec': 0})
        if not cleared:
            ok = False
    for i, step in enumerate(sc['steps'] if ok else []):
        action = step['action']
        t0, detail, passed = time.time(), '', True
        try:
            if action in ('wait_for', 'assert_text'):
                hit, _ = wait_for(timeout=step.get('timeout', 20), **sel(step))
                passed, detail = bool(hit), f"found={bool(hit)}"
            elif action == 'assert_absent':
                xml = hierarchy()
                if not nodes(xml):
                    raise RuntimeError('empty hierarchy: absence cannot be proven')
                passed = find(xml, **sel(step)) is None
                detail = f"absent={passed}"
            elif action == 'tap':
                hit, _ = wait_for(timeout=step.get('timeout', 20), **sel(step))
                if not hit:
                    passed, detail = False, 'selector not found'
                else:
                    rc, _, err = adb('shell', 'input', 'tap', str(hit[0]), str(hit[1]))
                    passed = rc == 0
                    detail = f"tapped {hit[0]},{hit[1]}" if rc == 0 else f'tap rc={rc}: {err.strip()}'
                    time.sleep(step.get('settle', 2))
            elif action == 'back':
                rc, _, err = adb('shell', 'input', 'keyevent', '4'); passed = rc == 0; detail = '' if rc == 0 else f'back rc={rc}: {err.strip()}'; time.sleep(step.get('settle', 2))
            elif action == 'swipe_up':
                rc, _, err = adb('shell', 'input', 'swipe', '540', '1600', '540', '600', '300'); passed = rc == 0; detail = '' if rc == 0 else f'swipe rc={rc}: {err.strip()}'; time.sleep(step.get('settle', 2))
            elif action == 'input_text':
                rc, _, err = adb('shell', 'input', 'text', shlex.quote(step['text'].replace(' ', '%s'))); passed = rc == 0; detail = '' if rc == 0 else f'input rc={rc}: {err.strip()}'; time.sleep(step.get('settle', 2))
            elif action == 'sleep':
                time.sleep(step.get('seconds', 2)); detail = 'explicit sleep (flagged)'
            elif action == 'run_flow':
                sub, sub_path = load_flow(Path(base_dir) / step['flow'], list(stack))
                sub_res = run_scenario(sub, evdir / ('flow-' + safe_name(sub['name'])), str(Path(sub_path).parent),
                                       tuple(stack) + (sub_path,), a11y_strict)
                passed, detail = sub_res['passed'], 'flow=' + sub['name']
            elif action == 'screenshot':
                detail = 'bytes=%d' % screenshot(evdir / ('step%d.png' % i))
            else:
                passed, detail = False, f'unknown action {action}'
        except Exception as e:
            passed, detail = False, f'{type(e).__name__}: {e}'
        steps_out.append({'step': i, 'action': action, 'passed': passed,
                          'detail': detail, 'sec': round(time.time() - t0, 2)})
        if not passed:
            ok = False
            break
    # evidence always
    a11y_res = None
    try:
        if not ok:
            screenshot(evdir / 'failure.png')
        screenshot(evdir / 'final.png')
        xml = hierarchy(); (evdir / 'hierarchy.xml').write_text(xml)
        try:
            a11y_res = qa_checks.a11y(xml)
            (evdir / 'a11y.json').write_text(json.dumps(a11y_res, indent=1))
            if a11y_strict and a11y_res['issues']:
                ok = False
                screenshot(evdir / 'failure.png')
        except Exception as e:
            a11y_res = {'error': str(e)}
            if a11y_strict:
                ok = False
        _, log, _ = adb('logcat', '-d', '-t', '300', timeout=30)
        (evdir / 'logcat.txt').write_text(log)
    except Exception as e:
        steps_out.append({'step': 'evidence', 'passed': False, 'detail': str(e)})
        ok = False
    result = {'scenario': sc['name'], 'passed': ok, 'steps': steps_out, 'a11y_issues': len(a11y_res.get('issues', [])) if a11y_res else None}
    (evdir / 'result.json').write_text(json.dumps(result, indent=1))
    return result

def main():
    global ADB
    ap = argparse.ArgumentParser()
    ap.add_argument('--tinydroid', required=True)
    ap.add_argument('--apk', required=True)
    ap.add_argument('--adb', required=True)
    ap.add_argument('--scenarios', required=True)
    ap.add_argument('--evidence', required=True)
    ap.add_argument('--net', action='store_true')
    ap.add_argument('--serve-port', type=int, default=18080)
    ap.add_argument('--a11y-strict', action='store_true')
    ap.add_argument('--tinydroid-commit', default='unknown')
    a = ap.parse_args()
    ADB = str(Path(a.adb).resolve()) if '/' in a.adb else a.adb
    a.tinydroid = str(Path(a.tinydroid).resolve()); a.apk = str(Path(a.apk).resolve())
    a.scenarios = str(Path(a.scenarios).resolve()); a.evidence = str(Path(a.evidence).resolve())
    ev = Path(a.evidence); ev.mkdir(parents=True, exist_ok=True)
    apk_hash = hashlib.sha256(Path(a.apk).read_bytes()).hexdigest()
    cmd = [a.tinydroid, '--serve', str(a.serve_port), '--adb', '5555']
    if a.net:
        cmd.append('--net')
    cmd.append(a.apk)
    log = open(ev / 'tinydroid.log', 'w')
    proc = subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT, cwd=str(Path(a.tinydroid).resolve().parent))
    results = []
    startup_error = None
    sh([ADB, 'disconnect', 'localhost:5555'], timeout=10)
    try:
        deadline = time.time() + 60
        while time.time() < deadline:
            if proc.poll() is not None:
                raise RuntimeError(f'tinydroid exited rc={proc.returncode} before adb ready')
            sh([ADB, 'connect', 'localhost:5555'], timeout=10)
            rc, out, _ = adb('shell', 'echo', 'ready', timeout=10)
            if rc == 0 and 'ready' in out:
                break
            time.sleep(2)
        else:
            raise RuntimeError('adb never ready')
        time.sleep(5)  # first frame settle
        for f in sorted(Path(a.scenarios).glob('*.json')):
            sc = json.loads(f.read_text())
            r = run_scenario(sc, ev / safe_name(sc['name']), str(Path(a.scenarios)), (), a.a11y_strict)
            print(sc['name'], 'PASS' if r['passed'] else 'FAIL', flush=True)
            results.append(r)
    except Exception as e:
        startup_error = f'{type(e).__name__}: {e}'
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=10)
        except subprocess.TimeoutExpired:
            proc.kill()
    redact_hits = qa_checks.redact_scan(ev)
    scenario_hashes = {f.name: hashlib.sha256(f.read_bytes()).hexdigest()
                       for f in sorted(Path(a.scenarios).glob('*.json'))}
    summary = {'apk': a.apk, 'apk_sha256': apk_hash, 'net': a.net,
               'tinydroid_commit': a.tinydroid_commit, 'scenario_sha256': scenario_hashes,
               'redact_hits': len(redact_hits),
               'passed': sum(r['passed'] for r in results), 'total': len(results),
               'results': results,
               'coverage_boundary': 'Tinydroid arm64 debug build only; other ABIs, sign-in flows, performance and final acceptance need a real device.', 'startup_error': startup_error}
    (ev / 'summary.json').write_text(json.dumps(summary, indent=1))
    rows = ''.join(f"<tr><td>{html.escape(r['scenario'])}</td><td>{'PASS' if r['passed'] else 'FAIL'}</td>"
                   f"<td><a href='{html.escape(r['scenario'], quote=True)}/final.png'>screenshot</a></td></tr>" for r in results)
    (ev / 'summary.html').write_text(
        f"<h1>Tinydroid QA batch</h1><p>{summary['passed']}/{summary['total']} passed. "
        f"APK sha256 {apk_hash}. Net {'on' if a.net else 'off'}.</p>"
        f"<p>{summary['coverage_boundary']}</p><table>{rows}</table>")
    print(f"BATCH {summary['passed']}/{summary['total']}")
    return 0 if summary['passed'] == summary['total'] and results and not redact_hits and not startup_error else 1

if __name__ == '__main__':
    sys.exit(main())
