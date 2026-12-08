package dev.lakshya.analystdesk.rag;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** PDF -> pages -> chunks. No embedding and no database here: each step of the pipeline stays separate. */
@Component
public class DocumentIngestor {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestor.class);

    private final int chunkChars;
    private final int overlapChars;

    public DocumentIngestor(@Value("${analyst.rag.chunk-chars}") int chunkChars,
                            @Value("${analyst.rag.overlap-chars}") int overlapChars) {
        this.chunkChars = chunkChars;
        this.overlapChars = overlapChars;
    }

    public List<Chunk> extract(Path pdf, String company, String fiscalYear, String docType) {
        List<Chunk> chunks = new ArrayList<>();
        int emptyPages = 0;
        try (PDDocument doc = Loader.loadPDF(pdf.toFile())) {
            PDFTextStripper stripper = new PDFTextStripper();
            int pages = doc.getNumberOfPages();
            for (int page = 1; page <= pages; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                // LESSON: extraction decides what the model can ever see. A table becomes a run of numbers
                // with its layout flattened, and a scanned page with no text layer becomes nothing at all.
                String text = stripper.getText(doc);
                List<String> pieces = Chunker.split(text, chunkChars, overlapChars);
                if (pieces.isEmpty()) {
                    emptyPages++;
                }
                for (int i = 0; i < pieces.size(); i++) {
                    String id = company + "-" + fiscalYear + "-" + docType + "-p" + page + "-c" + (i + 1);
                    chunks.add(new Chunk(id, company, fiscalYear, docType, page, pieces.get(i)));
                }
            }
            log.info("Extracted {} chunk(s) from {} page(s) of {} ({} page(s) had no text)",
                    chunks.size(), pages, pdf.getFileName(), emptyPages);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + pdf, e);
        }
        return chunks;
    }
}
