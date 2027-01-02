# Agentic QA package

External tooling: an agent runs JSON scenarios against an app inside
tinydroid and gets an evidence bundle it can check. Stdlib Python only, zero
runtime footprint in the tinydroid binary.

## Run

```sh
python3 tools/qa/runner.py --tinydroid ./tinydroid --apk app.apk --adb adb \
  --allowlist allowlist.json --aapt2 aapt2 \
  --scenarios tools/qa/examples/literate --evidence out/run1
python3 -m unittest tools/qa/tests/test_qa.py
```

Tinydroid is started localhost-only (`--serve`, `--adb 5555`); network stays
off unless `--net` is passed. Own/trusted debug APKs only: the runner itself enforces the allowlist gate
(`--allowlist` + `--aapt2` are required) and refuses to start tinydroid for
an unlisted or non-debuggable package.
Never use real credentials in scenarios or evidence; the bundle is
redaction-scanned and the run fails if secret-shaped strings appear.

## Scenario format

| Field | Meaning |
|---|---|
| `name` | Scenario name, also its evidence folder |
| `package` | App package (needed for `clear_state`) |
| `clear_state` | Optional; `pm clear` before steps, recorded in evidence |
| `offline` | Optional; scenario refuses to run when `--net` is passed |
| `steps[]` | Ordered steps, see below |

Steps: `wait_for`, `assert_text`, `assert_absent`, `tap`, `back`, `swipe_up`,
`input_text`, `screenshot`, `assert_offline` (fails when the runner was
started with `--net`; a scenario may also set `"offline": true` to refuse
the whole scenario under `--net`), `sleep` (explicit, flagged in the
report; examples never use it), and
`run_flow` (`{"action":"run_flow","flow":"other.json"}`, depth limit 3, cycles
refused). Selectors: `resource_id` > `desc` > `text`; `contains` and `regex`
match modes; per-step `timeout`. Waits poll the hierarchy until the condition
holds — never fixed sleeps.

Examples: `examples/` holds three generic scenarios with a placeholder
package; `examples/literate/` is the app-specific set they were generalised
from, and `examples/literate-guest/` is the signed-out set (sign-in
cancel, validation, Google button offline, VoxNexus model absent).
Both Literate sets assume a fresh guest session on the Midnight
Library redesign with no age gate: scenario 09 asserts the adult-rated
spotlight title is visible on Beranda, then proves the scroll by the
hero button disappearing after one swipe (Koleksi Novel
only appears with saved progress/bookshelf state, so it is not a
fresh-guest anchor). The guest Google scenario expects the
unconfigured-build message, so run it against a debug APK built
without backend configuration, offline, with no real credentials.

## Evidence

Per run: `summary.json`/`summary.html` (pass count, APK SHA-256, tinydroid
commit, scenario hashes, redaction hits, coverage boundary). Per scenario:
`result.json` (per-step timings), `final.png`, `failure.png` on failure,
`hierarchy.xml`, `logcat.txt`, `a11y.json`.

Checks (`checks.py`): `diff` (visual diff with masks/tolerance, see
`baselines/README.md`), `a11y` (clickable without label, small touch targets,
duplicate descriptions; findings warn by default, `--a11y-strict` on the
runner fails the scenario), `redact-scan`, `allowlist`, `discrepancy`.

## Accessibility limits

Automated hierarchy checks catch label existence, not label meaning.
Contrast and TalkBack behaviour are not covered. Manual pass before release:
enable TalkBack, swipe through every screen, confirm focus order, labels read
sensibly, and every action is reachable and activatable.

## Coverage boundary

Arm64 debug builds inside tinydroid only. Native-device behaviour (for
example armeabi-v7a), Google Sign-In, performance on real hardware, and final
acceptance stay on a physical device.
