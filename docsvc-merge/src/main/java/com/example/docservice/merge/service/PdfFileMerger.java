package com.example.docservice.merge.service;

import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.WriterProperties;
import com.itextpdf.kernel.utils.PdfMerger;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Pure iText merge, no Spring/DB dependencies so it is easy to unit test.
 *
 * Memory: each source is opened, its pages copied, and closed before the next one is opened, and
 * the output is written straight to a file, so heap use stays roughly flat no matter how many
 * documents are merged. Smart mode de-duplicates fonts/images shared between sources.
 */
@Component
public class PdfFileMerger {

    public record Source(String id, Path path) {
    }

    /** Thrown when one specific source PDF cannot be read (corrupt, password protected, ...). */
    public static class UnreadableSourceException extends RuntimeException {
        private final String sourceId;

        public UnreadableSourceException(String sourceId, Throwable cause) {
            super("Document " + sourceId + " could not be read as a PDF: " + cause.getMessage(), cause);
            this.sourceId = sourceId;
        }

        public String getSourceId() {
            return sourceId;
        }
    }

    /**
     * Merges the sources, in list order, into {@code output}.
     * @return total page count of the merged document
     */
    public int merge(List<Source> sources, Path output) throws IOException {
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("Nothing to merge");
        }
        WriterProperties wp = new WriterProperties().useSmartMode().setFullCompressionMode(true);
        try (PdfDocument target = new PdfDocument(new PdfWriter(output.toString(), wp))) {
            PdfMerger merger = new PdfMerger(target);
            for (Source source : sources) {
                appendSource(merger, source);
            }
            return target.getNumberOfPages();
        }
    }

    private static void appendSource(PdfMerger merger, Source source) {
        PdfReader reader;
        try {
            reader = new PdfReader(source.path().toString());
        } catch (IOException e) {
            throw new UnreadableSourceException(source.id(), e);
        }
        // Allows PDFs that only have an owner (permissions) password; user-password PDFs still fail.
        reader.setUnethicalReading(true);
        try (PdfDocument src = new PdfDocument(reader)) {
            int pages = src.getNumberOfPages();
            if (pages > 0) {
                merger.merge(src, 1, pages);
            }
        } catch (Exception e) { // iText throws runtime PdfException subclasses for corrupt/encrypted input
            throw new UnreadableSourceException(source.id(), e);
        }
    }
}
