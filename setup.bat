@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo [1/2] Python 확인...
where python >nul 2>nul || (echo Python 이 없습니다. python.org 에서 설치하고 "Add to PATH" 를 체크하세요.& pause & exit /b 1)
echo [2/2] QEMU 파일 받는 중 (몇 분 걸립니다)...
python get_qemu.py
if errorlevel 1 (echo 실패했습니다. 위 메시지를 Claude 에게 보내 주세요.& pause & exit /b 1)
echo.
echo 완료! 이제 Android Studio 에서 이 폴더를 열고 Sync 후 Run 하세요.
echo.
pause
