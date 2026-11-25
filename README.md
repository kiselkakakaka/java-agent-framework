# java-agent-framework

![Java](https://img.shields.io/badge/Java-21-6DB33F?style=flat&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2-6DB33F?style=flat&logo=spring&logoColor=white)
![LLM](https://img.shields.io/badge/LLM-OpenAI%20compatible-blue?style=flat)
![Maven](https://img.shields.io/badge/Maven-build-C71A36?style=flat&logo=apachemaven&logoColor=white)
![JUnit 5](https://img.shields.io/badge/JUnit-5-green?style=flat&logo=junit5&logoColor=white)
![GitHub Actions](https://img.shields.io/badge/CI-GitHub%20Actions-2088FF?style=flat&logo=githubactions&logoColor=white)

Расширяемый каркас AI-агента: веб-чат с диалогом, роутинг запросов на навыки через LLM и извлечение аргументов через LLM. Сам навык может быть **чистым Java-кодом** или **промптом** — каркас одинаково работает с обоими типами.

```mermaid
flowchart LR
    U[Пользователь] -->|REST /api/chat| O[AgentOrchestrator]
    O --> R[SkillRouter<br/>LLM: выбор навыка + уверенность]
    R -->|none / низкая уверенность| A[Ассистент<br/>LLM-диалог]
    R -->|навык выбран| P[ArgumentParser<br/>LLM: JSON-аргументы по схеме]
    P -->|не хватает данных| C[Запрос уточнения]
    P -->|аргументы готовы| S[Skill: код или промпт]
    S --> O
    O --> U
    O -.-> M[ConversationMemory<br/>история диалога]
```

## Как это работает

Один ход диалога проходит конвейер:

1. **Роутинг** — LLM получает реестр навыков (имя + описание + схема параметров) и возвращает строгий JSON `{"skill": "...", "confidence": 0.0–1.0}`. Ниже порога уверенности, мусорный ответ или выдуманное имя навыка — безопасный фолбэк на обычного ассистента.
2. **Парсинг аргументов** — LLM получает схему параметров выбранного навыка и извлекает значения из естественного языка. Обязательные поля валидируются: не хватает — агент вежливо просит уточнить, а не выдумывает.
3. **Выполнение** — навык получает контекст (сообщение, аргументы, история) и возвращает результат. Кодовый навык выполняется чистой Java, промпт-навык — одним обращением к LLM.
4. **Память** — история диалога по сессиям, последнее окно сообщений подставляется в промпты.

Каждый шаг — отдельный класс с единственной ответственностью, контракт между шагами — JSON. Поэтому каркас масштабируется без переписывания: новые навыки не трогают роутер и парсер.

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
        return List.of(SkillParameter.required("city", "string", "Название города"));
    }

    @Override
    public SkillResult execute(SkillContext context) {
        String city = context.arg("city");
        return SkillResult.plain("Погода в " + city + ": ..."); // здесь твой API-вызов
    }
}
```

Бин попал в реестр автоматически — больше ничего делать не нужно. Внутри навыка можно инжектить любые зависимости: клиенты API, репозитории, тот же `LlmClient`.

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
        system-prompt: |
          Ты — редактор. Сделай пересказ в 3-5 пунктах.
          Текст: {text}
```

Плейсхолдеры `{имя_аргумента}` заполняются значениями, которые извлёк парсер.

## API

| Метод | Путь | Назначение |
|---|---|---|
| `POST` | `/api/chat` | `{sessionId, message}` → ответ + мета (навык, уверенность, аргументы, время) |
| `GET` | `/api/skills` | реестр навыков для интерфейса: тип (код/промпт), источник (bean/yaml), параметры |
| `GET` | `/api/health` | доступность сервиса |

Веб-чат лежит в `src/main/resources/static/index.html` и показывает под каждым ответом, какой навык его сделал.

## Точки расширения

- **Память** — интерфейс `ConversationMemory`: подключи БД или Redis вместо in-memory.
- **Стриминг** — `LlmClient.complete` синхронный; SSE-поток добавляется второй реализацией клиента без трогания конвейера.
- **Навыки с состоянием / цепочки навыков** — `SkillContext` несёт историю диалога: маршрутизируйте на навык-оркестратор, который сам вызывает другие навыки.
- **Роутинг** — порог уверенности и размер истории настраиваются в `application.yml`; промпт роутера — константа в `SkillRouter`.

## Тесты

```bash
mvn test
```

Юнит-тесты роутера, парсера и реестра на мок-LLM: выбор навыка по JSON, порог уверенности, мусорный ответ, выдуманное имя навыка, извлечение аргументов, недостающие обязательные поля, подстановка аргументов в промпт-шаблон.
