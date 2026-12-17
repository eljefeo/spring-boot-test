package com.example.docservice.file.domain;

public enum SourceType {
    /** Uploaded by a client through the file service API. */
    UPLOAD,
    /** Produced by the merge service by merging other documents. */
    MERGED
}
