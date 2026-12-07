# Tiny11 런처 (Android, QEMU 내장)

폰에서 Tiny11 (Windows 11 경량판)을 QEMU 로 설치하고 부팅하는 앱입니다. Termux 는 필요 없습니다.

## 처음 한 번 준비 (PC)

1. 이 폴더를 영문 경로에 풉니다. 예: `C:\dev\Tiny11Android`
   (한글 경로, OneDrive, 바탕 화면 안은 피하세요.)
2. 폴더 안의 **setup.bat** 을 더블클릭합니다. (또는 PowerShell 에서 `python get_qemu.py`)
   QEMU 실행 파일과 펌웨어가 `app\src\main\jniLibs`, `app\src\main\assets` 에 들어갑니다.
   예전 프로젝트에 이미 받아 둔 것이 있으면 그 두 폴더를 복사해 와도 됩니다.
3. Android Studio 에서 이 폴더를 엽니다. Gradle JDK 는 Android Studio 기본값(Java 21 또는 25) 그대로 두면 됩니다.
4. Sync 후 폰을 USB 로 연결하고 Run 합니다.

## 앱 사용 순서

1. **버전 선택** (기본: Tiny11 B2 요구 사항 제거, 추천)
2. **Tiny11 설치하기**
   - 인터넷에서 받기: 연결 8개로 나눠 받고, 끊기면 이어서 받습니다.
   - Download 폴더에서 찾기: PC 에서 받아 폰의 Download 폴더에 넣은 ISO 를 그대로 씁니다 (가장 빠름).
     처음에 "모든 파일 접근" 권한을 허용해야 합니다.
3. Windows 설치 화면이 자동으로 열립니다. 설치를 끝까지 진행합니다 (폰에서는 몇 시간 걸릴 수 있습니다).
4. 바탕화면이 나오면 **Windows 설치 완료 표시**
5. **Tiny11 부팅** → 창에서 **드라이버 선택하기** → Qualcomm 기본 드라이버 → **확인**
6. 아래로 내려 **설치 파일 쓰기** → **부팅 시작**

## 화면 조작

- 탭: 왼쪽 클릭 / 길게 누르기: 오른쪽 클릭
- 한 손가락 끌기: 끌어서 놓기 / 두 손가락 위아래: 스크롤
- 위쪽 막대: 키보드, Win, Esc, Ctrl+Alt+Del, 숨기기, 닫기

## 알아둘 점

- "Qualcomm 기본 드라이버"는 실제 Windows 드라이버가 아니라 QEMU 실행 옵션 프리셋입니다.
  (가상 CPU 코어 = 폰 코어의 절반, 최대 4개 / RAM = 폰 RAM 의 1/3, 2~4GB / TCG 멀티스레드)
- 폰에는 하드웨어 가상화(KVM)가 없어서 소프트웨어 에뮬레이션입니다. 느린 것이 정상입니다.
- 문제가 생기면 앱 화면의 빨간 오류 글자를 확인하세요. QEMU 로그 마지막 줄이 같이 나옵니다.
- QEMU 는 GPLv2 입니다. 앱을 배포하려면 라이선스 의무를 지켜야 합니다.
- Tiny11 은 제3자가 수정한 Windows 이미지입니다. Windows 라이선스는 본인 책임입니다.
"# tiny11-launcher" 
"# tiny11-launcher" 
