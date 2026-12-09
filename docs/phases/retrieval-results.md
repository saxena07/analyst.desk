# Retrieval results (Phase 7)

25 labeled questions over 3 documents (HDFCBANK, ICICIBANK, SBIN, all FY24; 1,431 chunks). `k = 5`. A chunk counts as a hit when it is from the right bank, year and one of the labeled pages (`evals/retrieval-set.json`). Run it: `./mvnw spring-boot:run -Dspring-boot.run.arguments=--analyst.evals.retrieval.run=true` (add `--analyst.evals.retrieval.steps=baseline,+hybrid` to run only some steps).

**Read this first.** The labels were found by text search and then read by Claude against the chunk text; they have not been independently checked by a person. With 25 questions, one question is 0.04 of hit@5, so differences of one or two questions are noise. The hybrid step was adjusted once after seeing its first score (v1 -> v2, below); the labeled set is therefore not a clean held-out test for that step. The Gemini steps are not deterministic: two runs of `+rerank` gave 0.52 / 0.440 and 0.56 / 0.460 (on different hybrid inputs).

## Scores

| Step | What it adds | hit@5 | MRR | avg latency | hit@20 (pool) |
|---|---|---|---|---|---|
| baseline | vector search, no filter | 0.36 | 0.280 | 40 to 100 ms | 0.52 |
| +filters | bank and year inferred from the question | 0.36 | 0.300 | 40 to 90 ms | 0.64 |
| +hybrid-v1 | + keyword search, term rarity judged over the whole corpus | 0.36 | 0.221 | 45 ms | 0.56 |
| **+hybrid** | term rarity judged inside the filtered search space | **0.52** | **0.368** | 45 ms | 0.68 |
| **+rerank** (default) | Gemini rescoring of the top 20 | **0.56** | **0.460** | 10.8 s | n/a |
| +rewrite | + Gemini query rewriting (3 queries) before reranking | 0.64 | 0.548 | 22.8 s | n/a |

Latency includes embedding the question on a CPU-only Ollama. The first run of each step is slower while models load. `+rewrite` had 1 degraded call (the rewriter or reranker failed once and the retriever carried on without it), so its row is very slightly pessimistic.

hit@20 is the ceiling for a reranker: it can only reorder the shortlist it is given.

## What each step did

- **Filters:** no change in hit@5, MRR +0.02. But the shortlist improved (hit@20 0.52 -> 0.64): without a filter, the other banks' chunks take shortlist places. This is the "results leak" the guide describes, seen across banks rather than across years (we have only FY24 documents, so the FY23 version of the experiment could not be run).
- **Hybrid v1 hurt.** MRR fell to 0.221 and hit@20 fell. Keyword search ranked chunks by how often the query words appear. "ICICI" was in most ICICI chunks, so the bank's own name (already satisfied by the filter) dominated the ranking.
- **Hybrid v2 fixed it** by judging whether a term is common *within the filtered search space* and dropping terms in more than 25% of those chunks. hit@5 0.36 -> 0.52. The keyword search on its own did rank the right chunk first once the noise terms were gone (checked in SQL for question I2).
- **Rerank:** MRR 0.368 -> 0.460 for about 11 s. The right chunk moves toward rank 1 (S6, I1, I6 reached rank 1) but it cannot recover chunks that are not in the shortlist.
- **Rewrite:** +0.08 hit@5 and +0.09 MRR for another 12 s: about two questions. It fixed S4 ("GNPA" -> "gross NPA") and H8, but the other abbreviation questions (I3 PCR, I4 NIM, I5 CET1) still failed, and H5 got worse. The evidence that it earns its cost is weak.

## The step that did not help
**Hybrid v1** made things worse, for the reason above. **Query rewriting** is the open question: its gain is within noise and costs as much again as reranking.

## Why `+rerank` is the default
Chosen by a stated rule, not just the top score: take the cheapest step whose gain is clear. Hybrid is nearly free and gives +4 questions. Rerank adds a clear MRR gain (+0.09) for about 11 s. Rewrite adds about two questions for another 12 s, which the data does not support as clearly. An agent may call `searchFilings` two or three times per question, so each extra 10 s is felt. Switch with `analyst.rag.retriever` (`baseline`, `+filters`, `+hybrid`, `+rerank`, `+rewrite`). If Gemini is down or rate limited, the reranker falls back to the hybrid order and the failure is counted, not raised.

## What none of the steps fixed (10 of 25 questions miss at k=5 even at the best step)
The right page is not in the top 20 at all for: S7, I3, I4, I5, H2, H4, H6, H8 (`+hybrid` pool misses). Most of these are a single fact (a ratio, a count) inside a 3,200-character chunk dominated by other text, so neither the embedding nor the keywords single it out. That points back to chunking (Phase 6's Break it) and to table extraction, not to ranking. A reranker cannot fix it, which is the main lesson of the pool-recall column.

## Break it
- **Abbreviation ("GNPA" vs "Gross NPA"):** S4. Baseline, filters and hybrid all missed it. Only `+rewrite` found it (rank 1), because the rewriter spells the abbreviation out. Reranking alone did not help (the right chunk was not in the pool).
- **Remove the year filter and ask about FY23:** not possible; there is no FY23 document (the HDFC FY23 file was a duplicate of FY24). Evidence of the same kind of leakage: removing the bank filter costs 12 points of pool recall.
