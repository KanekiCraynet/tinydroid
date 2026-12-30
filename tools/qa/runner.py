#!/usr/bin/env python3
# Copyright Dzakri Phalosa Nugroho. AGPL-3.0-only (fork modification; see LICENSING.md).
"""Tinydroid agentic QA runner. Stdlib only.
Runs on InstaBox: starts pinned Tinydroid localhost-only, drives own debug APK
via adb pinned -s localhost:5555, hierarchy-selector steps, evidence bundle.
Scenarios: JSON (no PyYAML on InstaBox; authoring format documented in README).
"""
import argparse, hashlib, json, os, re, subprocess, sys, time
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
    adb('shell', 'uiautomator', 'dump', '/sdcard/window_dump.xml', timeout=30)
    _, out, _ = adb('shell', 'cat', '/sdcard/window_dump.xml', timeout=30)
    return out

def nodes(xml):
    try:
        root = ET.fromstring(xml)
    except ET.ParseError:
        return []
    return [n.attrib for n in root.iter('node')]

def find(xml, text=None, desc=None, contains=False, resource_id=None, regex=False):
    for a in nodes(xml):
        for key, want in (('text', text), ('content-desc', desc), ('resource-id', resource_id)):
            if want is None:
                continue
            got = a.get(key, '')
            hit = bool(re.search(want, got)) if regex else ((want in got) if contains else (got == want))
            if hit:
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
    _, data, _ = adb('exec-out', 'screencap', '-p', timeout=30, binary=True)
    Path(path).write_bytes(data)
    return len(data)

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
        adb('shell', 'pm', 'clear', sc['package'], timeout=30)
        steps_out.append({'step': 'clear_state', 'action': 'clear_state', 'passed': True,
                          'detail': sc['package'], 'sec': 0})
    for i, step in enumerate(sc['steps']):
        action = step['action']
        t0, detail, passed = time.time(), '', True
        try:
            if action in ('wait_for', 'assert_text'):
                hit, _ = wait_for(timeout=step.get('timeout', 20), **sel(step))
                passed, detail = bool(hit), f"found={bool(hit)}"
            elif action == 'assert_absent':
                xml = hierarchy()
                passed = find(xml, **sel(step)) is None
                detail = f"absent={passed}"
            elif action == 'tap':
                hit, _ = wait_for(timeout=step.get('timeout', 20), **sel(step))
                if not hit:
                    passed, detail = False, 'selector not found'
                else:
                    adb('shell', 'input', 'tap', str(hit[0]), str(hit[1]))
                    detail = f"tapped {hit[0]},{hit[1]}"
                    time.sleep(step.get('settle', 2))
            elif action == 'back':
                adb('shell', 'input', 'keyevent', '4'); time.sleep(step.get('settle', 2))
            elif action == 'swipe_up':
                adb('shell', 'input', 'swipe', '540', '1600', '540', '600', '300'); time.sleep(step.get('settle', 2))
            elif action == 'input_text':
                adb('shell', 'input', 'text', step['text'].replace(' ', '%s')); time.sleep(step.get('settle', 2))
            elif action == 'sleep':
                time.sleep(step.get('seconds', 2)); detail = 'explicit sleep (flagged)'
            elif action == 'run_flow':
                sub, sub_path = load_flow(Path(base_dir) / step['flow'], list(stack))
                sub_res = run_scenario(sub, evdir / ('flow-' + sub['name']), str(Path(sub_path).parent),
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
        except Exception as e:
            a11y_res = {'error': str(e)}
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
    ADB = a.adb
    ev = Path(a.evidence); ev.mkdir(parents=True, exist_ok=True)
    apk_hash = hashlib.sha256(Path(a.apk).read_bytes()).hexdigest()
    cmd = [a.tinydroid, '--serve', str(a.serve_port), '--adb', '5555']
    if a.net:
        cmd.append('--net')
    cmd.append(a.apk)
    log = open(ev / 'tinydroid.log', 'w')
    proc = subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT, cwd=str(Path(a.tinydroid).resolve().parent))
    results = []
    try:
        deadline = time.time() + 60
        while time.time() < deadline:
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
            r = run_scenario(sc, ev / sc['name'], str(Path(a.scenarios)), (), a.a11y_strict)
            print(sc['name'], 'PASS' if r['passed'] else 'FAIL', flush=True)
            results.append(r)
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
               'coverage_boundary': 'Tinydroid arm64 debug only; armeabi-v7a, Google Sign-In, VoxNexus perf, final acceptance = Galaxy A10s.'}
    (ev / 'summary.json').write_text(json.dumps(summary, indent=1))
    rows = ''.join(f"<tr><td>{r['scenario']}</td><td>{'PASS' if r['passed'] else 'FAIL'}</td>"
                   f"<td><a href='{r['scenario']}/final.png'>screenshot</a></td></tr>" for r in results)
    (ev / 'summary.html').write_text(
        f"<h1>Tinydroid QA batch</h1><p>{summary['passed']}/{summary['total']} passed. "
        f"APK sha256 {apk_hash}. Net {'on' if a.net else 'off'}.</p>"
        f"<p>{summary['coverage_boundary']}</p><table>{rows}</table>")
    print(f"BATCH {summary['passed']}/{summary['total']}")
    return 0 if summary['passed'] == summary['total'] and results and not redact_hits else 1

if __name__ == '__main__':
    sys.exit(main())
