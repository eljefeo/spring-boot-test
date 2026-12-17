package com.example.docservice.common;

/** A service this one depends on (e.g. the file service API behind Apigee) failed or was unreachable. Maps to 502. */
public class UpstreamException extends RuntimeException {
    public UpstreamException(String message, Throwable cause) {
        super(message, cause);
    }

    public UpstreamException(String message) {
        super(message);
    }
}
