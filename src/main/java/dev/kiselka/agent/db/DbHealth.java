package dev.kiselka.agent.db;

/**
 * Предохранитель для встроенной базы: когда PostgreSQL не отвечает, не долбим
 * его каждым запросом (каждое обращение = таймаут пула). Первая ошибка ставит
 * флаг на 30 секунд — ходы идут без сохранения; когда база вернётся (например,
 * после перезапуска агента), первый успешный вызов снимает флаг.
 */
public final class DbHealth {

    private static volatile long brokenUntil = 0;

    private DbHealth() {
    }

    /** true — база недавно не отвечала, JDBC-вызовы пропускаем. */
    public static boolean isDown() {
        return System.currentTimeMillis() < brokenUntil;
    }

    public static void markDown() {
        brokenUntil = System.currentTimeMillis() + 30_000;
    }

    /** Успешный вызов — база жива, флаг сбрасываем. */
    public static void markUp() {
        brokenUntil = 0;
    }
}
