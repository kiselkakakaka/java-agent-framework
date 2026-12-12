#!/bin/bash
# ============================================================
#  Kiselka Agent — установка одним файлом (macOS 12+)
#  Запуск: двойной клик по файлу в Finder (или: chmod +x файла
#  и ./KiselkaAgent-setup.command в Терминале).
#
#  Что делает: ставит Java 21 и Ollama (если их нет), скачивает
#  открытую модель qwen3.5:2b (~2 ГБ, один раз), забирает агент
#  и чат-приложение из GitHub Releases, создаёт приложение
#  «Kiselka Agent.app» и запускает всё. Дальше интернет нужен
#  только газете (сбор новостей/погоды/курсов). Без sudo и без пароля.
#
#  Навык «генерация изображений» (картинки/SVG/PDF): модель Z-Image
#  Turbo НЕ качается при установке — движок и веса (~6.7 ГБ) докачаются
#  один раз сами, при первом «нарисуй…» в чате.
# ============================================================

set -u

INSTALL_DIR="$HOME/Library/Application Support/KiselkaAgent"
REPO="kiselkakakaka/java-agent-framework"
RELEASE="https://github.com/$REPO/releases/latest/download"
MODEL="qwen3.5:2b"
[ -n "${AGENT_MODEL:-}" ] && MODEL="$AGENT_MODEL"
JAR_AGENT="java-agent-framework-0.1.0.jar"
JAR_CHAT="agent-chat-0.1.0.jar"
ARCH="$(uname -m)"

say()  { printf '\n\033[1;36m==> %s\033[0m\n' "$*"; }
ok()   { printf '    \033[0;32m%s\033[0m\n' "$*"; }
fail() { printf '\n\033[1;31m!!!! %s\033[0m\n' "$*"
         printf 'Проверь интернет и запусти установщик ещё раз — уже сделанные шаги пропускаются.\n'
         exit 1; }

# Наш бэкенд на 8080 глушим аккуратно (SIGTERM — Spring успевает остановить
# встроенный PostgreSQL). По командной строке видно, что это именно наш jar:
# чужие процессы на порту не трогаем. Без этого переустановка качает новые
# jar-ы, но старый бэкенд продолжает работать со старым кодом, а новый умирает
# на занятом порту молча.
stop_running_backend() {
    local pids pid
    pids="$(lsof -ti tcp:8080 2>/dev/null || true)"
    [ -f "$INSTALL_DIR/agent.pid" ] && pids="$pids $(cat "$INSTALL_DIR/agent.pid" 2>/dev/null)"
    for pid in $pids; do
        ps -o command= -p "$pid" 2>/dev/null | grep -q "java-agent-framework" && kill "$pid" 2>/dev/null
    done
    for _ in $(seq 1 10); do
        lsof -ti tcp:8080 >/dev/null 2>&1 || break
        sleep 1
    done
    for pid in $(lsof -ti tcp:8080 2>/dev/null); do
        ps -o command= -p "$pid" 2>/dev/null | grep -q "java-agent-framework" && kill -9 "$pid" 2>/dev/null
    done
    sleep 1
}

say "Kiselka Agent — локальная установка (macOS)"
echo "    Папка установки: $INSTALL_DIR"
echo "    Модель: $MODEL (~2 ГБ в Q4, скачается один раз)"
mkdir -p "$INSTALL_DIR"

# ── 1. Java 21+ ─────────────────────────────────────────────
java_major() { "$1" -version 2>&1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p'; }

JAVA_BIN="$(command -v java 2>/dev/null || true)"
find_bundled_java() {
    local d
    for d in "$INSTALL_DIR/jre"/jdk-*/Contents/Home "$INSTALL_DIR/jre"/jdk-*; do
        [ -x "$d/bin/java" ] && { printf '%s' "$d/bin/java"; return 0; }
    done
    return 1
}
if [ -z "$JAVA_BIN" ]; then JAVA_BIN="$(find_bundled_java || true)"; fi
if [ -n "$JAVA_BIN" ] && [ "$(java_major "$JAVA_BIN" 2>/dev/null || echo 0)" -lt 17 ]; then
    JAVA_BIN=""
fi

if [ -z "$JAVA_BIN" ]; then
    say "[1/6] Java 17+ не найдена — скачиваю Temurin JRE 21 (~40 МБ)"
    mac_arch="aarch64"; [ "$ARCH" = "x86_64" ] && mac_arch="x64"
    curl -fL -o "$INSTALL_DIR/temurin21.tar.gz" \
        "https://api.adoptium.net/v3/binary/latest/21/ga/mac/$mac_arch/jre/hotspot/normal/eclipse?project=jdk" \
        || fail "не удалось скачать Java"
    mkdir -p "$INSTALL_DIR/jre"
    tar -xzf "$INSTALL_DIR/temurin21.tar.gz" -C "$INSTALL_DIR/jre" || fail "не распаковалась Java"
    rm -f "$INSTALL_DIR/temurin21.tar.gz"
    JAVA_BIN="$(find_bundled_java)" || fail "не нашёл java в распакованном JRE"
    ok "Java установлена: $JAVA_BIN"
else
    say "[1/6] Java найдена: $JAVA_BIN"
fi
echo "    $("$JAVA_BIN" -version 2>&1 | head -1)"

# ── 2. Ollama ───────────────────────────────────────────────
OLLAMA_BIN="$(command -v ollama 2>/dev/null || true)"
OLLAMA_APP="/Applications/Ollama.app"
[ -x "$OLLAMA_APP/Contents/Resources/ollama" ] && OLLAMA_BIN="$OLLAMA_APP/Contents/Resources/ollama"
APP=""
if [ -z "$OLLAMA_BIN" ]; then
    say "[2/6] Ollama не найдена — скачиваю Ollama.app (~300 МБ)"
    curl -fL -o "$INSTALL_DIR/Ollama-darwin.zip" \
        "https://ollama.com/download/Ollama-darwin.zip" || fail "не удалось скачать Ollama"
    unzip -oq "$INSTALL_DIR/Ollama-darwin.zip" -d "$INSTALL_DIR" || fail "не распаковалась Ollama"
    rm -f "$INSTALL_DIR/Ollama-darwin.zip"
    APP_DEST="$HOME/Applications"
    mkdir -p "$APP_DEST"
    rm -rf "$APP_DEST/Ollama.app"
    mv "$INSTALL_DIR/Ollama.app" "$APP_DEST/" 2>/dev/null || fail "не смог установить Ollama.app"
    APP="$APP_DEST/Ollama.app"
    OLLAMA_BIN="$APP/Contents/Resources/ollama"
    [ -x "$OLLAMA_BIN" ] || OLLAMA_BIN="$APP/Contents/MacOS/Ollama"
    ok "Ollama установлена: $APP"
else
    say "[2/6] Ollama найдена: $OLLAMA_BIN"
fi

# ── сервис Ollama: запущен? нет — стартуем ──────────────────
ensure_ollama_serving() {
    curl -s "http://localhost:11434/" >/dev/null 2>&1 && return 0
    if [ -n "$APP" ]; then open -a "$APP" 2>/dev/null || open "$APP" 2>/dev/null; fi
    local i
    for i in $(seq 1 15); do
        curl -s "http://localhost:11434/" >/dev/null 2>&1 && return 0
        sleep 2
    done
    OLLAMA_CONTEXT_LENGTH=8192 nohup "$OLLAMA_BIN" serve >/dev/null 2>&1 &
    for i in $(seq 1 15); do
        curl -s "http://localhost:11434/" >/dev/null 2>&1 && return 0
        sleep 2
    done
    return 1
}

# ── 3. Модель ───────────────────────────────────────────────
say "[3/6] Проверяю сервис Ollama и модель $MODEL"
ensure_ollama_serving || fail "сервис Ollama не поднялся (порт 11434)"
ok "сервис Ollama работает"
if ! "$OLLAMA_BIN" list 2>/dev/null | grep -q "$MODEL"; then
    "$OLLAMA_BIN" pull "$MODEL" || fail "не удалось скачать модель"
fi
ok "модель готова"

# ── 4. Файлы агента ─────────────────────────────────────────
say "[4/6] Скачиваю бэкенд и чат-приложение из GitHub Releases"
stop_running_backend
curl -fL -o "$INSTALL_DIR/$JAR_AGENT" "$RELEASE/$JAR_AGENT" || fail "не скачался бэкенд"
curl -fL -o "$INSTALL_DIR/$JAR_CHAT"  "$RELEASE/$JAR_CHAT"  || fail "не скачался чат"
ok "$(du -h "$INSTALL_DIR/$JAR_AGENT" "$INSTALL_DIR/$JAR_CHAT" | tr '\n' ' ')"

# ── 5. Скрипты запуска и приложение ─────────────────────────
say "[5/6] Создаю KiselkaAgent.app и скрипты запуска"

cat > "$INSTALL_DIR/start-agent.sh" <<EOF
#!/bin/bash
# Запуск (и аккуратный перезапуск) бэкенда агента.
cd "$INSTALL_DIR" || exit 1
# 1) наш старый процесс на 8080 глушим: иначе новый jar молча умрёт на занятом порту
PIDS="\$(lsof -ti tcp:8080 2>/dev/null) \$(cat "$INSTALL_DIR/agent.pid" 2>/dev/null)"
for PID in \$PIDS; do
    ps -o command= -p "\$PID" 2>/dev/null | grep -q "java-agent-framework" && kill "\$PID" 2>/dev/null
done
for I in \$(seq 1 10); do lsof -ti tcp:8080 >/dev/null 2>&1 || break; sleep 1; done
for PID in \$(lsof -ti tcp:8080 2>/dev/null); do
    ps -o command= -p "\$PID" 2>/dev/null | grep -q "java-agent-framework" && kill -9 "\$PID" 2>/dev/null
done
# 2) старт
export AGENT_LLM_MODEL="$MODEL"
# скорость важнее глубоких размышлений: /no_think — модель отвечает сразу
export AGENT_LLM_THINK_MODE="off"
nohup "$JAVA_BIN" -jar "$INSTALL_DIR/$JAR_AGENT" --spring.profiles.active=local --server.port=8080 \\
    > "$INSTALL_DIR/agent.log" 2>&1 &
echo \$! > "$INSTALL_DIR/agent.pid"
# 3) ждём готовности и честно сообщаем результат (не «запущен», а «жив и отвечает»)
for I in \$(seq 1 60); do
    curl -sf "http://localhost:8080/api/health" >/dev/null 2>&1 && \\
        { echo "Бэкенд запущен и отвечает: http://localhost:8080 (лог: $INSTALL_DIR/agent.log)"; exit 0; }
    kill -0 "\$(cat "$INSTALL_DIR/agent.pid" 2>/dev/null)" 2>/dev/null || \\
        { echo "Бэкенд упал при старте — хвост лога:"; tail -n 20 "$INSTALL_DIR/agent.log"; exit 1; }
    sleep 1
done
echo "Бэкенд не ответил за 60 секунд — хвост лога $INSTALL_DIR/agent.log:"
tail -n 20 "$INSTALL_DIR/agent.log"
exit 1
EOF

cat > "$INSTALL_DIR/stop-agent.sh" <<'EOF'
#!/bin/bash
DIR="$HOME/Library/Application Support/KiselkaAgent"
KILLED=0
if [ -f "$DIR/agent.pid" ]; then
    PID=$(cat "$DIR/agent.pid")
    ps -o command= -p "$PID" 2>/dev/null | grep -q "java-agent-framework" && kill "$PID" 2>/dev/null && KILLED=1
fi
# по порту: убиваем только наш процесс (в командной строке — наш jar)
for PID in $(lsof -ti tcp:8080 2>/dev/null); do
    ps -o command= -p "$PID" 2>/dev/null | grep -q "java-agent-framework" && { kill "$PID" 2>/dev/null; KILLED=1; }
done
if [ "$KILLED" = "1" ]; then
    for I in $(seq 1 10); do lsof -ti tcp:8080 >/dev/null 2>&1 || break; sleep 1; done
    echo "Бэкенд остановлен."
else
    echo "Бэкенд и не был запущен."
fi
EOF

cat > "$INSTALL_DIR/start-chat.sh" <<EOF
#!/bin/bash
"$JAVA_BIN" -jar "$INSTALL_DIR/$JAR_CHAT"
EOF

APP_BUNDLE="$INSTALL_DIR/KiselkaAgent.app"
mkdir -p "$APP_BUNDLE/Contents/MacOS"
cat > "$APP_BUNDLE/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
    <key>CFBundleName</key><string>Kiselka Agent</string>
    <key>CFBundleDisplayName</key><string>Kiselka Agent</string>
    <key>CFBundleIdentifier</key><string>dev.kiselka.agent.chat</string>
    <key>CFBundleVersion</key><string>0.3.0</string>
    <key>CFBundlePackageType</key><string>APPL</string>
    <key>CFBundleExecutable</key><string>launch</string>
    <key>NSHighResolutionCapable</key><true/>
</dict></plist>
EOF
cat > "$APP_BUNDLE/Contents/MacOS/launch" <<EOF
#!/bin/bash
exec "$JAVA_BIN" -jar "$INSTALL_DIR/$JAR_CHAT"
EOF
chmod +x "$APP_BUNDLE/Contents/MacOS/launch" "$INSTALL_DIR/start-agent.sh" \
         "$INSTALL_DIR/stop-agent.sh" "$INSTALL_DIR/start-chat.sh"
ok "Приложение: $APP_BUNDLE (+ start-agent.sh / stop-agent.sh / start-chat.sh)"

# ── 6. Запуск ───────────────────────────────────────────────
say "[6/6] Запускаю агента и чат"
if "$INSTALL_DIR/start-agent.sh"; then
    ok "Бэкенд работает: http://localhost:8080 (профиль local: встроенная PostgreSQL + Ollama)"
else
    echo "    ВНИМАНИЕ: бэкенд не поднялся — вывод выше и $INSTALL_DIR/agent.log покажут причину."
    echo "    Чат всё равно откроется; позже можно запустить start-agent.sh вручную."
fi
open "$APP_BUNDLE" || "$INSTALL_DIR/start-chat.sh"

echo
echo "================================================"
echo " Готово! Окно чата открыто."
echo " - Данные диалогов: $INSTALL_DIR/data (файловая H2)"
echo " - Приложение «Kiselka Agent» — Launchpad/Spotlight:"
echo "   open \"$APP_BUNDLE\""
echo " - Остановить бэкенд: \"$INSTALL_DIR/stop-agent.sh\""
echo " ================================================="
