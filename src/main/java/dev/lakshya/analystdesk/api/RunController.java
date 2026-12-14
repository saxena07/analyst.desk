package dev.lakshya.analystdesk.api;

import dev.lakshya.analystdesk.coordinator.NoSuchRun;
import dev.lakshya.analystdesk.coordinator.ResearchDirector;
import dev.lakshya.analystdesk.coordinator.WrongState;
import dev.lakshya.analystdesk.hitl.Run;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The human's side of a run. */
@RestController
@RequestMapping("/runs/{id}")
public class RunController {

    public record Answer(List<String> acceptClaims) {
    }

    private final ResearchDirector director;

    public RunController(ResearchDirector director) {
        this.director = director;
    }

    @GetMapping
    public RunView get(@PathVariable String id) {
        return view(director.require(id));
    }

    @PostMapping("/approve")
    public RunView approve(@PathVariable String id) {
        return view(director.approve(id));
    }

    @PostMapping("/reject")
    public RunView reject(@PathVariable String id) {
        return view(director.reject(id));
    }

    @PostMapping("/answer")
    public RunView answer(@PathVariable String id, @RequestBody Answer answer) {
        return view(director.answer(id, answer.acceptClaims() == null ? List.of() : answer.acceptClaims()));
    }

    /** Asks to save the note; approve performs the write. */
    @PostMapping("/save-note")
    public RunView saveNote(@PathVariable String id) {
        return view(director.requestSave(id));
    }

    /** For a run that was RUNNING when the app stopped: carry on from the last saved state. */
    @PostMapping("/resume")
    public RunView resume(@PathVariable String id) {
        return view(director.advance(id));
    }

    private RunView view(Run run) {
        return RunView.of(run, director.result(run, run.board().activeMillis()));
    }

    @ExceptionHandler(NoSuchRun.class)
    ProblemDetail missing(NoSuchRun e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(WrongState.class)
    ProblemDetail conflict(WrongState e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
