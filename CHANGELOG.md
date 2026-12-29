# CHANGELOG

모든 버전 이력은 실제 Git 커밋과 GitHub Actions `Android Cloud CI` 실행 결과를 기준으로 기록한다.  
실기기 검증 여부는 별도 표기한다.

## [v1.8.1] — 2026-12-29 *(CI #35 실패 핫픽스 포함 · CI #36 및 실기기 검증 대기)*
- **핫픽스:** `ImportedClipsTab`에 `LocalContext` import 및 `val context = LocalContext.current` 추가 (`1dffaa8` CI #35 Issue #7 컴파일 에러 수정).
- **변경:**
  - **API 26–29 `BiometricManager` 안전 분기:** `SDK_INT >= Build.VERSION_CODES.R` 분기 및 구버전 폴백(`"이 기기에서는 앱 잠금을 지원하지 않아요"`) 추가.
  - **워치 Tile & 컴플리케이션 즉시 갱신:** `WearSurfaceUpdater.requestWearSurfaceUpdates(context)`를 `RecordingService` 녹음 시작/중지/착용 대기 전환 시 호출.
  - **파형 스크러빙 · 무음 스킵 재생:** `WaveformExtractor.kt`(96개 버킷 스트리밍 집계 + `cacheDir/waveforms/` 캐시 + `체크핀` 마커 오버레이 + `SEEK_CLOSEST_SYNC` + `lastSkippedRangeEndMs` 가드, 원본 `.m4a`/SHA-256 불변).

## [v1.8.0] (`v1.8.0-a`) — 2026-12-29
- **Commit:** `d7c6fe6` · **CI #34 PASSED** (`52465410210`, `9m 58s`, `debug-apks` `28 MB`, `core-test-and-lint-reports` `76.9 KB`)
- **변경:**
  - **폰 재생 컨트롤:** `±10초` 이동(`coerceIn(0, duration)`) 및 `LoudnessEnhancer` 기반 `음량 증폭`(+9 dB) 토글 추가(미지원 예외 폴백, `player.release()` 전 해제).
  - **폰 앱 잠금(기본 OFF):** `MainActivity` → `FragmentActivity` 전환, `BiometricPrompt`(`BIOMETRIC_STRONG | DEVICE_CREDENTIAL`), 5초 백그라운드 유예, ON/OFF 토글 본인 확인, `EXTRA_START_PHONE_HANDOFF` 잠금 외부 즉시 실행 보장.
  - **워치 Tile & 컴플리케이션:** `WbbTileService` / `WbbComplicationService` 추가(`대기 중`·`녹음 중`·`감시 중`·`착용 대기 중` 표시, `FLAG_IMMUTABLE` 진입, `consentAccepted` 보호).
  - **의존성:** `androidx.biometric:1.1.0`, `androidx.fragment:fragment-ktx:1.8.5`, `androidx.wear.tiles:1.4.1`, `androidx.wear.protolayout:1.2.1`, `watchface-complications-data-source-ktx:1.2.1`, `guava:33.3.1-android`.
  - *참고:* `v1.8.0-b` (`파형 스크러빙 · 무음 스킵 재생`)는 다음 단계로 분리 예정.

## [v1.7.4] — 2026-12-29
- **Commit:** `fd766fe` · **CI #30 PASSED** (`52344722558`, `6m 40s`)
- **변경:**
  - 타임스탬프 북마크 명칭을 **`체크핀`**(워치) / **`지금 체크핀`**(폰) / **`체크핀 저장됨`**으로 통일 (`보호`/`보호됨` 유지).
  - 워치 히어로 녹음/중지 버튼 축소 (`56.dp`, 소형 `50.dp`) 및 하단 칩과 비례 정렬.
  - 워치 상단 헤더 컨테이너 2줄 높이 고정 (`40.dp`, 소형 `36.dp`) — 대기 ↔ 녹음 전환 시 버튼 위치 고정.
  - `WatchSettingsScreen` 상단 패딩 보강 및 `TimeText` 아래 그라데이션 스크림 추가.
  - *실기기 검증:* 대기 (`docs/PROJECT_STATE.md` 3절 참고).

## [v1.7.3] — 2026-12-28
- **Commit:** `0d5beb7` · **CI #29 PASSED** (`52329791430`, `6m 35s`)
- *(이전 시도: `7d28cf1` CI #27 `createMediaRecorder()` 누락 실패 / `570334b` CI #28 구버전 로컬 번들 실패 → `0d5beb7` 통합본으로 해결)*
- **변경:**
  - Watch-Master 배터리 인계(`PATH_BATTERY_HANDOFF`) 및 Android 14+ 차단 fallback 알림 + `MainActivity.onNewIntent` warm tap 처리.
  - 폰 마이크 중재: `PhoneStartReason`, `PhoneRecState`, `getPhoneCardStatusLabel` 8종, API 31+ `OnModeChangedListener`, API 30 이하 1초 폴링, `2s/5s/10s` 재개 백오프.
  - 워치 `PARTIAL_WAKE_LOCK`(5분) + `64 KB` 버퍼 + `output.flush()` + 폰 `300초` 타임아웃 및 수신 진행률 표시.
  - `handleOnWrist` 시 `activeEventLabel` 초기화 및 UI stale 라벨 가드.
  - `PhoneRecordingService.createMediaRecorder()` 복원.

## [v1.7.2] — 2026-12-27
- **Commit:** `0fa79cd` · **CI #26 PASSED** (`52238596210`, `6m 52s`)
- **변경:**
  - 무료 내보내기 한도 30분 상향 및 `FreeSlicePickerDialog`.
  - `BuildConfig.DEBUG` 전용 Pro 테스트 오버라이드 추가.
  - 무음 공백 중복 정리, 2줄 필터/정렬, 워치 하단 액션 베젤 패딩 보강.

## [v1.7.1] — 2026-12-26
- **Commit:** `4f40f79` · **CI #25 PASSED** (`52137415479`, `5m 34s`)
- **변경:**
  - 워치 방사형 앰비언트 글로우 및 `WatchSettingsScreen`, `ic_settings.xml` 추가.

## [v1.7.0] — 2026-12-26
- **Commit:** `165f1f6` · **CI #24 PASSED** (`52132065212`, `6m 34s`)
- **변경:**
  - `PhoneRecordingService.kt`(선택적 폰 보조/이중 백업 녹음) 및 `ImportedClip.sourceDevice` 하위 호환 추가.
  - 무결성 SHA-256 공유 인텐트, 시나리오 프리셋, 시간대 필터 추가.
  - `docs/privacy-policy.html` v1.7.0 갱신.

## [v1.6.5] — 2026-12-25
- **Commit:** `2fed6d7` · **CI #23 PASSED** (`52127273424`, `6m 27s`)
- **변경:** 안정화 마일스톤(상세 이력은 Git log 참고).

## [v1.6.0 ~ v1.6.4]
- 소형 40mm 워치 스케일링, `ACTION_QUICK_TOGGLE`, `INITIAL_OFF_WRIST_GRACE_MS`(10s), 에포크 시드 `snapshotSeq`, `formatRangeLabel`, `WristWearMonitor.isSensorAvailable` 및 권한 알림 추가.
- *참고:* 개별 커밋 SHA는 `git log`에서 확인 가능.

## [v1.5.0]
- **CI #18 PASSED** (아카이브 문서 `docs/archive/09_v1.5_Product_Roadmap_and_Pricing_KO.md` 기준).
- **변경:** `SafBackupStore`(`DocumentsContract`), `OpenDocumentTree` 폴더 내보내기, 워치 단일 화면 컴팩트 레이아웃.

## [v1.4.2 ~ v1.4.4]
- `coerceInputValues = true`, `ExportErrorPayload`, `EventDetector.resetDebounce()`, `AacPcmEncoder` 재시도 상한, `NonCancellable` 종료 처리, `exportMutex`, `hasSeenOnWrist` 초기 오탐 가드, `BODY_SENSORS_BACKGROUND` 선언.
- *참고:* 개별 커밋 SHA는 `git log`에서 확인 가능.
