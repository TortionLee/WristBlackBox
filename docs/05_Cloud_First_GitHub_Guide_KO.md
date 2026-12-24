# 클라우드 우선(GitHub + GitHub Actions + Pages) 빌드·출시 가이드

로컬 PC에 Android Studio나 무거운 SDK를 깔지 않고도, **GitHub 클라우드**에서 단위 테스트·APK 빌드·릴리스 AAB 서명 빌드·개인정보 처리방침 호스팅까지 모두 처리하는 최소 절차입니다.

---

## 1단계. GitHub 비공개(또는 공개) 저장소 생성 및 푸시

1. [GitHub](https://github.com/new) 로그인 후 새 저장소 생성 (예: `WristBlackBox`).
   - GitHub Pages 무료 호스팅을 쓰려면 **Public** 저장소 또는 GitHub Pro 계정을 사용하세요.
2. 드라이브에서 받은 `WristBlackBox_v1.1_CloudReady_Source_and_Docs.zip` 압축을 풀고 폴더 안에서 실행:
   ```bash
   cd WristBlackBox
   git init -b main
   git add .
   git commit -m "feat: Wrist BlackBox v1.1 cloud-ready release"
   git remote add origin https://github.com/<내계정>/WristBlackBox.git
   git push -u origin main
   ```

## 2단계. 첫 번째 클라우드 빌드 결과 확인 (GitHub Actions)

1. 푸시 직후 GitHub 저장소의 **Actions** 탭을 엽니다.
2. `Android Cloud CI` 워크플로가 자동으로 실행됩니다 (JDK 17 + Android SDK 35 + Gradle 8.10.2).
   - 실행 순서: 정적 무결성 검증 → `:core:test` → `:wear:assembleDebug` → `:mobile:assembleDebug`
   - 서명 시크릿이 아직 없으면 릴리스 서명 단계는 안전하게 건너뜁니다.
3. 성공 후 하단 **Artifacts**에서 내려받기:
   - `debug-apks`: 갤럭시 워치8 / 폰 테스트용 APK
   - `core-test-reports`: 단위 테스트 HTML 리포트
4. 만약 컴파일 에러가 나면 해당 로그의 에러 메시지만 복사해 Gemini에 붙여넣으면 바로 수정 패치를 드릴 수 있습니다.

## 3단계. 개인정보 처리방침 웹페이지 배포 (GitHub Pages)

1. 저장소 **Settings → Pages → Build and deployment → Source**에서 **GitHub Actions** 선택.
2. **Actions → Deploy Privacy Policy (GitHub Pages)** 워크플로를 수동 실행(`Run workflow`)하거나 `docs/privacy-policy.html` 수정 후 푸시.
3. 생성된 공개 URL(`https://<내계정>.github.io/WristBlackBox/privacy-policy.html`)을 **Play Console 개인정보 처리방침 URL**에 그대로 입력합니다.
   - *배포 전 `docs/privacy-policy.html` 하단의 개발자 이메일 자리표시자만 실제 이메일로 교체하세요.*

## 4단계. 나중에 릴리스 서명 AAB까지 클라우드에서 생성하기

로컬에서 업로드 키스토어(`.jks`)를 1회 생성한 뒤 Base64로 인코딩해 GitHub Secrets에 등록합니다. (절대 `.jks` 파일을 Git에 커밋하지 마세요!)

```bash
# 1) 업로드 키스토어 생성 (1회)
keytool -genkeypair -v -keystore upload-keystore.jks \
  -keyalg RSA -keysize 2048 -validity 10000 -alias upload

# 2) Base64 변환 (macOS/Linux; Windows PowerShell은 [Convert]::ToBase64String([IO.File]::ReadAllBytes("upload-keystore.jks")))
base64 -w 0 upload-keystore.jks
```

GitHub 저장소 **Settings → Secrets and variables → Actions → New repository secret**에 다음 4개 등록:
| Secret 이름 | 값 |
|---|---|
| `WBB_KEYSTORE_BASE64` | 위 Base64 문자열 |
| `WBB_KEYSTORE_PASSWORD` | 키스토어 비밀번호 |
| `WBB_KEY_ALIAS` | `upload` |
| `WBB_KEY_PASSWORD` | 키 비밀번호 |

등록 후 `Android Cloud CI`를 다시 실행하면 **Artifacts**에 서명 완료된 `release-aabs` (`wear-release.aab`, `mobile-release.aab`)가 자동 생성됩니다.
