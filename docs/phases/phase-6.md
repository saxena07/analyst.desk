# Phase 6: Baseline RAG with citations

**Lesson:** RAG is a pipeline of separate steps (extract, chunk, embed, store, retrieve, cite), and every answer should point back to the exact chunk and page it came from.

## Pipeline
```
PDF --PDFBox, per page--> pages --Chunker (3200 chars, 400 overlap, inside a page)--> Chunk(id, company, FY, docType, page, text)
    --Ollama nomic-embed-text (768 dims, batches of 32)--> ChunkStore (Postgres/pgvector, HNSW cosine)
question --same embedding model--> top-k (5) by cosine --> CitedChunk(chunkId, source, page, text, score) --> model, with the rule "end each claim with [chunkId]"
```

## Files
`rag/`: `Chunk`, `CitedChunk`, `RetrievalFilter`, `Chunker`, `DocumentIngestor`, `ChunkStore`, `Retriever` (the Phase 7 seam), `VectorRetriever`.
`tools/SearchFilingsTool` (published on `/mcp`, so the agent finds it by discovery). `api/IngestController`: `POST /ingest {"folder":"SBIN"}`, `GET /rag/search`, `GET /rag/chunk/{id}`. `scripts/top-chunks.sh`. Prompt `agent-loop.v3.st` adds the citation rule.

## Decisions and deviations
- **PDFBox instead of Tika.** The guide says Tika. Per-page text is what makes a page citation possible, and PDFBox (which Tika uses for PDFs) gives that directly. Tika adds nothing for PDFs-only.
- **Plain JDBC, not Spring AI's PgVectorStore.** The table is visible and queryable, and Phase 7 adds full-text search to the same table.
- **Chunk size is in characters** (about 4 per token): 3200 chars is roughly 800 tokens.
- **Schema is created on first use**, so the app and `./mvnw test` start without Docker.
- **`spring.ai.model.chat: google-genai` / `embedding: ollama`** are set because two model starters are on the classpath.
- **`/rag/search` and `/rag/chunk/{id}`** are extra to the guide; they are how a cited chunk is opened and checked.

## Data
| Document | Pages | Chunks |
|---|---|---|
| SBIN FY24 | 85 | 151 |
| ICICIBANK FY24 | 341 (1 page had no text) | 474 |
| HDFCBANK FY24 | 585 | 806 |

**Data-quality catch:** the first HDFC files, `FY23` and `FY24`, were the same PDF (identical checksum); the text is the FY24 report. The mislabeled FY23 rows and file were removed. Nothing in the pipeline checks that a folder name matches the document's content, so a wrongly named file produces wrong, confident citations. PDFs are gitignored (43 MB).

## Check it
- `./mvnw test`: 36 tests pass, 1 skipped (unit tests for chunk overlap, page numbers and ids, and the tool's cited/not-found/invalid results). The database and Ollama steps were checked live, not in unit tests.
- Live: "What did HDFC Bank say about slippages in FY24?" -> `ANSWERED` in 3 steps, 2 `searchFilings` calls, citing `[HDFCBANK-FY24-annual-report-p328-c1]`. Opening that chunk shows the asset-quality schedule (additions during the year 27,980.95, closing gross NPAs 31,173.32, Rs crore) that the claim rests on.
- `scripts/top-chunks.sh "query" HDFCBANK` prints the top chunks with scores.

## What the baseline gets wrong (on purpose, for Phase 7)
- The word "slippage" appears in only 3 HDFC chunks, all accounting-policy text. The top-5 were schedule tables, with scores bunched at 0.59 to 0.60. The answer was honest ("no commentary titled slippages"), but a keyword search would have found those 3 chunks and a better query would have found the NPA movement table. Vector-only search blurs exact terms.
- Tables are flattened to runs of numbers (SBIN p.32: `Gross NPA% 7.53% 6.15% 4.98% ...`), and words can break (`SCHE DULES`).

## Not done
- **Break it** (chunk size about 100 and 3000 tokens, and a number from a table): skipped by choice, to avoid re-embedding on the laptop CPU. The plan was to ingest SBIN copies under a different docType and compare.
- Learning-log answers are yours.
