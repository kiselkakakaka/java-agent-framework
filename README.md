# java-agent-framework

![Java](https://img.shields.io/badge/Java-21-6DB33F?style=flat&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2-6DB33F?style=flat&logo=spring&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-336791?style=flat&logo=postgresql&logoColor=white)
![Liquibase](https://img.shields.io/badge/Liquibase-XML%20migrations-2962FF?style=flat&logo=liquibase&logoColor=white)
![LLM](https://img.shields.io/badge/LLM-OpenAI%20compatible-blue?style=flat)
![Maven](https://img.shields.io/badge/Maven-build-C71A36?style=flat&logo=apachemaven&logoColor=white)
![JUnit 5](https://img.shields.io/badge/JUnit-5-green?style=flat&logo=junit5&logoColor=white)

Расширяемый каркас AI-агента: веб-чат, роутинг запросов на навыки через LLM, извлечение аргументов через LLM, **многотактные дозапросы** и **динамические подсказки**. Всё состояние — в **PostgreSQL** (миграции **Liquibase** из XML): сообщения, уточнения и трейс роутинга переживают перезапуск. Навык может быть **сервисом со сложной Java-логикой** или **промптом из YAML** — каркас одинаково работает с обоими типами.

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
    O -.-> DB[(PostgreSQL via Liquibase<br/>chat_message · clarification · routing_trace)]
```

## Как это работает

Один ход диалога проходит конвейер:

1. **Проверка уточнений** — если в сессии есть незавершённый сбор данных (`ClarificationStore`, таблица `clarification`), сообщение пользователя считается ответом на дозапрос: парсер докапывает параметры с учётом уже собранных. Команда «отмена» прерывает цикл, лимит попыток (`agent.clarify.max-attempts`) не даёт зациклиться. Состояние уточнения живёт в БД — переживает перезапуск.
2. **Роутинг** — LLM получает реестр навыков (имя + описание + схема параметров) и возвращает строгий JSON `{"skill": "...", "confidence": 0.0–1.0}`. Ниже порога уверенности, мусорный ответ или выдуманное имя навыка — безопасный фолбэк на обычного ассистента.
3. **Парсинг аргументов** — LLM получает схему параметров выбранного навыка и извлекает значения из естественного языка. Обязательные поля валидируются: не хватает — агент задаёт уточняющий вопрос с чипами-примерами и ждёт ответа в следующем сообщении, а не выдумывает данные.
4. **Выполнение** — навык получает контекст (сессия, сообщение, аргументы, история) и возвращает результат. Кодовый навык — любой Spring-бин со сложной логикой, промпт-навык — одним обращением к LLM.
5. **Саджесты** — `SuggestionsService` предлагает 2-3 коротких продолжения диалога (JSON-массив от LLM), они приходят в мете ответа и рисуются чипами в чате. Отключается в конфиге.
6. **Память и трейс** — переписка пишется в `chat_message` (в контекст LLM отдаётся окно последних сообщений), а каждый ход — в `routing_trace`: видно, куда ушло сообщение (навык/ассистент/ошибка), с какой уверенностью и аргументами. Трейс отдаётся через `GET /api/trace?sessionId=...`.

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

## PostgreSQL и схема данных

Схема создаётся автоматически при старте приложения миграциями Liquibase — XML-чейнджлоги лежат в `src/main/resources/db/changelog/` (`db.changelog-master.xml` → `001-create-chat-tables.xml`).

Поднимаем Postgres и стартуем:

```bash
docker run -d --name agent-pg \
  -e POSTGRES_DB=agent_db -e POSTGRES_USER=agent -e POSTGRES_PASSWORD=agent \
  -p 5432:5432 postgres:16

mvn spring-boot:run   # Liquibase сам прогонит чейнджлоги и создаст таблицы
```

Параметры подключения переопределяются переменными окружения:

| Переменная | По умолчанию |
|---|---|
| `POSTGRES_URL` | `jdbc:postgresql://localhost:5432/agent_db` |
| `POSTGRES_USER` | `agent` |
| `POSTGRES_PASSWORD` | `agent` |

Схема:

| Таблица | Что хранит |
|---|---|
| `chat_session` | сессии чата (одна строка на sessionId) |
| `chat_message` | вся переписка: role (user/assistant), content, время; в контекст LLM отдаётся окно последних сообщений |
| `clarification` | незавершённые дозапросы: навык, собранные аргументы (JSON/JSONB), номер попытки, уверенность |
| `routing_trace` | трейс роутинга: куда ушло сообщение (навык/ассистент/ошибка), уверенность, аргументы, недостающие поля, саджесты, время выполнения |

JSON-колонки (`collected`, `arguments`, `missing`, `suggestions`) определены портируемыми (VARCHAR), а на настоящем PostgreSQL Liquibase через `<modifySql>` превращает их в **JSONB** — можно фильтровать и индексировать прямо в SQL:

```sql
-- какие сообщения ушли в конкретный навык и с какими аргументами
SELECT created_at, skill_name, arguments, confidence, duration_ms
FROM routing_trace WHERE skill_name = 'demo-order' ORDER BY created_at DESC;
```

Посмотреть трейс можно и без SQL: `GET /api/trace?sessionId=<id>` вернёт последние ходы сессии в JSON.

Интеграционные тесты гоняют **те же XML-чейнджлоги** на H2 в режиме PostgreSQL — миграции проверяются на каждый `mvn verify` без Docker.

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
| `GET` | `/api/trace` | `?sessionId=<id>` — трейс роутинга сессии: куда какое сообщение ушло, с какими аргументами и саджестами |
| `GET` | `/api/health` | доступность сервиса |

Веб-чат лежит в `src/main/resources/static/index.html`: под каждым ответом — какой навык его сделал, цикл уточнения подсвечивается, саджесты рисуются кликабельными чипами.

## Точки расширения

- **Миграции** — новые изменения схемы добавляются XML-чейнджлогами в `db/changelog/` ( Liquibase применяет их при старте, откат — штатный `rollback`).
- **Другое хранилище** — память (`ConversationMemory`) и уточнения (`ClarificationStore`) — интерфейсы; в комплекте есть JDBC-реализации под PostgreSQL и in-memory для тестов, поверх можно положить Redis.
- **Стриминг** — `LlmClient.complete` синхронный; SSE-поток добавляется второй реализацией клиента без трогания конвейера.
- **Цепочки навыков** — `SkillContext` несёт историю и сессию: навык-оркестратор может сам вызывать другие навыки.
- **Роутинг и саджесты** — пороги, лимиты попыток, размер истории и число подсказок настраиваются в `application.yml`.

## Тесты

```bash
mvn test
```

26 тестов на мок-LLM: выбор навыка по JSON, порог уверенности, мусорный ответ, выдуманное имя навыка; извлечение аргументов, недостающие обязательные поля, докапывание в несколько ходов с уже собранными значениями; полный цикл дозапроса оркестратором (вопрос → ответ пользователя → выполнение), отмена по команде, лимит попыток; генерация и парсинг саджестов; подстановка аргументов в промпт-шаблон. Плюс интеграционные тесты персистентности на H2 (PostgreSQL-режим): те же Liquibase-чейнджлоги создают схему, и проверяется, что сообщения, уточнения и трейс реально пишутся в таблицы.
