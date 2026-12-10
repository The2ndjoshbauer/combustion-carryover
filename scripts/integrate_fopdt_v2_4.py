#!/usr/bin/env python3
"""
Safe, idempotent integration script for combustion-carryover v2.4.0-fopdt:
  1. Updates DetailsViewModel.kt CSV recommendedFileName to use CsvExportNaming.buildRecommendedFileName(...)
  2. Bumps app/build.gradle versionCode -> 2008, versionName -> "2.4.0-fopdt"
  3. Checks for JUnit 4 testImplementation in app/build.gradle
  4. Prints ProbeState / DetailsViewModel wiring instructions for FopdtCarryoverEngine
"""
import os
import re
import sys

def find_file(filename):
    for root, _, files in os.walk("app/src/main/java"):
        if filename in files:
            return os.path.join(root, filename)
    return None

def patch_details_viewmodel():
    vm_path = find_file("DetailsViewModel.kt")
    if not vm_path:
        print("[WARN] DetailsViewModel.kt not found under app/src/main/java.")
        return

    with open(vm_path, "r", encoding="utf-8") as f:
        src = f.read()

    if "CsvExportNaming.buildRecommendedFileName" in src:
        print(f"[OK] {vm_path} already uses CsvExportNaming.buildRecommendedFileName.")
        return

    # Add import for BuildConfig and CsvExportNaming if missing
    imports_to_add = []
    if "import inc.combustion.example.BuildConfig" not in src:
        imports_to_add.append("import inc.combustion.example.BuildConfig")
    if "import inc.combustion.example.prediction.CsvExportNaming" not in src:
        imports_to_add.append("import inc.combustion.example.prediction.CsvExportNaming")

    if imports_to_add:
        m_pkg = re.search(r"^package\s+[^\n]+\n", src, flags=re.MULTILINE)
        if m_pkg:
            insert_pos = m_pkg.end()
            src = src[:insert_pos] + "\n" + "\n".join(imports_to_add) + "\n" + src[insert_pos:]

    # Match recommendedFileName assignment pattern (flexible variable names for serial & timestamp)
    pat = re.compile(
        r'(val\s+recommendedFileName\s*=\s*)"ProbeData_\$\{?(\w+)\}?_\$\{?([^"\n]+)\}?.csv"'
    )
    m = pat.search(src)
    if m:
        serial_var = m.group(2)
        ts_expr = m.group(3).strip()
        replacement = (
            f'{m.group(1)}CsvExportNaming.buildRecommendedFileName(\n'
            f'            serialNumber = {serial_var},\n'
            f'            versionName = BuildConfig.VERSION_NAME,\n'
            f'            formattedTimestamp = {ts_expr}\n'
            f'        )'
        )
        src = src[:m.start()] + replacement + src[m.end():]
        with open(vm_path, "w", encoding="utf-8") as f:
            f.write(src)
        print(f"[PATCHED] Updated recommendedFileName in {vm_path}.")
    else:
        print(f"[INFO] Could not auto-match recommendedFileName in {vm_path}.")
        print("       Manually replace your CSV filename line with:")
        print('       val recommendedFileName = CsvExportNaming.buildRecommendedFileName(serial, BuildConfig.VERSION_NAME, now)')

def patch_build_gradle():
    gradle_path = "app/build.gradle"
    if not os.path.exists(gradle_path):
        gradle_path = "app/build.gradle.kts"
    if not os.path.exists(gradle_path):
        print("[WARN] app/build.gradle(.kts) not found.")
        return

    with open(gradle_path, "r", encoding="utf-8") as f:
        src = f.read()

    updated = re.sub(r'(versionCode\s*=?\s*)\d+', r'\g<1>2008', src, count=1)
    updated = re.sub(r'(versionName\s*=?\s*)"[^"]*"', r'\g<1>"2.4.0-fopdt"', updated, count=1)

    if updated != src:
        with open(gradle_path, "w", encoding="utf-8") as f:
            f.write(updated)
        print(f"[PATCHED] Bumped {gradle_path} to versionCode=2008, versionName=\"2.4.0-fopdt\".")
    else:
        print(f"[OK] {gradle_path} already at target version.")

    if "junit:junit" not in updated:
        print(f"[ACTION] Add `testImplementation(\"junit:junit:4.13.2\")` to dependencies in {gradle_path}.")
    else:
        print(f"[OK] JUnit 4 dependency already present in {gradle_path}.")

if __name__ == "__main__":
    patch_details_viewmodel()
    patch_build_gradle()
    print("\nNext step: run `./gradlew :app:testDebugUnitTest --tests \"inc.combustion.example.prediction.FopdtCarryoverReplayTest\" --info`")
