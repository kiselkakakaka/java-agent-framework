@echo off
setlocal EnableExtensions EnableDelayedExpansion
chcp 65001 >nul
title Kiselka Agent - установка

REM ============================================================
REM  Kiselka Agent — установка одним файлом (Windows 10/11)
REM  Что делает: ставит Java 21 и Ollama (если их нет), скачивает
REM  открытую модель qwen3.5:2b (~2 ГБ, один раз), забирает
REM  агент и чат-приложение из GitHub Releases, создаёт ярлыки
REM  и запускает всё: бэкенд -> чат. Работает локально; интернет
REM  дальше нужен только газете (новости/погода/курсы).
REM ============================================================

set "ROOT=%LOCALAPPDATA%\KiselkaAgent"
set "REPO=kiselkakakaka/java-agent-framework"
set "RELEASE=https://github.com/%REPO%/releases/latest/download"
set "MODEL=qwen3.5:2b"
if defined AGENT_MODEL set "MODEL=%AGENT_MODEL%"

echo.
echo  ================================================
echo    Kiselka Agent — локальная установка
echo    Модель: %MODEL% (открытая, ~2 ГБ, скачается один раз)
echo  ================================================
echo.

REM ── 1. Java 21 ─────────────────────────────────────────────
for %%i in (java.exe) do set "JAVA_ABS=%%~$PATH:i"
if defined JAVA_ABS (
    echo  [1/6] Java найдена: !JAVA_ABS!
    goto java_done
)
echo  [1/6] Java не найдена — скачиваю Temurin JRE 21 (~40 МБ)...
if not exist "%ROOT%\jre" mkdir "%ROOT%\jre"
curl.exe -fL -o "%TEMP%\kiselka-temurin21.zip" "https://api.adoptium.net/v3/binary/latest/21/ga/windows/x64/jre/hotspot/normal/eclipse?project=jdk"
if errorlevel 1 goto fail
echo     Распаковка...
powershell -NoProfile -Command "Expand-Archive -Force '%TEMP%\kiselka-temurin21.zip' '%ROOT%\jre'"
for /d %%D in ("%ROOT%\jre\*jre") do set "JAVA_DIR=%%D"
if not defined JAVA_DIR set "JAVA_DIR=%ROOT%\jre"
set "JAVA_ABS=%JAVA_DIR%\bin\java.exe"
if not exist "%JAVA_ABS%" goto fail
echo     Java установлена: %JAVA_ABS%
:java_done
set "JAVAW_ABS=%JAVA_ABS:java.exe=javaw.exe%"
if not exist "%JAVAW_ABS%" set "JAVAW_ABS=%JAVA_ABS%"

REM ── 2. Ollama ──────────────────────────────────────────────
for %%i in (ollama.exe) do set "OLLAMA_ABS=%%~$PATH:i"
if not defined OLLAMA_ABS set "OLLAMA_ABS=%LOCALAPPDATA%\Programs\Ollama\ollama.exe"
if exist "%OLLAMA_ABS%" (
    echo  [2/6] Ollama найдена: %OLLAMA_ABS%
    goto ollama_done
)
echo  [2/6] Ollama не найдена — скачиваю установщик (~300 МБ)...
curl.exe -fL -o "%TEMP%\kiselka-ollama-setup.exe" "https://ollama.com/download/OllamaSetup.exe"
if errorlevel 1 goto fail
echo     Установка Ollama (тихая, займёт минуту)...
"%TEMP%\kiselka-ollama-setup.exe" /SILENT
set /a WAIT=0
:wait_ollama
if exist "%LOCALAPPDATA%\Programs\Ollama\ollama.exe" goto ollama_installed
timeout /t 3 /nobreak >nul
set /a WAIT+=1
if %WAIT% lss 40 goto wait_ollama
goto fail
:ollama_installed
set "OLLAMA_ABS=%LOCALAPPDATA%\Programs\Ollama\ollama.exe"
set "PATH=%PATH%;%LOCALAPPDATA%\Programs\Ollama"
echo     Ollama установлена.
:ollama_done

REM ── 3. Модель ──────────────────────────────────────────────
echo  [3/6] Запускаю сервис Ollama (если ещё не запущен)...
"%OLLAMA_ABS%" list >nul 2>nul
if errorlevel 1 (
    start "" /min "%LOCALAPPDATA%\Programs\Ollama\ollama app.exe"
    timeout /t 6 /nobreak >nul
)
echo  [3/6] Проверяю модель %MODEL% (первая установка — ~2 ГБ, наберись терпения)...
"%OLLAMA_ABS%" list | findstr /c:"%MODEL%" >nul
if errorlevel 1 "%OLLAMA_ABS%" pull %MODEL%
if errorlevel 1 goto fail
echo     Модель готова.

REM ── 4. Файлы агента ────────────────────────────────────────
if not exist "%ROOT%" mkdir "%ROOT%"
echo  [4/6] Останавливаю старый бэкенд (если работал) и скачиваю файлы из GitHub Releases...
REM наш бэкенд на 8080 глушим перед заменой jar-ов: иначе новый jar молча
REM умрёт на занятом порту, а чат продолжит общаться со старым кодом.
REM Убиваем только java-процессы на 8080, чужие слушатели не трогаем.
for /f "tokens=5" %%p in ('netstat -ano ^| findstr ":8080" ^| findstr "LISTENING"') do (
    tasklist /fi "PID eq %%p" 2>nul | findstr /i "java.exe" >nul 2>nul && taskkill /f /pid %%p >nul 2>nul
)
curl.exe -fL -o "%ROOT%\java-agent-framework.jar" "%RELEASE%/java-agent-framework-0.1.0.jar"
if errorlevel 1 goto fail
curl.exe -fL -o "%ROOT%\agent-chat.jar" "%RELEASE%/agent-chat-0.1.0.jar"
if errorlevel 1 goto fail

REM ── 5. Скрипты запуска и ярлыки ────────────────────────────
echo  [5/6] Создаю ярлыки и скрипты запуска...

> "%ROOT%\start-agent.bat" echo @echo off
>>"%ROOT%\start-agent.bat" echo set "AGENT_LLM_MODEL=%MODEL%"
>>"%ROOT%\start-agent.bat" echo REM скорость важнее размышлений: /no_think — модель отвечает сразу
>>"%ROOT%\start-agent.bat" echo set "AGENT_LLM_THINK_MODE=off"
>>"%ROOT%\start-agent.bat" echo REM наш старый процесс на 8080 глушим: иначе новый jar молча умрёт на занятом порту
>>"%ROOT%\start-agent.bat" echo for /f "tokens=5" %%%%p in ('netstat -ano ^^| findstr ":8080" ^^| findstr "LISTENING"') do (
>>"%ROOT%\start-agent.bat" echo     tasklist /fi "PID eq %%%%p" 2^>nul ^| findstr /i "java.exe" ^>nul 2^>^&1 ^&^& taskkill /f /pid %%%%p ^>nul 2^>nul
>>"%ROOT%\start-agent.bat" echo )
>>"%ROOT%\start-agent.bat" echo start "Kiselka Agent backend" /min "%JAVA_ABS%" -Dfile.encoding=UTF-8 -jar "%ROOT%\java-agent-framework.jar" --spring.profiles.active=local --server.port=8080
>>"%ROOT%\start-agent.bat" echo set /a TRIES=0
>>"%ROOT%\start-agent.bat" echo :waitloop
>>"%ROOT%\start-agent.bat" echo curl.exe -sf -o nul http://localhost:8080/api/health ^&^& (echo Бэкенд запущен и отвечает: http://localhost:8080 ^& exit /b 0)
>>"%ROOT%\start-agent.bat" echo set /a TRIES+=1
>>"%ROOT%\start-agent.bat" echo if %%TRIES%% lss 60 (timeout /t 1 /nobreak ^>nul ^& goto waitloop)
>>"%ROOT%\start-agent.bat" echo echo Бэкенд не ответил за 60 секунд — попробуй запустить start-agent.bat ещё раз позже.
>>"%ROOT%\start-agent.bat" echo exit /b 1

> "%ROOT%\start-chat.bat" echo @echo off
>>"%ROOT%\start-chat.bat" echo start "" "%JAVAW_ABS%" -jar "%ROOT%\agent-chat.jar"

> "%ROOT%\stop-agent.bat" echo @echo off
>>"%ROOT%\stop-agent.bat" echo REM по порту 8080 убиваем только java-процессы, чужие слушатели не трогаем
>>"%ROOT%\stop-agent.bat" echo for /f "tokens=5" %%%%p in ('netstat -ano ^^| findstr ":8080" ^^| findstr "LISTENING"') do (
>>"%ROOT%\stop-agent.bat" echo     tasklist /fi "PID eq %%%%p" 2^>nul ^| findstr /i "java.exe" ^>nul 2^>^&1 ^&^& taskkill /f /pid %%%%p ^>nul 2^>nul
>>"%ROOT%\stop-agent.bat" echo )
>>"%ROOT%\stop-agent.bat" echo echo Бэкенд остановлен (или и не был запущен).
>>"%ROOT%\stop-agent.bat" echo pause

powershell -NoProfile -ExecutionPolicy Bypass -Command "$ws = New-Object -ComObject WScript.Shell; $sm = [Environment]::GetFolderPath('Programs'); $d = [Environment]::GetFolderPath('Desktop'); $a = $ws.CreateShortcut($sm + '\Kiselka Agent\Чат.lnk'); New-Item -ItemType Directory -Force ($sm + '\Kiselka Agent') | Out-Null; $a.TargetPath = '%ROOT%\start-chat.bat'; $a.WorkingDirectory = '%ROOT%'; $a.Save(); $b = $ws.CreateShortcut($d + '\Kiselka Agent.lnk'); $b.TargetPath = '%ROOT%\start-chat.bat'; $b.WorkingDirectory = '%ROOT%'; $b.Save();" >nul 2>nul

REM ── 6. Запуск ──────────────────────────────────────────────
echo  [6/6] Запускаю агента и чат...
call "%ROOT%\start-agent.bat"
set /a TRIES=0
:wait_backend
curl.exe -sf -o nul http://localhost:8080/api/health
if not errorlevel 1 goto backend_ok
timeout /t 2 /nobreak >nul
set /a TRIES+=1
if %TRIES% lss 30 goto wait_backend
echo     ВНИМАНИЕ: бэкенд не ответил за 60 секунд. Чат всё равно откроется —
echo     попробуй позже запустить %ROOT%\start-agent.bat вручную.
goto launch_chat
:backend_ok
echo     Бэкенд работает (http://localhost:8080, профиль local: встроенная PostgreSQL + Ollama).
:launch_chat
call "%ROOT%\start-chat.bat"

echo.
echo  ================================================
echo    Готово! Окно чата открыто.
echo    - Данные диалогов: %ROOT%\data (файловая H2)
echo    - Остановить бэкенд: %ROOT%\stop-agent.bat
echo    - Запустить снова:   %ROOT%\start-agent.bat + start-chat.bat
echo    - Установщик можно удалить — всё уже в %ROOT%
echo  ================================================
echo.
pause
exit /b 0

:fail
echo.
echo  !!!!! Установка прервалась. Причины обычно две: нет интернета
echo  (нужен для скачивания Java/Ollama/модели) или антивирус заблокировал
echo  загрузку. Разреши загрузку и запусти установщик ещё раз —
echo  уже скачанные шаги пропускаются автоматически.
echo.
pause
exit /b 1
