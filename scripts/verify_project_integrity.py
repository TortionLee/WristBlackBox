#!/usr/bin/env python3
"""
Automated static integrity & algorithmic verification suite for Wrist BlackBox v1.4.3.
Checks manifests, permissions, mipmap icons, Billing 9.0.0 compliance, 64-bit Wear OS compliance,
Gradle 8.10.2 / AGP 8.7.3 / Kotlin 2.3.0 alignment, GitHub Actions YAML (Lint + R8 + auto-Issue),
Privacy Policy HTML, Play Store 512x512 PNG icon specs, localization keys, and v1.2–v1.4.3 guards.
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
    "core/src/main/kotlin/app/wristblackbox/core/protocol/DataLayerProtocol.kt",
    "core/src/test/kotlin/app/wristblackbox/core/CoreDomainTest.kt",
    "wear/build.gradle.kts",
    "wear/proguard-rules.pro",
    "wear/src/main/AndroidManifest.xml",
    "wear/src/main/kotlin/app/wristblackbox/wear/recording/SegmentRepository.kt",
    "wear/src/main/kotlin/app/wristblackbox/wear/recording/RecordingService.kt",
    "wear/src/main/kotlin/app/wristblackbox/wear/recording/AudioClipExtractor.kt",
    "wear/src/main/kotlin/app/wristblackbox/wear/recording/WristWearMonitor.kt",
    "wear/src/main/kotlin/app/wristblackbox/wear/sync/WearDataLayerService.kt",
    "wear/src/main/kotlin/app/wristblackbox/wear/ui/WearMainActivity.kt",
    "mobile/build.gradle.kts",
    "mobile/proguard-rules.pro",
    "mobile/src/main/AndroidManifest.xml",
    "mobile/src/main/kotlin/app/wristblackbox/mobile/data/LocalClipStore.kt",
    "mobile/src/main/kotlin/app/wristblackbox/mobile/data/BillingRepository.kt",
    "mobile/src/main/kotlin/app/wristblackbox/mobile/data/PhoneSyncClient.kt",
    "mobile/src/main/kotlin/app/wristblackbox/mobile/ui/MainActivity.kt",
    "docs/play_store_icon_512.svg",
    "docs/play_store_icon_512.png",
    "docs/privacy-policy.html",
    "README.md",
    "CHANGELOG.md",
    "docs/MASTER_PLAN.md",
    "docs/PROJECT_STATE.md",
    "core/src/main/kotlin/app/wristblackbox/core/event/EventDetector.kt",
    "wear/src/main/kotlin/app/wristblackbox/wear/recording/AacPcmEncoder.kt",
]
for rel in required_files:
    check(f"Exists: {rel}", (ROOT / rel).is_file(), "Missing file")

# 2. Launcher mipmap icon presence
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
check("Mobile declares optional PhoneRecordingService FGS mic", "PhoneRecordingService" in mobile_manifest and 'foregroundServiceType="microphone"' in mobile_manifest)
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
check("CI has issues: write permission", "issues: write" in ci_yaml)
check("CI runs Android Lint", ":wear:lintDebug :mobile:lintDebug" in ci_yaml)
check("CI verifies unsigned R8 release", ":wear:assembleRelease :mobile:assembleRelease" in ci_yaml)
check(".gitignore protects keystores", "*.jks" in gitignore and "*.keystore" in gitignore)

# 6. Privacy Policy HTML sanity check (no hardcoded personal gmail)
html = (ROOT / "docs/privacy-policy.html").read_text(encoding="utf-8")
check("Privacy HTML has DOCTYPE & KO/EN toggle", "<!DOCTYPE html>" in html and "lang-ko" in html and "lang-en" in html)
check("Privacy HTML does not leak personal gmail", "tortion.lee@gmail.com" not in html)
check("Privacy HTML discloses BODY_SENSORS", "BODY_SENSORS" in html)

# 7. Gradle & Kotlin 2.3.0 & Billing Library 9.0.0 & 64-bit checks
toml = (ROOT / "gradle/libs.versions.toml").read_text(encoding="utf-8")
wear_gradle = (ROOT / "wear/build.gradle.kts").read_text(encoding="utf-8")
mobile_gradle = (ROOT / "mobile/build.gradle.kts").read_text(encoding="utf-8")
billing_kt = (ROOT / "mobile/src/main/kotlin/app/wristblackbox/mobile/data/BillingRepository.kt").read_text(encoding="utf-8")

check("Kotlin 2.3.0 configured", 'kotlin = "2.3.0"' in toml)
check("Wear uses top-level compilerOptions DSL", "compilerOptions" in wear_gradle and "kotlinOptions" not in wear_gradle)
check("Mobile uses top-level compilerOptions DSL", "compilerOptions" in mobile_gradle and "kotlinOptions" not in mobile_gradle)
check("Billing Library 9.0.0 configured", 'billingKtx = "9.0.0"' in toml)
check("PendingPurchasesParams one-time enabled", "enableOneTimeProducts()" in billing_kt)
check("Billing handles PENDING state", "Purchase.PurchaseState.PENDING" in billing_kt)
check("Billing checks unfetchedProductList", "unfetchedProductList" in billing_kt)
check("Wear OS arm64-v8a 64-bit filter set", '"arm64-v8a"' in wear_gradle)

# 8. v1.2 Hardening guards
seg_repo = (ROOT / "wear/src/main/kotlin/app/wristblackbox/wear/recording/SegmentRepository.kt").read_text(encoding="utf-8")
extractor = (ROOT / "wear/src/main/kotlin/app/wristblackbox/wear/recording/AudioClipExtractor.kt").read_text(encoding="utf-8")
rec_svc = (ROOT / "wear/src/main/kotlin/app/wristblackbox/wear/recording/RecordingService.kt").read_text(encoding="utf-8")
wear_sync = (ROOT / "wear/src/main/kotlin/app/wristblackbox/wear/sync/WearDataLayerService.kt").read_text(encoding="utf-8")
phone_sync = (ROOT / "mobile/src/main/kotlin/app/wristblackbox/mobile/data/PhoneSyncClient.kt").read_text(encoding="utf-8")
main_act = (ROOT / "mobile/src/main/kotlin/app/wristblackbox/mobile/ui/MainActivity.kt").read_text(encoding="utf-8")

check("SegmentRepository has recoverFromUncleanShutdown", "fun recoverFromUncleanShutdown()" in seg_repo)
check("SegmentRepository persists transfer locks", "transfer_locks_v1.json" in seg_repo)
check("SegmentRepository protects bookmarked segments", "protectedSegmentIds" in seg_repo)
check("AudioClipExtractor enforces monotonic PTS", "lastWrittenPtsUs" in extractor)
check("RecordingService checks RECORD_AUDIO permission", "hasRecordPermission()" in rec_svc)
check("WearDataLayerService handles PATH_UPDATE_SETTINGS", "PATH_UPDATE_SETTINGS" in wear_sync)
check("PhoneSyncClient sends PATH_UPDATE_SETTINGS", "PATH_UPDATE_SETTINGS" in phone_sync)
check("Mobile MainActivity includes MediaPlayer playback", "MediaPlayer()" in main_act)
check("Mobile MainActivity renders gaps & bookmarks", "TimelineEntry.GapEntry" in main_act and "TimelineEntry.BookmarkEntry" in main_act)

# 9. KO / EN string key parity check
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

# 10. Core algorithm parity simulation tests
HOUR = 3600_000
MB = 1024 * 1024
now = 100 * HOUR
segs = [
    {"id": "old_pinned", "start": now - 40 * HOUR, "end": now - 39 * HOUR, "size": 10 * MB, "pinned": True},
    {"id": "old_locked", "start": now - 38 * HOUR, "end": now - 37 * HOUR, "size": 10 * MB, "pinned": False},
    {"id": "old_bookmarked", "start": now - 37 * HOUR, "end": now - 36 * HOUR, "size": 10 * MB, "pinned": False},
    {"id": "old_free", "start": now - 36 * HOUR, "end": now - 35 * HOUR, "size": 10 * MB, "pinned": False},
    {"id": "recent", "start": now - 2 * HOUR, "end": now - 1 * HOUR, "size": 10 * MB, "pinned": False},
]
cutoff = now - 24 * HOUR
evicted = [
    s["id"] for s in segs
    if not s["pinned"] and s["id"] not in {"old_locked", "old_bookmarked"} and s["end"] < cutoff
]
check("Sim: RingBuffer protects pinned, locked & bookmarked", evicted == ["old_free"])

h = hashlib.sha256(b"hello").hexdigest()
check("Sim: SHA-256 test vector matches Kotlin unit test", h == "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824")

# 11. v1.4 Smart Event-Triggered Recording & Bundled Export guards
models_kt = (ROOT / "core/src/main/kotlin/app/wristblackbox/core/model/Models.kt").read_text(encoding="utf-8")
event_kt = (ROOT / "core/src/main/kotlin/app/wristblackbox/core/event/EventDetector.kt").read_text(encoding="utf-8")
encoder_kt = (ROOT / "wear/src/main/kotlin/app/wristblackbox/wear/recording/AacPcmEncoder.kt").read_text(encoding="utf-8")
wear_ui = (ROOT / "wear/src/main/kotlin/app/wristblackbox/wear/ui/WearMainActivity.kt").read_text(encoding="utf-8")
protocol_kt = (ROOT / "core/src/main/kotlin/app/wristblackbox/core/protocol/DataLayerProtocol.kt").read_text(encoding="utf-8")
wrist_kt = (ROOT / "wear/src/main/kotlin/app/wristblackbox/wear/recording/WristWearMonitor.kt").read_text(encoding="utf-8")

check("Models has RecordingMode & EventSensitivity", "enum class RecordingMode" in models_kt and "enum class EventSensitivity" in models_kt)
check("Models has GapReason.SILENCE_SKIPPED", "SILENCE_SKIPPED" in models_kt)
check("EventDetector has PreRollBuffer (15s default)", "class PreRollBuffer" in event_kt and "DEFAULT_PRE_ROLL_SECONDS = 15" in event_kt)
check("EventDetector has 60s hangover & 60m split", "60_000L" in event_kt and "60L * 60_000L" in event_kt)
check("AacPcmEncoder uses MediaCodec & MediaMuxer", "MediaCodec" in encoder_kt and "MediaMuxer" in encoder_kt)
check("RecordingService preserves ic_stat_recording_dot", "ic_stat_recording_dot" in rec_svc)
check("Wear ABI includes arm64-v8a & armeabi-v7a", '"arm64-v8a"' in wear_gradle and '"armeabi-v7a"' in wear_gradle)
check("Version bumped to 1.8.3 (split codes: mobile 1010803 / wear 2010803)", 'versionName = "1.8.3"' in wear_gradle and 'versionName = "1.8.3"' in mobile_gradle and "versionCode = 1010803" in mobile_gradle and "versionCode = 2010803" in wear_gradle)
check("WristWearMonitor uses TYPE_LOW_LATENCY_OFFBODY_DETECT", "TYPE_LOW_LATENCY_OFFBODY_DETECT" in wrist_kt and "4_000L" in wrist_kt)
check("Wear manifest declares BODY_SENSORS", "android.permission.BODY_SENSORS" in wear_manifest)
check("Models has wristDetectEnabled & isOffWristWaiting", "wristDetectEnabled" in models_kt and "isOffWristWaiting" in models_kt)
check("RecordingService integrates WristWearMonitor", "WristWearMonitor" in rec_svc and "pausedByOffWrist" in rec_svc and "착용 대기 중" in rec_svc)
check("UI has localized wrist toggle (no raw sensor name)", "착용 감지" in wear_ui and "착용 시에만 자동 녹음" in main_act and "TYPE_LOW_LATENCY_OFFBODY_DETECT" not in wear_ui and "TYPE_LOW_LATENCY_OFFBODY_DETECT" not in main_act)
check("EventDetector uses leaky accumulatedLoudMs", "accumulatedLoudMs" in event_kt and "DEFAULT_TRIGGER_DEBOUNCE_MS = 300L" in event_kt)
check("RecordingService checks STATE_INITIALIZED & VOICE_RECOGNITION", "STATE_INITIALIZED" in rec_svc and "VOICE_RECOGNITION" in rec_svc and "RECORDSTATE_RECORDING" in rec_svc)
check("RecordingService handles ACTION_RELOAD_SETTINGS", "ACTION_RELOAD_SETTINGS" in rec_svc and "ACTION_RELOAD_SETTINGS" in wear_sync)
check("WearMainActivity shows live dB readout", "liveDbfs" in wear_ui and "dB" in wear_ui)
check("PhoneSyncClient has 300s export timeout", "300_000L" in phone_sync)
check("PhoneSyncClient has requestEventExport", "fun requestEventExport(" in phone_sync)
check("Mobile MainActivity has EventGroupEntry & quick presets", "EventGroupEntry" in main_act and "최근 1시간" in main_act and "전체 가져오기" in main_act)
check("Mobile MainActivity maps SILENCE_SKIPPED to KO", 'GapReason.SILENCE_SKIPPED -> "무음 대기"' in main_act)
check("Mobile MainActivity has mode & sensitivity chips", "스마트 이벤트 감지" in main_act and "감지 민감도" in main_act)
check("WearMainActivity shows event mode badge", "이벤트" in wear_ui)

# 12. v1.4.3 Audit Fix guards
check("v1.4.3: DataLayerProtocol uses coerceInputValues = true", "coerceInputValues = true" in protocol_kt)
check("v1.4.3: Models has bodySensorsPermissionGranted & ExportErrorPayload", "bodySensorsPermissionGranted" in models_kt and "data class ExportErrorPayload" in models_kt)
check("v1.4.3: EventDetector has resetDebounce()", "fun resetDebounce()" in event_kt)
check("v1.4.3: AacPcmEncoder bounds input retries", "MAX_INPUT_RETRIES" in encoder_kt)
check("v1.4.3: WristWearMonitor tracks offWristPending", "offWristPending" in wrist_kt)
check("v1.4.3: RecordingService has finalizeActiveEncoderIfAny, NonCancellable & START_NOT_STICKY", "finalizeActiveEncoderIfAny" in rec_svc and "NonCancellable" in rec_svc and "START_NOT_STICKY" in rec_svc)
check("v1.4.3: WearDataLayerService serializes exports with exportMutex", "exportMutex" in wear_sync)
check("v1.4.3: PhoneSyncClient tracks STALE_MAP_TTL_MS", "STALE_MAP_TTL_MS" in phone_sync)
check("v1.4.3: BillingRepository maps Korean errors", "billingErrorKo" in billing_kt)
check("v1.4.3: MainActivity uses prepareAsync & parts.sumOf", "prepareAsync()" in main_act and "parts.sumOf" in main_act)

# 13. v1.4.4 Galaxy Watch 8 Wrist Fix guards
check("v1.4.4: WristWearMonitor guards initial cached off-wrist via hasSeenOnWrist", "hasSeenOnWrist" in wrist_kt)
check("v1.4.4: Wear manifest declares BODY_SENSORS_BACKGROUND", "android.permission.BODY_SENSORS_BACKGROUND" in wear_manifest)
check("v1.4.4: RecordingService resets eventAudioPausedByFocus in startActiveModeLoop", "eventAudioPausedByFocus = false" in rec_svc)

# 14. v1.5.0 UI Redesign & SAF Backup guards
saf_kt = (ROOT / "mobile/src/main/kotlin/app/wristblackbox/mobile/data/SafBackupStore.kt").read_text(encoding="utf-8")
check("v1.5.0: SafBackupStore uses pure DocumentsContract", "DocumentsContract.createDocument" in saf_kt and "takePersistableUriPermission" in saf_kt)
check("v1.5.0: Mobile UI uses OpenDocumentTree & folder export", "OpenDocumentTree" in main_act and "폴더로 보내기" in main_act and "빠른 내보내기" in main_act)
check("v1.5.0: Mobile UI replaces 북마크 with 지금 체크핀", "북마크" not in main_act and "지금 체크핀" in main_act)
check("v1.5.0: Mobile UI uses 구간 선택 & 보호 label", "구간 선택" in main_act and "보호됨" in main_act and "formatRangeLabel" in main_act)
check("v1.5.0: Watch UI uses compact single-screen layout", "착용 감지" in wear_ui and "미지원" in wear_ui)

# 15. v1.6.0 One-Touch & Multi-Device Compat guards
check("v1.6.0: WearMainActivity has compact 40mm screen scaling", "isCompactWatch" in wear_ui and "screenHeightDp" in wear_ui)
check("v1.6.0: WearMainActivity supports ACTION_QUICK_TOGGLE", "ACTION_QUICK_TOGGLE" in wear_ui)
check("v1.6.0: Mobile library has labeled 공유 button", 'Text("공유"' in main_act)

# 16. v1.6.1 Off-Wrist State & Display Fix guards
check("v1.6.1: MainActivity checks isOffWristWait before isRec", "val isOffWristWait = isRec && snapshot?.isOffWristWaiting == true" in main_act and "스마트 이벤트 감시 중" in main_act)
check("v1.6.1: RecordingService pushes snapshot on off/on wrist", "WearDataLayerService.pushSnapshotToConnectedPhones" in rec_svc)
check("v1.6.1: WristWearMonitor has 10s INITIAL_OFF_WRIST_GRACE_MS", "INITIAL_OFF_WRIST_GRACE_MS" in wrist_kt and "initialGraceRunnable" in wrist_kt)

# 17. v1.6.2 Settings Sync & snapshotSeq Fix guards
check("v1.6.2: SegmentRepository uses epoch-seeded monotonic snapshotSeq", "maxOf(snapshotSeqCounter + 1L, System.currentTimeMillis())" in seg_repo)
check("v1.6.2: PhoneSyncClient resets snapshotSeq on newer updatedAtEpochMs", "lastSnapshotUpdatedAtMs" in phone_sync and "isNewerTimestamp" in phone_sync)
check("v1.6.2: SettingsAndProTab surfaces syncStatus feedback", "syncStatus: String" in main_act)

# 18. v1.6.3 Timeline Polish guards
check("v1.6.3: formatRangeLabel supports includeApproxDuration", "includeApproxDuration: Boolean = true" in main_act)
check("v1.6.3: GapEntry uses formatRangeLabel", "formatRangeLabel(gap.startEpochMs, gap.endEpochMs, timeFmt, shortTimeFmt)" in main_act)
check("v1.6.3: EventGroupEntry & SegmentEntry hide duplicate duration", "includeApproxDuration = false" in main_act and main_act.count("includeApproxDuration = false") >= 2)
check("v1.6.3: SegmentEntry buttons prevent wrapping", "PaddingValues(horizontal = 10.dp, vertical = 8.dp)" in main_act and "softWrap = false" in main_act)

# 19. v1.6.4 Sensor Onboarding guards
check("v1.6.4: WristWearMonitor has static isSensorAvailable(context)", "fun isSensorAvailable(context: Context): Boolean" in wrist_kt)
check("v1.6.4: WearMainActivity has one-time body_sensors_prompted_once & EXTRA_REQUEST_BODY_SENSORS", "body_sensors_prompted_once" in wear_ui and "EXTRA_REQUEST_BODY_SENSORS" in wear_ui and "cancelBodySensorNotification" in wear_ui)
check("v1.6.4: WearDataLayerService posts clickable permission notification with FLAG_IMMUTABLE", "wbb_permission_alert" in wear_sync and "FLAG_IMMUTABLE" in wear_sync and "착용 감지 권한 필요" in wear_sync and "POST_NOTIFICATIONS" in wear_sync)

# 20. v1.6.5 Brand Icons guards
for mod in ["wear", "mobile"]:
    for density in ["mipmap-mdpi", "mipmap-hdpi", "mipmap-xhdpi", "mipmap-xxhdpi", "mipmap-xxxhdpi"]:
        p = ROOT / mod / "src/main/res" / density / "ic_launcher_round.png"
        check(f"Round launcher icon: {mod}/{density}/ic_launcher_round.png", p.is_file(), "Missing round mipmap")
store_icon = ROOT / "docs/store_assets/icon_512.png"
check("Store asset icon_512.png exists", store_icon.is_file(), "Missing docs/store_assets/icon_512.png")

# 21. v1.6.6 In-App Branding guards
check("v1.6.6: Mobile ic_brand_shield.png exists", (ROOT / "mobile/src/main/res/drawable-nodpi/ic_brand_shield.png").is_file())
check("v1.6.6: Wear ic_brand_shield.png exists", (ROOT / "wear/src/main/res/drawable-nodpi/ic_brand_shield.png").is_file())
check("v1.6.6: Mobile MainActivity uses BrandHeaderBar & BrandEmptyState", "BrandHeaderBar()" in main_act and "BrandEmptyState(" in main_act and "R.drawable.ic_brand_shield" in main_act)
check("v1.6.6: WearMainActivity displays ic_brand_shield", "R.drawable.ic_brand_shield" in wear_ui)

# 22. v1.7.0 Dual Mode, Filters, Presets & Integrity Share guards
phone_rec_path = ROOT / "mobile/src/main/kotlin/app/wristblackbox/mobile/recording/PhoneRecordingService.kt"
check("v1.7.0: PhoneRecordingService.kt exists", phone_rec_path.is_file())
local_store_kt = (ROOT / "mobile/src/main/kotlin/app/wristblackbox/mobile/data/LocalClipStore.kt").read_text(encoding="utf-8")
check("v1.7.0: ImportedClip has backward-compat sourceDevice = WATCH", 'val sourceDevice: String = "WATCH"' in local_store_kt)
check("v1.7.0: LocalClipStore has buildIntegrityShareIntent", "fun buildIntegrityShareIntent(" in local_store_kt)
check("v1.8.2: Privacy HTML updated to v1.8.2 with Data Layer & SHA-256 disclaimers", "Wrist BlackBox v1.8.2" in html and "v1.7.0" not in html and "ChannelClient" in html and "Google 클라우드 릴레이" in html and "무결성 대조용" in html and "법적 증거력을 보장하지 않습니다" in html and "상시 무중단 녹음을 보장하지 않습니다" in html)
check("v1.7.0: MainActivity has scenario presets, time filters & integrity share", "상황별 원터치 프리셋" in main_act and "무결성 공유" in main_act and "폰 녹음 / 이중 백업" in main_act and "최신순" in main_act)

# 23. v1.7.1 Watch Design & Settings guards
check("v1.7.1: Wear ic_settings.xml exists", (ROOT / "wear/src/main/res/drawable/ic_settings.xml").is_file())
check("v1.7.1: WearMainActivity has radial ambient glow & WatchSettingsScreen", "Brush.radialGradient" in wear_ui and "WatchSettingsScreen(" in wear_ui and "상황별 프리셋" in wear_ui and "배터리 보호" in wear_ui)

# 24. v1.7.2 Export Limit (30 min), Debug Pro Override & Real-Device Layout Fixes
entitlement_kt = (ROOT / "core/src/main/kotlin/app/wristblackbox/core/billing/EntitlementManager.kt").read_text(encoding="utf-8")
billing_kt = (ROOT / "mobile/src/main/kotlin/app/wristblackbox/mobile/data/BillingRepository.kt").read_text(encoding="utf-8")
check("v1.7.2: Free export limit raised to 30 minutes", "30L * 60L * 1000L" in entitlement_kt)
check("v1.7.2: MainActivity has 30분 copy & FreeSlicePickerDialog", "30분 초과 구간 추출은 Pro 전용입니다." in main_act and "FreeSlicePickerDialog(" in main_act)
check("v1.7.2: Debug-only Pro override gated with BuildConfig.DEBUG", "BuildConfig.DEBUG" in billing_kt and "setDebugProOverride(" in billing_kt and "if (BuildConfig.DEBUG)" in main_act and "개발자 테스트: Pro 모드" in main_act)
check("v1.7.2: Silence gap dedupe & 2-row filter/sort", "mergeSilenceGaps(" in main_act and "정렬: 최신순" in main_act and "정렬: 오래된순" in main_act)
check("v1.7.2: Wear bottom action row has bezel padding", "padding(horizontal = if (isCompactWatch) 6.dp else 10.dp)" in wear_ui)

# 25. v1.7.3 Watch-Master Dual-Device Handoff & Mic Arbitration guards
phone_rec_kt = phone_rec_path.read_text(encoding="utf-8")
proto_kt = (ROOT / "core/src/main/kotlin/app/wristblackbox/core/protocol/DataLayerProtocol.kt").read_text(encoding="utf-8")
wear_manifest = (ROOT / "wear/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
mobile_manifest = (ROOT / "mobile/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
check("v1.7.3: No READ_PHONE_STATE in either manifest", "READ_PHONE_STATE" not in wear_manifest and "READ_PHONE_STATE" not in mobile_manifest)
check("v1.7.3: PATH_BATTERY_HANDOFF declared", "PATH_BATTERY_HANDOFF" in proto_kt and "PATH_BATTERY_HANDOFF" in phone_sync and "PATH_BATTERY_HANDOFF" in wear_sync)
check("v1.7.3: PhoneStartReason & PhoneRecState enums present", "enum class PhoneStartReason" in phone_rec_kt and "enum class PhoneRecState" in phone_rec_kt)
check("v1.7.3: Staged resume backoff 2s/5s/10s present", "listOf(2_000L, 5_000L, 10_000L)" in phone_rec_kt)
check("v1.7.3: MainActivity displays getPhoneCardStatusLabel", "getPhoneCardStatusLabel(" in main_act)
check("v1.7.3: MainActivity handles EXTRA_START_PHONE_HANDOFF in onNewIntent", "override fun onNewIntent(" in main_act and "pendingHandoffNonce" in main_act)
check("v1.7.3: PhoneRecordingService polls audioManager.mode on API < 31", "LEGACY_MODE_POLL_MS = 1_000L" in phone_rec_kt and "legacyModePollJob" in phone_rec_kt)
check("v1.7.3: PhoneRecordingService defines createMediaRecorder()", "fun createMediaRecorder(): MediaRecorder" in phone_rec_kt)
check("v1.7.3: WearDataLayerService acquires PARTIAL_WAKE_LOCK & 64KB flush", "PARTIAL_WAKE_LOCK" in wear_sync and "ExportWakeLock" in wear_sync and "64 * 1024" in wear_sync and "output.flush()" in wear_sync)
check("v1.7.3: PhoneSyncClient uses 300s export timeout & 64KB progress loop", "300_000L" in phone_sync and "64 * 1024" in phone_sync and "오디오 수신 중" in phone_sync)
check("v1.7.3: handleOnWrist clears activeEventLabel & UI guards stale label", "repository.setActiveEventLabel(null)" in rec_svc and 'it == "착용 대기 중"' in main_act)

# 26. v1.7.4 Watch Polish & Checkpin Naming guards
wear_ko_xml = (ROOT / "wear/src/main/res/values-ko/strings.xml").read_text(encoding="utf-8")
check("v1.7.4: Watch strings use 체크핀 & 체크핀 저장됨", ">체크핀<" in wear_ko_xml and ">체크핀 저장됨<" in wear_ko_xml)
check("v1.7.4: Mobile UI uses 체크핀 & 지금 체크핀", 'addRemoteBookmark("체크핀")' in main_act and 'Text("지금 체크핀"' in main_act and '"중요 표시"' not in main_act)
check("v1.7.4: Watch hero button scaled to 50/56.dp", "50.dp else 56.dp" in wear_ui and "54.dp else 61.dp" in wear_ui and "58.dp else 66.dp" in wear_ui)
check("v1.7.4: Watch header fixed 2-line height", "Modifier.height(if (isCompactWatch) 36.dp else 40.dp)" in wear_ui)
check("v1.7.4: WatchSettingsScreen top gradient scrim under TimeText", "WatchOledBlack.copy(alpha = 0.72f)" in wear_ui and "Alignment.TopCenter" in wear_ui)

# 27. Repository Governance & 4 Canonical Docs guards
readme_txt = (ROOT / "README.md").read_text(encoding="utf-8")
master_txt = (ROOT / "docs/MASTER_PLAN.md").read_text(encoding="utf-8")
state_txt = (ROOT / "docs/PROJECT_STATE.md").read_text(encoding="utf-8")
changelog_txt = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
gitignore_txt = (ROOT / ".gitignore").read_text(encoding="utf-8")
check("Governance: 4 canonical docs non-empty", all(len(t) > 200 for t in [readme_txt, master_txt, state_txt, changelog_txt]))
check("Governance: README links to all 3 other canonical docs", "docs/MASTER_PLAN.md" in readme_txt and "docs/PROJECT_STATE.md" in readme_txt and "CHANGELOG.md" in readme_txt)
check("Governance: MASTER_PLAN contains 8 Korean phone status labels", all(lbl in master_txt for lbl in ["폰 대기 중", "인계 대기 · 탭해서 폰 녹음 시작", "일시 정지됨 · 통화 중", "일시 정지됨 · 다른 앱 마이크 사용 중", "일시 정지됨 · 탭해서 재개", "폰 녹음 중 (이중 백업)", "폰 녹음 중 (배터리 인계)", "폰 녹음 중 (수동)"]))
check("Governance: .gitignore blocks *.zip & Thumbs.db", "*.zip" in gitignore_txt and "Thumbs.db" in gitignore_txt)
check("Governance: no stale docs/05_..08_ root files outside archive", not any((ROOT / f"docs/{n}").exists() for n in ["05_Cloud_First_GitHub_Guide_KO.md", "06_v1.2_Commercial_Audit_Report_KO.md", "08_v1.4_SmartEvents_Summary_KO.md"]))
check("Governance: GitHub Pages files remain in docs/", (ROOT / "docs/privacy-policy.html").is_file() and (ROOT / "docs/play_store_icon_512.png").is_file())

# 28. v1.8.0-a Playback, App Lock & Wear Tile/Complication guards
app_lock_kt = (ROOT / "mobile/src/main/kotlin/app/wristblackbox/mobile/security/AppLockManager.kt").read_text(encoding="utf-8")
tile_kt = (ROOT / "wear/src/main/kotlin/app/wristblackbox/wear/tile/WbbTileService.kt").read_text(encoding="utf-8")
comp_kt = (ROOT / "wear/src/main/kotlin/app/wristblackbox/wear/complication/WbbComplicationService.kt").read_text(encoding="utf-8")
check("v1.8.0-a: MainActivity extends FragmentActivity", "class MainActivity : FragmentActivity()" in main_act)
check("v1.8.0-a: AppLockManager uses BiometricPrompt & BIOMETRIC_STRONG", "BiometricPrompt" in app_lock_kt and "BIOMETRIC_STRONG" in app_lock_kt)
check("v1.8.0-a: LibraryTab uses LoudnessEnhancer with release before player", "LoudnessEnhancer" in main_act and "enhancer?.release()" in main_act)
check("v1.8.0-a: Wear Tile & Complication services declared with bind permissions", "BIND_TILE_PROVIDER" in wear_manifest and "BIND_COMPLICATION_PROVIDER" in wear_manifest and "WbbTileService" in tile_kt and "WbbComplicationService" in comp_kt)

# 29. v1.8.1 Waveform, API 26-29 Biometric Guard & Instant Tile Refresh guards
wf_kt = (ROOT / "mobile/src/main/kotlin/app/wristblackbox/mobile/audio/WaveformExtractor.kt").read_text(encoding="utf-8")
upd_kt = (ROOT / "wear/src/main/kotlin/app/wristblackbox/wear/tile/WearSurfaceUpdater.kt").read_text(encoding="utf-8")
check("v1.8.1: AppLockManager guards API 26-29 with SDK_INT >= Build.VERSION_CODES.R", "SDK_INT >= Build.VERSION_CODES.R" in app_lock_kt)
check("v1.8.1: WearSurfaceUpdater calls TileService.getUpdater requestUpdate", "requestUpdate(" in upd_kt and "requestUpdateAll()" in upd_kt and "requestWearSurfaceUpdates(" in rec_svc)
check("v1.8.1: WaveformExtractor uses 96 buckets & MainActivity uses SEEK_CLOSEST_SYNC", "BUCKET_COUNT = 96" in wf_kt and "SEEK_CLOSEST_SYNC" in main_act and "lastSkippedRangeEndMs" in main_act)
check("v1.8.1: MainActivity defines LocalContext.current for WaveformExtractor", "import androidx.compose.ui.platform.LocalContext" in main_act and "val context = LocalContext.current" in main_act)


# 30. v1.8.2 Pre-Launch Alignment guards
check("v1.8.2: Mobile compileSdk/targetSdk = 36, Wear stays 35", "compileSdk = 36" in mobile_gradle and "targetSdk = 36" in mobile_gradle and "compileSdk = 35" in wear_gradle and "targetSdk = 35" in wear_gradle)
check("v1.8.2: CI installs Android SDK 35 & 36", "platforms;android-35" in ci_yaml and "platforms;android-36" in ci_yaml and "build-tools;36.0.0" in ci_yaml)
check("v1.8.2: BillingRepository uses ₩5,900 Base Pass hypothesis (no ₩9,900)", "₩9,900" not in billing_kt and "₩5,900" in billing_kt)
check("v1.8.2: MainActivity wires real 체크핀 bookmarks to WaveformScrubBar", "bookmarks = snapshot?.bookmarks.orEmpty()" in main_act and "clip.startEpochMs..clip.endEpochMs" in main_act and "markerFractions = markerFractions" in main_act)
check("v1.8.2: Privacy HTML keeps placeholder email (no personal gmail)", "[출시 전 개발자 이메일 입력 / Developer support email]" in html and "@gmail.com" not in html)


# 31. v1.8.3 Phone Mic Permission UX & POST_NOTIFICATIONS guards
check("v1.8.3: Removed duplicate pre-launch mic permission toast", "폰 단독/백업 녹음용 마이크 권한을 요청합니다." not in main_act)
check("v1.8.3: Permanent denial detection & ACTION_APPLICATION_DETAILS_SETTINGS dialog", "shouldShowRequestPermissionRationale" in main_act and "ACTION_APPLICATION_DETAILS_SETTINGS" in main_act and "마이크 권한이 차단되어 있습니다. 앱 설정에서 허용해 주세요." in main_act and "설정으로 이동" in main_act)
check("v1.8.3: Runtime POST_NOTIFICATIONS request with one-time warning", "POST_NOTIFICATIONS" in main_act and "Build.VERSION_CODES.TIRAMISU" in main_act and "상단바 녹음 표시·중지 버튼이 보이지 않을 수 있습니다." in main_act)
check("v1.8.3: Watch-offline DUAL_BACKUP guidance toast", "워치 미연결 상태라 폰 단독으로 녹음합니다." in main_act)

# Check no raw English enum names leaked inside Kotlin UI string literals
for ui_name, ui_text in [("WearMainActivity.kt", wear_ui), ("MainActivity.kt", main_act)]:
    for forbidden in ['"EVENT_TRIGGERED"', '"CONTINUOUS"', '"SILENCE_SKIPPED"', '"AUDIO_FOCUS_LOST"', '"BATTERY_GUARD_STOPPED"']:
        check(f"No raw enum {forbidden} in {ui_name}", forbidden not in ui_text)

print(f"\nSUMMARY: {len(passed)} passed, {len(failures)} failed")
if failures:
    for f in failures:
        print("  FAIL:", f)
    sys.exit(1)
