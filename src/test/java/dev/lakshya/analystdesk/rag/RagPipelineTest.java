package dev.lakshya.analystdesk.rag;

import dev.lakshya.analystdesk.tools.SearchFilingsTool;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RagPipelineTest {

    @TempDir Path dir;

    @Test
    void chunksOverlapAndCoverAllTheText() {
        String text = "abcdefghij".repeat(100); // 1000 chars
        List<String> chunks = Chunker.split(text, 400, 100);
        assertThat(chunks).hasSize(3);
        assertThat(chunks.get(0)).hasSize(400);
        assertThat(chunks.get(1).substring(0, 100)).isEqualTo(chunks.get(0).substring(300)); // the overlap
        assertThat(chunks.get(2)).endsWith("hij");
    }

    @Test
    void aBlankPageProducesNoChunks() {
        assertThat(Chunker.split("  \n\n ", 400, 100)).isEmpty();
    }

    @Test
    void everyChunkKeepsItsOwnPageNumberAndAnId() throws IOException {
        Path pdf = dir.resolve("annual-report.pdf");
        try (PDDocument doc = new PDDocument()) {
            for (String line : List.of("Page one talks about slippages.", "Page two talks about provisions.")) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText(line);
                    cs.endText();
                }
            }
            doc.save(pdf.toFile());
        }

        List<Chunk> chunks = new DocumentIngestor(3200, 400).extract(pdf, "HDFCBANK", "FY24", "annual-report");

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).page()).isEqualTo(1);
        assertThat(chunks.get(0).text()).contains("slippages");
        assertThat(chunks.get(1).page()).isEqualTo(2);
        assertThat(chunks.get(1).id()).isEqualTo("HDFCBANK-FY24-annual-report-p2-c1");
    }

    @Test
    void theSearchToolReturnsCitedChunksAndTellsTheModelWhenThereAreNone() {
        Retriever fake = (q, filter, k) -> "SBIN".equals(filter.company())
                ? List.of(new CitedChunk("SBIN-FY24-annual-report-p9-c1", "SBIN FY24 annual-report", 9, "text", 0.8))
                : List.of();
        var tool = new SearchFilingsTool(fake, 5);

        assertThat(tool.searchFilings("slippages", "sbin").json()).contains("SBIN-FY24-annual-report-p9-c1").contains("\"page\":9");
        assertThat(tool.searchFilings("slippages", "HDFCBANK").json()).contains("NOT_FOUND").contains("hint");
        assertThat(tool.searchFilings("  ", null).json()).contains("INVALID_INPUT");
    }
}
