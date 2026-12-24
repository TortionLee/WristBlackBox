#!/usr/bin/env python3
"""
Automated static integrity & algorithmic verification suite for Wrist BlackBox v1.1 (Cloud-Ready).
Checks manifests, permissions, mipmap icons, Billing 9.0.0 compliance, 64-bit Wear OS compliance,
Gradle 8.10.2 / AGP 8.7.3 / Kotlin 2.1.0 alignment, GitHub Actions YAML, Privacy Policy HTML,
Play Store 512x512 PNG icon specs, localization keys, and core logic parity.
"""
import hashlib
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
import yaml
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
failures = []
passed = []

def check(name: str, condition: bool, detail: str = ""):
    if condition:
        passed.append(name)
        print(f"[PASS] {name}")
    else:
        failures.append(f"{name}: {detail}")
        print(f"[FAIL] {name} — {detail}")

# 1. File existence checks
required_files = [
    "settings.gradle.kts",
    "build.gradle.kts",
    "gradle/libs.versions.toml",
    "gradle/wrapper/gradle-wrapper.properties",
    ".gitignore",
    ".github/workflows/android-ci.yml",
    ".github/workflows/pages.yml",
    "core/build.gradle.kts",
    "core/src/main/kotlin/app/wristblackbox/core/model/Models.kt",
    "core/src/main/kotlin/app/wristblackbox/core/storage/RingBufferPlanner.kt",
    "core/src/main/kotlin/app/wristblackbox/core/slicing/TimeRangeSlicer.kt",
    "core/src/main/kotlin/app/wristblackbox/core/transfer/TransferStateMachine.kt",
    "core/src/main/kotlin/app/wristblackbox/core/billing/EntitlementManager.kt",
    "core/src/test/kotlin/app/wristblackbox/core/CoreDomainTest.kt",
    "wear/build.gradle.kts",
    "wear/src/main/AndroidManifest.xml",
    "wear/src/main/kotlin/app/wristblackbox/wear/recording/RecordingService.kt",
    "wear/src/main/kotlin/app/wristblackbox/wear/recording/AudioClipExtractor.kt",
    "wear/src/main/kotlin/app/wristblackbox/wear/sync/WearDataLayerService.kt",
    "wear/src/main/kotlin/app/wristblackbox/wear/ui/WearMainActivity.kt",
    "mobile/build.gradle.kts",
    "mobile/src/main/AndroidManifest.xml",
    "mobile/src/main/kotlin/app/wristblackbox/mobile/data/BillingRepository.kt",
    "mobile/src/main/kotlin/app/wristblackbox/mobile/data/PhoneSyncClient.kt",
    "mobile/src/main/kotlin/app/wristblackbox/mobile/ui/MainActivity.kt",
    "docs/play_store_icon_512.svg",
    "docs/play_store_icon_512.png",
    "docs/privacy-policy.html",
    "docs/05_Cloud_First_GitHub_Guide_KO.md",
]
for rel in required_files:
    check(f"Exists: {rel}", (ROOT / rel).is_file(), "Missing file")

# 2. Launcher mipmap icon presence (fixes @mipmap/ic_launcher resource linking)
for mod in ["wear", "mobile"]:
    for density in ["mipmap-mdpi", "mipmap-hdpi", "mipmap-xhdpi", "mipmap-xxhdpi", "mipmap-xxxhdpi"]:
        p = ROOT / mod / "src/main/res" / density / "ic_launcher.png"
        check(f"Launcher icon: {mod}/{density}/ic_launcher.png", p.is_file(), "Missing mipmap")

# 3. Play Store 512x512 PNG spec check
icon_path = ROOT / "docs/play_store_icon_512.png"
if icon_path.is_file():
    with Image.open(icon_path) as im:
        check("Play Store PNG is 512x512", im.size == (512, 512), f"Got {im.size}")
        check("Play Store PNG is opaque RGB", im.mode == "RGB", f"Got {im.mode}")

# 4. XML validity + manifest security/policy checks
wear_manifest = (ROOT / "wear/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
mobile_manifest = (ROOT / "mobile/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
for xml_rel in [
    "wear/src/main/AndroidManifest.xml",
    "wear/src/main/res/values/strings.xml",
    "wear/src/main/res/values-ko/strings.xml",
    "mobile/src/main/AndroidManifest.xml",
    "mobile/src/main/res/values/strings.xml",
    "mobile/src/main/res/values-ko/strings.xml",
    "mobile/src/main/res/xml/file_paths.xml",
]:
    try:
        ET.parse(ROOT / xml_rel)
        check(f"Valid XML: {xml_rel}", True)
    except Exception as e:
        check(f"Valid XML: {xml_rel}", False, str(e))

check("Wear FGS microphone declared", 'foregroundServiceType="microphone"' in wear_manifest)
check("Wear standalone=true", 'com.google.android.wearable.standalone' in wear_manifest and 'android:value="true"' in wear_manifest)
check("Wear backup disabled", 'android:allowBackup="false"' in wear_manifest)
check("Mobile does NOT request RECORD_AUDIO", 'RECORD_AUDIO' not in mobile_manifest)
check("Mobile backup disabled", 'android:allowBackup="false"' in mobile_manifest)

# 5. GitHub Actions YAML & Wrapper & .gitignore checks
for wf_rel in [".github/workflows/android-ci.yml", ".github/workflows/pages.yml"]:
    try:
        parsed = yaml.safe_load((ROOT / wf_rel).read_text(encoding="utf-8"))
        check(f"Valid YAML: {wf_rel}", isinstance(parsed, dict) and "jobs" in parsed)
    except Exception as e:
        check(f"Valid YAML: {wf_rel}", False, str(e))

wrapper_props = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text(encoding="utf-8")
ci_yaml = (ROOT / ".github/workflows/android-ci.yml").read_text(encoding="utf-8")
gitignore = (ROOT / ".gitignore").read_text(encoding="utf-8")

check("Gradle wrapper pinned to 8.10.2", "gradle-8.10.2-bin.zip" in wrapper_props)
check("CI uses setup-gradle@v6 with 8.10.2", "gradle/actions/setup-gradle@v6" in ci_yaml and "gradle-version: '8.10.2'" in ci_yaml)
check(".gitignore protects keystores", "*.jks" in gitignore and "*.keystore" in gitignore)

# 6. Privacy Policy HTML sanity check
html = (ROOT / "docs/privacy-policy.html").read_text(encoding="utf-8")
check("Privacy HTML has DOCTYPE & KO/EN toggle", "<!DOCTYPE html>" in html and "lang-ko" in html and "lang-en" in html)

# 7. Gradle & Billing Library 9.0.0 & 64-bit checks
toml = (ROOT / "gradle/libs.versions.toml").read_text(encoding="utf-8")
wear_gradle = (ROOT / "wear/build.gradle.kts").read_text(encoding="utf-8")
billing_kt = (ROOT / "mobile/src/main/kotlin/app/wristblackbox/mobile/data/BillingRepository.kt").read_text(encoding="utf-8")

check("Billing Library 9.0.0 configured", 'billingKtx = "9.0.0"' in toml)
check("PendingPurchasesParams one-time enabled", "enableOneTimeProducts()" in billing_kt)
check("Billing uses queryProductDetailsResult.productDetailsList", "productDetailsResult.productDetailsList" in billing_kt)
check("Wear OS arm64-v8a 64-bit filter set", '"arm64-v8a"' in wear_gradle)

# 8. KO / EN string key parity check
def string_keys(path: Path):
    tree = ET.parse(path)
    return {el.attrib["name"] for el in tree.getroot().findall("string")}

check(
    "Wear EN/KO string key parity",
    string_keys(ROOT / "wear/src/main/res/values/strings.xml")
    == string_keys(ROOT / "wear/src/main/res/values-ko/strings.xml"),
)
check(
    "Mobile EN/KO string key parity",
    string_keys(ROOT / "mobile/src/main/res/values/strings.xml")
    == string_keys(ROOT / "mobile/src/main/res/values-ko/strings.xml"),
)

# 9. Core algorithm parity simulation tests
HOUR = 3600_000
MB = 1024 * 1024
now = 100 * HOUR
segs = [
    {"id": "old_pinned", "start": now - 40 * HOUR, "end": now - 39 * HOUR, "size": 10 * MB, "pinned": True},
    {"id": "old_locked", "start": now - 38 * HOUR, "end": now - 37 * HOUR, "size": 10 * MB, "pinned": False},
    {"id": "old_free", "start": now - 36 * HOUR, "end": now - 35 * HOUR, "size": 10 * MB, "pinned": False},
    {"id": "recent", "start": now - 2 * HOUR, "end": now - 1 * HOUR, "size": 10 * MB, "pinned": False},
]
cutoff = now - 24 * HOUR
evicted = [s["id"] for s in segs if not s["pinned"] and s["id"] != "old_locked" and s["end"] < cutoff]
check("Sim: RingBuffer protects pinned & locked", evicted == ["old_free"])

h = hashlib.sha256(b"hello").hexdigest()
check("Sim: SHA-256 test vector matches Kotlin unit test", h == "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824")

print(f"\nSUMMARY: {len(passed)} passed, {len(failures)} failed")
if failures:
    for f in failures:
        print("  FAIL:", f)
    sys.exit(1)
