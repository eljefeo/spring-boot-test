package com.example.docservice.file.service;

import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.StorageException;
import com.example.docservice.config.FileServiceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;

/**
 * Writes PDFs to the NAS mount. Layout: {basePath}/{clientId}/{yyyy}/{MM}/{dd}/{documentId}.pdf
 *
 * Files are written to "{id}.pdf.part" and renamed into place, so a reader on the other server never
 * sees a half-written PDF. The DB stores the path relative to basePath, so the mount point can move.
 */
@Service
public class DocumentStorageService {

    private static final Logger log = LoggerFactory.getLogger(DocumentStorageService.class);
    private static final byte[] PDF_MAGIC = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    /** PDF readers tolerate a little junk before the header; so do we. */
    private static final int HEADER_SCAN_BYTES = 1024;

    private final Path basePath;

    public DocumentStorageService(FileServiceProperties props) {
        this.basePath = props.storage().basePath().toAbsolutePath().normalize();
    }

    public record StoredFile(String relativePath, long size, String sha256) {
    }

    public StoredFile store(String clientId, String documentId, InputStream content) {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        Path relative = Path.of(safeSegment(clientId),
                String.valueOf(today.getYear()),
                "%02d".formatted(today.getMonthValue()),
                "%02d".formatted(today.getDayOfMonth()),
                documentId + ".pdf");
        Path target = resolve(relative.toString());
        Path part = target.resolveSibling(documentId + ".pdf.part");

        try {
            Files.createDirectories(target.getParent());
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            long size;
            try (InputStream in = new DigestInputStream(requirePdfHeader(content), sha)) {
                size = Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
            }
            moveIntoPlace(part, target);
            return new StoredFile(relative.toString().replace('\\', '/'), size, HexFormat.of().formatHex(sha.digest()));
        } catch (BadRequestException e) {
            deleteQuietly(part);
            throw e;
        } catch (IOException e) {
            deleteQuietly(part);
            throw new StorageException("Failed to write " + target, e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Resolves a DB file_path against the NAS base path, refusing anything that escapes it. */
    public Path resolve(String relativePath) {
        Path p = basePath.resolve(relativePath).normalize();
        if (!p.startsWith(basePath)) {
            throw new IllegalArgumentException("Path escapes storage root: " + relativePath);
        }
        return p;
    }

    public void delete(String relativePath) {
        deleteQuietly(resolve(relativePath));
    }

    private static void moveIntoPlace(Path part, Path target) throws IOException {
        try {
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static InputStream requirePdfHeader(InputStream in) throws IOException {
        PushbackInputStream pb = new PushbackInputStream(in, HEADER_SCAN_BYTES);
        byte[] head = new byte[HEADER_SCAN_BYTES];
        int n = 0;
        int r;
        while (n < head.length && (r = pb.read(head, n, head.length - n)) != -1) {
            n += r;
        }
        if (n == 0) {
            throw new BadRequestException("File is empty");
        }
        if (indexOf(head, n, PDF_MAGIC) < 0) {
            throw new BadRequestException("File is not a PDF");
        }
        pb.unread(head, 0, n);
        return pb;
    }

    private static int indexOf(byte[] data, int len, byte[] pattern) {
        outer:
        for (int i = 0; i <= len - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** Keeps client ids from creating odd directory names or path traversal. */
    static String safeSegment(String s) {
        String cleaned = s.replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.isBlank() || cleaned.startsWith(".") ? "_" + cleaned : cleaned;
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            log.warn("Could not delete {}", p, e);
        }
    }
}
