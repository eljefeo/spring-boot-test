package com.example.docservice.worker;

/**
 * "There is new work for worker X." Published inside the transaction that inserts the PENDING row.
 * Workers react only AFTER that transaction commits (see PollingWorker#onWorkRequested); before the
 * commit, the worker's query cannot see the new row yet.
 */
public record WorkRequestedEvent(WorkerType type, String reason) {
}
