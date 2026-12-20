package dev.kiselka.agent.workspace;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static dev.kiselka.agent.workspace.PersonalData.HEADER;
import static dev.kiselka.agent.workspace.PersonalData.owner;

@RestController
@RequestMapping("/api/workspace")
public class WorkspaceController {
    private final PersonalData data;
    private final Library library;
    private final Automations jobs;

    public WorkspaceController(PersonalData data, Library library, Automations jobs) {
        this.data = data;
        this.library = library;
        this.jobs = jobs;
    }

    public record Text(String text) {}
    public record Question(Long fileId, String question, boolean summary) {}
    public record Toggle(boolean enabled) {}

    @GetMapping
    public ResponseEntity<?> state(@RequestHeader(HEADER) String key, @RequestParam String sessionId) {
        String account = owner(key);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "streamId", PersonalData.session(key, sessionId), "model", data.useModel(),
                "facts", data.facts(account), "files", library.files(account), "jobs", jobs.jobs(account)));
    }

    @PostMapping("/facts")
    public PersonalData.Fact remember(@RequestHeader(HEADER) String key, @RequestBody Text input) {
        return data.save(owner(key), null, input.text());
    }

    @PutMapping("/facts/{id}")
    public PersonalData.Fact change(@RequestHeader(HEADER) String key, @PathVariable long id, @RequestBody Text input) {
        return data.save(owner(key), id, input.text());
    }

    @DeleteMapping("/facts/{id}")
    public void forget(@RequestHeader(HEADER) String key, @PathVariable long id) {
        data.forget(owner(key), id);
    }

    @PostMapping("/files")
    public Library.FileInfo upload(@RequestHeader(HEADER) String key, @RequestPart MultipartFile file) throws IOException {
        return library.upload(owner(key), file.getOriginalFilename(), file.getBytes());
    }

    @DeleteMapping("/files/{id}")
    public void remove(@RequestHeader(HEADER) String key, @PathVariable long id) {
        library.delete(owner(key), id);
    }

    @PostMapping("/ask")
    public Library.Answer ask(@RequestHeader(HEADER) String key, @RequestBody Question input) {
        return library.ask(owner(key), input.fileId(), input.question(), input.summary());
    }

    @PostMapping("/jobs")
    public Automations.Job schedule(@RequestHeader(HEADER) String key, @RequestBody Automations.Request input) {
        return jobs.create(owner(key), input);
    }

    @PatchMapping("/jobs/{id}")
    public void toggle(@RequestHeader(HEADER) String key, @PathVariable long id, @RequestBody Toggle input) {
        jobs.enable(owner(key), id, input.enabled());
    }

    @PostMapping("/jobs/{id}/run")
    public void run(@RequestHeader(HEADER) String key, @PathVariable long id) {
        jobs.runNow(owner(key), id);
    }

    @DeleteMapping("/jobs/{id}")
    public void delete(@RequestHeader(HEADER) String key, @PathVariable long id) {
        jobs.delete(owner(key), id);
    }

    @GetMapping("/runs")
    public ResponseEntity<List<Automations.Run>> runs(@RequestHeader(HEADER) String key) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.runs(owner(key)));
    }

    @PostMapping("/runs/{id}/seen")
    public void seen(@RequestHeader(HEADER) String key, @PathVariable long id) {
        jobs.seen(owner(key), id);
    }
}
