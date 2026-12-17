package com.example.docservice.ops;

import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.ForbiddenException;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.config.SecurityProperties;
import com.example.docservice.security.ClientContext;
import com.example.docservice.worker.PollingWorker;
import com.example.docservice.worker.WorkerStatus;
import com.example.docservice.worker.WorkerType;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Operations endpoints (restricted to docservice.security.ops-client-ids), in BOTH WARs, each listing
 * its own workers:
 *
 *   file-service:    POST /ops/v1/workers/{feedback|long-term-storage}/run
 *   merge-service: POST /ops/v1/workers/merge/run
 *                  GET  /ops/v1/workers     status of this WAR's workers on the server that receives it
 *
 * The VIP sends the call to one server; that is enough, because one run drains every due row.
 * Status is per server, so call it twice (or check Splunk) to see both servers.
 */
@RestController
@RequestMapping("/ops/v1/workers")
public class OpsController {

    private static final Logger log = LoggerFactory.getLogger(OpsController.class);

    public record RunResponse(String worker, boolean accepted, WorkerStatus status) {
    }

    private final Map<WorkerType, PollingWorker> workers = new EnumMap<>(WorkerType.class);
    private final ClientContext clients;
    private final SecurityProperties security;

    public OpsController(List<PollingWorker> workers, ClientContext clients, SecurityProperties security) {
        workers.forEach(w -> this.workers.put(w.type(), w));
        this.clients = clients;
        this.security = security;
    }

    @PostMapping("/{worker}/run")
    public ResponseEntity<RunResponse> run(@PathVariable("worker") String worker, HttpServletRequest request) {
        String caller = requireOps(request);
        PollingWorker w = find(worker);
        boolean accepted = w.requestRun("on-demand:ops-api");
        Actions.info(log, Actions.WORKER_TRIGGER, accepted ? "success" : "skipped",
                "Worker run requested through ops API", LogFields.WORKER, w.type().id(), "requestedBy", caller);
        return ResponseEntity.status(accepted ? HttpStatus.ACCEPTED : HttpStatus.CONFLICT)
                .body(new RunResponse(w.type().id(), accepted, w.status()));
    }

    @GetMapping
    public List<WorkerStatus> status(HttpServletRequest request) {
        requireOps(request);
        return workers.values().stream().map(PollingWorker::status).toList();
    }

    private PollingWorker find(String id) {
        try {
            PollingWorker w = workers.get(WorkerType.fromId(id));
            if (w != null) {
                return w;
            }
        } catch (IllegalArgumentException ignored) {
            // fall through
        }
        throw new BadRequestException("Unknown worker '" + id + "'; this application runs: "
                + workers.keySet().stream().map(WorkerType::id).toList());
    }

    private String requireOps(HttpServletRequest request) {
        // Ops rights belong to the authenticated Apigee app itself, never to an on-behalf-of client.
        String clientId = clients.resolve(request).callerId();
        if (!security.opsClientIds().contains(clientId)) {
            Actions.warn(log, Actions.WORKER_TRIGGER, "rejected", "Ops endpoint called by non-ops client");
            throw new ForbiddenException("Not allowed to call ops endpoints");
        }
        return clientId;
    }
}
