package com.example.docservice.merge;

import com.example.docservice.merge.client.FileApiClient;
import com.example.docservice.merge.client.FileServiceDocument;
import com.example.docservice.merge.domain.ClaimedMerge;
import com.example.docservice.merge.service.MergeEngine;
import com.example.docservice.merge.service.DocumentGroupCheck;
import com.example.docservice.merge.service.PdfFileMerger;
import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.NotFoundException;
import com.example.docservice.config.MergeServiceProperties;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** One merge: group check through the file service, each source downloaded once, merged in order, uploaded. */
class MergeEngineTest {

    @TempDir
    Path tmp;

    private FileApiClient fileApi;
    private MergeEngine engine;

    @BeforeEach
    void setUp() {
        fileApi = mock(FileApiClient.class);
        MergeServiceProperties props = TestMergeProperties.with(tmp.resolve("work"), 10_000_000L);
        engine = new MergeEngine(fileApi, new DocumentGroupCheck(fileApi, props), new PdfFileMerger(), props);

        doAnswer(inv -> {
            onePagePdf(inv.getArgument(2));
            return null;
        }).when(fileApi).downloadContent(eq("acme"), anyString(), any(Path.class));
        when(fileApi.uploadMerged(eq("acme"), eq("g1"), any(Path.class), anyString(), any(), anyString()))
                .thenReturn(meta("merged-1", "g1", 3000));
    }

    private static ClaimedMerge claim(List<String> ids) {
        return new ClaimedMerge("c-1", "acme", "g1", "pack.pdf", "ORDER-1", 1, "corr-1", "token-1", ids);
    }

    @Test
    void mergesInOrderDownloadsEachSourceOnceUploadsAndCleansUp() throws Exception {
        when(fileApi.lookup(eq("acme"), anyList())).thenReturn(new FileApiClient.LookupResult(
                List.of(meta("a", "g1", 1000), meta("b", "g1", 1000)), List.of()));

        MergeEngine.Result r = engine.run(claim(List.of("a", "b", "a")));

        assertThat(r.pageCount()).isEqualTo(3);
        assertThat(r.document().documentId()).isEqualTo("merged-1");
        verify(fileApi, times(1)).downloadContent(eq("acme"), eq("a"), any(Path.class));
        verify(fileApi, times(1)).downloadContent(eq("acme"), eq("b"), any(Path.class));
        verify(fileApi).uploadMerged(eq("acme"), eq("g1"), any(Path.class), eq("pack.pdf"), eq("ORDER-1"),
                eq("merge:c-1"));
        try (var left = Files.list(tmp.resolve("work"))) {
            assertThat(left).isEmpty();
        }
    }

    @Test
    void documentTheClientCannotAccessStopsBeforeAnyDownload() {
        when(fileApi.lookup(eq("acme"), anyList())).thenReturn(new FileApiClient.LookupResult(
                List.of(meta("a", "g1", 1000)), List.of("secret")));

        assertThatThrownBy(() -> engine.run(claim(List.of("a", "secret"))))
                .isInstanceOf(NotFoundException.class);
        verify(fileApi, never()).downloadContent(anyString(), anyString(), any(Path.class));
    }

    @Test
    void documentFromAnotherGroupIsRejected() {
        when(fileApi.lookup(eq("acme"), anyList())).thenReturn(new FileApiClient.LookupResult(
                List.of(meta("a", "g1", 1000), meta("b", "other-group", 1000)), List.of()));

        assertThatThrownBy(() -> engine.run(claim(List.of("a", "b"))))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("b");
        verify(fileApi, never()).uploadMerged(anyString(), anyString(), any(Path.class), anyString(), any(), anyString());
    }

    private static FileServiceDocument meta(String id, String group, long size) {
        return new FileServiceDocument(id, group, "acme", id + ".pdf", "application/pdf", size, "sha", "UPLOAD", null,
                "acme", Instant.now());
    }

    private static void onePagePdf(Path p) throws Exception {
        try (PdfDocument doc = new PdfDocument(new PdfWriter(p.toString()))) {
            doc.addNewPage();
        }
    }
}
