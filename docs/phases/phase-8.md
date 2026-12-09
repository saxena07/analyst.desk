# Phase 8: Designing a specialist agent

**Lesson:** a specialist is a narrow agent: one role, one system prompt, only the tools it is allowed, its own context and a typed result, so it can be tested and trusted on its own.

## What was built
Three specialists, each called directly (`POST /agents/{name}/run`). Nothing decides which one to call; that is Phase 9.

| Agent | Allowed tools | Job |
|---|---|---|
| `filing-analyst` | `searchFilings` | What the annual reports say, with `[chunkId]` citations. Returns `NEEDS` for any calculation. |
| `quant-analyst` | `getFinancials`, `compareMetric`, `computeCagr` | Every number, trend and ratio. Returns `NEEDS` when asked for reasons or commentary. |
| `transcript-analyst` | `searchTranscripts` (does not exist yet) | No transcripts are ingested, so it returns `NEEDS` **without calling the model**. |

## Class guide (`dev.lakshya.analystdesk`)
| Class | What it is for |
|---|---|
| `agents/Agent` | The interface every agent shares: `name()` and `run(Task)`. |
| `agents/Task` | The input: an id, an instruction, and `inputs` (company, fiscal year). |
| `agents/AgentResult` | The typed output the coordinator will read: `status` (`DONE`, `NEEDS`, `FAILED`), `claims` (text + citations + confidence), `needs`, `error`, `usage`, `warnings`. Its nested records are `Claim`, `ErrorInfo`, `Usage`. |
| `agents/AgentSpec` | A specialist described as data: name, prompt file, allowed tools, step and token limits. Rejects a spec with no tools. |
| `agents/AgentSpecs` | Loads every `agents/specs/*.yml` from the classpath. Adding a spec file declares a specialist. |
| `agents/SpecialistAgent` | The one class that runs any specialist: filters the tools, runs the loop, reads the answer, builds the `AgentResult`. The spec is what makes agents differ. |
| `agents/Citations` | The code that decides whether a citation is real (see below). |
| `agents/AgentRegistry` | Builds one `SpecialistAgent` per spec and finds one by name. It does not choose which to use. |
| `agents/ManualAgentLoop` (changed) | Gained `run(prompt, tools, question, maxSteps, maxTokens)`: the same loop with a given prompt, a given tool list and a token budget. The old `run(question, maxSteps)` behaves as before. |
| `agents/LoopResult` (changed) | Now also reports `totalTokens`, and says when it stopped on the token budget. |
| `api/AgentController` | `GET /agents` (list the specs) and `POST /agents/{name}/run`. Unknown name is 404. |
| `resources/agents/specs/*.yml` | The three specs. |
| `resources/llm/prompts/*-analyst.v1.st` | One system prompt per specialist. |
| `SpecialistAgentTest` | 9 tests (see below). |

## How one task runs
1. `SpecialistAgent` asks the `ToolSource` for tools, then hands the loop **only** the ones in its spec. If an allowed tool does not exist, it returns `NEEDS` at once.
2. The loop runs with the specialist's prompt. A final answer that starts with `NEEDS:` is read by code and returned as a typed `NEEDS`. No second model call.
3. Otherwise one more model call (`StructuredCaller`) turns the answer into claims.
4. **Code checks every citation** (`Citations`): a chunk id must appear in a tool result from this run, and a tool reference such as `getFinancials(...)` must name a tool that was called. Claims without a valid citation are dropped and reported in `warnings`. If none are left the result is `FAILED` (`UNCITED_CLAIMS`).
5. A model or quota error becomes `FAILED` (`MODEL_ERROR`), a hit step or token limit becomes `FAILED` (`LIMIT_REACHED`). A caller always gets an `AgentResult`. The one exception: if the tool server is down, the endpoint returns 503, as in Phase 5.

## Decisions and deviations
- **One `SpecialistAgent` class plus specs**, not three classes. The guide's `Agent` interface is kept so a differently built agent (the Writer, which has no tools) can still implement it.
- **`NEEDS` is a protocol, not a guess.** The prompt says when to reply `NEEDS:`; code reads it. For a missing tool it never reaches the model.
- **`AgentResult.warnings` is an addition** to the guide's shape, so dropped claims are visible instead of silent.
- **Prompt tightened after a live run:** the first Filing Analyst prompt returned `NEEDS` on "what did HDFC say about slippages", because the topic sounded numeric. The rule now says to return `NEEDS` only when the task itself asks to calculate, compare or look up a metric.
- **The Transcript Analyst is a stub on purpose** (your decision): the spec and prompt exist, the tool does not.

## Two bugs the live run found (unit tests missed both)
- **Citation check failed on real MCP output.** Over MCP a tool result is a JSON string inside JSON, so quotes are escaped. My check looked for plain `"chunkId":"..."`, rejected every real citation, and a correct answer came back `FAILED`. The test fake returned plain JSON. Fix: un-escape before matching, and the test fake now returns the MCP-wrapped form.
- **A Gemini 429 became an HTTP 500** with no `AgentResult`. Fix: model errors become `FAILED` / `MODEL_ERROR` (test added).
- A third slip: a `%` in my new prompt text broke `String.formatted`. The tests caught it.

## Check it
- `./mvnw test`: 53 tests pass, 1 skipped. The 9 new ones check: only allowed tools are offered (quant gets 3, filing gets 1, neither sees `saveNote`); a numeric task to the Filing Analyst returns `NEEDS` with no formatting call; a missing tool returns `NEEDS` with no model call; an invented citation is dropped; no valid citation means `FAILED`; a tool reference is valid only if that tool ran; the step limit and a broken model give `FAILED`; the three spec files load with distinct tools and existing prompts.
- Live (Postgres, Ollama and Gemini running):
  - `filing-analyst`, "What did HDFC Bank say about slippages in FY24?": `DONE` in 3 of 3 runs, with two claims cited to `HDFCBANK-FY24-annual-report-p328-c1`.
  - `filing-analyst`, "Compute the CAGR of HDFC Bank gross NPA FY22 to FY24": `NEEDS` ("numeric computation by the Quant Analyst") in 3 of 3 successful runs, 1 step, about 600 tokens, no search. One further run hit a Gemini quota error, which is what led to the `MODEL_ERROR` fix.
  - `quant-analyst`, HDFC gross NPA FY24 versus ICICI: `DONE`, claims cited to `getFinancials(...)` and `compareMetric(...)`. The figures (3.0%, 2.0%) are **SAMPLE data**.
  - `quant-analyst`, "Explain why slippages rose": `NEEDS` (filing text).
  - `transcript-analyst`: `NEEDS`, 0 steps, 0 tokens.

```bash
curl -s localhost:8080/agents/filing-analyst/run -H 'Content-Type: application/json' \
  -d '{"instruction":"What did HDFC Bank say about slippages in FY24?","inputs":{"company":"HDFCBANK"}}'
```

## Limits to know
- **A tool-reference citation only proves the tool was called, not that the arguments match.** `compareMetric([HDFCBANK, ICICIBANK], ...)` is accepted for any claim. Checking the figure itself against the tool result is a job for the Fact-Checker (Phase 11).
- **Quant figures are SAMPLE placeholders** (`data/financials.csv`). Cited, but not real.
- **Usage counts the tool loop only,** not the formatting call.
- **The model decides `NEEDS`.** Prompts make it reliable (3 of 3 here); it is not guaranteed. Three runs is a small sample.
- Gemini quota errors happen on the free tier; see `MODEL_ERROR`.

## Not done
- **Break it** (one specialist with all tools and a generic prompt, compare accuracy, tokens and wrong-tool use): not run. Say if you want it.
- Learning-log answers are yours.
