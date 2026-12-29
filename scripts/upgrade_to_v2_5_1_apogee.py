#!/usr/bin/env python3
"""
Finalizes the v2.5.1-apogee upgrade:
  1. Removes obsolete v2.5.0 helper script if present
  2. Bumps app/build.gradle to versionCode = 2010, versionName = "2.5.1-apogee"
"""
import os
import re

for path in ["scripts/upgrade_to_v2_5_apogee.py"]:
    if os.path.exists(path):
        os.remove(path)
        print(f"[REMOVED] {path}")

gradle_path = "app/build.gradle"
if os.path.exists(gradle_path):
    with open(gradle_path, "r", encoding="utf-8") as f:
        src = f.read()
    updated = re.sub(r'(versionCode\s*=\s*)\d+', r'\g<1>2010', src, count=1)
    updated = re.sub(r'(versionName\s*=\s*)"[^"]*"', r'\g<1>"2.5.1-apogee"', updated, count=1)
    if updated != src:
        with open(gradle_path, "w", encoding="utf-8") as f:
            f.write(updated)
        print('[PATCHED] app/build.gradle -> versionCode = 2010, versionName = "2.5.1-apogee"')
    else:
        print('[OK] app/build.gradle already at 2.5.1-apogee')
else:
    print("[WARN] app/build.gradle not found")
