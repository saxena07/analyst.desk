# Phase 7: Measuring and improving retrieval

**Lesson:** you cannot improve retrieval you have not measured. Build a labeled set, add one technique at a time, keep what moves the numbers.

## What was built
- `evals/retrieval-set.json`: 25 questions with labeled pages (see the caveat in `retrieval-results.md` on how they were labeled).
- `evals/RetrievalBenchmark` and `RetrievalBenchmarkRunner`: hit@5, MRR, latency per step, a per-question rank grid, and pool recall (hit@20). Off unless `analyst.evals.retrieval.run=true`. It counts degraded model calls so a rate-limited run cannot pass as a real measurement.
- Four decorators behind `Retriever`: `FilteredRetriever`, `HybridRetriever` (reciprocal rank fusion with Postgres full-text), `RerankingRetriever` + `GeminiReranker`, `QueryRewriter` + `MultiQueryRetriever`. `RetrievalConfig` assembles every step and picks the default by `analyst.rag.retriever`.
- `ChunkStore`: generated `tsvector` column with a GIN index, year and document-type filters, full-text search.
- `docs/phases/retrieval-results.md`: the scores, the diagnosis and the decision.

## Class guide: what each class is for

All in `dev.lakshya.analystdesk`. Read them in this order: `Retriever`, `VectorRetriever`, `FilteredRetriever`, `HybridRetriever` + `RankFusion`, `RerankingRetriever` + `GeminiReranker`, `RetrievalConfig`.

### The idea (the decorator pattern)
Every improvement is a class that **implements `Retriever` and also holds another `Retriever`**. It does its own small job, then calls the one inside it. That lets us stack steps like layers and measure each layer by adding it alone.

The default `+rerank` is built like this (the outermost class runs first):

```
FilteredRetriever            "which bank / year is this question about?"
 └─ RerankingRetriever       "get 20 candidates, then let Gemini pick the best 5"
     └─ HybridRetriever      "ask two searches, merge their lists"
         ├─ VectorRetriever  search 1: by meaning (embedding)
         └─ ChunkStore.searchText   search 2: by exact words (Postgres full-text)
```

### Search steps (`rag/`)
| Class | Kind | What it does |
|---|---|---|
| `Retriever` | interface | The one method everything shares: `retrieve(query, filter, k)` returns the k best chunks. |
| `VectorRetriever` | baseline (Phase 6) | Embeds the question with Ollama and asks `ChunkStore` for the nearest chunks. The deliberately dumb starting point. No longer a `@Component`, so `RetrievalConfig` decides which retriever is the default. |
| `FilteredRetriever` | decorator | If the question names a bank ("ICICI") or a year ("FY24") and no filter was given, it fills the filter in, then calls the retriever inside. An explicit filter always wins. |
| `CompanyAliases` | helper | The lookup used by `FilteredRetriever`: "sbi", "state bank of india" mean `SBIN`; "FY24" or "fiscal year 24" mean `FY24`. Returns null when two banks are named (a comparison), so nothing is filtered wrongly. A stand-in for a real company table. |
| `HybridRetriever` | decorator | Runs the vector search and the keyword search, each for 20 results, and merges them. Vectors find meaning ("bad loans" matches "NPA"); keywords find exact terms ("slippages"). |
| `RankFusion` | helper | The merge: reciprocal rank fusion. A chunk scores 1/(60 + rank) in each list it appears in, and the scores add up. It uses ranks, not scores, because cosine similarity and keyword scores are on different scales. |
| `RerankingRetriever` | decorator | Asks the retriever inside for a wider shortlist (20), hands it to a `Reranker`, keeps the best k. If the reranker fails, it falls back to the shortlist order and records that in `Degradations`. |
| `Reranker` | interface | `rerank(query, candidates, k)`. An interface so tests can use a fake and the model can be swapped. |
| `GeminiReranker` | implements `Reranker` | One Gemini call: shows the question plus all 20 candidates (first 1,600 characters each) and asks for a 0-10 score per chunk. Sorts by score. This is the slow step (about 8-11 s). |
| `MultiQueryRetriever` | decorator | Asks `QueryRewriter` for 2-3 rewordings, runs the retriever inside for the original plus each rewrite, and merges the lists with `RankFusion`. The original question is always included. |
| `QueryRewriter` | component | One Gemini call: "spell out GNPA as gross non-performing assets, use the bank's wording". Used only by `+rewrite`. |
| `RetrievalFilter` | record | The filter passed around: company, fiscal year, doc type. A null field means "don't filter on this". |
| `Degradations` | component | A counter of "the reranker or rewriter failed and we carried on without it". Production should carry on, but the benchmark must not silently measure a degraded run, so it reads this counter. |
| `RetrievalConfig` | configuration | Builds every step (`baseline`, `+filters`, `+hybrid-v1`, `+hybrid`, `+rerank`, `+rewrite`) into a map, and exposes the one named by `analyst.rag.retriever` as **the** `Retriever` bean used by `searchFilings`. This is where you see the stacking. |
| `ChunkStore` (changed) | storage | Gained the `tsvector` column and GIN index, the `searchText` keyword query, the year/doc-type filters, and the "drop terms that appear in over 25% of the filtered chunks" rule. |

### Measuring (`evals/`)
| Class | What it does |
|---|---|
| `RetrievalBenchmark` | Loads `evals/retrieval-set.json`, runs one retriever over all 25 questions, and computes hit@5, MRR, average latency and each question's rank. `firstRelevantRank` decides whether a returned chunk counts as correct: right company, right year, one of the labelled pages. |
| `RetrievalBenchmarkRunner` | The switch. Only runs when `analyst.evals.retrieval.run=true`: runs every step in `RetrievalConfig.Steps`, prints the table, the per-question grid and pool recall (hit@20), then exits. |

### Tests
`RetrievalStepsTest` checks the pure logic with no database or model: `RankFusion` ordering, `CompanyAliases` filter inference (including "no filter when ambiguous"), the reranker ordering and failure fallback, the rewriter failure fallback, and the benchmark's hit logic.

### Follow one question through `+rerank`
"What did HDFC Bank say about slippages in FY24?"
1. `FilteredRetriever` reads it: company `HDFCBANK`, year `FY24`.
2. `RerankingRetriever` asks below for 20 candidates.
3. `HybridRetriever` gets 20 from `VectorRetriever` and 20 from `ChunkStore.searchText`, and `RankFusion` merges them into one list of 20.
4. `GeminiReranker` scores all 20 in one call; the best 5 come back, best first.
5. `searchFilings` gives those 5 (with `[chunkId]` ids) to the agent, which cites them.

## Decisions and deviations
- **Filter inference sits outermost** and rerank outermost over multi-query (the guide nests them the other way) so every step searches the right shelf and the reranker judges against the user's original question.
- **Postgres `ts_rank_cd` is not BM25.** It has no document-frequency weighting, so the store drops terms that appear in more than a quarter of the (filtered) chunks.
- **Gemini is the reranker and rewriter,** at your choice. One call scores all 20 candidates (first 1,600 characters each). Gemini returned invalid JSON on about 13 of ~150 calls in the first benchmark run; the existing retry loop fixed those.
- **Startup cycle fixed:** the chat model resolves tools at startup, and `searchFilings` now needs the reranker, which needs the chat model. The reranker and rewriter take a `@Lazy` chat caller.
- **Default retriever is now `+rerank`:** every `searchFilings` call costs one Gemini call and about 8 to 11 s.
- **MCP client timeout raised from 10 s to 60 s.** The new default made a search slower than the old timeout, and tool calls were being cut off (a `TimeoutException` in the log). Found by the live check, not by a test.

## Check it
- `./mvnw test`: 44 tests pass, 1 skipped. New: fusion math, filter inference (including "no filter when ambiguous"), reranker ordering and failure fallback, rewriter failure fallback, benchmark hit logic.
- Not unit-tested: the SQL (full-text query, term-frequency filter). It was checked by running the benchmark and by querying Postgres directly.
- Benchmark: see `retrieval-results.md`.
- Live: "What did HDFC Bank say about slippages in FY24?" now answers `ANSWERED` in 2 steps with the real figures, each cited `[HDFCBANK-FY24-annual-report-p328-c1]` (additions during the year Rs 27,980.95 crore; fresh additions to net NPAs Rs 8,615.17 crore). In Phase 6 the same question got "no specific commentary found". I did not open the Rs 8,615.17 crore figure against the page; only the first figure was checked against the chunk earlier.
- One live run was killed by the operating system (exit 137) with very little free memory; the rerun was clean.

## Not done
- Learning-log answers are yours.
