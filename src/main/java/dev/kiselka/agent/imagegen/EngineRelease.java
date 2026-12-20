package dev.kiselka.agent.imagegen;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.zip.ZipInputStream;

/** Метаданные проверенного релиза поставляются с приложением, отдельно от скачиваемых ZIP. */
record EngineRelease(String platform, String executable, int bytes, String sha256) {
    private static final String RELEASE = "master-1278-f5917dd";

    static EngineRelease current() throws IOException {
        return forPlatform(System.getProperty("os.name"), System.getProperty("os.arch"));
    }

    static EngineRelease forPlatform(String osName, String archName) throws IOException {
        String os = osName.toLowerCase(Locale.ROOT);
        String arch = archName.toLowerCase(Locale.ROOT);
        boolean x64 = arch.equals("amd64") || arch.equals("x86_64");
        if (os.startsWith("mac") && (arch.equals("aarch64") || arch.equals("arm64"))) {
            return new EngineRelease("Darwin-macOS-26.7.3-arm64", "sd-cli", 48_775_825,
                    "05071a13729682d422b4b7db38640715442d67c74b4dce0fd2d3a03729f145a7");
        }
        if (os.equals("linux") && x64) {
            return new EngineRelease("Linux-Ubuntu-24.04-x86_64", "sd-cli", 35_489_846,
                    "df7bad29e6522d28463ecc6b01dabc3804d671aeb49cf766984cd7f265059299");
        }
        if (os.startsWith("windows") && x64) {
            return new EngineRelease("win-cpu-x64", "sd-cli.exe", 20_719_875,
                    "df424fb3bbbc8424d8d18ee2cc4db5109017bac4919e2da1466709e334a17eef");
        }
        throw new IOException("Нет проверенной сборки sd-cli для " + osName + " " + archName);
    }

    String filename() {
        return "sd-master-f5917dd-bin-" + platform + ".zip";
    }

    String url() {
        return "https://github.com/leejet/stable-diffusion.cpp/releases/download/" + RELEASE + "/" + filename();
    }

    // Читаем ограниченный объём. Распаковываем именно проверенные байты, не открывая ZIP повторно.
    Verified verify(InputStream input) throws IOException {
        byte[] zip = new byte[bytes];
        if (input.readNBytes(zip, 0, bytes) != bytes || input.read() != -1) {
            throw new IOException("Неверный размер архива sd-cli");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(zip);
            if (!HexFormat.of().formatHex(digest).equals(sha256)) {
                throw new IOException("Не совпадает SHA-256 архива sd-cli");
            }
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("Недоступен SHA-256", e);
        }
        return new Verified(zip);
    }

    final class Verified {
        private final byte[] zip;

        private Verified(byte[] zip) {
            this.zip = zip;
        }

        void cache(Path target) throws IOException {
            Path temp = Files.createTempFile(target.getParent(), "sd-cache-", ".part");
            try {
                Files.write(temp, zip);
                Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        }

        Installed unpack(Path parent) throws IOException {
            return EngineRelease.this.unpack(zip, parent);
        }
    }

    /** Каждый запуск получает отдельный каталог без старых программ и библиотек. */
    private Installed unpack(byte[] verifiedZip, Path parent) throws IOException {
        Path dir = Files.createTempDirectory(parent, "sd-run-");
        Installed installed = new Installed(dir.resolve(executable));
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(verifiedZip))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                if (entry.isDirectory() || !name.matches("[A-Za-z0-9][A-Za-z0-9_.-]*")) {
                    throw new IOException("Неверный путь в архиве sd-cli");
                }
                if (name.equals(executable) || name.endsWith(".dll") || name.endsWith(".dylib")
                        || name.matches(".*\\.so(\\.[0-9]+)*") || name.endsWith(".txt")) {
                    Files.copy(zip, dir.resolve(name));
                }
            }
            if (!Files.isRegularFile(installed.cli())) {
                throw new IOException("В архиве отсутствует " + executable);
            }
            if (executable.equals("sd-cli")) {
                Files.setPosixFilePermissions(installed.cli(), PosixFilePermissions.fromString("rwx------"));
            }
            return installed;
        } catch (IOException | RuntimeException e) {
            installed.close();
            throw e;
        }
    }

    static final class Installed implements AutoCloseable {
        private final Path cli;

        private Installed(Path cli) {
            this.cli = cli;
        }

        Path cli() {
            return cli;
        }

        @Override
        public void close() throws IOException {
            Path dir = cli.getParent();
            try (var files = Files.newDirectoryStream(dir)) {
                for (Path file : files) {
                    Files.delete(file);
                }
            }
            Files.delete(dir);
        }
    }
}
