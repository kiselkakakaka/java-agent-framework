package dev.kiselka.agent.pg;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Маппинг платформы на имя classpath-ресурса binaries: имена должны
 * совпадать с ресурсами в jar-ах io.zonky.test.postgres:embedded-postgres-binaries-*
 * (postgres-linux-x86_64.txz, postgres-darwin-arm_64.txz и т.д.).
 */
class PgLauncherTest {

    private String platform(String osName, String osArch) {
        String savedOs = System.getProperty("os.name");
        String savedArch = System.getProperty("os.arch");
        try {
            System.setProperty("os.name", osName);
            System.setProperty("os.arch", osArch);
            return new PgLauncher(null).platform();
        } finally {
            System.setProperty("os.name", savedOs);
            System.setProperty("os.arch", savedArch);
        }
    }

    @Test
    void linuxIntel() {
        assertThat(platform("Linux", "amd64")).isEqualTo("linux-x86_64");
    }

    @Test
    void linuxArm() {
        assertThat(platform("Linux", "aarch64")).isEqualTo("linux-arm_64");
    }

    @Test
    void macIntel() {
        assertThat(platform("Mac OS X", "x86_64")).isEqualTo("darwin-x86_64");
    }

    @Test
    void macAppleSilicon() {
        assertThat(platform("Mac OS X", "aarch64")).isEqualTo("darwin-arm_64");
    }

    @Test
    void windows() {
        assertThat(platform("Windows 11", "amd64")).isEqualTo("windows-x86_64");
    }
}
