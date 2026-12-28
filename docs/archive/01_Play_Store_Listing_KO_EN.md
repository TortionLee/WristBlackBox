# Google Play Store 등록 문안 (KO / EN)

> Wear OS 가이드라인 준수: "Android Wear" 용어 미사용, 핵심 기능 명확히 기재, 기기 프레임/부가 텍스트 없는 1:1 스크린샷 요건 반영.

---

## 한국어 (ko-KR)

### 앱 이름 (최대 30자)
**리스트 블랙박스 - 워치 녹음기**

### 간단한 설명 (최대 80자)
폰 없이 워치 단독 순환 녹음. 하루치 타임라인을 보고 필요한 구간 원음만 폰으로 가져오세요.

### 자세한 설명 (최대 4,000자)
**내 목소리와 기록의 주권은 내 손목 위에 있어야 합니다.**

리스트 블랙박스(Wrist BlackBox)는 갤럭시 워치 등 Wear OS 스마트워치에서 단독으로 동작하는 로컬 우선(Local-First) 순환 녹음 블랙박스입니다. 하루치 음성을 클라우드나 스마트폰으로 먼저 올려 버리는 대신, 워치 내부에만 정해진 기간(1일·3일·7일) 동안 보관하다가 나중에 정말 필요한 구간만 골라 스마트폰으로 안전하게 가져옵니다.

**핵심 기능**
- **워치 단독 녹음**: 스마트폰 연결이 끊어져도 워치 자체 마이크로 안정적으로 녹음합니다.
- **투명한 녹음 상태 & 즉시 중지**: 실행 중 상시 알림과 직관적인 중지 버튼, 마이크 사용 표시를 제공합니다.
- **자동 순환 보관 (링버퍼)**: 보존 기간 또는 저장 공간 한도에 도달하면 오래된 일반 파일부터 자동 정리합니다.
- **메타데이터 타임라인**: 폰에는 녹음 시간·북마크·누락 구간 정보만 동기화되어 대용량 오디오가 자동으로 옮겨지지 않습니다.
- **구간 선택 무손실 추출**: 필요한 시간대만 선택해 AAC 원본 음질 그대로 전송합니다.
- **전송 실패 시 원본 보호**: SHA-256 무결성 검증 완료(ACK) 전까지 워치 원본을 절대 삭제하지 않습니다.
- **배터리 보호 & 누락 기록**: 통화·권한 변경·저전력 중단 시점을 타임라인에 명확히 남깁니다.

**100% 프라이버시 보장**
- 외부 클라우드 서버 없음 · 계정 가입 불필요
- 광고 및 분석 추적 SDK 0개

**무료 / Pro 안내**
- **무료**: 워치 단독 녹음, 1일 순환 보관, 타임라인 조회, 15분 이하 구간 내보내기, 일일 북마크 5개
- **Pro (₩9,900 일회성 구매, 구독 없음)**: 3일/7일 순환 보관 확장, 15분 초과 연속 구간 병합 추출, 중요 세그먼트 삭제 보호(고정), 북마크 무제한, 배터리 보호 임계값 설정

*주의: 본 앱은 대한민국 통신비밀보호법 제14조 등 사용자 거주 지역의 녹음 관련 법령을 준수하는 합법적 용도로만 사용해야 합니다.*

---

## English (en-US)

### App Name (max 30 chars)
**Wrist BlackBox: Watch Recorder**

### Short Description (max 80 chars)
Standalone Wear OS ring-buffer recorder. Keep audio local, export only what matters.

### Full Description (max 4,000 chars)
**Your recordings stay on your wrist until you decide otherwise.**

Wrist BlackBox is a local-first, standalone circular audio recorder designed for Wear OS smartwatches (including Galaxy Watch series). Instead of silently uploading your entire day to the cloud or your phone, Wrist BlackBox keeps recordings in an on-watch ring buffer (1, 3, or 7 days) and lets you selectively transfer only the exact time range you need.

**Key Features**
- **Standalone Watch Recording**: Keep recording even when your phone is disconnected or left behind.
- **Transparent Controls**: Ongoing foreground notification with 1-tap Stop and Bookmark actions.
- **Smart Ring Buffer**: Automatically rotates out the oldest unpinned recordings when retention or storage limits are reached.
- **Metadata-Only Timeline**: Your phone displays segment times, bookmarks, and gap markers—never bulk auto-uploads.
- **Selective Lossless Export**: Pull only the minutes you choose across segment boundaries in original AAC-LC quality.
- **SHA-256 Verified Transfer Protection**: Originals stay locked on the watch until transfer integrity is verified.
- **Zero Cloud, Zero Ads**: No accounts, no servers, no analytics SDKs.

**Free vs. Pro**
- **Free**: Standalone recording, 1-day retention, timeline preview, exports up to 15 minutes, 5 bookmarks/day.
- **Pro (One-time unlock, no subscription)**: 3-day & 7-day retention, unlimited range export duration, pin segments to protect from auto-eviction, unlimited bookmarks, and configurable battery guard threshold.

*Always comply with local recording consent laws in your jurisdiction.*

---

## 권장 스크린샷 촬영 목록 (Play Store 규격)
- **Wear OS (1:1 비율, 최소 1장 / 권장 4장, 기기 프레임·추가 텍스트 금지)**:
  1. 동의 및 로컬 보관 안내 화면
  2. 녹음 중 화면 (`녹음 중`, 중지 버튼, 북마크, 배터리/보관일 표시)
  3. 대기 화면 (`대기 중`, 시작 버튼)
  4. 상시 알림(Notification) 화면 (중지·북마크 액션 표시)
- **Mobile Phone (9:16 비율, 권장 4장)**:
  1. 타임라인 메타데이터 목록 (배터리/보관일/누락 건수 포함)
  2. 가져온 클립 목록 (`SHA-256 검증 완료` 배지 + 공유/삭제)
  3. Pro 일회성 구매 화면 (`₩9,900 · 구독 없음`)
  4. 로컬 우선 법적 고지 온보딩 화면
