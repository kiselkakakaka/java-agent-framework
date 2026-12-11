package dev.kiselka.agent.imagegen;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SSE-поток живого прогресса генерации изображений: чат подписывается до
 * отправки сообщения и рисует карточку прогресса, пока навык работает.
 */
@RestController
@RequestMapping("/api/imagegen")
public class ImageGenStreamController {

    private final ImageGenEvents events;

    public ImageGenStreamController(ImageGenEvents events) {
        this.events = events;
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestParam("sessionId") String sessionId) {
        return events.subscribe(sessionId);
    }
}
