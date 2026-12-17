package com.example.docservice.merge;

import com.example.docservice.merge.service.PdfFileMerger;
import com.example.docservice.merge.service.PdfFileMerger.Source;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PdfFileMergerTest {

    @TempDir
    Path dir;

    private final PdfFileMerger merger = new PdfFileMerger();

    @Test
    void mergesInOrderAndCountsPages() throws Exception {
        Path a = blankPdf("a.pdf", 2);
        Path b = blankPdf("b.pdf", 3);
        Path out = dir.resolve("out.pdf");

        int pages = merger.merge(List.of(new Source("A", a), new Source("B", b), new Source("A", a)), out);

        assertThat(pages).isEqualTo(7);
        try (PdfDocument merged = new PdfDocument(new PdfReader(out.toString()))) {
            assertThat(merged.getNumberOfPages()).isEqualTo(7);
        }
    }

    @Test
    void reportsWhichSourceIsBroken() throws Exception {
        Path good = blankPdf("good.pdf", 1);
        Path bad = dir.resolve("bad.pdf");
        Files.writeString(bad, "%PDF-1.7 this is not really a pdf");

        assertThatThrownBy(() -> merger.merge(
                List.of(new Source("GOOD", good), new Source("BAD", bad)), dir.resolve("out.pdf")))
                .isInstanceOf(PdfFileMerger.UnreadableSourceException.class)
                .extracting(e -> ((PdfFileMerger.UnreadableSourceException) e).getSourceId())
                .isEqualTo("BAD");
    }

    private Path blankPdf(String name, int pages) throws Exception {
        Path p = dir.resolve(name);
        try (PdfDocument doc = new PdfDocument(new PdfWriter(p.toString()))) {
            for (int i = 0; i < pages; i++) {
                doc.addNewPage();
            }
        }
        return p;
    }
}
