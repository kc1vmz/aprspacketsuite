/*
 *
 * APRSPacketSuite
 * Copyright (c) 2026 John Rokicki KC1VMZ
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public
 * License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with this program. If not, see
 * https://www.gnu.org/licenses/.
 *
 * http://www.kc1vmz.com
 */
package com.kc1vmz.aprs.suite;

import static com.kc1vmz.aprs.suite.PacketWire.ascii;
import static com.kc1vmz.aprs.suite.SuiteStore.bad;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@Service
class RunService {
    private static final Logger LOG = LoggerFactory.getLogger(RunService.class);
    private final SuiteStore store;
    private final SuiteModel model;
    private final String bindAddress;
    private final TransactionTemplate transactions;
    private final java.util.concurrent.ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<UUID, Session> active = new ConcurrentHashMap<>();
    private final JsonTransmission jsonTransmission = new JsonTransmission();

    RunService(SuiteStore store, SuiteModel model, @Value("${suite.bind-address}") String bindAddress,
               PlatformTransactionManager transactionManager) {
        this.store = store;
        this.model = model;
        this.bindAddress = bindAddress;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    record Start(SuiteStore.Reference suite, SuiteModel.Profile profile, Integer port, boolean interactive) {}
    record Injection(String source, SuiteStore.Reference packet, JsonNode inlinePacket,
                     SuiteStore.Reference expectation, SuiteStore.Reference suite, boolean interrupt,
                     SuiteStore.Reference station, Map<String, String> overrides) {}
    record Execution(UUID id, SuiteStore.Reference suite, SuiteModel.Plan plan) {}
    private record InvalidResponses(long count, AssertionObservation last) {}
    private record AssertionObservation(ResponsePackets.Observation packet, List<ResponsePackets.Difference> differences) {}

    private static final class ResponseWindow {
        private final ArrayBlockingQueue<ResponsePackets.Observation> inbox = new ArrayBlockingQueue<>(256);
        private volatile InvalidResponses invalid = new InvalidResponses(0, null);
    }

    private static final class ExecutionInterrupted extends IOException {}

    Map<String, Object> start(Start request) throws IOException {
        var suite = request.suite() == null ? null : loadSuite(request.suite());
        if (suite == null && !request.interactive()) {
            throw bad("Choose a suite or open an interactive session with an explicit profile");
        }
        var profile = request.profile();
        if (profile == null) {
            throw bad("Choose an interface for this run");
        }
        var plan = suite == null ? null : model.resolve(suite, profile);
        int port = request.port() == null ? 0 : request.port();
        if (port < 0 || port > 65535 || (profile == SuiteModel.Profile.JSON && port != 0)) {
            throw bad("Provide a valid TCP port or omit it for automatic allocation");
        }
        UUID id = UUID.randomUUID();
        ServerSocket listener = profile == SuiteModel.Profile.JSON ? null
                : new ServerSocket(port, 1, InetAddress.getByName(bindAddress));
        String authority = bindAddress.contains(":") ? "[" + bindAddress + "]" : bindAddress;
        String endpoint = listener == null ? "/api/v1/aprs/stream?run=" + id
                : authority + ":" + listener.getLocalPort();
        var session = new Session(id, profile, request.interactive(), listener);
        try {
            store.jdbc.update("""
                    INSERT INTO test_run (id,state,profile,suite_id,suite_revision,snapshot,endpoint,interactive)
                    VALUES (?, 'WAITING', ?, ?, ?, ?, ?, ?)
                    """, id, profile.name(), request.suite() == null ? null : request.suite().id(),
                    request.suite() == null ? null : request.suite().revision(),
                    store.json.valueToTree(plan).toString(), endpoint, request.interactive());
            if (plan != null) {
                session.enqueue(new Execution(UUID.randomUUID(), request.suite(), plan), false);
            }
            if (profile == SuiteModel.Profile.JSON) {
                session.transmitToken = jsonTransmission.open(id);
            }
            active.put(id, session);
            LOG.info("Run {} opened on {} at {} (interactive={})", id, profile, endpoint, request.interactive());
            if (listener != null) {
                workers.submit(session::accept);
            }
            var result = new LinkedHashMap<>(Map.<String, Object>of("id", id, "profile", profile, "endpoint", endpoint,
                    "state", "WAITING", "interactive", request.interactive()));
            if (profile == SuiteModel.Profile.JSON) {
                result.put("transmitToken", session.transmitToken);
            }
            return result;
        } catch (RuntimeException error) {
            close(listener);
            throw error;
        }
    }

    UUID inject(UUID id, Injection request) {
        Session session = active.get(id);
        if (session == null || !session.interactive) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An active interactive session is required");
        }
        SuiteModel.Plan plan;
        if (request.suite() != null) {
            if (request.packet() != null || request.inlinePacket() != null
                    || request.source() != null || request.expectation() != null
                    || request.station() != null || request.overrides() != null) {
                throw bad("Queue a suite or a packet in each request");
            }
            plan = model.resolve(loadSuite(request.suite()), session.profile);
        } else {
            var step = model.resolveInjection(session.profile, request.source(), request.packet(),
                    request.inlinePacket(), request.expectation(), request.station(), request.overrides());
            plan = new SuiteModel.Plan(step.packet().name(), List.of(step.source()), List.of(step));
        }
        var execution = new Execution(UUID.randomUUID(), request.suite(), plan);
        session.enqueue(execution, request.interrupt());
        return execution.id();
    }

    private SuiteModel.Suite loadSuite(SuiteStore.Reference reference) {
        return store.model(store.get("suites", reference).document(), SuiteModel.Suite.class);
    }

    StreamingResponseBody stream(UUID id) {
        Session session = active.get(id);
        if (session == null || session.profile != SuiteModel.Profile.JSON) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Waiting JSON run not found");
        }
        if (!session.claimed.compareAndSet(false, true)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Run already has a client");
        }
        return session::json;
    }

    List<Map<String, Object>> jsonFeeds() {
        return active.values().stream().filter(session -> session.profile == SuiteModel.Profile.JSON && !session.finished.get())
                .map(session -> Map.<String, Object>of("id", session.id, "label", "Suite run " + session.id,
                        "type", "JSON", "active", true, "txEnabled", true,
                        "health", session.connected ? "CONNECTED" : "WAITING", "producerStation", "N0TEST",
                        "streamUrl", "/api/v1/aprs/feeds/" + session.id + "/stream")).toList();
    }

    JsonTransmission.Result transmitJson(String authorization, JsonNode request) {
        return jsonTransmission.submit(authorization, request, (id, requestId, packet) -> {
            Session session = active.get(id);
            return session == null ? new JsonTransmission.Rejection("run_unavailable", "Run is no longer active")
                    : session.receiveJson(requestId, packet);
        });
    }

    Map<String, Object> jsonTransmitStatus(String authorization, String requestId) {
        return jsonTransmission.status(authorization, requestId);
    }

    void stop(UUID id) {
        Session session = active.get(id);
        if (session == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Active run not found");
        }
        session.finish("STOPPED", "operator stop");
    }

    void delete(UUID id) {
        transactions.executeWithoutResult(transaction -> {
            String state = store.jdbc.query("SELECT state FROM test_run WHERE id = ? FOR UPDATE",
                    (rs, row) -> rs.getString(1), id).stream().findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Run not found"));
            if (state.equals("WAITING") || state.equals("RUNNING")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Stop the run before deleting it");
            }
            store.jdbc.update("DELETE FROM run_event WHERE run_id = ?", id);
            store.jdbc.update("DELETE FROM test_run WHERE id = ?", id);
        });
    }

    @PreDestroy
    void shutdown() {
        active.values().forEach(session -> session.finish("INTERRUPTED", "service shutdown"));
        workers.shutdownNow();
    }

    private final class Session {
        private final UUID id;
        private final SuiteModel.Profile profile;
        private final boolean interactive;
        private final ServerSocket listener;
        private final LinkedBlockingDeque<Execution> pending = new LinkedBlockingDeque<>(64);
        private final AtomicBoolean claimed = new AtomicBoolean();
        private final AtomicBoolean finished = new AtomicBoolean();
        private volatile Socket socket;
        private volatile Thread runner;
        private volatile String disconnectReason;
        private volatile boolean connected;
        private volatile String transmitToken;
        private Execution executing;
        private volatile boolean interruptExecution;
        private volatile ResponseWindow responseWindow;
        private boolean failed;
        private long sequence;
        private final long started = System.nanoTime();

        private Session(UUID id, SuiteModel.Profile profile, boolean interactive, ServerSocket listener) {
            this.id = id;
            this.profile = profile;
            this.interactive = interactive;
            this.listener = listener;
        }

        private void accept() {
            runner = Thread.currentThread();
            try (Socket client = listener.accept()) {
                socket = client;
                close(listener);
                if (finished.get()) {
                    return;
                }
                if (!connect(Map.of("remote", client.getRemoteSocketAddress().toString()))) {
                    return;
                }
                client.setTcpNoDelay(true);
                client.setSoTimeout(30_000);
                var input = new java.io.BufferedInputStream(client.getInputStream());
                var output = client.getOutputStream();
                boolean verified = true;
                TncSession tnc = null;
                if (profile == SuiteModel.Profile.APRS_IS) {
                    write(output, ascii("# APRSPacketSuite 0.1\r\n"), "SESSION", Map.of("event", "greeting"));
                    verified = login(input, output);
                } else if (profile == SuiteModel.Profile.TNC2_COMMAND) {
                    tnc = new TncSession(input, output);
                    tnc.start();
                }
                client.setSoTimeout(0);
                boolean allowTransmit = verified;
                TncSession commandSession = tnc;
                var reader = workers.submit(() -> receive(input, commandSession, allowTransmit));
                try {
                    if (commandSession != null) {
                        awaitMonitoring(commandSession);
                    }
                    serve(output, verified);
                } finally {
                    reader.cancel(true);
                }
            } catch (Exception error) {
                interrupted(error);
            }
        }

        private void awaitMonitoring(TncSession commandSession) throws IOException, InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!commandSession.monitoring() && disconnectReason == null && System.nanoTime() < deadline) {
                Thread.sleep(25);
            }
            if (!commandSession.monitoring()) {
                throw new IOException("Client did not enable TNC monitoring");
            }
        }

        private boolean login(java.io.InputStream input, OutputStream output) throws IOException {
            var line = new PacketWire.LineReader().read(input);
            if (line.diagnostic() != null) throw new IOException(line.diagnostic().message());
            var login = line.monitor().strip().split("\\s+");
            boolean format = login.length >= 4 && login[0].equalsIgnoreCase("user")
                    && login[2].equalsIgnoreCase("pass")
                    && login[1].matches("[A-Za-z0-9]{1,9}(?:-[A-Za-z0-9]{1,2})?");
            String call = format ? login[1] : "NOCALL";
            boolean verified = format && login[3].matches("[0-9]{1,5}")
                    && Integer.parseInt(login[3]) == passcode(call);
            String status = verified ? "verified" : "unverified";
            write(output, ascii("# logresp " + call + " " + status + ", server N0TEST\r\n"),
                    "LOGIN", Map.of("callsign", call, "status", status));
            return verified;
        }

        private void receive(java.io.InputStream input, TncSession tnc, boolean allowed) {
            var kiss = new PacketWire.KissReader();
            var lines = new PacketWire.LineReader();
            try {
                while (!finished.get()) {
                    PacketWire.Received packet = switch (profile) {
                        case KISS -> kiss.read(input);
                        case TNC2_COMMAND -> tnc.receive();
                        default -> lines.read(input);
                    };
                    if (profile == SuiteModel.Profile.APRS_IS && packet.monitor() != null && packet.monitor().startsWith("#")) {
                        store.event(id, "SESSION", Map.of("event", "client comment"), null);
                        continue;
                    }
                    recordReception(packet, allowed, null);
                }
            } catch (IOException error) {
                disconnectReason = error instanceof EOFException ? "client closed the connection"
                        : "client read failed: " + error.getMessage();
            }
        }

        private synchronized JsonTransmission.Rejection receiveJson(String requestId, PacketWire.Received packet) {
            if (finished.get() || !connected) {
                String reason = "Open the run's NDJSON stream before transmitting";
                store.event(id, "BLOCKED", Map.of("requestId", requestId, "error", reason), null);
                return new JsonTransmission.Rejection("run_unavailable", reason);
            }
            try {
                var error = recordReception(packet, true, requestId);
                return error == null ? null : new JsonTransmission.Rejection("invalid_packet", error.message());
            } catch (IOException error) {
                store.event(id, "BLOCKED", Map.of("requestId", requestId, "error", error.getMessage()), null);
                return new JsonTransmission.Rejection("run_unavailable", error.getMessage());
            }
        }

        private PacketValidator.Issue recordReception(PacketWire.Received packet, boolean allowed, String requestId)
                throws IOException {
            ResponseWindow window = allowed ? responseWindow : null;
            var detail = new LinkedHashMap<String, Object>();
            if (requestId != null) detail.put("requestId", requestId);
            if (packet.monitor() != null) detail.put("monitor", packet.monitor());
            var issues = PacketValidator.validate(packet);
            var error = issues.stream().filter(issue -> issue.severity() == PacketValidator.Severity.ERROR)
                    .findFirst().orElse(null);
            detail.put("validation", Map.of("status", error != null ? "INVALID" : issues.isEmpty() ? "VALID" : "WARNING",
                    "issues", issues));
            if (error != null) {
                detail.put("layer", error.layer());
                detail.put("error", error.message());
                if (window == null) {
                    store.event(id, "INVALID", detail, packet.wire());
                } else {
                    long sequence = store.responseEvent(id, "INVALID", detail, packet.wire());
                    window.invalid = new InvalidResponses(window.invalid.count() + 1,
                            new AssertionObservation(new ResponsePackets.Observation(packet.monitor(), sequence),
                                    List.of(new ResponsePackets.Difference(error.field(), "Valid " + error.layer(),
                                            error.message()))));
                }
                return error;
            }
            var decoded = ResponsePackets.decode(packet.monitor());
            if (decoded != null) {
                detail.put("packetType", decoded.type());
                detail.put("fields", decoded.fields());
            }
            if (window == null) {
                store.event(id, allowed ? "RECEIVED" : "BLOCKED", detail, packet.wire());
            } else {
                if (requestId != null && window.inbox.remainingCapacity() == 0) {
                    throw new IOException("Client response queue is full");
                }
                long sequence = store.responseEvent(id, "RECEIVED", detail, packet.wire());
                if (!window.inbox.offer(new ResponsePackets.Observation(packet.monitor(), sequence))) {
                    throw new IOException("Client response queue is full");
                }
            }
            return null;
        }

        private synchronized boolean connect(Map<String, ?> detail) {
            if (finished.get()) {
                return false;
            }
            connected = true;
            store.jdbc.update("UPDATE test_run SET state='RUNNING' WHERE id=? AND state='WAITING'", id);
            var event = new LinkedHashMap<String, Object>(detail);
            event.put("event", "client connected");
            store.event(id, "SESSION", event, null);
            return true;
        }

        private synchronized void enqueue(Execution execution, boolean interrupt) {
            if (finished.get() || pending.remainingCapacity() == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Session closed or execution queue full");
            }
            var detail = new LinkedHashMap<String, Object>();
            detail.put("executionId", execution.id());
            detail.put("suite", execution.suite());
            detail.put("snapshot", execution.plan());
            detail.put("status", "QUEUED");
            detail.put("priority", interrupt);
            store.event(id, "EXECUTION", detail, null);
            if (interrupt) {
                pending.addFirst(execution);
                interruptExecution = executing != null;
            } else {
                pending.addLast(execution);
            }
        }

        private void serve(OutputStream output, boolean verified) throws IOException, InterruptedException {
            store.event(id, "SESSION", Map.of("event", "protocol ready"), null);
            long heartbeatAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (!finished.get()) {
                checkConnected();
                Execution execution;
                synchronized (this) {
                    if (finished.get()) {
                        return;
                    }
                    execution = pending.poll();
                    executing = execution;
                    if (execution != null) {
                        executionEvent(execution, "RUNNING");
                    }
                }
                if (execution == null) {
                    if (profile == SuiteModel.Profile.JSON && System.nanoTime() >= heartbeatAt) {
                        heartbeat(output);
                        heartbeatAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                    }
                    Thread.sleep(100);
                    continue;
                }
                failed = false;
                String status;
                try {
                    replay(output, verified, execution.plan());
                    status = failed ? "FAILED" : "COMPLETED";
                } catch (ExecutionInterrupted ignored) {
                    status = "INTERRUPTED";
                }
                synchronized (this) {
                    if (finished.get()) {
                        return;
                    }
                    executionEvent(execution, status);
                    executing = null;
                    interruptExecution = false;
                    if (!interactive) {
                        finish(failed ? "FAILED" : "COMPLETED", "suite replay finished");
                    }
                }
                heartbeatAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            }
        }

        private void executionEvent(Execution execution, String status) {
            store.event(id, "EXECUTION", Map.of("executionId", execution.id(),
                    "name", execution.plan().name(), "status", status), null);
        }

        private void replay(OutputStream output, boolean verified, SuiteModel.Plan plan)
                throws IOException, InterruptedException {
            int[] jumpCounts = new int[plan.steps().size()];
            for (int index = 0; index < plan.steps().size(); ) {
                checkExecution();
                var step = plan.steps().get(index);
                switch (step.references().kind()) {
                    case WAIT -> {
                        controlEvent(index, Map.of("event", "wait", "seconds", step.references().waitSeconds()));
                        delay(output, step.delayMillis());
                        index++;
                    }
                    case GOTO -> {
                        int limit = step.references().jumps() == null ? 1 : step.references().jumps();
                        boolean jumping = jumpCounts[index] < limit;
                        if (jumping) {
                            jumpCounts[index]++;
                        }
                        controlEvent(index, Map.of("event", jumping ? "jump" : "jump limit reached",
                                "targetStep", step.targetIndex() + 1, "jumpsTaken", jumpCounts[index], "limit", limit));
                        index = jumping ? step.targetIndex() : index + 1;
                    }
                    case SEND -> {
                        replayPacket(output, verified, step);
                        index++;
                    }
                }
            }
        }

        private void controlEvent(int index, Map<String, ?> fields) {
            var detail = new LinkedHashMap<String, Object>(fields);
            detail.put("executionId", executing.id());
            detail.put("step", index + 1);
            store.event(id, "STEP", detail, null);
        }

        private void replayPacket(OutputStream output, boolean verified, SuiteModel.ResolvedStep step)
                throws InterruptedException, IOException {
            delay(output, step.delayMillis());
            var window = verified && step.expectation() != null ? new ResponseWindow() : null;
            responseWindow = window;
            try {
                emit(output, step, step.packet(), false);
                if (step.expectation() != null) {
                    if (verified) {
                        assertResponse(output, step, window);
                    } else {
                        result(step, "SKIPPED", null, "RECEIVE_ONLY", 0, null, null);
                        delay(output, step.expectation().timeoutMillis());
                    }
                }
            } finally {
                responseWindow = null;
            }
        }

        private void delay(OutputStream output, long millis) throws InterruptedException, IOException {
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
            long heartbeatAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (System.nanoTime() < end) {
                checkExecution();
                if (profile == SuiteModel.Profile.JSON && System.nanoTime() >= heartbeatAt) {
                    heartbeat(output);
                    heartbeatAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                }
                TimeUnit.NANOSECONDS.sleep(Math.max(0, Math.min(end - System.nanoTime(),
                        TimeUnit.MILLISECONDS.toNanos(100))));
            }
            checkExecution();
        }

        private void checkExecution() throws IOException {
            checkConnected();
            if (interruptExecution) {
                throw new ExecutionInterrupted();
            }
        }

        private void checkConnected() throws IOException {
            if (disconnectReason != null || finished.get()) {
                throw new IOException(disconnectReason == null ? "session closed" : disconnectReason);
            }
        }

        private void assertResponse(OutputStream output, SuiteModel.ResolvedStep step, ResponseWindow window)
                throws IOException, InterruptedException {
            var expectation = step.expectation();
            var packetMatches = expectation.match() == SuiteModel.Match.MULTIPLE_PACKETS
                    ? new ResponsePackets.PacketMatches(expectation.packets()) : null;
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(expectation.timeoutMillis());
            String observed = null;
            long responses = 0;
            AssertionObservation closest = null;
            while (System.nanoTime() < deadline) {
                checkExecution();
                long remaining = deadline - System.nanoTime();
                var received = window.inbox.poll(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
                if (received != null) {
                    checkExecution();
                    observed = received.monitor();
                    responses++;
                    var differences = packetMatches == null ? PacketWire.differences(expectation, observed)
                            : List.<ResponsePackets.Difference>of();
                    var candidate = new AssertionObservation(received, differences);
                    if (closest == null || differences.size() <= closest.differences().size()) closest = candidate;
                    boolean matched = packetMatches == null
                            ? differences.isEmpty() : packetMatches.accept(received);
                    if (matched) {
                        boolean forbidden = expectation.policy() == SuiteModel.Policy.FORBIDDEN;
                        result(step, forbidden ? "FAIL" : "PASS", observed, forbidden ? "FORBIDDEN_MATCH" : "MATCHED",
                                responses + window.invalid.count(), candidate, packetMatches);
                        if (step.reply() != null) {
                            emit(output, step, step.reply(), true);
                        }
                        return;
                    }
                }
            }
            checkExecution();
            InvalidResponses invalid = window.invalid;
            long count = responses + invalid.count();
            if (closest == null && invalid.last() != null) {
                closest = invalid.last();
            }
            String reason = count == 0 ? "NO_RESPONSE" : "UNMATCHED_RESPONSE";
            if (responses == 0 && invalid.count() > 0) reason = "INVALID_RESPONSE";
            if (packetMatches != null && packetMatches.observedSequences().stream().anyMatch(java.util.Objects::nonNull)) {
                reason = "PARTIAL_MATCH";
            }
            result(step, expectation.policy() == SuiteModel.Policy.REQUIRED ? "FAIL" : "PASS",
                    observed, reason, count, closest, packetMatches);
        }

        private void result(SuiteModel.ResolvedStep step, String result, String observed,
                            String reason, long responses, AssertionObservation closest, ResponsePackets.PacketMatches packetMatches) {
            failed |= result.equals("FAIL");
            var detail = new LinkedHashMap<String, Object>();
            detail.put("packet", step.packet().name());
            detail.put("expectation", step.expectation());
            detail.put("result", result);
            detail.put("observed", observed);
            detail.put("reason", reason);
            detail.put("responseCount", responses);
            if (closest != null) {
                detail.put("observedResponse", closest.packet());
                detail.put("differences", closest.differences());
            }
            if (packetMatches != null) {
                detail.put("observedPackets", packetMatches.observed());
                detail.put("observedPacketSequences", packetMatches.observedSequences());
            }
            detail.put("executionId", executing.id());
            store.event(id, "ASSERTION", detail, null);
        }

        private void emit(OutputStream output, SuiteModel.ResolvedStep step, SuiteModel.Packet packet, boolean reply)
                throws IOException {
            packet = packet.materialize(Instant.now());
            byte[] monitor = PacketWire.monitor(step.source(), packet);
            byte[] wire = packet.wire(profile);
            if (wire == null) {
                wire = switch (profile) {
                    case KISS -> PacketWire.kiss(step.source(), packet);
                    case JSON -> jsonReception(step.source(), packet, monitor);
                    default -> PacketWire.line(monitor);
                };
            }
            var detail = new LinkedHashMap<String, Object>();
            detail.put("packet", packet.name());
            detail.put("description", packet.description());
            detail.put("source", step.source());
            detail.put("fixture", reply ? step.references().reply() : step.references().packet());
            detail.put("executionId", executing.id());
            detail.put("monitorBase64", Base64.getEncoder().encodeToString(monitor));
            if (packet.structured()) {
                detail.put("format", packet.format());
                detail.put("formatVersion", packet.formatVersion());
                detail.put("fields", packet.fields());
            }
            if (packet.wrapped() != null) {
                detail.put("innerPacket", packet.innerPacket());
                detail.put("innerSource", packet.wrapped().source());
            }
            write(output, wire, "SENT", detail);
        }

        private void json(OutputStream output) {
            runner = Thread.currentThread();
            try {
                if (!connect(Map.of("transport", "HTTP"))) {
                    return;
                }
                var hello = jsonEvent("hello");
                hello.put("latest_sequence", 0);
                hello.put("producer", Map.of("station", "N0TEST", "software", "APRSPacketSuite"));
                hello.put("capabilities", Map.of("events", java.util.List.of("rx", "heartbeat"),
                        "features", java.util.List.of("tx"), "transports", java.util.List.of("ndjson-http"),
                        "max_record_bytes", 65536, "tx_status_ttl_ms", JsonTransmission.STATUS_TTL_MS));
                write(output, jsonLine(hello), "SESSION", Map.of("event", "hello"));
                serve(output, true);
            } catch (Exception error) {
                interrupted(error);
            }
        }

        private void heartbeat(OutputStream output) throws IOException {
            var heartbeat = jsonEvent("heartbeat");
            heartbeat.put("latest_sequence", sequence);
            write(output, jsonLine(heartbeat), "SESSION", Map.of("event", "heartbeat"));
        }

        private Map<String, Object> jsonEvent(String type) {
            var envelope = new LinkedHashMap<String, Object>();
            envelope.put("protocol", "lora-aprs-json");
            envelope.put("protocol_version", "1");
            envelope.put("schema_version", "1.0");
            envelope.put("event", type);
            envelope.put("boot_id", id.toString());
            envelope.put("uptime_ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            return envelope;
        }

        private byte[] jsonReception(String source, SuiteModel.Packet packet, byte[] monitor) throws IOException {
            var event = jsonEvent("rx");
            event.put("sequence", ++sequence);
            event.put("event_id", "all:" + id + ":" + sequence);
            event.put("created_at", Instant.now().toString());
            event.put("receiver", Map.of("station", "N0TEST", "interface", id.toString()));
            event.put("reception", Map.of());
            var fields = new LinkedHashMap<String, Object>();
            fields.put("raw_tnc2_base64", Base64.getEncoder().encodeToString(monitor));
            String text = new String(monitor, java.nio.charset.StandardCharsets.UTF_8);
            if (Arrays.equals(monitor, text.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                fields.put("tnc2", text);
            }
            fields.put("parse_status", "parsed");
            fields.put("source", jsonAddress(source));
            fields.put("destination", jsonAddress(packet.destination()));
            var path = new java.util.ArrayList<Map<String, Object>>();
            if (packet.path() != null && !packet.path().isEmpty()) {
                for (String hop : packet.path().split(",")) {
                    var address = jsonAddress(hop);
                    address.put("repeated", hop.endsWith("*"));
                    String call = (String) address.get("call");
                    String kind = "station";
                    if (call.matches("qA[A-Za-z]")) {
                        kind = "q_construct";
                    } else if (call.matches("(?i)TCP(IP|XX)")) {
                        kind = "internet";
                    } else if (call.matches("(?i)(WIDE|TRACE|RELAY)[0-9]*")) {
                        kind = "alias";
                    }
                    address.put("kind", kind);
                    path.add(address);
                }
            }
            fields.put("path", path);
            byte[] payload = packet.bytes();
            var information = new LinkedHashMap<String, Object>();
            information.put("raw_base64", Base64.getEncoder().encodeToString(payload));
            String payloadText = new String(payload, java.nio.charset.StandardCharsets.UTF_8);
            if (Arrays.equals(payload, payloadText.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                information.put("text", payloadText);
            }
            information.put("dti_hex", java.util.HexFormat.of().toHexDigits(payload[0]));
            int dti = Byte.toUnsignedInt(payload[0]);
            if ((dti >= 32 && dti <= 126) || dti == 28 || dti == 29) {
                information.put("dti", String.valueOf((char) dti));
            }
            fields.put("information", information);
            event.put("packet", fields);
            return jsonLine(event);
        }

        private Map<String, Object> jsonAddress(String text) {
            var address = new LinkedHashMap<String, Object>();
            String[] parts = text.replace("*", "").split("-", 2);
            address.put("text", text);
            address.put("call", parts[0]);
            if (parts.length == 2) {
                address.put("suffix", parts[1]);
            }
            return address;
        }

        private byte[] jsonLine(Map<String, Object> event) throws IOException {
            return (store.json.writeValueAsString(event) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }

        private void write(OutputStream output, byte[] wire, String kind, Map<String, ?> detail) throws IOException {
            synchronized (output) {
                output.write(wire);
                output.flush();
            }
            store.event(id, kind, detail, wire);
        }

        private void interrupted(Exception error) {
            String reason = error instanceof EOFException ? "client closed the connection"
                    : error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            finish("INTERRUPTED", reason);
        }

        private synchronized void finish(String state, String reason) {
            if (finished.compareAndSet(false, true)) {
                jsonTransmission.close(transmitToken);
                close(listener);
                close(socket);
                Thread thread = runner;
                if (thread != null && thread != Thread.currentThread()) {
                    thread.interrupt();
                }
                if (executing != null) {
                    executionEvent(executing, "INTERRUPTED");
                }
                Execution queued;
                while ((queued = pending.poll()) != null) {
                    executionEvent(queued, "CANCELLED");
                }
                store.event(id, "SESSION", Map.of("event", connected ? "client disconnected" : "listener closed",
                        "reason", reason, "state", state), null);
                store.jdbc.update("UPDATE test_run SET state=? WHERE id=?", state, id);
                active.remove(id, this);
                LOG.info("Run {} ended in state {}", id, state);
            }
        }
    }

    static int passcode(String callsign) {
        String base = callsign.toUpperCase(Locale.ROOT).split("-", 2)[0];
        int hash = 0x73e2;
        for (int index = 0; index < base.length(); index++) {
            hash ^= base.charAt(index) << (index % 2 == 0 ? 8 : 0);
        }
        return hash & 0x7fff;
    }

    private static void close(Closeable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (IOException ignored) {
                // Closing a completed or disconnected session is best effort.
            }
        }
    }
}
