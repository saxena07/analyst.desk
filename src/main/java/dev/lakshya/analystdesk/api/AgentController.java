package dev.lakshya.analystdesk.api;

import dev.lakshya.analystdesk.agents.AgentRegistry;
import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.agents.AgentSpec;
import dev.lakshya.analystdesk.agents.SpecialistAgent;
import dev.lakshya.analystdesk.agents.Task;
import dev.lakshya.analystdesk.agents.ToolSourceUnavailable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** For testing ONE specialist at a time. Nothing here chooses an agent for you; that is Phase 9. */
@RestController
public class AgentController {

    public record RunRequest(String taskId, @NotBlank String instruction, Map<String, String> inputs) {
    }

    private final AgentRegistry registry;

    public AgentController(AgentRegistry registry) {
        this.registry = registry;
    }

    @GetMapping("/agents")
    public List<AgentSpec> list() {
        return registry.specs();
    }

    @PostMapping("/agents/{name}/run")
    public ResponseEntity<?> run(@PathVariable String name, @Valid @RequestBody RunRequest request) {
        SpecialistAgent agent = registry.find(name).orElse(null);
        if (agent == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No agent named " + name,
                    "available", registry.specs().stream().map(AgentSpec::name).toList()));
        }
        String id = request.taskId() == null || request.taskId().isBlank() ? UUID.randomUUID().toString() : request.taskId();
        AgentResult result = agent.run(new Task(id, request.instruction(), request.inputs()));
        return ResponseEntity.ok(result);
    }

    @ExceptionHandler(ToolSourceUnavailable.class)
    ResponseEntity<Map<String, String>> toolsDown(ToolSourceUnavailable e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", e.getMessage()));
    }
}
