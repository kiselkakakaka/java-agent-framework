package dev.kiselka.agent.imagegen;

import java.util.Map;

/** Куда навык/движок отправляют события живого прогресса генерации. */
@FunctionalInterface
public interface ProgressListener {

    void accept(Map<String, Object> event);
}
