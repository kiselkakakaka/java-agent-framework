package dev.kiselka.agent.newspaper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Расписание газеты: сбор данных днём (agent.newspaper.collect-cron)
 * и утренний выпуск с печатью (agent.newspaper.print-cron).
 * Выключатель всего навыка — agent.newspaper.enabled (в тестах выключен).
 */
@Component
public class NewspaperScheduler {

    private static final Logger log = LoggerFactory.getLogger(NewspaperScheduler.class);

    private final NewspaperService service;
    private final NewspaperProperties props;

    public NewspaperScheduler(NewspaperService service, NewspaperProperties props) {
        this.service = service;
        this.props = props;
    }

    /** Дневной сбор: кладёт свежие снимки рубрик в БД для утреннего выпуска. */
    @Scheduled(cron = "${agent.newspaper.collect-cron:0 15 * * * *}")
    public void collect() {
        if (!props.enabled()) {
            return;
        }
        try {
            service.collectAll();
        } catch (Exception e) {
            log.error("Дневной сбор газеты не удался: {}", e.getMessage());
        }
    }

    /** Утренний выпуск: LLM пишет газету из собранных данных, страница идёт на принтер. */
    @Scheduled(cron = "${agent.newspaper.print-cron:0 30 7 * * *}")
    public void morningIssue() {
        if (!props.enabled()) {
            return;
        }
        try {
            NewspaperService.PublishResult result = service.morningIssue();
            log.info("Утренний выпуск {}: печать — {}", result.date(), result.printStatus());
        } catch (Exception e) {
            log.error("Утренний выпуск газеты не удался: {}", e.getMessage());
        }
    }
}
