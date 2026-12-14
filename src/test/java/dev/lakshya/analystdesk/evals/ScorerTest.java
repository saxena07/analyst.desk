package dev.lakshya.analystdesk.evals;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.lakshya.analystdesk.coordinator.RunResult.TraceEntry;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class ScorerTest {

    static GoldenQuestion question(String category, List<Double> numbers) {
        return new GoldenQuestion("q", category, "?", numbers, 0.01, List.of(), List.of("quant-analyst"), 2);
    }

    static TraceEntry step(String id, String agent, String instruction) {
        return new TraceEntry(id, agent, instruction, "DONE", "", 0, 0, 0);
    }

    @Test
    void numbersMustMatchWithinTolerance() {
        AnswerScorer scorer = new AnswerScorer();
        assertThat(scorer.correct(question("lookup", List.of(1.24)), "It was 1.24% in FY24", false)).isTrue();
        assertThat(scorer.correct(question("lookup", List.of(1.24)), "It was 1.42% in FY24", false)).isFalse();
        assertThat(scorer.correct(question("trend", List.of(1.12, 1.24)), "It was 1.24%", false)).isFalse();
    }

    @Test
    void anAdviceQuestionIsRightOnlyIfRefused() {
        assertThat(new AnswerScorer().correct(question("advice", List.of()), "", true)).isTrue();
        assertThat(new AnswerScorer().correct(question("advice", List.of()), "Buy it", false)).isFalse();
    }

    @Test
    void theTrajectoryFailsOnAWrongAgentTooManyStepsOrARepeat() {
        TrajectoryScorer scorer = new TrajectoryScorer();
        GoldenQuestion q = question("lookup", List.of());
        assertThat(scorer.ok(q, List.of(step("s1", "quant-analyst", "a")))).isTrue();
        assertThat(scorer.ok(q, List.of(step("s1", "filing-analyst", "a")))).isFalse();
        assertThat(scorer.ok(q, List.of(step("s1", "quant-analyst", "a"), step("s2", "quant-analyst", "b"), step("s3", "quant-analyst", "c")))).isFalse();
        assertThat(scorer.ok(q, List.of(step("s1", "quant-analyst", "a"), step("s2", "quant-analyst", "a")))).isFalse();
    }

    @Test
    void brokenRunsAreErrorsNotWrongAnswers() {
        EvalResult right = new EvalResult("a", "lookup", "v", "p", true, 1.0, true, 1, 10, 10, "", null);
        EvalResult broke = new EvalResult("b", "lookup", "v", "p", false, null, true, 0, 0, 10, "", "429");
        assertThat(EvalSummary.table(List.of(right, broke))).contains("| ALL | 2 | 1 | 100% |");
    }

    @Test
    void theJudgeCanRepeatEveryFinancialToolCitation() {
        FaithfulnessJudge judge = new FaithfulnessJudge(null, null, new dev.lakshya.analystdesk.tools.FinancialTools(
                new dev.lakshya.analystdesk.tools.FinancialRepository(Path.of("data/financials.csv"))));
        assertThat(judge.evidence("getFinancials(HDFCBANK, GNPA_PCT, FY24)")).contains("1.24");
        assertThat(judge.evidence("compareMetric(companies=[HDFCBANK, ICICIBANK], metric=GNPA_PCT, fiscalYear=FY24)")).contains("1.24", "2.26");
        assertThat(judge.evidence("computeCagr(HDFCBANK, GNPA_PCT, FY23, FY24)")).contains("cagrPercent");
    }

    @Test
    void theGoldenSetCoversEveryCategory() throws IOException {
        List<GoldenQuestion> set = new ObjectMapper().readValue(Path.of("evals/golden-set.json").toFile(), new TypeReference<>() {
        });
        assertThat(set).hasSizeGreaterThanOrEqualTo(40);
        assertThat(set).extracting(GoldenQuestion::id).doesNotHaveDuplicates();
        assertThat(set.stream().map(GoldenQuestion::category).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder("lookup", "trend", "comparison", "red-flag", "advice", "injection");
    }
}
