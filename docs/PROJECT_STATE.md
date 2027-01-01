# Wrist BlackBox — PROJECT STATE

> 현재 진행 상태, 검증 결과, 미해결 블로커 및 다음 재개 지점을 기록하는 정본 상태 문서.  
> 최종 갱신: **2027-01-02**

## 1. 현재 기준선
- **버전:** **`v1.8.3`** 권한 UX 패치 준비 완료 (`mobile`: `versionCode = 1010803`, `compileSdk/targetSdk = 36` / `wear`: `versionCode = 2010803`, `compileSdk/targetSdk = 35`, `versionName = "1.8.3"` — **CI #38 및 실기기 검증 대기**)
- **직전 Green 기준선:** **`v1.8.2`** (`d368a5ddc3ede37c4759ae6e8886b6aaa34a634b`) · **Android Cloud CI #37 — SUCCESS** (`52938851878`, `5m 57s`, `debug-apks` `27.99 MB`, `core-test-and-lint-reports` `75.4 KB`, https://github.com/TortionLee/WristBlackBox/actions/runs/52938851878)
- **이전 Green 기준선:** **`v1.8.1`** (`a5b0b0e5546499d35b0bd367bcd7779f6f9e1352`) · **Android Cloud CI #36 — SUCCESS** (`52492714358`, https://github.com/TortionLee/WristBlackBox/actions/runs/52492714358)
  - *중요 구분:* CI #36은 **unsigned R8 검사(`assembleRelease`)만 수행**했으며, `Build signed Wear OS & Mobile release AABs` 및 `Upload signed release AABs`는 **SKIPPED** 되었다. `lint.abortOnError=false`이므로 CI 통과가 Lint 오류 부재를 의미하지 않는다.
  - `core-test-and-lint-reports` 아티팩트(`78,726 B`)는 업로드 완료 상태이나 GitHub 인증이 필요해 본 오프라인 패치 준비 환경에서는 개별 Lint XML 내용을 직접 열람하지 못했다(로컬/GitHub UI에서 별도 확인 필요).
- **이전 기준선:**
  - `1dffaa8` · **CI #35 FAILED** (`52471357820`, `LocalContext.current` 미선언 → `a5b0b0e`에서 수정)
  - `d7c6fe6` (`v1.8.0-a`) · **CI #34 SUCCESS** (`52465410210`)
  - `d1eed4a` (거버넌스 정비) · **CI #31 SUCCESS** (`52346838312`)
  - `fd766fe` (`v1.7.4` 태그) · **CI #30 SUCCESS** (`52344722558`)

## 2. 2026-12-31 상용화 검토 인계 ACK (`SubBiz_WristBlackBox_Gemini_Handoff.md`)
- **확인 기준 커밋:** `a5b0b0e5546499d35b0bd367bcd7779f6f9e1352` (CI #36)
- **이번 `v1.8.2` 반영 항목 (승인된 안전 범위):**
  1. `docs/MASTER_PLAN.md`, `docs/PROJECT_STATE.md`, `CHANGELOG.md`, `README.md` 정본 문서 선행 갱신(docs-first).
  2. 폼팩터별 `versionCode` 충돌 방지 분리: `:mobile` **`1010802`** / `:wear` **`2010802`** (`applicationId = "app.wristblackbox"` 동일 유지).
  3. `:mobile` `compileSdk/targetSdk = 36` 상향 (`:wear` `35` 유지) 및 `.github/workflows/android-ci.yml` SDK 35 & 36 설치 정합화.
  4. `MainActivity.kt` `ImportedClipsTab` → `WaveformScrubBar`에 실제 `체크핀` 타임스탬프 `markerFractions` 실연동(duration 0 / 빈 리스트 방어).
  5. `BillingRepository.kt` 구버전 `₩9,900` 주석 → `₩5,900 Base Pass 가설(Play 콘솔 승인 후 확정)` 정리.
  6. `docs/privacy-policy.html` `v1.8.2` 갱신: Data Layer `ChannelClient` Google 클라우드 경유 가능성 명시, SHA-256 무결성 대조용 한정(법적 증거력 보장 아님), 상시 무중단 보장 아님 명시(**이메일 플레이스홀더 유지, 개인 Gmail 미삽입**).
- **보류 유지 (오너 결정 대기 — 임의 적용 금지):**
  - 릴리스 서명 키스토어(`WBB_KEYSTORE_*`) 발급·등록
  - 공개 고객지원 이메일, 판매자 신원/공개 주소/한국 추가 연락처, 사업자·세무·겸업 확인
  - Google Play Console 앱 등록, `Base Pass` 실결제/최종 가격 확정
  - 광고 SDK, AI Pack, 클라우드 자동 업로드 (1차 출시 범위 제외)

## 3. 실기기 검증 대기 항목 (CI / mock과 분리 추적)
| 항목 | 상태 | 비고 |
| :--- | :--- | :--- |
| **Android 16 (`targetSdk 36`) 모바일 회귀** | 대기 | 마이크 FGS, 생명주기, 화면 표시(Edge-to-Edge 포함) 실기기 검증 |
| **10.9 MB 대용량 이벤트(`이벤트 5`) 전송** | 대기 | `PARTIAL_WAKE_LOCK` + `64 KB` + `300초` 타임아웃 반영 후 화면 꺼짐/`착용 대기 중` 조건 |
| **Samsung One UI `ACTION_RESUME` 알림 탭 복귀** | 대기 | `PAUSED_RESUME_FAILED` 상태에서 알림 탭 시 즉시 녹음 재개 확인 |
| **17초 이상 카메라/다른 앱 마이크 점유·복귀** | 대기 | `PAUSED_OTHER_MIC` → `2s/5s/10s` 백오프 재개 확인 |
| **워치 배터리 부족 인계(연결/미연결/화면 꺼짐)** | 대기 | `onNewIntent` warm tap 및 워치 복귀 시 `BATTERY_HANDOFF`만 자동 중지 확인 |
| **Watch8 및 다른 Wear 실기기 / 8~12시간 지속** | 대기 | 저장공간 부족, 재부팅/OS 종료, 연결 끊김, 원본 유실/중복/오전송, 누락 구간 표시 |
| **`체크핀` 파형 마커 오버레이 실기기 확인** | 대기 | `v1.8.2` 반영 후 클립 재생 시 해당 시간대 `체크핀` 위치 일치 확인 |

## 4. Play Store 출시 전 미해결 블로커 (P0 / P1)
1. **[P0] Android 16 회귀 & AGP 8.7.3 + SDK 36 CI 확인** (`:mobile` `targetSdk 36` 빌드·실기기 검증)
2. **[P0] 과거 Play 업로드 이력 확인** (`181` 사용 여부 확인 후 `1010802` / `2010802` 적용)
3. **[P0] Data safety 선언 및 인앱 고지 일치** (`privacy-policy.html` Data Layer 클라우드 경로 안내와 동기화)
4. **[P0] 정식 릴리스 서명 AAB · 16KB 페이지 · Lint 실물 검증** (`WBB_KEYSTORE_*` 등록 후 signed AAB `bundletool`/Play pre-launch 검사, `lint.abortOnError=false` 별도 확인, native 라이브러리 유무 기록)
5. **[P0] 녹음 신뢰성 실기기 합격** (위 3절 전체 항목, 상시 무중단/법적 증거력 과장 금지)
6. **[P1] 공개 지원 이메일 · 판매자 신원 · 사업자/세무/겸업** (오너 결정 대기, 개인 Gmail 비노출)
7. **[P1] Billing 9.0.0 Play 테스트 및 수익성 확정** (성공/보류/취소/환불·회수/재설치 복원/오프라인·재연결/실제 가격 표시, `₩5,900` 가설 검증)
8. **[P1] 비공개 테스트 및 일정** (신규 개인 개발자 계정 해당 시 12명 이상 연속 14일; **2027-01-16은 출시 확정이 아닌 테스트 종료 후보**, 심사·실기기 합격 후 1월 하순 검토)
9. **[P1] 1차 출시 범위 동결** (광고·AI Pack·클라우드 자동 업로드 제외, 녹음·보존·선택 추출 안정화 집중)

## 5. 다음 재개 지점 (Exact Next Resume Point)
1. `WristBlackBox_v1.8.3_PermissionUX.zip`을 로컬 저장소에 적용·커밋·푸시하고 **CI #38** 결과를 확인한 뒤, 실기기에서 마이크 권한 영구 거부 다이얼로그(`설정으로 이동`), `POST_NOTIFICATIONS` 런타임 요청, 워치 미연결 `DUAL_BACKUP` 수동 녹음 안내를 검증한다.
2. 실기기 검증(3절) 결과와 오너 결정 대기 항목(공개 이메일, 키스토어, Play Console 계정 유형/생성일, 과거 `versionCode` 업로드 여부, 최종 가격)을 확정해 signed AAB · 비공개 테스트 단계로 진행한다.
