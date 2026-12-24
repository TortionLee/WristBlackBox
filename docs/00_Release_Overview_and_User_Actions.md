# Wrist BlackBox v1.0.0 — 상업 출시 패키지 개요 및 사용자 작업 안내

- **프로젝트**: `SubBiz_WristBlackBox` (독립 상업화 버전 v1.0.0)
- **작성일**: 2026-12-25 KST
- **원본 기획서 대비 상태**: v0.1 기획/평가 문서만 존재하던 상태에서 → **멀티모듈 Kotlin/Compose 프로덕션 코드, Google Play Billing 9.0.0 결제, 단위 테스트, 스토어 등록 자산, 개인정보 처리방침·이용약관, 출시 체크리스트, 빌드/검증 스크립트**까지 일괄 완성.
- **기존 v0.1 문서 보호**: 루트 폴더의 원본 4개 문서는 수정/덮어쓰지 않고 보존했으며, 본 패키지는 `v1.0_Commercial_Release/` 하위 폴더에 버전 분리 저장했습니다.

## 1. 모듈 구조

| 모듈 | 역할 | 주요 기술 |
|---|---|---|
| `:core` | 순수 Kotlin 도메인/프로토콜 (링버퍼 삭제 플래너, 크로스 세그먼트 슬라이서, SHA-256 ACK 원본 보호 상태머신, 무료/Pro 권한 게이트) | Kotlin 2.1.0, `kotlinx.serialization`, JUnit |
| `:wear` | 갤럭시 워치8 / Wear OS 3.0+ **단독 실행** 녹음 앱 (5분 분할 AAC-LC `.m4a`, 포그라운드 서비스 `microphone`, 통화/포커스 중단 누락 기록, 배터리 가드, 1탭 북마크) | Wear Compose 1.4.0, `arm64-v8a` 64비트 대응, Data Layer `ChannelClient` |
| `:mobile` | 안드로이드 컴패니언 앱 (메타데이터 전용 타임라인, 선택 구간 무손실 추출·전송, SHA-256 검증 수신, `FileProvider` 공유, 일회성 Pro 결제) | Jetpack Compose M3, **Google Play Billing Library 9.0.0** |

## 2. 로컬에서 빌드 및 서명하는 방법

1. 본 폴더의 `WristBlackBox_v1.0_Source_and_Docs.zip` 압축 해제
2. Android Studio (Ladybug 이상, JDK 17)에서 루트 폴더 열기 → Gradle Sync
3. 단위 테스트 실행:
   ```bash
   ./gradlew :core:test
   ```
4. 디버그 APK 설치 및 실기기 검증 (갤럭시 워치8 + 안드로이드 폰):
   ```bash
   ./gradlew :wear:installDebug :mobile:installDebug
   ```
5. 릴리스 서명 환경변수 설정 후 AAB 생성:
   ```bash
   export WBB_KEYSTORE_PATH="/path/to/upload-keystore.jks"
   export WBB_KEYSTORE_PASSWORD="YOUR_PASSWORD"
   export WBB_KEY_ALIAS="upload"
   export WBB_KEY_PASSWORD="YOUR_KEY_PASSWORD"
   ./scripts/generate_release_bundle.sh
   ```

## 3. 사용자(개발자) 측 필수 후속 작업

자동화 환경에서 대신할 수 없는 계정·법무·서명 항목입니다:
1. **최종 패키지명/상표 확정**: 현재 가칭 `app.wristblackbox` 사용 중 → KIPRIS/Play Store 중복 확인 후 필요시 변경
2. **Release Keystore 생성 및 보관**: 업로드 키(.jks) 생성 및 안전한 백업
3. **Google Play Console 등록**:
   - 개발자 계정 인증 및 **한국 판매자 정보 표시** (전자상거래법 요건)
   - 인앱 상품 ID `wrist_blackbox_pro_unlock` (일회성 구매, 권장가 ₩9,900) 등록 및 라이선스 테스터 검증
   - **Wear OS 전용 릴리스 트랙** 활성화 및 포그라운드 서비스(`microphone`) 정책 신고
   - 개인정보 처리방침 공개 URL 호스팅 (문서 `02_Privacy_Policy_and_Terms_KO_EN.md` 그대로 게시 가능)
4. **실기기 10분/1시간/12시간 검증**: 갤럭시 워치8에서 녹음 재생, 배터리 소모율, 통화 중단 복귀, 전송 중 블루투스 차단 시 원본 보존 확인
5. **재직 중 겸업/IP 규정 및 세무 신고 점검**
