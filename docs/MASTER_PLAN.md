# Wrist BlackBox (리스트 블랙박스) — MASTER PLAN

> 단일 정본(Single Source of Truth) 마스터 설계·운영 문서.  
> 기준 버전: **`v1.8.3`** (Mobile `versionCode = 1010803` / Wear OS `versionCode = 2010803`, base `d368a5d` **CI #37 Green**) · 최종 갱신: 2027-01-02

## 1. 제품 목표 및 핵심 가치
- **한 줄 정의:** Wear OS 워치를 1차 블랙박스(주녹음 기기)로 삼고, 배터리 부족·통화·외부 앱 충돌 상황에서도 스마트폰과 안전하게 인계·보존하는 로컬 우선(Local-First) 오디오 기록기.
- **핵심 원칙:**
  1. **워치 주도(Watch-Master):** 평시 녹음은 워치가 담당하며, 단순 블루투스 끊김만으로 폰이 무단 녹음을 시작하지 않는다.
  2. **무손실·로컬 우선:** 모든 오디오 원본은 기기 내부 저장소에만 보관되며, 전송 중 끊겨도 워치 원본을 보존한다.
  3. **투명한 권한·OS 준수:** `READ_PHONE_STATE` 없이 `AudioManager`와 `AudioRecordingCallback`만으로 마이크 중재를 수행하고, Android 14+ 백그라운드 마이크 제한을 정직하게 사용자에게 안내한다.

## 2. 3단계 수익화 전략 (단위 경제성 반영)
| 구분 | 가격 (안) | 포함 기능 | 원가 구조 |
| :--- | :--- | :--- | :--- |
| **무료 (Free)** | ₩0 | 워치 단독 녹음, 스마트 이벤트, 착용 감지, **최대 30분 구간 내보내기**(v1.7.2 상향), 체크핀, 보호 *(1차 출시 광고 미포함)* | 서버비 ₩0 |
| **기본 패스 (Base Pass)** | **일회성 ₩5,900 가설** *(Play 콘솔 승인 후 확정)* | 무제한 길이 내보내기, 멀티 파트 이벤트 일괄 가져오기, 로컬 폴더 백업(SAF) *(자동 클라우드 업로드 1차 출시 제외)* | 서버비 ₩0 |
| **AI 팩 (AI Pack)** | **월 ₩4,900 ~ ₩5,900 (추후 별도 검증)** *(사용량 한도 필수)* | *(1차 출시 제외)* 추후 음성→텍스트(STT), 핵심 요약, 다국어 번역, 원터치 전송 | 변동비(LLM/STT API) — 쿼터 검증 후 도입 |

## 3. 워치 주도형(Watch-Master) 아키텍처 & 4대 핵심 흐름

### Flow 1. 워치 배터리 부족 → 폰 인계 (Battery Handoff)
```mermaid
flowchart TD
    A["워치 배터리 <= 임계값 (10/15/20%)"] --> B["워치 handleBatteryGuardStop() 안전 저장"]
    B --> C{"폰 연결됨?"}
    C -- "예" --> D["PATH_BATTERY_HANDOFF 전송"]
    C -- "아니오" --> E["워치 알림: 배터리 부족 · 녹음 안전 종료"]
    D --> F["폰 PhoneRecordingService 인계 시도"]
    F --> G{"Android 14+ 백그라운드 마이크 허용?"}
    G -- "허용" --> H["PhoneRecState.RECORDING (BATTERY_HANDOFF)"]
    G -- "차단" --> I["BLOCKED_BG_MIC + 알림: 탭해서 폰 녹음 시작"]
    I --> J["알림 탭 → MainActivity onNewIntent(EXTRA_START_PHONE_HANDOFF)"]
    J --> H
```

### Flow 2. 워치 복귀 시 자동 정리 (Reconnect Auto-Stop)
```mermaid
flowchart TD
    A["워치 상태 스냅샷 수신 (isRecording / isOffWristWaiting)"] --> B{"폰이 BATTERY_HANDOFF로 녹음 중?"}
    B -- "아니오 (MANUAL / DUAL_BACKUP)" --> Z["폰 녹음 유지"]
    B -- "예" --> C{"워치 녹음 또는 착용 대기 재개?"}
    C -- "아니오" --> Z
    C -- "예" --> D["폰 배터리 인계 녹음 자동 종료 및 로컬 클립 확정"]
```

### Flow 3. 통화 · 외부 앱 마이크 중재 (Mic Arbitration)
```mermaid
flowchart TD
    A["폰 녹음 중 (RECORDING)"] --> B{"통화 모드 감지?"}
    B -- "API 31+: OnModeChangedListener" --> C["PAUSED_CALL"]
    B -- "API 30 이하: 1초 폴링(legacyModePollJob)" --> C
    A --> D{"다른 앱 마이크 점유 (AudioRecordingCallback)?"}
    D -- "예" --> E["PAUSED_OTHER_MIC"]
    C --> F["통화/점유 종료 감지"]
    E --> F
    F --> G["단계적 재개 백오프: 2s → 5s → 10s"]
    G -- "성공" --> A
    G -- "실패" --> H["PAUSED_RESUME_FAILED (알림 탭해서 재개)"]
```

### Flow 4. 워치 → 폰 대용량 오디오 안정 전송 (WakeLock + 64 KB)
```mermaid
flowchart TD
    A["폰 PATH_REQUEST_EXPORT (300초 타임아웃)"] --> B["워치 WearDataLayerService: PARTIAL_WAKE_LOCK 획득(5분)"]
    B --> C["64 KB 버퍼 스트리밍 + output.flush()"]
    C --> D["폰 수신 진행률 표시 (오디오 수신 중 X / Y MB)"]
    D --> E{"전송 완료?"}
    E -- "예" --> F["PATH_EXPORT_ACK + 체크섬 검증 + 클립 저장"]
    E -- "아니오/끊김" --> G["오디오 전송 중 연결이 끊어졌습니다 (워치 원본 보존)"]
    F --> H["finally: WakeLock 안전 해제 & 채널 종료"]
    G --> H
```

## 4. 데이터 흐름 & 인터페이스 계약

### 4.1 `DataLayerProtocol` (`core/.../DataLayerProtocol.kt`)
- `PATH_INDEX_SNAPSHOT = "/wristblackbox/v1/index_snapshot"`
- `PATH_REQUEST_INDEX = "/wristblackbox/v1/request_index"`
- `PATH_REQUEST_EXPORT = "/wristblackbox/v1/request_export"`
- `PATH_EXPORT_MANIFEST = "/wristblackbox/v1/export_manifest"`
- `PATH_EXPORT_CHANNEL = "/wristblackbox/v1/export_audio_channel"`
- `PATH_EXPORT_ACK = "/wristblackbox/v1/export_ack"`
- `PATH_EXPORT_ERROR = "/wristblackbox/v1/export_error"`
- `PATH_TOGGLE_PIN = "/wristblackbox/v1/toggle_pin"`
- `PATH_UPDATE_SETTINGS = "/wristblackbox/v1/update_settings"`
- `PATH_REMOTE_BOOKMARK = "/wristblackbox/v1/add_bookmark"`
- `PATH_BATTERY_HANDOFF = "/wristblackbox/v1/battery_handoff"`
- JSON 코덱: `ignoreUnknownKeys = true`, `encodeDefaults = true`, `explicitNulls = false`, `coerceInputValues = true`

### 4.2 `PhoneStartReason` / `PhoneRecState`
- `PhoneStartReason`: `NONE`, `MANUAL`, `DUAL_BACKUP`, `BATTERY_HANDOFF`
- `PhoneRecState`: `IDLE`, `RECORDING`, `PAUSED_CALL`, `PAUSED_OTHER_MIC`, `PAUSED_RESUME_FAILED`, `BLOCKED_BG_MIC`

### 4.3 `getPhoneCardStatusLabel(state, reason)` (8개 한국어 문구 정본)
| `PhoneRecState` | `PhoneStartReason` | 표시 문구 |
| :--- | :--- | :--- |
| `IDLE` | (전체) | `폰 대기 중` |
| `BLOCKED_BG_MIC` | (전체) | `인계 대기 · 탭해서 폰 녹음 시작` |
| `PAUSED_CALL` | (전체) | `일시 정지됨 · 통화 중` |
| `PAUSED_OTHER_MIC` | (전체) | `일시 정지됨 · 다른 앱 마이크 사용 중` |
| `PAUSED_RESUME_FAILED` | (전체) | `일시 정지됨 · 탭해서 재개` |
| `RECORDING` | `DUAL_BACKUP` | `폰 녹음 중 (이중 백업)` |
| `RECORDING` | `BATTERY_HANDOFF` | `폰 녹음 중 (배터리 인계)` |
| `RECORDING` | 그 외 (`MANUAL` 등) | `폰 녹음 중 (수동)` |

## 5. UI & 브랜드 기준 (`v1.7.4`)
- **명칭 통일:** 타임스탬프 북마크는 **`체크핀`** (워치) / **`지금 체크핀`** (폰 히어로 버튼) / **`체크핀 저장됨`** (토스트·피드백). 파일 삭제 방지 잠금은 **`보호` / `보호됨`** 으로 명확히 분리.
- **내부 Enum 노출 금지:** UI 문자열에 `EVENT_TRIGGERED`, `CONTINUOUS`, `SILENCE_SKIPPED`, `AUDIO_FOCUS_LOST`, `BATTERY_GUARD_STOPPED` 등 영문 Enum 원문 노출 금지.
- **워치 화면 비례:** 히어로 녹음/중지 버튼 **`56.dp`** (소형 40mm `50.dp`), 펄스 `61.dp`/`54.dp`, 컨테이너 `66.dp`/`58.dp`.
- **상단 헤더 고정:** 대기 ↔ 녹음(dB 표시) 전환 시 버튼이 위아래로 움직이지 않도록 헤더 `Column` 높이를 **`40.dp`** (소형 `36.dp`)로 고정.
- **설정 화면 클리핑 방지:** `WatchSettingsScreen` 상단 패딩 `40.dp`/`34.dp` + `TimeText` 아래 **`Brush.verticalGradient` 상단 스크림**(`38.dp`/`32.dp`).
- **브랜드 자산:** 투명 배경 방패 로고(`ic_brand_shield.png`)를 워치/폰 공통 사용. Play Store 아이콘(`docs/play_store_icon_512.png`)은 불투명 RGB 512×512 유지.

## 6. 멀티 기기 호환성 체크리스트
- **OS / ABI:** Wear OS 3.0+ (`minSdk 30`), Android 8.0+ 폰 (`minSdk 26`, 비공개 테스트 권장 Android 11+), `arm64-v8a` · `armeabi-v7a` 지원.
- **40mm 소형 워치:** `screenHeightDp < 210` 조건에서 히어로 버튼·헤더·상하 여백 자동 축소.
- **API 30(Android 11) 이하 통화 감지:** `OnModeChangedListener` 미지원 구간에서 `LEGACY_MODE_POLL_MS = 1_000L` 폴링 루프 동작.
- **탈착 센서 편차:** `hasSeenOnWrist` 가드로 초기 캐시 `0.0` 오탐 방지, 미지원 기기는 `미지원` 표기.
- **Android 14+ 백그라운드 마이크 제한:** 차단 시 `BLOCKED_BG_MIC` 전환 및 알림 탭 → `MainActivity.onNewIntent`로 안전 복귀.

## 7. Play Store 컴플라이언스
- `wear`/`mobile` 매니페스트 모두 **`READ_PHONE_STATE` 미사용**.
- `mobile`의 `RECORD_AUDIO`는 **선택적 권한**이며, 직접 시작 또는 배터리 인계 활성화 시에만 사용함을 UI에 명시.
- `docs/privacy-policy.html`에 `BODY_SENSORS` 로컬 전용 처리 안내 포함, 개인 Gmail 주소 미노출.
- `docs/play_store_icon_512.png`: 512×512 불투명 RGB.
- 정식 서명 키스토어(`*.jks`, `*.keystore`, `keystore.properties`)는 Git 커밋 절대 금지(`.gitignore` 보호).

## 8. 검증 기준
- `python3 scripts/verify_project_integrity.py` **0 failed** (모든 필수 파일·XML·YAML·정본 문서·버전·금지어 검사).
- GitHub Actions `Android Cloud CI` 통과: `:core:test`, Android Lint, Debug APK 빌드, Unsigned R8 Release 체크.
- 핵심 실기기 시나리오(전송·인계·통화/카메라 중재·UI 비례)는 GitHub CI와 분리하여 `docs/PROJECT_STATE.md`에서 별도 추적.

## 9. 저장소 거버넌스 정책 (Repository Governance Policy)
1. **4대 정본 문서 원칙:** 살아 있는 문서는 `docs/MASTER_PLAN.md`, `docs/PROJECT_STATE.md`, `CHANGELOG.md`, `README.md` 4개만 유지한다.
2. **구버전 문서 아카이브:** 날짜/버전별 스냅샷 문서는 `docs/archive/`로 이동해 Git 이력과 원본을 보존하며, 중복 생성을 금지한다.
3. **고정 배포 경로 보호:** GitHub Pages가 참조하는 `docs/privacy-policy.html`, `docs/play_store_icon_512.png` 및 `docs/store_assets/`는 이동·이름 변경하지 않는다.
4. **Docs-First 원칙:** 기능/UX 변경 전 정본 문서를 먼저 갱신하고, 코드·테스트·CI 결과를 1:1로 맞춘다.
5. **빌드·ZIP 분리:** 로컬 패치 ZIP, 키스토어, 빌드 산출물, OS 잡파일은 `.gitignore`로 차단한다.

## 10. 경쟁사 벤치마킹 및 기능 우선순위 (`v1.8` / `v2.0`)

### 10.1 주요 경쟁사 분석
| 서비스 | 핵심 강점 | 과금 / 구조 | Wrist BlackBox 차별점 |
| :--- | :--- | :--- | :--- |
| **DayHack (JoCoding)** | Apple Watch · Wear OS · 모바일 AI 녹음·요약·검색·질문 | `₩7,700/월 · ₩77,000/년` 구독형 | **비구독 1회 결제 ₩5,900** + 선택형 AI Pack, **15초 RAM 프리롤 · 배터리 인계 · SHA-256 무결성 · 로컬 우선** |
| **보이스 블랙박스 (taejinsoft, 폰 전용)** | 10분 분할 저장, **±10초 이동 · 음량 증폭**, 드라이브 자동 백업, 통화 자동 일시정지 | 폰 단독 | 워치 주도(Watch-Master) 듀얼 기기 아키텍처 + 스마트 이벤트(15초 프리롤) |
| **글로벌 벤치마크 (ClawHark, Easy Voice Recorder, Plaud, Otter 등)** | Wear OS Tile/컴플리케이션, 파형 스크러빙·무음 스킵 재생, 앱 잠금 | 프리미엄 구독 또는 하드웨어 결합 | 별도 전용 기기 없이 기존 Wear OS 워치 활용, 서버비 ₩0 기본 티어 |

### 10.2 ROI 기준 차기 로드맵 (`v1.8` / `v2.0`)
| 단계 | ROI 순위 | 기능 | 목적 / 기대 효과 |
| :--- | :--- | :--- | :--- |
| **`v1.8` (출시 전 우선)** | 1 | **Wear OS Tile & 컴플리케이션 원탭 실행** | 워치 페이스에서 즉시 녹음 시작·중지 진입 속도 단축 |
| **`v1.8` (출시 전 우선)** | 2 | **재생 화면 ±10초 이동 · 음량 증폭** | 작은 소리·회의/증거 녹음 청취 편의성 대폭 개선 |
| **`v1.8` (출시 전 우선)** | 3 | **파형 스크러빙 · 무음 스킵 재생** | 긴 녹음에서 핵심 구간 탐색 시간 단축 |
| **`v1.8` (출시 전 우선)** | 4 | **생체/PIN 앱 잠금** | 민감한 녹음 파일 프라이버시 보호 강화 |
| **`v2.0` (AI Pack 구독형)** | 5 | **한국어 STT · 화자 분리 · 요약 · 대화 검색/질문** | DayHack 대응, 월 쿼터 적용으로 LLM/STT 변동비 방어 |
| **`v2.0` (AI Pack / Base 확장)** | 6 | **`drive.file` OAuth 자동 클라우드 백업** | SAF 수동 폴더 지정을 넘어선 원터치 Google 드라이브 연동 |

## 11. `v1.8` 상세 설계 (출시 전 UX · 보안 4대 기능)

> 기준: **Docs-First 설계 확정본** (`v1.7.4` 코드 미변경 상태).  
> 모든 신규 기능은 기존 녹음·배터리 인계·SHA-256 무결성 검증을 절대 방해하거나 원본 `.m4a` 파일을 변형하지 않는다.

### 11.1 구현 순서 (2단계 롤아웃)
1. **`v1.8.0-a` (저위험 · 빠른 체감):** `±10초 이동 · 음량 증폭` + `생체/PIN 앱 잠금` + `Wear OS Tile / 컴플리케이션 원탭 실행`
2. **`v1.8.0-b` (백그라운드 분석 · 인터랙티브 UI):** `파형 스크러빙 · 무음 스킵 재생` (`WaveformExtractor` + 캐시 + `체크핀` 마커 오버레이)

---

### 11.2 Wear OS Tile & 컴플리케이션 원탭 실행
- **사용 API:** AndroidX Wear Tiles / ProtoLayout & Watch Face Complication DataSource API (**추가 민감 권한 0개**).
- **표시 상태:** 현재 워치 스냅샷(`대기 중` / `녹음 중` / `감시 중` / `착용 대기 중`)을 간결하게 표시.
- **탭 동작:** `WearMainActivity` 실행 또는 기존 `ACTION_QUICK_TOGGLE` 인텐트 호출.
- **예외 처리(Fallback):** 첫 실행 동의 미완료(`consentAccepted == false`) 시 조용히 마이크를 켜지 않고 `ConsentScreen`으로 안전 이동.

```mermaid
flowchart TD
    A["Tile / Complication 탭"] --> B{"consentAccepted?"}
    B -- "아니오" --> C["WearMainActivity (ConsentScreen 표시)"]
    B -- "예" --> D["ACTION_QUICK_TOGGLE → 녹음/감시 시작·중지"]
    D --> E["스냅샷 갱신 → TileService.getUpdater().requestUpdate()"]
```

```kotlin
// 의사코드 (Tile / Complication 탭 라우팅)
fun buildLaunchIntent(context: Context, consentAccepted: Boolean): Intent =
    if (!consentAccepted) {
        Intent(context, WearMainActivity::class.java)
    } else {
        Intent(context, WearMainActivity::class.java).apply {
            action = WearMainActivity.ACTION_QUICK_TOGGLE
        }
    }
```

- **대상 파일:** `wear/src/main/kotlin/app/wristblackbox/wear/tile/QuickRecordTileService.kt` (신규), `wear/src/main/kotlin/app/wristblackbox/wear/complication/RecordComplicationService.kt` (신규), `wear/src/main/AndroidManifest.xml`, `wear/build.gradle.kts`.
- **검증 기준:** 타일/컴플리케이션 추가 후 4개 상태 문구 일치, 미동의 상태에서 마이크 무단 실행 없음, CI 빌드·Lint 통과.

---

### 11.3 재생 화면 `±10초 이동 · 음량 증폭`
- **`±10초 이동`:** `MediaPlayer.seekTo((currentPos ± 10_000).coerceIn(0, duration))`.
- **`음량 증폭`:** Android 표준 `LoudnessEnhancer(mediaPlayer.audioSessionId)` 기반 토글 (`OFF` / `+6 dB` / `+12 dB` 단계 또는 ON/OFF 스위치).
- **예외 처리(Fallback):** 기기·드라이버 미지원 시 발생하는 `RuntimeException` / `UnsupportedOperationException`을 포착해 크래시 없이 증폭 버튼만 비활성/숨김 처리.

```mermaid
flowchart TD
    A["재생 시작 (MediaPlayer.prepareAsync 완료)"] --> B["LoudnessEnhancer(audioSessionId) 초기화 시도"]
    B -- "성공" --> C["증폭 버튼 활성화 (OFF / +6dB / +12dB)"]
    B -- "미지원 예외" --> D["증폭 버튼 숨김/비활성 (일반 재생 유지)"]
    E["-10초 / +10초 버튼 탭"] --> F["seekTo((currentPos ± 10_000).coerceIn(0, duration))"]
```

```kotlin
// 의사코드 (안전한 음량 증폭)
fun attachEnhancer(sessionId: Int): LoudnessEnhancer? = runCatching {
    LoudnessEnhancer(sessionId).apply {
        setTargetGain(0) // mB 단위: +6dB = 600, +12dB = 1200
        enabled = false
    }
}.getOrNull()
```

- **대상 파일:** `mobile/src/main/kotlin/app/wristblackbox/mobile/ui/MainActivity.kt` (재생 컨트롤 영역).
- **검증 기준:** 0초/끝 지점 경계에서 `-10초`/`+10초` 크래시 없음, 미지원 기기 예외 시 일반 재생 정상 동작, 클립 전환/종료 시 `enhancer.release()` 호출.

---

### 11.4 파형 스크러빙 · 무음 스킵 재생
- **경량 피크 추출기 (`WaveformExtractor.kt`):** 백그라운드 코루틴에서 `MediaExtractor` + `MediaCodec`으로 `.m4a` 진폭을 디코딩하여 **96개 정규화 피크 바(`0f..1f`)** 로 다운샘플링.
- **캐시:** 클립 ID 또는 SHA-256 접두어 키 기반의 작은 사이드카 JSON/바이너리 캐시 파일로 저장 → 같은 클립 재오픈 시 즉시 렌더링.
- **인터랙티브 스크러빙:** 96개 바를 Canvas로 렌더링하고 **`체크핀` 타임스탬프 마커**를 바 위에 오버레이.
- **`무음 스킵 재생` 토글:** 연속된 저에너지 구간(예: **`< 0.08f`가 `1.5초` 이상 지속**)을 감지하여 재생 중에만 `seekTo(silenceEndMs)`로 부드럽게 건너뛴다. **원본 `.m4a` 파일 및 SHA-256 해시는 절대 수정하지 않는다.**
- **예외 처리(Fallback):** 60분+ 장시간 클립은 추출 중 스켈레톤/진행 바 표시, 피크 로딩 중에도 일반 재생은 즉시 가능.

```mermaid
flowchart TD
    A["클립 재생 화면 진입"] --> B{"파형 캐시 존재?"}
    B -- "예" --> C["96개 피크 즉시 로드 + 체크핀 마커 오버레이"]
    B -- "아니오" --> D["스켈레톤 표시 (재생은 즉시 허용)"]
    D --> E["백그라운드 WaveformExtractor (MediaExtractor+MediaCodec)"]
    E --> F["96개 정규화 피크(0f..1f) 저장 → UI 갱신"]
    C --> G{"무음 스킵 토글 ON?"}
    F --> G
    G -- "예" --> H["연속 <0.08f & >=1.5s 구간 감지 → seekTo(구간 끝)"]
    G -- "아니오" --> I["일반 연속 재생"]
```

```kotlin
// 의사코드 (무음 구간 계산 & 스킵)
data class SilenceRange(val startMs: Long, val endMs: Long)

fun findSilenceRanges(
    peaks: FloatArray, // length = 96
    durationMs: Long,
    threshold: Float = 0.08f,
    minSilenceMs: Long = 1_500L
): List<SilenceRange> {
    if (peaks.isEmpty() || durationMs <= 0L) return emptyList()
    val binMs = durationMs / peaks.size.toFloat()
    val out = mutableListOf<SilenceRange>()
    var runStart = -1
    for (i in peaks.indices) {
        if (peaks[i] < threshold) {
            if (runStart < 0) runStart = i
        } else if (runStart >= 0) {
            val s = (runStart * binMs).toLong()
            val e = (i * binMs).toLong()
            if (e - s >= minSilenceMs) out.add(SilenceRange(s, e))
            runStart = -1
        }
    }
    if (runStart >= 0) {
        val s = (runStart * binMs).toLong()
        if (durationMs - s >= minSilenceMs) out.add(SilenceRange(s, durationMs))
    }
    return out
}
```

- **대상 파일:** `mobile/src/main/kotlin/app/wristblackbox/mobile/data/WaveformExtractor.kt` (신규), `mobile/src/main/kotlin/app/wristblackbox/mobile/ui/MainActivity.kt` (재생 모달/카드).
- **검증 기준:** 동일 클립 재열기 시 캐시 즉시 적중, `체크핀` 마커 위치 정확도, 무음 스킵 ON/OFF 토글 후 원본 SHA-256 불변, 60분 클립에서 UI ANR 없음.

---

### 11.5 생체/PIN 앱 잠금 (폰 전용, 기본 OFF 선택 토글)
- **설정 위치:** `설정·Pro` 탭 내 **`앱 잠금`** 스위치 (기본값 `false`).
- **인증 방식:** AndroidX `BiometricPrompt` + `BIOMETRIC_STRONG | DEVICE_CREDENTIAL` (생체 인증 실패/미등록 시 기기 PIN/패턴/비밀번호 자동 폴백 — **앱 내 비밀번호 저장 없음, 분실/초기화 리스크 0**).
- **인증 요구 시점:**
  1. 앱 진입 시 (Cold Start 또는 백그라운드 복귀 후 유예 시간 **5초** 초과 시).
  2. `앱 잠금` 스위치를 **ON 또는 OFF로 전환할 때** (무단 해제 방지).
- **녹음 보호 원칙:** 진행 중인 워치 녹음, 폰 보조/백업 녹음, `BATTERY_HANDOFF`, 알림 액션은 앱 잠금 상태와 무관하게 **절대 차단·중단하지 않는다**.
- **예외 처리(Fallback):** 기기 잠금 화면 자체가 미설정된 경우(`BIOMETRIC_ERROR_NONE_ENROLLED`) 한국어 안내(`"기기 보안 잠금(지문/PIN)을 먼저 설정해 주세요"`)를 표시하고 스위치를 `OFF`로 유지.

```mermaid
flowchart TD
    A["앱 진입 (Cold Start / BG > 5초)"] --> B{"appLockEnabled?"}
    B -- "아니오" --> Z["메인 화면 즉시 표시"]
    B -- "예" --> C["잠금 오버레이 표시 + BiometricPrompt 호출"]
    C -- "성공" --> Z
    C -- "실패/취소" --> D["잠금 오버레이 유지 (재시도 버튼)"]
    E["설정·Pro: 앱 잠금 스위치 토글 (ON↔OFF)"] --> F{"기기 보안 잠금 등록됨?"}
    F -- "아니오" --> G["안내: 기기 보안 잠금(지문/PIN)을 먼저 설정해 주세요 (OFF 유지)"]
    F -- "예" --> H["BiometricPrompt 인증"]
    H -- "성공" --> I["설정 값 반영"]
    H -- "취소/실패" --> J["기존 상태 유지"]
```

```kotlin
// 의사코드 (BiometricPrompt 설정)
val promptInfo = BiometricPrompt.PromptInfo.Builder()
    .setTitle("리스트 블랙박스 잠금 해제")
    .setSubtitle("생체 인증 또는 기기 PIN을 입력해 주세요")
    .setAllowedAuthenticators(
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
        BiometricManager.Authenticators.DEVICE_CREDENTIAL
    )
    .build()
```

- **대상 파일:** `mobile/src/main/kotlin/app/wristblackbox/mobile/security/AppLockManager.kt` (신규), `mobile/src/main/kotlin/app/wristblackbox/mobile/ui/MainActivity.kt`, `mobile/build.gradle.kts` (`androidx.biometric`).
- **검증 기준:** 기본값 `OFF`, ON/OFF 전환 시 인증 필수, 백그라운드 5초 초과 복귀 시 잠금 작동, 잠금 중에도 녹음/인계 서비스 정상 유지, 미등록 기기 안내 표시 후 `OFF` 유지.

### 11.6 사전 코드 리뷰 반영 수정 사항 & 실사용 시나리오 예외 검토표 (`v1.8`)
| 영역 | 시나리오 / 예외 | 확정 동작 |
| :--- | :--- | :--- |
| **앱 잠금 (`FragmentActivity`)** | `BiometricPrompt` 기반 클래스 제약 | `MainActivity`를 `ComponentActivity` → **`FragmentActivity`** 로 변경 |
| **앱 잠금 + 인계** | 잠금 ON + 워치 배터리 인계 알림 탭(`EXTRA_START_PHONE_HANDOFF`) | **`LaunchedEffect(handoffNonce)`를 잠금 오버레이 바깥에 배치** → 녹음 즉시 시작, UI 열람만 잠금 유지 |
| **앱 잠금 유예 시간** | 백그라운드 전환 후 `5초 이내` / `5초 초과` 복귀 | `5초 이내` 재인증 생략, `5초 초과` 시 재인증 요구 |
| **앱 잠금 토글** | ON↔OFF 변경 / 기기 잠금 미설정(`BIOMETRIC_ERROR_NONE_ENROLLED`) | 변경 전 본인 확인 필수, 미설정 시 `"기기 보안 잠금(지문/PIN)을 먼저 설정해 주세요"` 안내 후 OFF 유지 |
| **Wear OS Tile & 컴플리케이션** | 최초 동의 전(`consentAccepted == false`) 탭 | `WearMainActivity` → `ConsentScreen` 진입 (무단 녹음 방지) |
| **Wear OS Tile & 컴플리케이션** | 상태 표시 및 탭 경로 | `대기 중` / `녹음 중` / `감시 중` / `착용 대기 중` 표시, `FLAG_IMMUTABLE` `PendingIntent` / `LaunchAction` 사용 |
| **재생 `±10초` · 증폭** | `0초` 미만 / `총 길이` 초과 이동 | `coerceIn(0, duration)` 안전 클램핑 |
| **재생 `±10초` · 증폭** | `LoudnessEnhancer` 미지원 / 클립 전환·종료 | 예외 포착 시 버튼 숨김/비활성 폴백, `enhancer?.release()`를 `player?.release()` **보다 먼저** 호출 |
| **파형 · 무음 스킵 (`v1.8.0-b`)** | 60분+ AAC 장시간 파일 & 탐색 오차 | PCM 전체 버퍼링 금지 → **96개 `FloatArray` 버킷 스트리밍 집계** + `Dispatchers.IO` + `finally` 해제 + `seekTo(ms, SEEK_CLOSEST_SYNC)` + `lastSkippedRangeEndMs` 중복 점프 차단 |

### 11.7 `v1.8.1` 확정 반영 사항 (CI #34 Green 기반 보강)
- **API 26–29 `BiometricManager` 안전 분기:** `Build.VERSION.SDK_INT >= Build.VERSION_CODES.R`에서만 `BIOMETRIC_STRONG | DEVICE_CREDENTIAL`을 사용하고, API 26–29에서는 `BIOMETRIC_WEAK` / `setDeviceCredentialAllowed(true)` 및 `runCatching` 폴백(`"이 기기에서는 앱 잠금을 지원하지 않아요"`)으로 크래시를 원천 차단.
- **즉시 워치 표면 갱신(`requestWearSurfaceUpdates`):** `RecordingService` 녹음 시작/중지/착용 대기 전환 시 `TileService.getUpdater().requestUpdate(...)`와 `ComplicationDataSourceUpdateRequester.requestUpdateAll()`을 `runCatching`으로 즉시 호출.
- **스트리밍 96 버킷 `WaveformExtractor` & 무음 스킵 재생:** `Dispatchers.IO`에서 `MediaExtractor` + `MediaCodec` PCM을 **96개 `FloatArray` 버킷(`0f..1f`)** 으로 직접 집계(전체 PCM 버퍼링 금지), `cacheDir/waveforms/` 사이드카 캐시, `체크핀` 마커 오버레이, `무음 스킵 재생`(`< 0.08f`, `>= 1_500ms`, `seekTo(ms, SEEK_CLOSEST_SYNC)`, `lastSkippedRangeEndMs` 가드, 원본 `.m4a`/SHA-256 불변).

## 12. 상용화 검토 인계 반영 (`v1.8.2` · 2026-12-31 `SubBiz_WristBlackBox_Gemini_Handoff.md`)
> 기준 커밋: `a5b0b0e5546499d35b0bd367bcd7779f6f9e1352` (**Android Cloud CI #36 SUCCESS**).  
> 오너 결정이 필요한 항목(키스토어·개인정보/공개 연락처·실결제/최종 가격·광고·AI Pack·클라우드 자동 업로드)은 임의 적용하지 않고 보류한다.

### 12.1 폼팩터별 `versionCode` 분리 체계 (동일 `applicationId = "app.wristblackbox"`)
| 모듈 | 대역 규칙 | `v1.8.2` `versionCode` | `compileSdk` / `targetSdk` | 비고 |
| :--- | :--- | ---: | :--- | :--- |
| **`:mobile`** | `1_000_000 + major*10_000 + minor*100 + patch` | **`1010802`** | `36` / `36` | 기존 `181` 초과, Android 16 타깃 상향 |
| **`:wear`** | `2_000_000 + major*10_000 + minor*100 + patch` | **`2010802`** | `35` / `35` | Wear OS 35 유지, 충돌 없는 별도 대역 |

- 동일 패키지(`app.wristblackbox`) 및 동일 서명 아이덴티티를 유지하며, Play 콘솔 내 기존 `181` 업로드 여부를 출시 전 확인한다.

### 12.2 P0 / P1 출시 게이트 및 Acceptance Gate
| 우선순위 | 게이트 항목 | 확인된 사실 / 현재 상태 | Acceptance Gate (통과 기준) | 담당 |
| :--- | :--- | :--- | :--- | :--- |
| **P0** | Android 16 (`targetSdk 36`) 회귀 | `:mobile` 36 상향 & CI SDK 35+36 반영(`v1.8.2`). `:wear` 35 유지 | Android 16 환경 마이크 FGS·생명주기·화면 표시 회귀 PASS (AGP 8.7.3 경고 여부 CI 확인) | 개발/QA |
| **P0** | `versionCode` 충돌 방지 분리 | `:mobile` `1010802` / `:wear` `2010802` 분리 완료 | Play 콘솔 과거 업로드 이력 확인 및 양 모듈 단조 증가 업로드 PASS | 개발/오너 |
| **P0** | Data Layer 경로 고지 정합화 | `privacy-policy.html`에 Bluetooth 외 Google 클라우드 경로 경유 가능성 명시 | 인앱 고지 · 개인정보처리방침 · Play Data safety 선언 일치 (자체 백엔드 없음 ≠ 클라우드 경유 없음) | 개발/오너 |
| **P0** | CI vs 릴리스 AAB / Lint / 16KB 페이지 | CI #36은 **unsigned R8 검사만 수행**, signed AAB/artifact는 SKIPPED. `lint.abortOnError=false` | 릴리스 키 등록 후 signed AAB 실물 `bundletool`/Play pre-launch 검증, 64-bit/16KB 페이지 호환 확인(native 라이브러리 부재 시 사실 기록), Lint 오류·경고 별도 점검 | 개발/오너 |
| **P0** | 녹음 신뢰성 최우선 실기기 검증 | CI/mock과 실기기 관찰 분리 추적 중 | 10.9MB 전송, Samsung `ACTION_RESUME`, 17초+ 마이크 점유/복귀, 배터리 인계, Watch8 외 Wear 실기기, 8~12시간 지속, 저장공간 부족, 재부팅/OS 종료, 연결 끊김, 원본 유실/중복/오전송, 누락 구간 표시 PASS | QA/오너 |
| **P0** | 법적/고지 한계 준수 | `privacy-policy.html` 반영 완료 | 상시 무중단 보장 금지, SHA-256은 무결성 대조용(법적 증거력 보장 아님), 사용자 참여·동의 기반 합법적 기록만 지원 | 개발/오너 |
| **P1** | 공개 지원 이메일 · 판매자 신원 | 플레이스홀더 유지(개인 Gmail 미노출) | 오너 결정: 공개 지원 이메일, 판매자 신원/공개 주소/한국 추가 연락처, 사업자·세무·겸업 확인 | 오너 |
| **P1** | Billing 9.0.0 실결제 · 수익성 | `BillingRepository.kt` 주석 `₩5,900 Base Pass 가설` 정합화 | Play 테스트(성공/보류/취소/환불·회수/재설치 복원/오프라인·재연결/실제 가격 표시) & 수수료·지원비·환불 포함 수익성 승인 | 개발/오너 |
| **P1** | 1차 출시 범위 동결 | 광고·AI Pack·클라우드 자동 업로드 미포함 | 1차 출시는 녹음·보존·선택 추출 안정화 집중 (AI Pack 쿼터는 추후 별도 검증) | 오너 |
| **P1** | 비공개 테스트 및 일정 | 계정 유형/생성일 미확인 | 신규 개인 개발자 계정 해당 시 12명 이상 연속 14일 비공개 테스트 완료 → **2027-01-16은 테스트 종료 후보**(출시 확정 아님, 1월 하순 심사/실기기 합격 후 검토) | 오너 |

### 12.4 `v1.8.3` 권한 UX 수정 (실기기 리포트 반영)
- **마이크 영구 거부 감지 + 설정 이동:** `phoneAudioLauncher` 거부 시 `!ActivityCompat.shouldShowRequestPermissionRationale(...)`이면 영구 거부/차단 상태로 판정해 `"마이크 권한이 차단되어 있습니다. 앱 설정에서 허용해 주세요."` `AlertDialog`와 `ACTION_APPLICATION_DETAILS_SETTINGS`(`설정으로 이동`) 버튼을 제공한다.
- **중복 토스트 제거:** `onTogglePhoneRecording`의 선행 `"폰 단독/백업 녹음용 마이크 권한을 요청합니다."` 토스트를 제거해 시스템 팝업·거부 안내 토스트와 겹치지 않도록 정리한다.
- **`POST_NOTIFICATIONS` 런타임 요청:** Android 13+(API 33+)에서 폰 녹음 시작 시 알림 권한이 없으면 함께 요청하며, 거부되어도 녹음 자체는 막지 않고 1회성 안내(`"알림 권한이 꺼져 있어 상단바 녹음 표시·중지 버튼이 보이지 않을 수 있습니다."`)만 표시한다.
- **워치 미연결 안내:** `DUAL_BACKUP` + 워치 미연결 상태에서 수동 `폰 녹음 시작` 시 `"워치 미연결 상태라 폰 단독으로 녹음합니다."` 안내로 혼선을 줄인다.

### 12.3 `v1.8.2` 반영 항목 (코드·문서 정합화)
- **정본 문서 선행 갱신:** `docs/MASTER_PLAN.md`, `docs/PROJECT_STATE.md`, `CHANGELOG.md`, `README.md`.
- **체크핀 마커 실연동:** `MainActivity.kt` `ImportedClipsTab`에 `snapshot?.bookmarks`를 전달해 `WaveformScrubBar`의 `markerFractions`를 실제 클립 범위 내 `체크핀` 비율로 계산(duration 0/빈 리스트 방어 포함).
- **문구/주석 정합화:** `BillingRepository.kt` 구버전 `₩9,900` → `₩5,900 Base Pass 가설`, `docs/privacy-policy.html` `v1.8.2`·Data Layer 클라우드 경유·SHA-256 무결성 한정·무중단 비보장 반영(이메일 플레이스홀더 유지).
