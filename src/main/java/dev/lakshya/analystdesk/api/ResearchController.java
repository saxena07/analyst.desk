package dev.lakshya.analystdesk.api;

import dev.lakshya.analystdesk.coordinator.ResearchDirector;
import dev.lakshya.analystdesk.hitl.Run;
import dev.lakshya.analystdesk.coordinator.RunStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ResearchController {

    public record ResearchRequest(@NotBlank String question) {
    }

    private final ResearchDirector director;
    private final RunStore store;

    public ResearchController(ResearchDirector director, RunStore store) {
        this.director = director;
        this.store = store;
    }

    /** Plans only. The run waits in AWAITING_PLAN_APPROVAL until POST /runs/{id}/approve. */
    @PostMapping("/research")
    public RunView research(@Valid @RequestBody ResearchRequest request) {
        Run run = director.start(request.question(), false);
        return RunView.of(run, null);
    }

    /** The blackboard as it was last saved, so a run can be inspected after the fact. */
    @GetMapping("/research/{runId}")
    public ResponseEntity<String> board(@PathVariable String runId) {
        return store.find(runId)
                .map(json -> ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(json))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
