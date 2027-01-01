# Wrist BlackBox (리스트 블랙박스)

Wear OS 워치를 1차 블랙박스(주녹음 기기)로 두고, 배터리 부족·통화·외부 앱 충돌 상황에서도 스마트폰과 안전하게 인계·보존하는 로컬 우선(Local-First) 오디오 기록 앱입니다.

- **현재 버전:** `v1.8.3` (Mobile `versionCode = 1010803` / Wear OS `versionCode = 2010803`)
- **직전 Green 기준선:** `d368a5d` (`v1.8.2`) · **Android Cloud CI #37:** [PASSED (`52938851878`)](https://github.com/TortionLee/WristBlackBox/actions/runs/52938851878) *(unsigned R8 검사만 수행, signed AAB SKIPPED)*
- **개인정보처리방침 (GitHub Pages):** `docs/privacy-policy.html`

## 정본 문서 (4 Canonical Docs)
| 문서 | 역할 |
| :--- | :--- |
| [`docs/MASTER_PLAN.md`](docs/MASTER_PLAN.md) | 제품 목표, 수익화, Watch-Master 흐름도, 인터페이스 계약, UI/호환성/컴플라이언스, 거버넌스 정책 |
| [`docs/PROJECT_STATE.md`](docs/PROJECT_STATE.md) | 현재 버전·CI 상태, 실기기 검증 대기 항목, 출시 블로커, To-do, 다음 재개 지점 |
| [`CHANGELOG.md`](CHANGELOG.md) | 버전별 변경 이력, 커밋 SHA, CI 결과 |
| [`README.md`](README.md) | 저장소 진입점, 폴더 구조, 빌드·CI·릴리스 가이드 |

## 폴더 구조 및 역할
| 경로 | 역할 |
| :--- | :--- |
| `core/` | 공용 도메인 모델, 프로토콜(`DataLayerProtocol`), 이벤트 감지기, 링버퍼 플래너, 단위 테스트 |
| `wear/` | Wear OS 앱 (`RecordingService`, `WearDataLayerService`, `WristWearMonitor`, `WearMainActivity`) |
| `mobile/` | Android 폰 앱 (`PhoneRecordingService`, `PhoneSyncClient`, `LocalClipStore`, `SafBackupStore`, `BillingRepository`, `MainActivity`) |
| `docs/` | 정본 문서(`MASTER_PLAN.md`, `PROJECT_STATE.md`), GitHub Pages 배포 파일(`privacy-policy.html`, `play_store_icon_512.png`), `store_assets/` |
| `docs/archive/` | 과거 버전별 스냅샷 문서(`00_` ~ `09_*.md`, Git 이력 보존용) |
| `scripts/` | 무결성 검증 스크립트(`verify_project_integrity.py`) 및 릴리스 번들 보조 스크립트 |
| `.github/workflows/` | `android-ci.yml` (빌드·테스트·Lint·R8 체크), `pages.yml` (개인정보처리방침 배포) |

## 빌드 · 테스트 · CI
- **Cloud CI (권장):** `main` 브랜치에 푸시하면 `.github/workflows/android-ci.yml`이 `:core:test`, Android Lint, Debug APK(`debug-apks`), Unsigned R8 Release 체크를 자동 실행합니다.
- **정적 무결성 검사 (Python + `pyyaml` 환경):**
  ```bash
  python3 scripts/verify_project_integrity.py
  ```
- **로컬 Gradle (JDK 17 / Android SDK 환경):**
  ```bash
  ./gradlew :core:test :wear:assembleDebug :mobile:assembleDebug
  ```

## 릴리스 태그 예시 (PowerShell)
```powershell
git tag -a v1.8.3 -m "Release v1.8.3: phone mic permanent denial dialog, POST_NOTIFICATIONS, watch-offline UX"
git push origin v1.8.3
```

## ADB 빠른 점검 (PowerShell)
```powershell
adb devices
adb install -r wear-debug.apk
adb install -r mobile-debug.apk
```
