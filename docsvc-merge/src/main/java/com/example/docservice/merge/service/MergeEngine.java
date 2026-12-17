package com.example.docservice.merge.service;

import com.example.docservice.merge.client.FileApiClient;
import com.example.docservice.merge.client.FileServiceDocument;
import com.example.docservice.merge.domain.ClaimedMerge;
import com.example.docservice.common.StorageException;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.config.MergeServiceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Does one merge for the worker (no database work here):
 *
 *   1. re-check access: every source exists, the client can access it, and it's in the requested group
 *   2. download each distinct source once into a private temp folder
 *   3. merge in request order with iText
 *   4. upload to the file service (sourceType=MERGED, into the requested group, for the client) with
 *      Idempotency-Key "merge:{mergeId}" -> file service stores it and queues the client's callback.
 *      If this worker's lease ran out and another worker redoes the merge, the file service returns the
 *      document already stored instead of creating a second one.
 *   5. delete the temp folder
 *
 * Exceptions are classified by the worker: NotFound/BadRequest/Forbidden/UnreadableSource are permanent,
 * Upstream/Storage are temporary.
 */
@Component
public class MergeEngine {

    private static final Logger log = LoggerFactory.getLogger(MergeEngine.class);

    private final FileApiClient fileApi;
    private final DocumentGroupCheck groupCheck;
    private final PdfFileMerger merger;
    private final MergeServiceProperties props;

    public MergeEngine(FileApiClient fileApi, DocumentGroupCheck groupCheck, PdfFileMerger merger,
                           MergeServiceProperties props) {
        this.fileApi = fileApi;
        this.groupCheck = groupCheck;
        this.merger = merger;
        this.props = props;
    }

    public record Result(FileServiceDocument document, int pageCount) {
    }

    public static String uploadIdempotencyKey(String mergeId) {
        return "merge:" + mergeId;
    }

    public Result run(ClaimedMerge c) {
        // 1.
        Map<String, FileServiceDocument> byId = groupCheck.verify(c.clientId(), c.documentGroupId(), c.documentIds());

        Path workDir = null;
        try {
            Files.createDirectories(props.effectiveTempPath());
            workDir = Files.createTempDirectory(props.effectiveTempPath(), "merge-" + c.mergeId() + "-");

            // 2.
            long dlStart = System.nanoTime();
            Map<String, Path> local = new LinkedHashMap<>();
            for (String id : byId.keySet()) {
                Path target = workDir.resolve(id + ".pdf");
                fileApi.downloadContent(c.clientId(), id, target);
                local.put(id, target);
            }
            Actions.info(log, Actions.MERGE_PDF, "success", "Sources downloaded",
                    "downloaded", local.size(), LogFields.DURATION_MS, ms(dlStart));

            // 3.
            List<PdfFileMerger.Source> sources = new ArrayList<>();
            for (String id : c.documentIds()) {
                sources.add(new PdfFileMerger.Source(id, local.get(id)));
            }
            Path merged = workDir.resolve("merged.pdf");
            long mergeStart = System.nanoTime();
            int pages = merger.merge(sources, merged);
            Actions.info(log, Actions.MERGE_PDF, "success", "Documents merged",
                    "sourceCount", sources.size(), "pageCount", pages, "sizeBytes", Files.size(merged),
                    LogFields.DURATION_MS, ms(mergeStart));

            // 4.
            FileServiceDocument stored = fileApi.uploadMerged(c.clientId(), c.documentGroupId(), merged,
                    c.outputFilename(), c.externalRef(), uploadIdempotencyKey(c.mergeId()));
            return new Result(stored, pages);

        } catch (IOException e) {
            throw new StorageException("Merge failed using temporary files", e);
        } finally {
            // 5.
            if (workDir != null) {
                try {
                    FileSystemUtils.deleteRecursively(workDir);
                } catch (IOException e) {
                    log.warn("Could not delete temp folder {}", workDir, e);
                }
            }
        }
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
