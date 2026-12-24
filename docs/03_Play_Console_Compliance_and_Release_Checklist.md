# Google Play Console 준수사항 및 상업 출시 체크리스트

## 1. 기술 규격 (2026년 하반기 Play Store 필수 기준)

- [x] **Google Play Billing Library 9.0.0** 적용 (`libs.versions.toml` — 2028년 8월 31일까지 지원)
- [x] **일회성 구매 PendingPurchases 명시**: `PendingPurchasesParams.newBuilder().enableOneTimeProducts().build()` 적용 완료
- [x] **Wear OS 64비트(`arm64-v8a`) 전용 ABI 필터** 적용 (2026년 9월 15일 이후 Wear OS 필수)
- [x] **순수 Kotlin/Java 구현**으로 16 KB 메모리 페이지 크기 호환 기본 충족
- [x] **Foreground Service 타입 선언**: `android:foregroundServiceType="microphone"` + `FOREGROUND_SERVICE_MICROPHONE` 권한 선언
- [x] **Target SDK 35** / Wear OS minSdk 30 (Wear OS 3.0+) / Mobile minSdk 26
- [x] **ProGuard/R8 릴리스 난독화 및 리소스 축소** 활성화 (`isMinifyEnabled = true`, `isShrinkResources = true`)
- [x] **백업 차단**: `android:allowBackup="false"`로 민감 음성 파일의 의도치 않은 클라우드 백업 차단

## 2. Play Console > 정책 및 프로그램 신고서 초안

### 포그라운드 서비스 (`microphone`) 선언서 문안 (붙여넣기용)
- **사용 유형**: `microphone` (오디오 녹음)
- **핵심 기능 설명**: 사용자가 스마트워치에서 명시적으로 녹음을 시작한 경우, 화면이 꺼진 상태에서도 단독 마이크 녹음을 유지하고 상시 알림을 통해 녹음 상태와 즉시 중지(Stop) 버튼을 제공합니다.
- **데모 시연 영상 촬영 가이드**: (1) 워치 앱 실행 → (2) 법적 고지 동의 및 마이크 권한 허용 → (3) 시작 버튼 탭 → (4) 화면 꺼짐/홈 화면 복귀 후에도 상시 알림 표시 확인 → (5) 알림의 중지 버튼 탭으로 즉시 종료 확인.

### 데이터 보안(Data Safety) 선언 가이드
- 데이터 수집 여부: **아니요 (수집하는 데이터 없음)** — 모든 오디오/메타데이터는 기기 내(로컬) 및 사용자 페어링 기기 간 직접 통신으로만 처리되며 개발자 서버로 전송되지 않음.
- 제3자 공유 여부: **아니요**
- 계정 삭제 URL: **해당 없음** (계정 기능 미제공)

### Wear OS 품질 체크리스트 (WO-P/V/G)
- [x] WO-V14: 필수 텍스트 `12sp` 이상
- [x] WO-V16: 원형 `192dp` 화면 내 잘림/겹침 방지 레이아웃
- [x] 최소 터치 타겟 `48x48dp` 이상 (`sizeIn(minHeight = 48.dp)`)
- [x] WO-G5: 기기 프레임/추가 텍스트 없는 1:1 스크린샷 준비 안내 완료
- [ ] **사용자 작업**: Play Console에서 `고급 설정 > 폼팩터 > Wear OS` 활성화 및 전용 트랙 업로드

## 3. 국내 상업 판매 전 법무/계정 최종 확인 (사용자)

- [ ] **상표/명칭 확인**: `Wrist BlackBox` / `리스트 블랙박스` KIPRIS 및 Play Store 유사명 점검
- [ ] **한국 판매자 정보 등록**: Play Console 결제 프로필에 상호/사업자번호/주소/통신판매업신고(해당 시) 기재
- [ ] **재직 중 겸업/IP 규정 확인**: 본업 회사의 겸업 및 지식재산권 귀속 규정 점검
- [ ] **서명 키 생성 및 백업**: 업로드 키스토어(.jks) 생성 후 오프라인 이중 백업
- [ ] **결제 라이선스 테스터 검증**: Google Play Console 내부 테스트 트랙에서 `wrist_blackbox_pro_unlock` 결제 및 재설치 후 구매 복원 테스트
