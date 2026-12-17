package com.example.docservice.file;

import com.example.docservice.TestProperties;
import com.example.docservice.common.BadRequestException;
import com.example.docservice.file.service.DocumentStorageService;
import com.example.docservice.file.service.DocumentStorageService.StoredFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentStorageServiceTest {

    @TempDir
    Path nas;

    private DocumentStorageService storage;

    @BeforeEach
    void setUp() {
        storage = new DocumentStorageService(TestProperties.fileService(nas));
    }

    @Test
    void storesPdfUnderClientAndDateAndReturnsChecksum() throws Exception {
        byte[] pdf = "%PDF-1.7\n...fake body...".getBytes(StandardCharsets.US_ASCII);

        StoredFile f = storage.store("acme", "doc-1", new ByteArrayInputStream(pdf));

        assertThat(f.relativePath()).startsWith("acme/").endsWith("/doc-1.pdf");
        assertThat(f.size()).isEqualTo(pdf.length);
        assertThat(f.sha256()).hasSize(64);
        assertThat(Files.readAllBytes(storage.resolve(f.relativePath()))).isEqualTo(pdf);
        try (var files = Files.walk(nas)) {
            assertThat(files.noneMatch(p -> p.toString().endsWith(".part"))).isTrue();
        }
    }

    @Test
    void rejectsNonPdf() {
        assertThatThrownBy(() -> storage.store("acme", "doc-2",
                new ByteArrayInputStream("hello".getBytes(StandardCharsets.US_ASCII))))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void clientIdCannotEscapeStorageRoot() throws Exception {
        StoredFile f = storage.store("../../etc", "doc-3",
                new ByteArrayInputStream("%PDF-1.4".getBytes(StandardCharsets.US_ASCII)));
        assertThat(storage.resolve(f.relativePath())).startsWith(nas.toAbsolutePath().normalize());
        assertThatThrownBy(() -> storage.resolve("../outside.pdf")).isInstanceOf(IllegalArgumentException.class);
    }
}
