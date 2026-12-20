# 무선 ADB

NEMESIS용 무선 ADB 제어 앱의 개발 소스입니다. 앱 아이콘으로 실행하며 시작·정지, Wi-Fi 정보와 QR 코드, 연결 상태 및 송수신량, 연결·명령 기록을 볼 수 있습니다.

무선 CarPlay·Android Auto가 쓰는 차량 Wi-Fi(폰 프로젝션 AP)의 주소에만 ADB를 열고, 등록해 둔 Mac의 ADB 키 하나만 받습니다.

## 1.0.17

- **루트 셸** 버튼: 켜면 다음 시작부터 `adb shell`, `adb push`, `adb pull`이 루트로 동작합니다. 실행 중에 바꾸면 정지 후 다시 시작할 때 적용됩니다. 접속은 그대로 등록된 키 하나만 허용합니다.
- **부팅 시작** 버튼: 켜면 폰 프로젝션 Wi-Fi가 떠 있고 ADB가 꺼져 있을 때 자동으로 켭니다(부팅 후, 주차 뒤 Wi-Fi가 돌아온 뒤). 자동으로 켤 때는 화면 알림을 띄우지 않습니다. 앱에서 정지를 누르면 그 부팅 동안은 다시 켜지 않습니다.
- 두 옵션은 `/data/nemesis/blackr-wireless-adb-options`에 저장되고 업데이트해도 남습니다.
- NEMESIS의 ADB(순정 adbd, 5555 포트)와는 같은 포트를 쓰므로 동시에 켤 수 없습니다.
- 예전의 자체 USB Wi-Fi AP 기능은 뺐습니다. AP는 무선 CarPlay·Android Auto 모드가 띄운 것을 씁니다.

대상: 국내 아이오닉 5 `NEEV.KOR.0000.V039.001.260902`, NEMESIS 1.17.3에서 동작 확인.

검사: `sh tests/run.sh`

## 인증 및 빌드

개인정보 보호를 위해 Mac의 ADB 공개키, APK 서명키, Wi-Fi 정보, 설치 식별자와 개인용 빌드 결과물은 이 저장소에 포함하지 않습니다. 네이티브 ADB는 단일 공개키를 고정하는 구조이므로 사용자 자신의 공개키로 설치 패키지를 구성해야 합니다. 현재 패키징 절차는 개발 환경에 의존하며 범용 설치 도구는 준비되지 않았습니다.

빌드에는 Android 4.4 대상 도구, NDK, NEMESIS 패키저 및 HMG-API ADB 소스가 필요합니다.

## 라이선스

AP 및 차량 연동에 사용된 코드는 AGPL-3.0-or-later이며 [LICENSE](LICENSE)를 확인해 주세요. 추가 구성 요소의 출처와 라이선스는 `package/runtime/ADBD-NOTICES.txt`, `package/runtime/QR-NOTICES.txt`, `ui/vendor/UPSTREAM.txt`에 있습니다.
