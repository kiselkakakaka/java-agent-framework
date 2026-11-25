# java-agent-framework

![Java](https://img.shields.io/badge/Java-21-6DB33F?style=flat&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2-6DB33F?style=flat&logo=spring&logoColor=white)
![LLM](https://img.shields.io/badge/LLM-OpenAI%20compatible-blue?style=flat)
![Maven](https://img.shields.io/badge/Maven-build-C71A36?style=flat&logo=apachemaven&logoColor=white)
![JUnit 5](https://img.shields.io/badge/JUnit-5-green?style=flat&logo=junit5&logoColor=white)
![GitHub Actions](https://img.shields.io/badge/CI-GitHub%20Actions-2088FF?style=flat&logo=githubactions&logoColor=white)

Расширяемый каркас AI-агента: веб-чат, роутинг запросов на навыки через LLM, извлечение аргументов через LLM, **многотактные дозапросы** и **динамические подсказки**. Навык может быть **сервисом со сложной Java-логикой** или **промптом из YAML** — каркас одинаково работает с обоими типами.

```mermaid
flowchart LR
    U[Пользователь] -->|REST /api/chat| O[AgentOrchestrator]
    O --> P0{Есть незавершённое<br/>уточнение?}
    P0 -->|да| RES[ArgumentParser<br/>докапывает параметры<br/>из ответа пользователя]
    P0 -->|нет| R[SkillRouter<br/>LLM: выбор навыка + уверенность]
    R -->|none / низкая уверенность| A[Ассистент<br/>LLM-диалог]
    R -->|навык выбран| P[ArgumentParser<br/>LLM: JSON-аргументы по схеме]
    P -->|не хватает данных| C[Дозапрос: вопрос + чипы-подсказки<br/>лимит попыток, команда отмены]
    RES -->|всё собрано| S[Skill: сервис на Java или промпт]
    P -->|аргументы готовы| S
    C --> U
    S --> SUG[SuggestionsService<br/>LLM: чипы продолжения]
    A --> SUG
    SUG --> O
    O --> U
    O -.-> M[ConversationMemory<br/>история диалога]
```

## Как это работает

Один ход диалога проходит конвейер:

1. **Проверка уточнений** — если в сессии есть незавершённый сбор данных (`ClarificationStore`), сообщение пользователя считается ответом на дозапрос: парсер докапывает параметры с учётом уже собранных. Команда «отмена» прерывает цикл, лимит попыток (`agent.clarify.max-attempts`) не даёт зациклиться.
2. **Роутинг** — LLM получает реестр навыков (имя + описание + схема параметров) и возвращает строгий JSON `{"skill": "...", "confidence": 0.0–1.0}`. Ниже порога уверенности, мусорный ответ или выдуманное имя навыка — безопасный фолбэк на обычного ассистента.
3. **Парсинг аргументов** — LLM получает схему параметров выбранного навыка и извлекает значения из естественного языка. Обязательные поля валидируются: не хватает — агент задаёт уточняющий вопрос с чипами-примерами и ждёт ответа в следующем сообщении, а не выдумывает данные.
4. **Выполнение** — навык получает контекст (сессия, сообщение, аргументы, история) и возвращает результат. Кодовый навык — любой Spring-бин со сложной логикой, промпт-навык — одним обращением к LLM.
5. **Саджесты** — `SuggestionsService` предлагает 2-3 коротких продолжения диалога (JSON-массив от LLM), они приходят в мете ответа и рисуются чипами в чате. Отключается в конфиге.
6. **Память** — история диалога по сессиям, последнее окно сообщений подставляется в промпты.

Каждый шаг — отдельный класс с единственной ответственностью, контракт между шагами — JSON. Поэтому каркас масштабируется без переписывания: новые навыки не трогают роутер, парсер и цикл уточнения.

## Быстрый старт

### Локальная LLM (Ollama)

```bash
ollama pull qwen2.5:7b
mvn spring-boot:run
# открой http://localhost:8080
```

По умолчанию каркас смотрит на `http://localhost:11434/v1` — это Ollama.

### Облачная OpenAI-совместимая LLM

```bash
AGENT_LLM_BASE_URL=https://api.openai.com/v1 \
AGENT_LLM_API_KEY=sk-... \
AGENT_LLM_MODEL=gpt-4o-mini \
mvn spring-boot:run
```

Подойдёт любой совместимый эндпоинт: OpenAI, vLLM, LM Studio, OpenRouter.

## Как добавить навык

### Вариант 1 — кодовый навык (один класс)

```java
@Component
public class WeatherSkill implements Skill {

    @Override
    public String name() { return "weather"; }

    @Override
    public String description() { return "Смотрит текущую погоду в городе"; }

    @Override
    public List<SkillParameter> parameters() {
        return List.of(SkillParameter.required("city", "string",
                "Название города", "Москва")); // example → чип-подсказка в дозапросе
    }

    @Override
    public SkillResult execute(SkillContext context) {
        String city = context.arg("city");
        return SkillResult.plain("Погода в " + city + ": ..."); // здесь твой API-вызов
    }
}
```

Бин попал в реестр автоматически — больше ничего делать не нужно. Если обязательный параметр не назван, каркас сам запустит дозапрос: спросит, подождёт ответа в следующем сообщении и докапит недостающее.

### Вариант 2 — промпт-навык в application.yml (без Java-кода)

```yaml
agent:
  skills:
    prompt-skills:
      - name: summarize
        description: "Кратко пересказывает длинный текст"
        parameters:
          - name: text
            type: string
            description: "Текст для пересказа"
            required: true
            example: "вставь сюда длинный текст"
        system-prompt: |
          Ты — редактор. Сделай пересказ в 3-5 пунктах.
          Текст: {text}
```

Плейсхолдеры `{имя_аргумента}` заполняются значениями, которые извлёк парсер.

## Сложные сервисы внутри навыков

`execute()` — это обычный метод Spring-бина: внутрь навыка инжектятся любые зависимости, и он может быть полноценным сервисом, а не строкой-ответом:

```java
@Component
public class OrderSkill implements Skill {

    private final OrderRepository orders;      // БД
    private final PaymentClient payments;      // внешний API
    private final LlmClient llm;               // LLM внутри навыка — тоже можно
    private final ConversationMemory memory;   // история сессии

    // конструктор с инжекцией...

    @Override
    public SkillResult execute(SkillContext context) {
        // многошаговая логика: проверки, вызовы внешних систем, записи в БД,
        // а LLM доступен для подзадач (суммаризация, генерация письма клиенту...)
        Order order = orders.save(context.sessionId(), context.arguments());
        payments.reserve(order.total());
        return SkillResult.of("Заказ " + order.id() + " оформлен", order.toMeta());
    }
}
```

Контекст даёт навыку всё, что есть у агента: `sessionId` (состояние по сессии), `arguments` (собранные LLM параметры), `history` (диалог). Демо-пример с несколькими обязательными параметрами — `DemoOrderSkill`: спроси в чате «оформи демо-заявку» и собери заявку в несколько сообщений.

## API

| Метод | Путь | Назначение |
|---|---|---|
| `POST` | `/api/chat` | `{sessionId, message}` → ответ + мета: навык, уверенность, аргументы, флаг уточнения, недостающие поля, саджесты, время |
| `GET` | `/api/skills` | реестр навыков для интерфейса: тип (код/промпт), источник (bean/yaml), параметры |
| `GET` | `/api/health` | доступность сервиса |

Веб-чат лежит в `src/main/resources/static/index.html`: под каждым ответом — какой навык его сделал, цикл уточнения подсвечивается, саджесты рисуются кликабельными чипами.

## Точки расширения

- **Память** — интерфейс `ConversationMemory`: подключи БД или Redis вместо in-memory.
- **Уточнения** — интерфейс `ClarificationStore`: храни незавершённые сборы данных в Redis/БД, чтобы дозапросы переживали перезапуск.
- **Стриминг** — `LlmClient.complete` синхронный; SSE-поток добавляется второй реализацией клиента без трогания конвейера.
- **Цепочки навыков** — `SkillContext` несёт историю и сессию: навык-оркестратор может сам вызывать другие навыки.
- **Роутинг и саджесты** — пороги, лимиты попыток, размер истории и число подсказок настраиваются в `application.yml`.

## Тесты

```bash
mvn test
```

22 юнит-теста на мок-LLM: выбор навыка по JSON, порог уверенности, мусорный ответ, выдуманное имя навыка; извлечение аргументов, недостающие обязательные поля, докапывание в несколько ходов с уже собранными значениями; полный цикл дозапроса оркестратором (вопрос → ответ пользователя → выполнение), отмена по команде, лимит попыток; генерация и парсинг саджестов; подстановка аргументов в промпт-шаблон.
