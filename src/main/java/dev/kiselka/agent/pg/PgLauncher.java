package dev.kiselka.agent.pg;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Встроенный PostgreSQL: binaries лежат прямо в jar (classpath-ресурсы из
 * io.zonky.test.postgres:embedded-postgres-binaries-*), при старте приложения
 * распаковываются в data/postgres/home и поднимают серверный процесс —
 * без sudo, без системных сервисов, без установок.
 * <p>
 * Кластер (data/postgres/pgdata) инициализируется один раз и переживает
 * перезапуск приложения; если сервер уже работает с этого кластера — процесс
 * переиспользуется, второй не создаётся. Аутентификация trust с
 * listen_addresses=127.0.0.1: наружу база не торчит.
 * <p>
 * DataSource объявлен с @DependsOn("pgLauncher") — БД гарантированно готова
 * до первого подключения Liquibase и пула соединений.
 */
@Component("pgLauncher")
public class PgLauncher {

    private static final Logger log = LoggerFactory.getLogger(PgLauncher.class);

    /** Версия должна совпадать с pom-зависимостями io.zonky.test.postgres:embedded-postgres-binaries-*. */
    private static final String PG_VERSION = "17.4.0";

    private final PgProperties props;

    private Path pgHome;
    private Path pgData;
    private Path logFile;
    private int port = -1;
    private Process process;

    public PgLauncher(PgProperties props) {
        this.props = props;
    }

    // ---------- жизненный цикл ----------

    @PostConstruct
    public synchronized void start() {
        port = props.port();
        if (!props.enabled()) {
            log.info("Встроенный PostgreSQL выключен (agent.postgres.enabled=false) — "
                    + "DataSource возьмёт spring.datasource.url из конфигурации");
            return;
        }
        long start = System.currentTimeMillis();
        if (props.dbName() == null || !props.dbName().matches("[a-z_][a-z0-9_]*")) {
            throw new IllegalStateException("agent.postgres.db-name: ожидается простой идентификатор "
                    + "из [a-z0-9_], получено: " + props.dbName());
        }
        if (props.user() == null || props.user().isBlank()) {
            throw new IllegalStateException("agent.postgres.user не задан");
        }
        try {
            // normalize() обязателен: dataDir вида "./data/postgres" оставляет
            // сегмент "." в пути, а без него Path.startsWith ниже ложно
            Path dataRoot = Path.of(props.dataDir()).toAbsolutePath().normalize();
            Files.createDirectories(dataRoot);
            pgData = dataRoot.resolve("pgdata");
            logFile = dataRoot.resolve("postgres.log");
            Path socketDir = dataRoot.resolve("sock");
            Files.createDirectories(socketDir);
            pgHome = extractBinaries(dataRoot.resolve("home"));

            if (!Files.exists(pgData.resolve("PG_VERSION"))) {
                log.info("Первый запуск: инициализирую кластер PostgreSQL в {}", pgData);
                runTool("initdb", 120, "-D", pgData.toString(), "-U", props.user(),
                        "-A", "trust", "-E", "UTF8");
            }

            port = choosePort();
            if (postmasterAlive()) {
                log.info("PostgreSQL уже работает на порту {} из этого кластера — переиспользую процесс", port);
            } else {
                Files.deleteIfExists(pgData.resolve("postmaster.pid"));
                ProcessBuilder pb = new ProcessBuilder(binPath("postgres").toString(),
                        "-D", pgData.toString(),
                        "-p", String.valueOf(port),
                        "-k", socketDir.toString(),
                        "-c", "listen_addresses=127.0.0.1");
                pb.redirectErrorStream(true);
                pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
                process = pb.start();
                waitReady(60);
                log.info("Сервер PostgreSQL поднят на порту {}", port);
            }
            ensureDatabase();
            log.info("PostgreSQL готов за {} мс: {} (данные: {})",
                    System.currentTimeMillis() - start, jdbcUrl(), pgData);
        } catch (Exception e) {
            throw new IllegalStateException("Встроенный PostgreSQL не поднялся (см. "
                    + (logFile != null ? logFile : "лог приложения") + "): " + e.getMessage(), e);
        }
    }

    @PreDestroy
    public synchronized void stop() {
        if (!props.enabled()) {
            return;
        }
        try {
            // pg_ctl останавливает только сервер нашего кластера; чужой постгрес
            // на соседнем порту он не тронет («not running» для чужого data dir)
            runTool("pg_ctl", 30, "-D", pgData.toString(), "-m", "fast", "stop");
            log.info("PostgreSQL остановлен");
        } catch (Exception e) {
            log.warn("pg_ctl stop не сработал ({}), останавливаю дочерний процесс", e.getMessage());
            if (process != null) {
                process.destroy();
            }
        }
    }

    /** Адрес для DataSource: сервер уже готов, порт известен. */
    public String jdbcUrl() {
        return "jdbc:postgresql://127.0.0.1:" + port + "/" + props.dbName();
    }

    // ---------- запуск ----------

    /** Свободный порт: наш живой процесс переиспользуется, чужие порты пропускаются. */
    private int choosePort() {
        if (portOccupied(props.port()) && pgData != null
                && Files.exists(pgData.resolve("postmaster.pid"))) {
            return props.port();
        }
        for (int p = props.port(); p < props.port() + 10; p++) {
            if (!portOccupied(p)) {
                return p;
            }
        }
        throw new IllegalStateException("Не нашёл свободный порт рядом с " + props.port());
    }

    private boolean portOccupied(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 300);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Жив ли сервер из нашего кластера: pid из postmaster.pid существует И порт отвечает. */
    private boolean postmasterAlive() {
        try {
            Path pidFile = pgData.resolve("postmaster.pid");
            if (!Files.exists(pidFile)) {
                return false;
            }
            String firstLine = Files.readAllLines(pidFile).stream()
                    .findFirst().orElse("").strip();
            long pid = Long.parseLong(firstLine);
            return ProcessHandle.of(pid).isPresent() && portOccupied(port);
        } catch (Exception e) {
            return false;
        }
    }

    private void waitReady(int seconds) throws InterruptedException {
        long deadline = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (!process.isAlive()) {
                throw new IllegalStateException("процесс postgres умер при старте, лог: " + logFile);
            }
            if (portOccupied(port)) {
                return;
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException("postgres не открыл порт " + port + " за " + seconds + " с");
    }

    /** База приложения: создаётся при первом старте, повторный запуск молча проходит мимо. */
    private void ensureDatabase() throws Exception {
        String adminUrl = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        try (Connection c = DriverManager.getConnection(adminUrl, props.user(), "");
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT 1 FROM pg_database WHERE datname = '" + props.dbName() + "'")) {
            if (!rs.next()) {
                st.execute("CREATE DATABASE " + props.dbName());
                log.info("Создана база данных '{}'", props.dbName());
            }
        }
    }

    // ---------- binaries ----------

    /**
     * Распаковка binaries текущей платформы из classpath в home/<версия>.
     * Повторные запуски пропускаются по маркеру .extracted-ok — распаковка
     * выполняется один раз на машину, дальше только старт сервера.
     * Маркер ставится только после проверки результата: без bin/initdb
     * дальше идти нет смысла, бросаем понятную ошибку.
     */
    private Path extractBinaries(Path homeRoot) throws Exception {
        Path home = homeRoot.resolve(PG_VERSION).normalize();
        if (Files.exists(home.resolve(".extracted-ok"))) {
            return home;
        }
        String platform = platform();
        String resource = "postgres-" + platform + ".txz";
        log.info("Распаковываю PostgreSQL {} ({}), ресурс {}", PG_VERSION, platform, resource);
        long extracted = extractResource(resource, home);
        Path initdb = home.resolve("bin").resolve(platform.startsWith("windows") ? "initdb.exe" : "initdb");
        if (extracted == 0 || !Files.exists(initdb)) {
            throw new IllegalStateException("из ресурса " + resource + " не извлёкся bin/initdb "
                    + "(записей: " + extracted + ", home: " + home + ") — проверь, что jar собран "
                    + "с embedded-postgres-binaries-* зависимостями");
        }
        Files.writeString(home.resolve(".extracted-ok"), "ok");
        return home;
    }

    /** Извлечение tar.xz из classpath (с fallback через getResources), количество записанных файлов. */
    private long extractResource(String resource, Path home) throws Exception {
        // основной путь: app classloader (Spring Boot LaunchedClassLoader вскрывает nested jar)
        try (InputStream raw = PgLauncher.class.getClassLoader().getResourceAsStream(resource)) {
            if (raw != null) {
                return extractPayload(resource, raw, home);
            }
        }
        // fallback: перебор всех URL ресурса (когда основной classloader молчит)
        var urls = PgLauncher.class.getClassLoader().getResources(resource);
        while (urls.hasMoreElements()) {
            try (InputStream raw = urls.nextElement().openStream()) {
                long count = extractPayload(resource, raw, home);
                if (count > 0) {
                    return count;
                }
            }
        }
        return 0;
    }

    /**
     * Поток ресурса — либо сам tar.xz (обычный classpath: mvn, IDE), либо ВЕСЬ
     * вложенный jar с binaries внутри (Spring Boot fat jar: nested-URL не
     * вскрывает jar внутри jar). Отличаем по ZIP-магии PK и при необходимости
     * достаём txz из вложенного jar.
     */
    private long extractPayload(String resource, InputStream raw, Path home) throws Exception {
        byte[] bytes = raw.readAllBytes();
        if (bytes.length < 8) {
            log.warn("Ресурс binaries пуст ({} байт)", bytes.length);
            return 0;
        }
        if (bytes[0] == 'P' && bytes[1] == 'K') {
            log.info("Поток — вложенный jar ({} КБ), достаю из него {}", bytes.length / 1024, resource);
            try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(
                    new java.io.ByteArrayInputStream(bytes))) {
                java.util.zip.ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (resource.equals(entry.getName())) {
                        return extractTarXz(zip.readAllBytes(), home);
                    }
                }
            }
            throw new IllegalStateException("в вложенном jar с binaries нет ресурса " + resource);
        }
        return extractTarXz(bytes, home);
    }

    private long extractTarXz(byte[] compressed, Path home) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < Math.min(8, compressed.length); i++) {
            hex.append(String.format("%02X ", compressed[i]));
        }
        log.info("Binaries payload: {} байт, начало: {}", compressed.length, hex.toString().strip());
        int seen = 0, files = 0;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(
                new XZCompressorInputStream(new java.io.ByteArrayInputStream(compressed), true))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                seen++;
                Path target = home.resolve(entry.getName()).normalize();
                if (!target.startsWith(home)) {
                    continue; // защита от path traversal в архиве
                }
                if (entry.isSymbolicLink()) {
                    // libpq.so.5 и соседние — ссылки: иначе Files.copy запишет
                    // в файл путь цели вместо содержимого («file too short»)
                    Files.createDirectories(target.getParent());
                    Files.deleteIfExists(target);
                    Files.createSymbolicLink(target, Path.of(entry.getLinkName()));
                    files++;
                    continue;
                }
                if (entry.isLink()) {
                    Files.createDirectories(target.getParent());
                    Files.deleteIfExists(target);
                    Files.createLink(target, home.resolve(entry.getLinkName()).normalize());
                    files++;
                    continue;
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                Files.copy(tar, target, StandardCopyOption.REPLACE_EXISTING);
                if ((entry.getMode() & 0111) != 0) {
                    target.toFile().setExecutable(true, false);
                }
                files++;
            }
        }
        log.info("Записей в архиве {}, файлов распаковано: {}", seen, files);
        if (files == 0 && seen == 0) {
            throw new IllegalStateException("XZ-архив binaries декодировался в пустой tar — payload битый");
        }
        return files;
    }

    /** Имя classpath-ресурса binaries: linux-x86_64, linux-arm_64, darwin-x86_64, darwin-arm_64, windows-x86_64. */
    String platform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String osPart = os.contains("win") ? "windows"
                : os.contains("mac") || os.contains("darwin") ? "darwin" : "linux";
        String archPart = arch.contains("aarch64") || arch.contains("arm64") ? "arm_64" : "x86_64";
        return osPart + "-" + archPart;
    }

    private Path binPath(String tool) {
        String exe = platform().startsWith("windows") ? tool + ".exe" : tool;
        return pgHome.resolve("bin").resolve(exe);
    }

    /** Внешняя утилита (initdb/pg_ctl): вывод в файл рядом с логами, ошибка — с хвостом вывода. */
    private void runTool(String tool, int timeoutSec, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(binPath(tool).toString());
        command.addAll(List.of(args));
        Path out = Path.of(props.dataDir()).toAbsolutePath().resolve(tool + "-last.log");
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(out.toFile()));
        Process p = pb.start();
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS) || p.exitValue() != 0) {
            p.destroyForcibly();
            throw new IllegalStateException(tool + " завершился с ошибкой:\n" + tail(out));
        }
    }

    private String tail(Path file) {
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return text.length() > 2000 ? "…" + text.substring(text.length() - 2000) : text;
        } catch (Exception e) {
            return "(лог недоступен: " + e.getMessage() + ")";
        }
    }
}
