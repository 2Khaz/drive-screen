# Drive Screen Android

Google Drive MP4·MP3를 재생하는 Android 8.0 이상용 앱입니다. 재생기와 전체 대기열을 Android Media3 `MediaSessionService`에 두므로 웹 페이지가 백그라운드에서 멈춰도 앱이 직접 다음 파일로 전환합니다.

## 사용

1. 휴대폰에서 [APK 다운로드](https://2khaz.github.io/drive-screen/downloads/drive-screen-1.0.0.apk)를 열어 설치합니다.
2. 앱의 **Discord 연결**을 누릅니다.
3. 브라우저에서 본인의 Discord 계정으로 로그인하고, 앱과 같은 연결 코드인지 확인한 뒤 **이 앱 연결 승인**을 누릅니다.
4. 2분 안에 **앱으로 돌아가기**를 누릅니다.
5. 보관함 또는 재생목록에서 파일을 선택합니다. **전체 반복**은 기본으로 켜져 있습니다.

영상은 앱에서 바로 볼 수 있습니다. **작은 창(PiP)** 버튼이나 홈 화면 이동으로 작은 창을 열 수 있고, 화면을 끄면 Android 재생 서비스가 소리를 이어 재생합니다. MP3는 저장한 커버 이미지를 표시합니다. 잠금화면·이어폰의 재생/일시정지/다음/이전 제어도 지원합니다.

파일을 길게 누르면 기존 재생목록에 담거나 현재 목록에서 뺄 수 있습니다. **메뉴**에서는 목록 생성·이름 변경·삭제 및 로그아웃을 할 수 있습니다. 기존 웹 플레이어의 재생목록을 함께 사용합니다.

기기에서 앱을 강제 종료하거나 네트워크가 끊기면 재생을 지속할 수 없습니다. 통화·다른 앱의 오디오 우선권·이어폰 분리 때에는 Android의 미디어 정책을 따릅니다.

## 연결과 인증

Google 서비스 계정 키와 Discord 비밀 키는 앱에 포함하지 않습니다. 브라우저에서 승인한 2분짜리 일회용 요청을 앱이 PKCE 확인 정보로 교환합니다. 승인 URL에는 앱 세션이나 Google 토큰을 넣지 않습니다. 앱 세션은 Android Keystore 키로 암호화해 앱 전용 저장소에 보관하며 백업 대상에서 제외합니다.

재생 중에는 유효한 앱 세션을 만료 전에 갱신하고, Google 읽기 토큰도 갱신합니다. 미디어는 Google에서 앱으로 직접 받으며 Worker를 통과하지 않습니다.

## 빌드

JDK 17 이상, Android SDK 36을 사용합니다.

```sh
./gradlew assembleRelease testDebugUnitTest lintRelease
```

GitHub Actions의 **Android APK** 작업이 APK·단위 검사·Lint와 Android 15 에뮬레이터 검사를 수행합니다. 직접 생성한 MP4·MP3로 `KEYCODE_SLEEP`으로 화면을 끈 상태의 MP4→MP3→MP4 전환, foreground 서비스 유지, PiP 중 파일 전환과 암호화한 로그인 정보 저장·복원·삭제를 확인했습니다. 세 기기 검사는 모두 통과했으며 개인 Drive 파일은 재생하지 않았습니다. 실제 Samsung 기기에서의 확인은 별도로 필요합니다.

릴리스 서명은 로컬에서 수행합니다. `.android-signing/`의 비공개 키를 보관해야 이후 같은 앱으로 업데이트할 수 있습니다. 키와 비밀번호는 저장소·APK·CI 아티팩트에 포함하지 않습니다. 서명 도구는 `scripts/SignAndroid.java`이며 Google의 `apksig` 라이브러리를 사용합니다.
