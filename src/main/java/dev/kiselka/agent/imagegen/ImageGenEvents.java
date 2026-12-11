package dev.kiselka.agent.imagegen;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Живой прогресс генерации изображений: шина событий на SSE.
 * <p>
 * Чат открывает GET /api/imagegen/stream и получает события, пока POST /api/chat
 * выполняет навык: скачивание весов, шаги диффузии с ETA, промежуточные превью
 * картинки (она «проявляется» в реальном времени), финальные пути файлов.
 * История последних событий отдаётся новому подписчику, чтобы карточка прогресса
 * не мигала при переподключении.
 */
@Component
public class ImageGenEvents {

    private static final Logger log = LoggerFactory.getLogger(ImageGenEvents.class);
    private static final int BACKLOG_LIMIT = 200;

    private final Map<String, SseEmitter> emitters = new ConcurrentHashMap<>();
    private final Map<String, List<Map<String, Object>>> backlogs = new ConcurrentHashMap<>();
    private final ObjectMapper mapper;

    public ImageGenEvents(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** Подписка чата: сначала отдаем накопленные события, потом живые. */
    public SseEmitter subscribe(String sessionId) {
        SseEmitter emitter = new SseEmitter(0L);
        SseEmitter previous = emitters.put(sessionId, emitter);
        if (previous != null) {
            previous.complete(); // одно живое соединение на сессию
        }
        emitter.onCompletion(() -> emitters.remove(sessionId, emitter));
        emitter.onTimeout(() -> emitters.remove(sessionId, emitter));
        emitter.onError(e -> emitters.remove(sessionId, emitter));
        List<Map<String, Object>> past = backlogs.get(sessionId);
        if (past != null) {
            for (Map<String, Object> event : List.copyOf(past)) {
                if (!send(emitter, event)) {
                    return emitter;
                }
            }
        }
        return emitter;
    }

    /** Новая генерация в сессии: сбрасываем историю прошлых событий. */
    public void reset(String sessionId) {
        backlogs.remove(sessionId);
    }

    public void publish(String sessionId, Map<String, Object> event) {
        List<Map<String, Object>> backlog = backlogs.computeIfAbsent(sessionId,
                key -> Collections.synchronizedList(new ArrayList<>()));
        backlog.add(event);
        if (backlog.size() > BACKLOG_LIMIT) {
            backlog.subList(0, backlog.size() - BACKLOG_LIMIT).clear();
        }
        SseEmitter emitter = emitters.get(sessionId);
        if (emitter != null) {
            send(emitter, event);
        }
    }

    private boolean send(SseEmitter emitter, Map<String, Object> event) {
        try {
            emitter.send(SseEmitter.event().name("progress").data(mapper.writeValueAsString(event)));
            return true;
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE-подписчик отвалился: {}", e.getMessage());
            emitters.values().remove(emitter);
            return false;
        }
    }
}
