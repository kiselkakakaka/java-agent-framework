package dev.kiselka.agent.workspace;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

@Service
public class Library {
    private final JdbcTemplate db;
    private final PersonalData data;

    public Library(JdbcTemplate db, PersonalData data) {
        this.db = db;
        this.data = data;
    }

    public record FileInfo(long id, String name, int parts, long created) {}
    public record Hit(long id, String name, int part, String location, String text) {
        String label() {
            return name + " · " + location + " · фрагмент " + part;
        }
    }
    public record Answer(String text, List<Hit> sources, boolean generated) {
        String formatted() {
            if (sources.isEmpty()) return text;
            var result = new StringBuilder(text);
            for (int i = 0; i < sources.size(); i++) {
                Hit hit = sources.get(i);
                result.append("\n\n[").append(i + 1).append("] ").append(hit.label());
                if (!generated) result.append("\n").append(hit.text());
            }
            return result.toString();
        }
    }

    @Transactional
    public FileInfo upload(String owner, String name, byte[] bytes) {
        if (name == null || name.isBlank() || name.length() > 240 || name.matches("(?s).*[\\\\/\\p{Cntrl}].*")) {
            throw new IllegalArgumentException("Недопустимое имя файла");
        }
        if (files(owner).size() >= 30) throw new IllegalArgumentException("В библиотеке уже 30 файлов");
        List<DocumentReader.Part> parts = DocumentReader.read(name, bytes);
        long now = System.currentTimeMillis();
        long id = PersonalData.insert(db,
                "INSERT INTO library_file(owner_id,filename,parts,created_ms) VALUES(?,?,?,?)",
                owner, name, parts.size(), now);
        List<Object[]> rows = new ArrayList<>();
        for (var part : parts) rows.add(new Object[]{id, rows.size() + 1, part.location(), part.text()});
        db.batchUpdate("INSERT INTO library_part(file_id,part_no,location,body) VALUES(?,?,?,?)", rows);
        db.update("""
                INSERT INTO personal_run(job_id, due_ms, file_id, run_key, state)
                SELECT id, ?, ?, ?, 'QUEUED' FROM personal_job
                WHERE owner_id=? AND enabled=TRUE AND schedule_type='UPLOAD'
                """, now, id, "upload-" + id, owner);
        return new FileInfo(id, name, parts.size(), now);
    }

    public List<FileInfo> files(String owner) {
        return db.query("SELECT id,filename,parts,created_ms FROM library_file WHERE owner_id=? ORDER BY id DESC",
                (r, n) -> new FileInfo(r.getLong(1), r.getString(2), r.getInt(3), r.getLong(4)), owner);
    }

    public void delete(String owner, long id) {
        PersonalData.requireRow(db.update("DELETE FROM library_file WHERE owner_id=? AND id=?", owner, id));
    }

    /** Поиск и краткая выжимка ограничены выбранным файлом или библиотекой владельца. */
    public Answer ask(String owner, Long file, String question, boolean summary) {
        if (summary && file == null) throw new IllegalArgumentException("Выберите документ для пересказа");
        String task = summary && (question == null || question.isBlank())
                ? "Сделай краткую выжимку главных фактов и выводов." : data.checked(question, 500);
        List<Hit> hits = find(owner, file, summary ? "" : task);
        if (hits.isEmpty()) return new Answer("Совпадений нет. Попробуйте другие ключевые слова.", List.of(), false);
        if (data.useModel()) {
            var context = new StringBuilder();
            for (int i = 0; i < hits.size(); i++) {
                context.append("[").append(i + 1).append("] ").append(hits.get(i).text()).append("\n");
            }
            try {
                String result = data.generate("Используй только данные из фрагментов, ссылайся на их номера [1], [2]. "
                        + "Если сведений нет, прямо сообщи об этом. " + task, context.toString());
                if (summary && hits.size() == 6 && hits.getLast().part() > 6) {
                    result += "\n\nВыжимка по выборке из 6 фрагментов, всего в документе " + hits.getLast().part() + ".";
                }
                return new Answer(result, hits, true);
            } catch (RuntimeException unavailable) {
                return new Answer("Модель недоступна. Показываю исходные фрагменты.", hits, false);
            }
        }
        return new Answer("Локальный поиск без отправки текста модели.", hits, false);
    }

    private record Ranked(Hit hit, int score) {}

    private List<Hit> find(String owner, Long file, String query) {
        String sql = """
                SELECT f.id,f.filename,p.part_no,p.location,p.body
                FROM library_file f JOIN library_part p ON p.file_id=f.id WHERE f.owner_id=?
                """ + (file == null ? "" : " AND f.id=?") + " ORDER BY f.id DESC,p.part_no";
        List<Hit> hits = db.query(sql,
                (r, n) -> new Hit(r.getLong(1), r.getString(2), r.getInt(3), r.getString(4), r.getString(5)),
                file == null ? new Object[]{owner} : new Object[]{owner, file});
        if (file != null && hits.isEmpty()) throw new IllegalArgumentException("Документ не найден");
        if (query.isBlank()) {
            // Для длинных документов даём модели выборку от начала до конца.
            if (hits.size() <= 6) return hits;
            List<Hit> sample = new ArrayList<>();
            for (int i = 0; i < 6; i++) sample.add(hits.get(i * (hits.size() - 1) / 5));
            return sample;
        }
        Set<String> terms = terms(query);
        return hits.stream().map(hit -> {
            Set<String> words = terms(hit.text());
            int score = (int) terms.stream().filter(words::contains).count();
            if (normalize(hit.text()).contains(normalize(query))) score += 10;
            return new Ranked(hit, score);
        }).filter(r -> r.score() > 0).sorted(Comparator.comparingInt(Ranked::score).reversed())
                .limit(5).map(Ranked::hit).toList();
    }

    private static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    private static final Set<String> STOP = Set.of("что", "как", "где", "для", "это", "когда",
            "какие", "какой", "какая", "про", "или", "есть", "мне", "документе", "the", "and");

    private static final Pattern WORDS = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern RUSSIAN = Pattern.compile("[а-я]+");
    private static final Pattern DIGITS = Pattern.compile("\\d+");

    static int relevance(String text, String query) {
        Set<String> words = terms(text);
        return (int) terms(query).stream().filter(words::contains).count();
    }

    private static Set<String> terms(String text) {
        return Arrays.stream(WORDS.split(normalize(text)))
                .filter(s -> (s.length() > 2 || DIGITS.matcher(s).matches()) && !STOP.contains(s))
                .map(s -> s.length() > 5 && RUSSIAN.matcher(s).matches() ? s.substring(0, 5) : s)
                .collect(Collectors.toSet());
    }
}
