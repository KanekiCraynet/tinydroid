# Baselines
No binary baselines are committed: they are environment-specific and must be
human-approved per runner. Capture a baseline from a known-good run, store it
beside your evidence, and update it only in the same change as an intentional
UI change. Compare with `checks.py diff --max-pct 0.5` (masks for dynamic areas).
