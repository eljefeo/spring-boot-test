package com.example.docservice.longtermstorage;

import java.nio.file.Path;

/**
 * The external archive system. {@link HttpLongTermStorageGateway} is a generic multipart-upload
 * implementation; replace or adapt it once the archive system's API contract is known.
 */
public interface LongTermStorageGateway {

    /**
     * Sends the document to the archive system.
     * @return the archive system's reference/id for the document (may be null if it returns none)
     * @throws RuntimeException on any failure; the worker retries with backoff
     */
    String archive(ClaimedLongTermStorage longTermStorage, Path file);
}
