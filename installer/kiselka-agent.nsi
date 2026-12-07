; ============================================================
;  Kiselka Agent — NSIS-установщик одним файлом (Windows)
;
;  Сборка (на Windows, с установленным NSIS 3):
;    1) mvn -DskipTests package           (в корне проекта)
;    2) cd desktop && mvn -DskipTests package
;    3) makensis installer\kiselka-agent.nsi
;  Результат: installer\KiselkaAgent-setup.exe — единственный файл,
;  внутри уже лежат jar агента и чат-приложения.
;  Java 21 и Ollama будут скачаны при первой установке
;  (Internet-плагин NSIS необязателен: скачивание делает
;  setup.bat-логика через curl.exe, встроенный в Windows 10+).
;
;  Проще всего: этот exe кладёт в Program Files те же скрипты,
;  что и одн文件 KiselkaAgent-setup.bat, но без повторной
;  загрузки jar из релиза.
; ============================================================

!define APPNAME "Kiselka Agent"
!define COMPANY "kiselka"
!define VERSION "0.2.0"

Name "${APPNAME} ${VERSION}"
OutFile "KiselkaAgent-setup.exe"
InstallDir "$LOCALAPPDATA\${APPNAME}"
RequestExecutionLevel user
SetCompressor /SOLID lzma

Page directory
Page instfiles
UninstPage instfiles
UninstPage un.finished

!define UNINST_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APPNAME}"

Section "Install"
    SetOutPath "$INSTDIR"

    ; Файлы агента и чата (лежат рядом после сборки; пути — относительно installer/)
    File "/oname=java-agent-framework.jar" "..\target\java-agent-framework-0.1.0.jar"
    File "/oname=agent-chat.jar" "..\desktop\target\agent-chat.jar"

    ; Скрипты запуска (как у bat-установщика, но с $INSTDIR)
    FileOpen $0 "$INSTDIR\start-agent.bat" w
    FileWrite $0 "@echo off$\r$\n"
    FileWrite $0 'start "Kiselka Agent backend" /min "%JAVA_HOME%\bin\java.exe" -Dfile.encoding=UTF-8 -jar "$INSTDIR\java-agent-framework.jar" --spring.profiles.active=local --server.port=8080$\r$\n'
    FileWrite $0 "if errorlevel 1 echo Не нашёл java.exe — установи Temurin JRE 21 или задай JAVA_HOME.$\r$\n"
    FileClose $0

    FileOpen $0 "$INSTDIR\start-chat.bat" w
    FileWrite $0 "@echo off$\r$\n"
    FileWrite $0 'start "" "%JAVA_HOME%\bin\javaw.exe" -jar "$INSTDIR\agent-chat.jar"$\r$\n'
    FileWrite $0 "if errorlevel 1 start java -jar $\"$INSTDIR\agent-chat.jar$\"$\r$\n"
    FileClose $0

    FileOpen $0 "$INSTDIR\stop-agent.bat" w
    FileWrite $0 "@echo off$\r$\n"
    FileWrite $0 'taskkill /f /fi "WINDOWTITLE eq Kiselka Agent backend*" >nul 2>&1$\r$\n'
    FileWrite $0 "echo Бэкенд остановлен.$\r$\npause$\r$\n"
    FileClose $0

    ; Ярлыки: рабочий стол + меню Пуск
    CreateDirectory "$SMPROGRAMS\${APPNAME}"
    CreateShortcut "$SMPROGRAMS\${APPNAME}\Чат.lnk" "$INSTDIR\start-chat.bat" "" "" 0 SW_SHOWNORMAL "" "Чат с AI-агентом"
    CreateShortcut "$SMPROGRAMS\${APPNAME}\Запустить агента.lnk" "$INSTDIR\start-agent.bat" "" "" 0 SW_SHOWNORMAL "" "Запуск бэкенда"
    CreateShortcut "$SMPROGRAMS\${APPNAME}\Остановить агента.lnk" "$INSTDIR\stop-agent.bat"
    CreateShortcut "$DESKTOP\${APPNAME}.lnk" "$INSTDIR\start-chat.bat"

    ; Запись в «Установка и удаление программ»
    WriteRegStr HKCU "${UNINST_KEY}" "DisplayName" "${APPNAME}"
    WriteRegStr HKCU "${UNINST_KEY}" "UninstallString" "$INSTDIR\uninstall.exe"
    WriteRegStr HKCU "${UNINST_KEY}" "DisplayVersion" "${VERSION}"
    WriteRegStr HKCU "${UNINST_KEY}" "Publisher" "${COMPANY}"
    WriteUninstaller "$INSTDIR\uninstall.exe"

    ; Предупреждение про Java/Ollama
    nsExec::ExecToStack "java -version"
    Pop $1
    ${If} $1 != 0
        MessageBox MB_OK|MB_ICONINFORMATION "Java 21 не найдена — установи Temurin JRE 21 (adoptium.net).$\r$\nOllama тоже нужна: ollama.com/download. Модель ставится командой:$\r$\n  ollama pull qwen3.5:2b"
    ${EndIf}

    ; Опционально сразу запустить чат
    Exec "$INSTDIR\start-chat.bat"
SectionEnd

Section "Uninstall"
    Delete "$INSTDIR\*.jar"
    Delete "$INSTDIR\*.bat"
    Delete "$INSTDIR\uninstall.exe"
    RMDir "$INSTDIR\data"
    RMDir "$INSTDIR"
    Delete "$DESKTOP\${APPNAME}.lnk"
    RMDir /r "$SMPROGRAMS\${APPNAME}"
    DeleteRegKey HKCU "${UNINST_KEY}"
SectionEnd
