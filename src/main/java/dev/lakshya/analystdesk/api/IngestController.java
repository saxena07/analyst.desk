package dev.lakshya.analystdesk.api;

import dev.lakshya.analystdesk.rag.Chunk;
import dev.lakshya.analystdesk.rag.ChunkStore;
import dev.lakshya.analystdesk.rag.CitedChunk;
import dev.lakshya.analystdesk.rag.DocumentIngestor;
import dev.lakshya.analystdesk.rag.RetrievalFilter;
import dev.lakshya.analystdesk.rag.Retriever;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** Ingest a folder of PDFs, and look at what retrieval returns. Layout: data/docs/{TICKER}/{FY}/{docType}.pdf */
@RestController
public class IngestController {

    private static final Logger log = LoggerFactory.getLogger(IngestController.class);

    public record IngestRequest(@NotBlank String folder) {
    }

    public record Ingested(String file, int pages, int chunks) {
    }

    private final Path root;
    private final DocumentIngestor ingestor;
    private final ChunkStore store;
    private final Retriever retriever;

    public IngestController(@Value("${analyst.data.docs}") Path root, DocumentIngestor ingestor,
                            ChunkStore store, Retriever retriever) {
        this.root = root.toAbsolutePath().normalize();
        this.ingestor = ingestor;
        this.store = store;
        this.retriever = retriever;
    }

    /** Body: {"folder":"HDFCBANK/FY24"}. Slow (embedding thousands of chunks), so it is synchronous and logs progress. */
    @PostMapping("/ingest")
    public ResponseEntity<?> ingest(@Valid @RequestBody IngestRequest request) throws IOException {
        Path folder = root.resolve(request.folder()).normalize();
        // The folder comes from the request, so it must stay inside data/docs.
        if (!folder.startsWith(root) || !Files.isDirectory(folder)) {
            return ResponseEntity.badRequest().body(Map.of("error", "folder must be an existing folder under data/docs"));
        }
        List<Ingested> done = new ArrayList<>();
        List<Path> pdfs;
        try (Stream<Path> walk = Files.walk(folder)) {
            pdfs = walk.filter(p -> p.getFileName().toString().endsWith(".pdf")).sorted().toList();
        }
        for (Path pdf : pdfs) {
            Path rel = root.relativize(pdf);
            if (rel.getNameCount() != 3) {
                log.warn("Skipping {} (needs {TICKER}/{FY}/{docType}.pdf)", rel);
                continue;
            }
            String ticker = rel.getName(0).toString();
            String year = rel.getName(1).toString();
            String docType = rel.getName(2).toString().replaceFirst("\\.pdf$", "");
            List<Chunk> chunks = ingestor.extract(pdf, ticker, year, docType);
            int pages = chunks.stream().mapToInt(Chunk::page).max().orElse(0);
            store.replaceDocument(ticker, year, docType, chunks);
            done.add(new Ingested(rel.toString(), pages, chunks.size()));
            log.info("Ingested {} ({} chunks)", rel, chunks.size());
        }
        return ResponseEntity.ok(Map.of("ingested", done, "totalChunksInStore", store.count()));
    }

    /** What the model would see for a query: the top-k chunks with scores. Used by scripts/top-chunks.sh. */
    @GetMapping("/rag/search")
    public List<CitedChunk> search(@RequestParam String query, @RequestParam(required = false) String company,
                                   @RequestParam(defaultValue = "5") int k) {
        return retriever.retrieve(query, new RetrievalFilter(company), Math.min(Math.max(k, 1), 20));
    }

    /** Open a cited chunk to check a claim against its source. */
    @GetMapping("/rag/chunk/{id}")
    public ResponseEntity<?> chunk(@PathVariable String id) {
        CitedChunk c = store.findById(id);
        return c == null ? ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "no chunk " + id)) : ResponseEntity.ok(c);
    }
}
