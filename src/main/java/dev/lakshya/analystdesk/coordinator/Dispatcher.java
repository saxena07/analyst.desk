package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.Agent;
import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.agents.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs a batch of steps at the same time. It never sees the Blackboard: it takes finished Tasks in and hands
 * results back, so only the caller's thread can merge them.
 */
@Component
public class Dispatcher {

    /** One step ready to run. agent is null when the plan named a specialist that does not exist. */
    public record Job(PlanStep step, Agent agent, Task task) {
    }

    private static final Logger log = LoggerFactory.getLogger(Dispatcher.class);

    // LESSON: the limit is shared by all runs, because the rate limit it protects is shared too.
    private final Semaphore permits;
    private final Duration stepTimeout;
    private final Clock clock;

    public Dispatcher(@Value("${analyst.dispatch.max-concurrency}") int maxConcurrency,
                      @Value("${analyst.dispatch.step-timeout}") Duration stepTimeout, Clock clock) {
        this.permits = new Semaphore(maxConcurrency, true);
        this.stepTimeout = stepTimeout;
        this.clock = clock;
    }

    /** Returns one result per job, in the order of the jobs, whatever order they finished in. */
    public List<MergeResult> dispatch(List<Job> jobs) {
        Map<String, String> logContext = MDC.getCopyOfContextMap(); // the run id does not follow a new thread
        // LESSON: not try-with-resources. close() waits for every task, so one stuck call would hold the whole
        // run past its timeout. shutdownNow() interrupts stragglers and returns at once.
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Future<MergeResult>> futures = jobs.stream()
                    .map(job -> executor.submit(() -> {
                        if (logContext != null) {
                            MDC.setContextMap(logContext);
                        }
                        return runOne(job, executor, logContext);
                    }))
                    .toList();
            return futures.stream().map(Dispatcher::join).toList();
        } finally {
            executor.shutdownNow();
        }
    }

    private MergeResult runOne(Job job, ExecutorService executor, Map<String, String> logContext) throws InterruptedException {
        permits.acquire();
        long started = clock.millis();
        long t0 = System.nanoTime();
        try {
            log.info("Step {} -> starting {}", job.step().id(), job.step().agent());
            Future<AgentResult> call = executor.submit(() -> {
                if (logContext != null) {
                    MDC.setContextMap(logContext);
                }
                return call(job);
            });
            AgentResult result;
            MergeResult.Outcome outcome;
            try {
                // LESSON: the timeout starts when the step starts, not when it was queued behind the limit.
                result = call.get(stepTimeout.toMillis(), TimeUnit.MILLISECONDS);
                outcome = result.status() == AgentResult.Status.FAILED ? MergeResult.Outcome.FAILED : MergeResult.Outcome.SUCCEEDED;
            } catch (TimeoutException e) {
                call.cancel(true); // a late answer is ignored, even if the request itself cannot be interrupted
                result = AgentResult.failed(job.step().id(), "TIMEOUT",
                        "No answer within " + stepTimeout.toMillis() + " ms", null);
                outcome = MergeResult.Outcome.TIMED_OUT;
            } catch (ExecutionException e) {
                result = AgentResult.failed(job.step().id(), "AGENT_ERROR", String.valueOf(e.getCause().getMessage()), null);
                outcome = MergeResult.Outcome.FAILED;
            }
            return new MergeResult(job.step(), outcome, result, started, (System.nanoTime() - t0) / 1_000_000);
        } finally {
            permits.release();
        }
    }

    private static AgentResult call(Job job) {
        if (job.agent() == null) {
            return AgentResult.failed(job.step().id(), "UNKNOWN_AGENT", "No specialist named " + job.step().agent(), null);
        }
        return job.agent().run(job.task());
    }

    private static MergeResult join(Future<MergeResult> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a batch", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Dispatch failed", e.getCause());
        }
    }
}
