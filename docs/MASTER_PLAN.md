# Wrist BlackBox (리스트 블랙박스) — MASTER PLAN

> 단일 정본(Single Source of Truth) 마스터 설계·운영 문서.  
> 기준 버전: **`v1.7.4`** (`versionCode = 174`, `fd766fe`, **CI #30 Green**) · 최종 갱신: 2026-12-29

## 1. 제품 목표 및 핵심 가치
- **한 줄 정의:** Wear OS 워치를 1차 블랙박스(주녹음 기기)로 삼고, 배터리 부족·통화·외부 앱 충돌 상황에서도 스마트폰과 안전하게 인계·보존하는 로컬 우선(Local-First) 오디오 기록기.
- **핵심 원칙:**
  1. **워치 주도(Watch-Master):** 평시 녹음은 워치가 담당하며, 단순 블루투스 끊김만으로 폰이 무단 녹음을 시작하지 않는다.
  2. **무손실·로컬 우선:** 모든 오디오 원본은 기기 내부 저장소에만 보관되며, 전송 중 끊겨도 워치 원본을 보존한다.
  3. **투명한 권한·OS 준수:** `READ_PHONE_STATE` 없이 `AudioManager`와 `AudioRecordingCallback`만으로 마이크 중재를 수행하고, Android 14+ 백그라운드 마이크 제한을 정직하게 사용자에게 안내한다.

## 2. 3단계 수익화 전략 (단위 경제성 반영)
| 구분 | 가격 (안) | 포함 기능 | 원가 구조 |
| :--- | :--- | :--- | :--- |
| **무료 (Free)** | ₩0 | 워치 단독 녹음, 스마트 이벤트, 착용 감지, **최대 30분 구간 내보내기**(v1.7.2 상향), 체크핀, 보호, 폰 하단 가벼운 배너 광고(추후) | 서버비 ₩0 (광고 보전) |
| **기본 패스 (Base Pass)** | **일회성 ₩5,900** (얼리버드) *또는* **연 ₩4,900** | 광고 제거, 무제한 길이 내보내기, 멀티 파트 이벤트 일괄 가져오기, Google 드라이브/로컬 자동 백업(SAF) | 서버비 ₩0 |
| **AI 팩 (AI Pack)** | **월 ₩4,900 ~ ₩5,900** *(사용량 한도 필수)* | 음성→텍스트(STT), 핵심 요약, 다국어 번역, 문자/이메일 원터치 전송(`ACTION_SEND`) | 변동비(LLM/STT API) — 초저가 단독 구독 금지 |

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
