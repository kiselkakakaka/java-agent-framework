package dev.kiselka.agent.imagegen;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EngineReleaseTest {
    @TempDir
    Path parent;

    @Test
    void pinsOnlySupportedTargets() throws Exception {
        for (String[] target : new String[][]{
                {"Mac OS X", "aarch64"}, {"Linux", "amd64"}, {"Windows 11", "x86_64"}}) {
            var release = EngineRelease.forPlatform(target[0], target[1]);
            assertThat(release.url()).startsWith("https://github.com/leejet/stable-diffusion.cpp/releases/download/master-1278-f5917dd/")
                    .endsWith(release.filename());
            assertThat(release.sha256()).matches("[0-9a-f]{64}");
        }
        assertThatThrownBy(() -> EngineRelease.forPlatform("Linux", "arm64")).isInstanceOf(IOException.class);
    }

    @Test
    void rejectsModifiedTruncatedAndOversizedDownloads() throws Exception {
        byte[] zip = zip("sd-cli.exe");
        var release = fixture(zip);
        for (int length : new int[]{zip.length - 1, zip.length + 1}) {
            assertThatThrownBy(() -> release.verify(new ByteArrayInputStream(Arrays.copyOf(zip, length))))
                    .isInstanceOf(IOException.class).hasMessageContaining("размер");
        }
        zip[10] ^= 1;
        assertThatThrownBy(() -> release.verify(new ByteArrayInputStream(zip)))
                .isInstanceOf(IOException.class).hasMessageContaining("SHA-256");
    }

    @Test
    void unpacksOnlyVerifiedBytesIntoIsolatedDirectories() throws Exception {
        byte[] zip = zip("sd-cli.exe", "ggml.dll", "sd-server.exe", "start-server.bat");
        var release = fixture(zip);
        var verified = release.verify(new ByteArrayInputStream(zip));
        Path cache = parent.resolve(release.filename());
        verified.cache(cache);
        assertThat(Files.readAllBytes(cache)).isEqualTo(zip);
        zip[20] ^= 1;
        Files.write(cache, zip);
        try (var input = Files.newInputStream(cache)) {
            assertThatThrownBy(() -> release.verify(input)).hasMessageContaining("SHA-256");
        }
        Path dir;
        try (var first = verified.unpack(parent); var second = verified.unpack(parent)) {
            dir = first.cli().getParent();
            assertThat(first.cli()).isNotEqualTo(second.cli());
            assertThat(dir.resolve("ggml.dll")).isRegularFile();
            assertThat(dir.resolve("sd-server.exe")).doesNotExist();
            assertThat(dir.resolve("start-server.bat")).doesNotExist();
            Files.writeString(first.cli(), "modified");
            assertThat(Files.readString(second.cli())).isEqualTo("fixture");
        }
        assertThat(dir).doesNotExist();
    }

    @Test
    void rejectsUnexpectedPathsAndMissingCliAndCleansUp() throws Exception {
        for (byte[] zip : new byte[][]{zip("sd-cli.exe", "../outside.dll"), zip("ggml.dll")}) {
            var verified = fixture(zip).verify(new ByteArrayInputStream(zip));
            assertThatThrownBy(() -> verified.unpack(parent)).isInstanceOf(IOException.class);
            assertThat(parent).isEmptyDirectory();
        }
    }

    private EngineRelease fixture(byte[] bytes) throws Exception {
        return new EngineRelease("fixture", "sd-cli.exe", bytes.length,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    }

    private byte[] zip(String... names) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
