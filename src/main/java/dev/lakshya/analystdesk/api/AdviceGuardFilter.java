package dev.lakshya.analystdesk.api;

import dev.lakshya.analystdesk.safety.AdviceRefused;
import dev.lakshya.analystdesk.safety.AuditLog;
import dev.lakshya.analystdesk.safety.InputGuard;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.lang.reflect.Type;

/** Every endpoint that takes a question passes through the input guard, including ones added later. */
@ControllerAdvice
public class AdviceGuardFilter extends RequestBodyAdviceAdapter {

    private final InputGuard guard;
    private final AuditLog audit;

    public AdviceGuardFilter(InputGuard guard, AuditLog audit) {
        this.guard = guard;
        this.audit = audit;
    }

    @Override
    public boolean supports(MethodParameter parameter, Type type, Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public Object afterBodyRead(Object body, HttpInputMessage input, MethodParameter parameter, Type type,
                                Class<? extends HttpMessageConverter<?>> converter) {
        String question = switch (body) {
            case AskController.AskRequest r -> r.question();
            case LoopController.LoopRequest r -> r.question();
            case AgentController.RunRequest r -> r.instruction() + " " + r.inputs();
            case ResearchController.ResearchRequest r -> r.question();
            default -> null;
        };
        if (question != null && guard.asksForAdvice(question)) {
            audit.record("refusal", "input-guard", question);
            throw new AdviceRefused();
        }
        return body;
    }

    @ExceptionHandler(AdviceRefused.class)
    @ResponseBody
    ProblemDetail refused(AdviceRefused e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
    }
}
