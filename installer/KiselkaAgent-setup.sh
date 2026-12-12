#!/bin/bash
# ============================================================
#  Kiselka Agent — установка одним файлом (Linux x86_64 / arm64)
#  Запуск: chmod +x KiselkaAgent-setup.sh && ./KiselkaAgent-setup.sh
#
#  Что делает: ставит Java 21 и Ollama (если их нет, без sudo —
#  в папку установки), скачивает открытую модель qwen3.5:2b
#  (~2 ГБ, один раз), забирает агент и чат-приложение из
#  GitHub Releases, создаёт ярлык в меню приложений и запускает
#  всё. Дальше интернет нужен только газете (сбор новостей/погоды/курсов).
#
#  Навык «генерация изображений» (картинки/SVG/PDF): модель Z-Image
#  Turbo НЕ качается при установке — движок и веса (~6.7 ГБ) докачаются
#  один раз сами, при первом «нарисуй…» в чате.
# ============================================================

set -u

INSTALL_DIR="$HOME/.local/share/KiselkaAgent"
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

# Наш бэкенд на 8080 глушим перед заменой jar-ов: SIGTERM — Spring успевает
# остановить встроенный PostgreSQL. pkill -f по полному пути нашего jar:
# чужие процессы не заденем. lsof — если есть в системе.
stop_running_backend() {
    pkill -f "$INSTALL_DIR/$JAR_AGENT" 2>/dev/null || true
    if command -v lsof >/dev/null 2>&1; then
        local pid
        for pid in $(lsof -ti tcp:8080 2>/dev/null); do
            ps -o command= -p "$pid" 2>/dev/null | grep -q "java-agent-framework" && kill "$pid" 2>/dev/null
        done
        for _ in $(seq 1 10); do lsof -ti tcp:8080 >/dev/null 2>&1 || break; sleep 1; done
        for pid in $(lsof -ti tcp:8080 2>/dev/null); do
            ps -o command= -p "$pid" 2>/dev/null | grep -q "java-agent-framework" && kill -9 "$pid" 2>/dev/null
        done
    else
        sleep 3
    fi
}

say "Kiselka Agent — локальная установка (Linux)"
echo "    Папка установки: $INSTALL_DIR"
echo "    Модель: $MODEL (~2 ГБ в Q4, скачается один раз)"
mkdir -p "$INSTALL_DIR"

# ── 1. Java 21+ ─────────────────────────────────────────────
java_major() { "$1" -version 2>&1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p'; }

JAVA_BIN="$(command -v java 2>/dev/null || true)"
find_bundled_java() {
    local d
    for d in "$INSTALL_DIR/jre"/jdk-*/; do
        [ -x "$d/bin/java" ] && { printf '%s' "$d/bin/java"; return 0; }
    done
    return 1
}
if [ -z "$JAVA_BIN" ]; then JAVA_BIN="$(find_bundled_java || true)"; fi
if [ -n "$JAVA_BIN" ] && [ "$(java_major "$JAVA_BIN" 2>/dev/null || echo 0)" -lt 17 ]; then
    JAVA_BIN=""
fi

if [ -z "$JAVA_BIN" ]; then
    say "[1/6] Java 17+ не найдена — скачиваю Temurin JRE 21 (~45 МБ)"
    lin_arch="x64"; [ "$ARCH" = "aarch64" ] && lin_arch="aarch64"
    curl -fL -o "$INSTALL_DIR/temurin21.tar.gz" \
        "https://api.adoptium.net/v3/binary/latest/21/ga/linux/$lin_arch/jre/hotspot/normal/eclipse?project=jdk" \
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
if [ -z "$OLLAMA_BIN" ] && [ -x "$INSTALL_DIR/ollama/bin/ollama" ]; then
    OLLAMA_BIN="$INSTALL_DIR/ollama/bin/ollama"
fi
if [ -z "$OLLAMA_BIN" ]; then
    say "[2/6] Ollama не найдена — скачиваю (~1 ГБ, без sudo, в папку установки)"
    ol_arch="amd64"; [ "$ARCH" = "aarch64" ] && ol_arch="arm64"
    mkdir -p "$INSTALL_DIR/ollama"
    # Свежая Ollama раздаётся только как .tar.zst, а реестр моделей требует
    # свежий клиент (старые tgz-сборки отклоняются реестром с ошибкой 412)
    OL_FILE="ollama-linux-$ol_arch.tar.zst"
    curl -fL -o "$INSTALL_DIR/$OL_FILE" "https://ollama.com/download/$OL_FILE" \
        || fail "не удалось скачать Ollama"
    if command -v zstd >/dev/null 2>&1; then
        zstd -dc "$INSTALL_DIR/$OL_FILE" | tar -xf - -C "$INSTALL_DIR/ollama" \
            || fail "не распаковалась Ollama"
    elif python3 -c "import zstandard" 2>/dev/null \
        || python3 -m pip install -q --user zstandard 2>/dev/null \
        || python3 -m pip install -q --user --break-system-packages zstandard 2>/dev/null \
        || python3 -m pip install -q zstandard 2>/dev/null \
        || python3 -m pip install -q --break-system-packages zstandard 2>/dev/null; then
        say "    zstd не найден — распаковываю через python-zstandard"
        python3 -c '
import sys, tarfile, zstandard
r = zstandard.ZstdDecompressor().stream_reader(open(sys.argv[1], "rb"))
t = tarfile.open(fileobj=r, mode="r|")
try: t.extractall(sys.argv[2], filter="data")
except TypeError: t.extractall(sys.argv[2])
' "$INSTALL_DIR/$OL_FILE" "$INSTALL_DIR/ollama" || fail "не распаковалась Ollama"
    else
        rm -f "$INSTALL_DIR/$OL_FILE"
        fail "для установки Ollama нужен zstd. Поставь и запусти установщик ещё раз:
    Debian/Ubuntu: sudo apt install zstd
    Fedora/RHEL:   sudo dnf install zstd
    Arch:          sudo pacman -S zstd"
    fi
    rm -f "$INSTALL_DIR/$OL_FILE"
    OLLAMA_BIN="$INSTALL_DIR/ollama/bin/ollama"
    [ -x "$OLLAMA_BIN" ] || fail "не нашёл бинарник ollama"
    ok "Ollama установлена: $OLLAMA_BIN"
else
    say "[2/6] Ollama найдена: $OLLAMA_BIN"
fi

# ── сервис Ollama: запущен? нет — стартуем ──────────────────
ensure_ollama_serving() {
    curl -s "http://localhost:11434/" >/dev/null 2>&1 && return 0
    OLLAMA_CONTEXT_LENGTH=8192 nohup "$OLLAMA_BIN" serve > "$INSTALL_DIR/ollama.log" 2>&1 &
    local i
    for i in $(seq 1 20); do
        curl -s "http://localhost:11434/" >/dev/null 2>&1 && return 0
        sleep 2
    done
    return 1
}

# ── 3. Модель ───────────────────────────────────────────────
say "[3/6] Проверяю сервис Ollama и модель $MODEL"
ensure_ollama_serving || fail "сервис Ollama не поднялся (порт 11434, лог: $INSTALL_DIR/ollama.log)"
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

# ── 5. Скрипты запуска и ярлык меню ─────────────────────────
say "[5/6] Создаю скрипты запуска и ярлык в меню приложений"

cat > "$INSTALL_DIR/start-agent.sh" <<EOF
#!/bin/bash
# Запуск (и аккуратный перезапуск) бэкенда агента.
cd "$INSTALL_DIR" || exit 1
# 1) наш старый процесс глушим: иначе новый jar молча умрёт на занятом порту
pkill -f "$INSTALL_DIR/$JAR_AGENT" 2>/dev/null
if command -v lsof >/dev/null 2>&1; then
    for PID in \$(lsof -ti tcp:8080 2>/dev/null); do
        ps -o command= -p "\$PID" 2>/dev/null | grep -q "java-agent-framework" && kill "\$PID" 2>/dev/null
    done
    for I in \$(seq 1 10); do lsof -ti tcp:8080 >/dev/null 2>&1 || break; sleep 1; done
fi
sleep 1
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

cat > "$INSTALL_DIR/stop-agent.sh" <<EOF
#!/bin/bash
pkill -f "$INSTALL_DIR/$JAR_AGENT" 2>/dev/null
if command -v lsof >/dev/null 2>&1; then
    for PID in \$(lsof -ti tcp:8080 2>/dev/null); do
        ps -o command= -p "\$PID" 2>/dev/null | grep -q "java-agent-framework" && kill "\$PID" 2>/dev/null
    done
    for I in \$(seq 1 10); do lsof -ti tcp:8080 >/dev/null 2>&1 || break; sleep 1; done
fi
echo "Бэкенд остановлен (или и не был запущен)."
EOF

cat > "$INSTALL_DIR/start-chat.sh" <<EOF
#!/bin/bash
"$JAVA_BIN" -jar "$INSTALL_DIR/$JAR_CHAT"
EOF
chmod +x "$INSTALL_DIR/start-agent.sh" "$INSTALL_DIR/stop-agent.sh" "$INSTALL_DIR/start-chat.sh"

DESKTOP_FILE="$HOME/.local/share/applications/kiselka-agent.desktop"
mkdir -p "$HOME/.local/share/applications"
cat > "$DESKTOP_FILE" <<EOF
[Desktop Entry]
Type=Application
Name=Kiselka Agent
Comment=Локальный AI-агент: чат с открытой моделью
Exec=$JAVA_BIN -jar $INSTALL_DIR/$JAR_CHAT
Terminal=false
Categories=Network;InstantMessaging;
EOF
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$HOME/.local/share/applications" 2>/dev/null
ok "Ярлык: $DESKTOP_FILE (+ start-agent.sh / stop-agent.sh / start-chat.sh)"

# ── 6. Запуск ───────────────────────────────────────────────
say "[6/6] Запускаю агента и чат"
if "$INSTALL_DIR/start-agent.sh"; then
    ok "Бэкенд работает: http://localhost:8080 (профиль local: встроенная PostgreSQL + Ollama)"
else
    echo "    ВНИМАНИЕ: бэкенд не поднялся — вывод выше и $INSTALL_DIR/agent.log покажут причину."
    echo "    Позже можно запустить $INSTALL_DIR/start-agent.sh вручную."
fi
if [ -n "${DISPLAY:-}" ] || [ -n "${WAYLAND_DISPLAY:-}" ]; then
    nohup "$JAVA_BIN" -jar "$INSTALL_DIR/$JAR_CHAT" >/dev/null 2>&1 &
    ok "Окно чата открыто"
else
    echo "    Графики нет (SSH-сессия) — чат запусти на машине с экраном:"
    echo "    $INSTALL_DIR/start-chat.sh"
fi

echo
echo "================================================"
echo " Готово! Чат — из меню приложений («Kiselka Agent»)"
echo " - Данные диалогов: $INSTALL_DIR/data (файловая H2)"
echo " - Остановить бэкенд: $INSTALL_DIR/stop-agent.sh"
echo " ================================================="
