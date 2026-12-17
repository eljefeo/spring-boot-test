package com.example.docservice.common;

/** NAS read/write failure. */
public class StorageException extends RuntimeException {
    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
