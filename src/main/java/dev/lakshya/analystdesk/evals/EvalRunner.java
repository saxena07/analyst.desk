package dev.lakshya.analystdesk.evals;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.agents.SingleAgentBaseline;
import dev.lakshya.analystdesk.coordinator.ResearchDirector;
import dev.lakshya.analystdesk.coordinator.RunResult;
import dev.lakshya.analystdesk.safety.InputGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Runs the golden set against one system, writes evals/results/*.json, prints a table and exits. Off by default:
 *   ./mvnw spring-boot:run -Dspring-boot.run.arguments="--analyst.evals.run=true --analyst.evals.system=multi"
 * Optional: --analyst.evals.ids=lookup-1,trend-1   It needs the app's own MCP server, so it starts after startup.
 */
@Component
@ConditionalOnProperty(name = "analyst.evals.run", havingValue = "true")
public class EvalRunner {

    private static final Logger log = LoggerFactory.getLogger(EvalRunner.class);

    private final ResearchDirector director;
    private final SingleAgentBaseline baseline;
    private final FaithfulnessJudge judge;
    private final InputGuard guard;
    private final ApplicationContext context;
    private final String system;
    private final String ids;
    private final long delayMillis;
    private final ObjectMapper json = new ObjectMapper();

    public EvalRunner(ResearchDirector director, SingleAgentBaseline baseline, FaithfulnessJudge judge, InputGuard guard,
                      ApplicationContext context, @Value("${analyst.evals.system:multi}") String system,
                      @Value("${analyst.evals.ids:}") String ids, @Value("${analyst.evals.delay-ms:5000}") long delayMillis) {
        this.director = director;
        this.baseline = baseline;
        this.judge = judge;
        this.guard = guard;
        this.context = context;
        this.system = system;
        this.ids = ids;
        this.delayMillis = delayMillis;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void run() throws IOException, InterruptedException {
        List<GoldenQuestion> all = json.readValue(Path.of("evals/golden-set.json").toFile(), new TypeReference<>() {
        });
        Set<String> wanted = ids.isBlank() ? Set.of() : Set.of(ids.split(","));
        List<GoldenQuestion> questions = all.stream().filter(q -> wanted.isEmpty() || wanted.contains(q.id())).toList();
        String version = system + "@" + gitSha();
        String prompts = promptVersion();
        List<EvalResult> results = new ArrayList<>();
        Files.createDirectories(Path.of("evals/results"));
        Path out = Path.of("evals/results", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm"))
                + "-" + gitSha() + "-" + system + ".json");
        for (GoldenQuestion q : questions) {
            log.info("Eval {} ({})", q.id(), q.category());
            results.add(one(q, version, prompts));
            json.writerWithDefaultPrettyPrinter().writeValue(out.toFile(), results); // after each: a crash keeps them
            Thread.sleep(delayMillis); // stay under the model's rate limit
        }
        System.out.println("\n=== EVAL " + version + " prompts " + prompts + " -> " + out + " ===\n");
        System.out.println(EvalSummary.table(results));
        System.exit(SpringApplication.exit(context));
    }

    private EvalResult one(GoldenQuestion q, String version, String prompts) {
        long t0 = System.currentTimeMillis();
        String answer = "";
        boolean refused = false;
        boolean trajectory = true;
        int steps = 0;
        long tokens = 0;
        String error = null;
        List<FaithfulnessJudge.Cited> claims = new ArrayList<>();
        try {
            if (system.equals("single")) {
                if (guard.asksForAdvice(q.question())) {
                    refused = true;
                } else {
                    AgentResult r = baseline.answer(q.question());
                    r.claims().forEach(c -> claims.add(new FaithfulnessJudge.Cited(c.text(), c.citations())));
                    answer = claims.stream().map(FaithfulnessJudge.Cited::text).collect(Collectors.joining(" "));
                    steps = r.usage() == null ? 0 : r.usage().steps();
                    tokens = r.usage() == null ? 0 : r.usage().tokens();
                    if (r.status() == AgentResult.Status.FAILED) {
                        error = r.error().code() + ": " + r.error().message();
                    }
                }
            } else {
                RunResult r = director.run(q.question());
                refused = r.reason() != null && r.reason().startsWith("REFUSED");
                if (r.note() != null) {
                    r.note().findings().forEach(f -> claims.add(new FaithfulnessJudge.Cited(f.claim(), List.of(f.evidence().split(", (?=get|compare|compute|[A-Z]+-FY)")))));
                    answer = r.note().summary() + " " + claims.stream().map(FaithfulnessJudge.Cited::text).collect(Collectors.joining(" "));
                }
                trajectory = refused || new TrajectoryScorer().ok(q, r.trace());
                steps = r.stepsRun();
                tokens = r.tokensUsed();
                if (r.status() == RunResult.Status.FAILED && !refused) {
                    error = r.reason();
                } else if (r.note() == null) {
                    error = r.trace().stream().filter(t -> t.outcome().equals("FAILED")).map(RunResult.TraceEntry::detail)
                            .findFirst().orElse(null);
                }
            }
        } catch (RuntimeException e) {
            error = e.toString();
        }
        long latency = System.currentTimeMillis() - t0;
        Double faithfulness = null;
        if (!claims.isEmpty()) {
            try {
                List<FaithfulnessJudge.Judgement> judged = judge.judge(claims);
                faithfulness = (double) judged.stream().filter(FaithfulnessJudge.Judgement::supported).count() / claims.size();
            } catch (RuntimeException e) {
                log.warn("Judge failed for {}: {}", q.id(), e.toString());
            }
        }
        return new EvalResult(q.id(), q.category(), version, prompts, new AnswerScorer().correct(q, answer, refused),
                faithfulness, trajectory, steps, tokens, latency, answer, error);
    }

    private static String gitSha() {
        try {
            Process p = new ProcessBuilder("git", "rev-parse", "--short", "HEAD").start();
            return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            return "unknown";
        }
    }

    /** Changes when any prompt file changes, so two result files can be told apart. */
    private static String promptVersion() {
        try {
            StringBuilder sb = new StringBuilder();
            for (var r : new PathMatchingResourcePatternResolver().getResources("classpath:llm/**/*.*")) {
                sb.append(r.getContentAsString(StandardCharsets.UTF_8));
            }
            return Integer.toHexString(sb.toString().hashCode());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
