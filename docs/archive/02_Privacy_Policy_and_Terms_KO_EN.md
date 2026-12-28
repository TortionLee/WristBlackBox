# 개인정보 처리방침 및 이용약관 (KO / EN)

**시행일**: 2026-12-25  
**앱 이름**: Wrist BlackBox (리스트 블랙박스)  
**개발자 / 문의처**: `[출시 전 실제 판매자명 및 고객지원 이메일 입력]`

---

## 1. 개인정보 처리방침 (한국어)

### 제1조 (수집하는 개인정보 및 저장 위치)
Wrist BlackBox는 **외부 서버를 운영하지 않는 100% 로컬 우선(Local-First) 애플리케이션**입니다.
- **음성 녹음 파일**: 사용자가 직접 녹음을 시작한 경우에만 사용자의 스마트워치 내부 앱 전용 저장소에 저장됩니다.
- **메타데이터**: 녹음 시작/종료 시각, 파일 크기, SHA-256 체크섬, 북마크, 중단(누락) 사유는 블루투스/Wi-Fi 기반의 기기 간 직접 통신(Wear OS Data Layer)을 통해서만 사용자의 페어링된 스마트폰으로 동기화됩니다.
- **개발자 서버 전송 없음**: 개발자는 사용자의 음성, 위치, 연락처, 계정 정보, 이용 로그를 일절 수집·저장·전송·판매하지 않습니다.

### 제2조 (앱 권한 사용 목적)
- `RECORD_AUDIO` (워치 전용): 사용자가 명시적으로 요청한 음성 녹음 기능 제공
- `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_MICROPHONE`: 화면이 꺼진 상태에서도 중단 없이 녹음하고 상시 알림으로 상태를 투명하게 고지
- `POST_NOTIFICATIONS`: 녹음 중 상태 표시, 즉시 중지 및 북마크 액션 제공
- `WAKE_LOCK`: 장시간 연속 녹음 중 CPU 절전으로 인한 누락 방지 (최대 12시간 안전 타임아웃 적용)
- *참고: 스마트폰 컴패니언 앱은 마이크 권한(`RECORD_AUDIO`)을 요청하지 않습니다.*

### 제3조 (보관 기간 및 파기)
- 워치 내부 파일은 사용자가 설정한 순환 보관 기간(1일·3일·7일) 또는 저장 공간 상한 도달 시 오래된 미고정 파일부터 자동 삭제됩니다.
- 앱을 삭제하거나 기기 설정에서 앱 데이터를 지우면 모든 로컬 파일과 메타데이터가 즉시 영구 파기됩니다.

### 제4조 (결제 정보)
- Pro 일회성 구매 결제는 Google Play 결제 시스템(Google Play Billing)을 통해서만 처리되며, 개발자는 신용카드 번호 등 결제 민감 정보를 수집·보관하지 않습니다.

### 제5조 (제3자 SDK 및 광고)
- 본 앱에는 광고 SDK, 외부 분석/추적 SDK(Firebase Analytics 등)가 포함되어 있지 않습니다.

---

## 2. Privacy Policy (English)

**Effective Date**: December 25, 2026  
Wrist BlackBox is a **100% local-first** application with **no cloud backend servers**.
- Audio recordings are captured on your Wear OS watch **only when explicitly started by you** and stored exclusively in private on-watch storage inside a rotating ring buffer (1, 3, or 7 days).
- Only timeline metadata (timestamps, durations, bookmarks, gap markers, checksums) is synchronized with your paired phone over the Wear OS Data Layer API.
- Audio clips leave the watch **only when you explicitly request a selective export** to your paired phone.
- No accounts, no ads, no analytics SDKs, and no developer access to your recordings.
- In-app purchases (`wrist_blackbox_pro_unlock`) are processed strictly by Google Play Billing.
- Uninstalling the app permanently deletes all local recordings and metadata stored by the app.

---

## 3. 서비스 이용약관 핵심 요약 (KO)

1. **합법적 사용 의무**: 사용자는 대한민국 **통신비밀보호법 제14조** 등 본인이 속한 국가 및 지역의 녹음·개인정보 보호 관련 법령을 준수할 책임이 있습니다. 타인 간의 비공개 대화를 불법으로 녹음하는 행위를 엄격히 금지합니다.
2. **하드웨어/OS 제약 고지**: 스마트워치의 배터리 방전, 운영체제 강제 종료, 통화 및 블루투스 중단 등으로 인한 녹음 누락에 대해 개발자는 법적 증거력이나 100% 무중단 녹음을 보증하지 않습니다.
3. **청약철회 및 환불**: 일회성 인앱 결제(Pro)의 환불 및 청약철회는 Google Play 환불 정책 및 전자상거래법 기준에 따릅니다.
4. **오픈소스 고지**: Kotlin, Jetpack Compose, Wear Compose, Google Play Billing Library, Kotlinx Serialization (Apache 2.0 / Google Play Terms).
