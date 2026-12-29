# Wrist BlackBox — PROJECT STATE

> 현재 진행 상태, 검증 결과, 미해결 블로커 및 다음 재개 지점을 기록하는 정본 상태 문서.  
> 최종 갱신: **2026-12-29**

## 1. 현재 기준선
- **버전:** **`v1.8.1`** 핫픽스 패키징 완료 (`versionCode = 181`, `versionName = "1.8.1"` — **CI #36 및 실기기 검증 대기**)
- **직전 CI 실패 기록:** `1dffaa8` · **CI #35 FAILED** (`52471357820`, `3m 25s`, Issue #7: `MainActivity.kt:1566` `LocalContext.current` 미선언) → 본 핫픽스에서 수정
- **직전 Green 기준선:** **`v1.8.0-a`** (`d7c6fe6`) · **Android Cloud CI #34 — SUCCESS** (`52465410210`, `9m 58s`, `debug-apks` `28 MB`, `core-test-and-lint-reports` `76.9 KB`, https://github.com/TortionLee/WristBlackBox/actions/runs/52465410210)
- **기준 커밋:** **`fd766fe`** (`fd766fef257d37533f125cf5e46763254066ff36`, `main`)
- **GitHub Actions CI:** **Android Cloud CI #30 — SUCCESS**
  - Run ID: `52344722558` · 소요 시간: `6m 40s` (잡 `6m 33s`)
  - URL: https://github.com/TortionLee/WristBlackBox/actions/runs/52344722558
  - Artifacts: `debug-apks` (`24.6 MB`), `core-test-and-lint-reports` (`74 KB`)
  - *참고 주석(Warning/Notice):* Node.js 20 deprecated 경고 1건, Gradle 8.10.2 업데이트 안내 1건 (빌드 성공에 영향 없음)
- **문서·거버넌스 정비:** `d1eed4a` (`main`) · **Android Cloud CI #31 — SUCCESS** (`52346838312`, `1m 58s`, `debug-apks` `24.6 MB`, `core-test-and-lint-reports` `74 KB`)
- **Git 태그:** `v1.7.4` → `fd766fe` 확인 완료.

## 2. 완료된 핵심 기능 (`v1.7.4` 기준)
- 워치 단독 녹음(상시 / 스마트 이벤트), 15초 Pre-Roll, 60초 Hangover, 60분 분할.
- 착용/탈착 감지(`TYPE_LOW_LATENCY_OFFBODY_DETECT`, `hasSeenOnWrist` 가드, 미지원 기기 비활성화).
- 워치 주도형(Watch-Master) 배터리 인계(`PATH_BATTERY_HANDOFF`) + Android 14+ 차단 fallback 알림 + `onNewIntent` warm tap 처리.
- 폰 마이크 중재: API 31+ `OnModeChangedListener`, API 30 이하 1초 폴링, 외부 앱 마이크 점유 감지, `2s/5s/10s` 단계적 재개 백오프.
- 대용량 오디오 안정 전송: 워치 `PARTIAL_WAKE_LOCK`(5분) + `64 KB` 버퍼 스트리밍 + `flush()` + 폰 `300초` 타임아웃 + 수신 진행률 표시.
- UI 다듬기(`v1.7.4`): `체크핀` / `지금 체크핀` / `체크핀 저장됨` 명칭 통일(`보호`/`보호됨` 유지), 워치 히어로 버튼 축소(`56/50dp`), 상단 헤더 2줄 높이 고정(`40/36dp`), `WatchSettingsScreen` 상단 스크림.
- 무료 내보내기 한도 30분 상향(`v1.7.2`), `FreeSlicePickerDialog`, `BuildConfig.DEBUG` 전용 Pro 테스트 토글, 무결성 SHA-256 공유 카드.
- Google Play Billing Library `9.0.0`, SAF 기반 폴더 백업(`DocumentsContract`).

## 3. 실기기 검증 대기 항목 (CI 통과와 별개)
| 항목 | 상태 | 비고 |
| :--- | :--- | :--- |
| **10.9 MB 대용량 이벤트(`이벤트 5`) 전송 실기기 테스트** | 대기 | `PARTIAL_WAKE_LOCK` + `64 KB` + `300초` 타임아웃 반영 후 화면 꺼짐/`착용 대기 중` 조건 재테스트 필요 |
| **Samsung One UI `ACTION_RESUME` 알림 탭 복귀 테스트** | 대기 | `PAUSED_RESUME_FAILED` 상태에서 알림 탭 시 즉시 녹음 재개 확인 |
| **17초 이상 카메라/다른 앱 마이크 점유 양보·복귀 테스트** | 대기 | `PAUSED_OTHER_MIC` → `2s/5s/10s` 백오프 재개 확인 |
| **워치 배터리 부족 인계(연결/미연결/화면 꺼짐)** | 대기 | `onNewIntent` warm tap 및 워치 복귀 시 `BATTERY_HANDOFF`만 자동 중지되는지 확인 |

## 4. Play Store 출시 전 미해결 블로커
1. **공개 지원 이메일 확정** 및 `docs/privacy-policy.html` 반영 (개인 Gmail 미노출 유지)
2. **정식 릴리스 업로드 키스토어 발급** (`WBB_KEYSTORE_*` GitHub Secrets 등록)
3. **Google Play Console 앱 등록** 및 상품 ID(`Base Pass`, `AI Pack`) 설정
4. **상표/앱 이름 중복 확인** (KIPRIS · Play Store)
5. **`v1.7+` 실기기 스크린샷 및 스토어 그래픽 제작** (원형 워치 + 폰)
6. **AdMob 하단 배너 연동** (무료 티어)
7. **`drive.file` OAuth 연동** (기본 패스 확장)
8. **Wear OS Tile / Complication 정식 연동**
9. **한국어 문자열 `values-ko/strings.xml` 추출 정리** (현재 일부 UI 문구 하드코딩)
10. **비공개 테스트(Closed Testing) 14일 / 12~20명 기준 충족**

## 5. 우선순위 To-Do
- **[P0]** `v1.7.4` 실기기 설치 후 위 **3절 4개 시나리오** 검증
- **[완료]** `v1.7.4` Git 태그(`fd766fe`) 푸시 및 CI #31(`d1eed4a`) 통과
- **[P1]** 공개 지원 이메일 확정 및 `privacy-policy.html` 갱신
- **[P1]** 릴리스 키스토어 + Play Console 설정 및 스크린샷 제작
- **[P2]** Node.js 20 deprecation 대비 GitHub Actions 워크플로 액션 버전 업데이트 검토

### 차기 버전 로드맵 참조 (`docs/MASTER_PLAN.md` 10~11절 — `v1.8` 상세 설계 확정)
- **`v1.8.0-a` (저위험 · 빠른 체감):** 재생 화면 `±10초 이동 · 음량 증폭` + `생체/PIN 앱 잠금`(기본 OFF, `BIOMETRIC_STRONG | DEVICE_CREDENTIAL`) + `Wear OS Tile / 컴플리케이션 원탭 실행`.
- **`v1.8.0-b` (백그라운드 분석 · 인터랙티브 UI):** `파형 스크러빙 · 무음 스킵 재생`(`WaveformExtractor` 96 피크 캐시 + `체크핀` 마커 오버레이, 원본 SHA-256 불변).
- **`v2.0` (AI Pack 구독형):** 한국어 STT · 화자 분리 · 요약 · 대화 검색/질문 (DayHack 대응, 월 쿼터 적용), `drive.file` OAuth 자동 클라우드 백업.

## 6. 다음 재개 지점 (Exact Next Resume Point)
- `WristBlackBox_repo_governance_sync.zip` 적용·푸시 및 `v1.7.4` 태그 완료 후, **`v1.7.4` debug-apk**로 실기기(특히 **10.9 MB 전송** · **카메라 17초+ 양보** · **Samsung One UI `ACTION_RESUME`**) 테스트 결과를 공유받아 `v1.7.5` 또는 출시 준비(`v1.8.0`)로 진행한다.
