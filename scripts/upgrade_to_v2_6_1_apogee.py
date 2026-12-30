#!/usr/bin/env python3
"""
Finalizes the v2.6.1-apogee upgrade:
  1. Removes obsolete upgrade helper scripts
  2. Bumps app/build.gradle to versionCode = 2012, versionName = "2.6.1-apogee"
  3. Patches BOTH AndroidManifest.xml (foregroundServiceType dataSync -> connectedDevice +
     FOREGROUND_SERVICE_CONNECTED_DEVICE permission) AND CombustionService.kt
     (FOREGROUND_SERVICE_TYPE_DATA_SYNC -> FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
     so Android 14–16 never crashes on launch and never kills 6+ hour background cooks.
"""
import os
import re

for path in [
    "scripts/upgrade_to_v2_6_apogee.py",
    "scripts/upgrade_to_v2_5_1_apogee.py",
    "scripts/upgrade_to_v2_5_apogee.py",
]:
    if os.path.exists(path):
        os.remove(path)
        print(f"[REMOVED] {path}")

gradle_path = "app/build.gradle"
if os.path.exists(gradle_path):
    with open(gradle_path, "r", encoding="utf-8") as f:
        src = f.read()
    updated = re.sub(r'(versionCode\s*=\s*)\d+', r'\g<1>2012', src, count=1)
    updated = re.sub(r'(versionName\s*=\s*)"[^"]*"', r'\g<1>"2.6.1-apogee"', updated, count=1)
    if updated != src:
        with open(gradle_path, "w", encoding="utf-8") as f:
            f.write(updated)
        print('[PATCHED] app/build.gradle -> versionCode = 2012, versionName = "2.6.1-apogee"')
    else:
        print('[OK] app/build.gradle already at 2.6.1-apogee')
else:
    print("[WARN] app/build.gradle not found")

# 1. Patch AndroidManifest.xml files
manifest_candidates = [
    "app/src/main/AndroidManifest.xml",
    "combustion-android-ble/src/main/AndroidManifest.xml",
    "combustion-android-ble/combustion-android-ble/src/main/AndroidManifest.xml",
]

for mpath in manifest_candidates:
    if not os.path.exists(mpath):
        continue
    with open(mpath, "r", encoding="utf-8") as f:
        msrc = f.read()
    mnew = msrc

    # Keep DfuService untouched if separate; patch CombustionService's dataSync -> connectedDevice
    if 'CombustionService' in mnew and 'foregroundServiceType="dataSync"' in mnew:
        mnew = re.sub(
            r'(<service[^>]*CombustionService[^>]*foregroundServiceType=")dataSync(")',
            r'\g<1>connectedDevice\g<2>',
            mnew,
            flags=re.DOTALL,
        )
        print(f"[PATCHED] {mpath}: CombustionService foregroundServiceType -> connectedDevice")
    elif 'foregroundServiceType="dataSync"' in mnew and 'DfuService' not in mnew:
        mnew = mnew.replace('foregroundServiceType="dataSync"', 'foregroundServiceType="connectedDevice"')
        print(f"[PATCHED] {mpath}: foregroundServiceType dataSync -> connectedDevice")

    if "FOREGROUND_SERVICE_CONNECTED_DEVICE" not in mnew and mpath.startswith("app/"):
        perm_line = '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" />\n'
        mnew = re.sub(r'(<manifest[^>]*>\s*\n)', r'\1' + perm_line, mnew, count=1)
        print(f"[PATCHED] {mpath}: added FOREGROUND_SERVICE_CONNECTED_DEVICE permission")

    if mnew != msrc:
        with open(mpath, "w", encoding="utf-8") as f:
            f.write(mnew)
    else:
        print(f"[OK] {mpath} checked")

# 2. Patch CombustionService.kt (CRITICAL matching runtime flag for API 34+!)
patched_service_kt = False
for root, _, files in os.walk("."):
    if ".git" in root or "build" in root:
        continue
    for fn in files:
        if fn == "CombustionService.kt":
            spath = os.path.join(root, fn)
            with open(spath, "r", encoding="utf-8") as f:
                ssrc = f.read()
            if "FOREGROUND_SERVICE_TYPE_DATA_SYNC" in ssrc:
                snew = ssrc.replace(
                    "FOREGROUND_SERVICE_TYPE_DATA_SYNC",
                    "FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE",
                )
                with open(spath, "w", encoding="utf-8") as f:
                    f.write(snew)
                print(f"[PATCHED] {spath}: FOREGROUND_SERVICE_TYPE_DATA_SYNC -> FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE")
                patched_service_kt = True
            elif "FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE" in ssrc:
                print(f"[OK] {spath} already uses FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE")
                patched_service_kt = True

if not patched_service_kt:
    print("[NOTE] CombustionService.kt was not found locally (likely comes from a prebuilt Maven/AAR dependency).")
    print("       If CombustionService comes from an AAR that still calls FOREGROUND_SERVICE_TYPE_DATA_SYNC,")
    print('       declare android:foregroundServiceType="connectedDevice|dataSync" in app/src/main/AndroidManifest.xml')
    print("       so API 34+ never throws SecurityException on launch.")
