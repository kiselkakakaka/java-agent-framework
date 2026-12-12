package dev.kiselka.agent.imagegen;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Лестница разрешения: спуск при падении графа Z-Image на крупных размерах. */
class ImageGenResolutionLadderTest {

    @Test
    void безИсторииСпускаетсяОтЗапрошенногоРазмера() {
        assertArrayEquals(new int[]{1024, 768, 576},
                ImageGenerationSkill.resolutionLadder(1024, 0));
        assertArrayEquals(new int[]{768, 576},
                ImageGenerationSkill.resolutionLadder(768, 0));
    }

    @Test
    void сохранённыйРабочийРазмерСтановитсяСтартовым() {
        assertArrayEquals(new int[]{576},
                ImageGenerationSkill.resolutionLadder(1024, 576));
        assertArrayEquals(new int[]{768, 576},
                ImageGenerationSkill.resolutionLadder(1024, 768));
    }

    @Test
    void проверенныйРазмерВышеЗапрошенногоНеМешает() {
        assertArrayEquals(new int[]{512},
                ImageGenerationSkill.resolutionLadder(512, 1024));
    }

    @Test
    void пропорцииСохраняютсяИВыравниваютсяПо16() {
        assertTrue(Arrays.equals(new int[]{512, 512},
                ImageGenerationSkill.fitSize(new int[]{1024, 1024}, 512)));
        int[] wide = ImageGenerationSkill.fitSize(new int[]{1200, 630}, 768);
        // 768 длинная сторона, вторая пропорциональна и кратна 16
        assertTrue(wide[0] % 16 == 0 && wide[1] % 16 == 0);
        assertTrue(Math.max(wide[0], wide[1]) == 768);
        assertTrue(Math.abs((double) wide[0] / wide[1] - (double) 1200 / 630) < 0.05);
    }

    @Test
    void мелкийРазмерНеУжимаетсяНиже320() {
        int[] tiny = ImageGenerationSkill.fitSize(new int[]{320, 320}, 256);
        assertTrue(tiny[0] >= 320 && tiny[1] >= 320);
    }

    @Test
    void вычислительныйСбойПризнаётсяПамятным() {
        String real = "движок sd-cli упал (код 1): [E] z_image compute failed: "
                + "GGML status: error (operation failed) --- execution_engine.cpp:506";
        assertTrue(ImageGenerationSkill.isCapacityFailure(real));
        assertTrue(ImageGenerationSkill.isCapacityFailure(
                "[E] failed to allocate Metal buffer 6.5 GB"));
        assertTrue(ImageGenerationSkill.isCapacityFailure(
                "z_image segment 1/1 (graph) failed during workspace capacity check"));
        assertFalse(ImageGenerationSkill.isCapacityFailure(
                "Движок не уложился в 12 мин — генерация прервана"));
        assertFalse(ImageGenerationSkill.isCapacityFailure(null));
    }
}
