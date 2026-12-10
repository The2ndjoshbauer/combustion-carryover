#!/usr/bin/env python3
"""
Finalizes the v2.5.0-apogee upgrade:
  1. Removes obsolete FopdtCarryoverEngine.kt and FopdtCarryoverReplayTest.kt (replaced by ApogeeEngine / ApogeeReplayTest)
  2. Bumps app/build.gradle to versionCode = 2009, versionName = "2.5.0-apogee"
"""
import os
import re

obsolete = [
    "app/src/main/java/inc/combustion/example/prediction/FopdtCarryoverEngine.kt",
    "app/src/test/java/inc/combustion/example/prediction/FopdtCarryoverReplayTest.kt",
    "scripts/integrate_fopdt_v2_4.py",
]

for path in obsolete:
    if os.path.exists(path):
        os.remove(path)
        print(f"[REMOVED] {path}")
    else:
        print(f"[OK] Already absent: {path}")

gradle_path = "app/build.gradle"
if os.path.exists(gradle_path):
    with open(gradle_path, "r", encoding="utf-8") as f:
        src = f.read()
    updated = re.sub(r'(versionCode\s*=\s*)\d+', r'\g<1>2009', src, count=1)
    updated = re.sub(r'(versionName\s*=\s*)"[^"]*"', r'\g<1>"2.5.0-apogee"', updated, count=1)
    if updated != src:
        with open(gradle_path, "w", encoding="utf-8") as f:
            f.write(updated)
        print('[PATCHED] app/build.gradle -> versionCode = 2009, versionName = "2.5.0-apogee"')
    else:
        print('[OK] app/build.gradle already at 2.5.0-apogee')
else:
    print("[WARN] app/build.gradle not found")
