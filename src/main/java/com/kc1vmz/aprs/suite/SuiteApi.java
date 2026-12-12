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

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/v1")
class SuiteApi {
    private static final String RESOURCES = "/{kind:packets|stations|expectations|suites}";

    private final SuiteStore store;
    private final SuiteModel model;
    private final RunService runs;
    private final ResourceBundles bundles;
    private final ResourceGroups groups;
    private final SuiteBuilder builder;
    private final ApplicationInfo applicationInfo;

    SuiteApi(SuiteStore store, SuiteModel model, RunService runs, ResourceBundles bundles, ResourceGroups groups,
             SuiteBuilder builder, Environment environment) {
        this.store = store;
        this.model = model;
        this.runs = runs;
        this.bundles = bundles;
        this.groups = groups;
        this.builder = builder;
        applicationInfo = new ApplicationInfo(
                environment.getRequiredProperty("suite.info.version"),
                environment.getRequiredProperty("suite.info.author"),
                environment.getRequiredProperty("suite.info.copyright-year"),
                environment.getRequiredProperty("suite.info.website"),
                environment.getRequiredProperty("suite.info.license-type"),
                environment.getRequiredProperty("suite.info.license-url"));
    }

    record ApplicationInfo(String version, String author, String copyrightYear, String website,
                           String licenseType, String licenseUrl) {}

    @GetMapping("/application-info")
    ApplicationInfo applicationInfo() {
        return applicationInfo;
    }

    @PostMapping("/suite-builder/preview")
    @Operation(summary = "Preview generated suite resources and steps")
    SuiteBuilder.Preview previewSuite(@RequestBody SuiteBuilder.Request request) {
        return builder.preview(request);
    }

    @PostMapping("/suite-builder")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a suite and its resources from a template")
    SuiteStore.Revision buildSuite(@RequestBody SuiteBuilder.Request request) {
        return builder.create(request);
    }

    @GetMapping("/export")
    ResponseEntity<ResourceBundles.Bundle> exportResources() {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .header("Content-Disposition", "attachment; filename=\"aprs-packet-suite-export.json\"")
                .body(bundles.export());
    }

    @PostMapping("/imports/review")
    ResourceBundles.Review reviewImport(@RequestBody ResourceBundles.ImportRequest request) {
        return bundles.review(request);
    }

    @PostMapping("/imports")
    ResourceBundles.Review importResources(@RequestBody ResourceBundles.ImportRequest request) {
        return bundles.commit(request);
    }

    @GetMapping(RESOURCES)
    @Operation(summary = "List current resource revisions", description = "Omit groupId for all resources of this kind.")
    List<SuiteStore.Revision> resources(@PathVariable String kind,
            @Parameter(description = "Group UUID or root") @RequestParam(required = false) String groupId) {
        return groupId == null ? store.list(kind) : groups.members(kind, groupId);
    }

    @PostMapping(RESOURCES)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a resource",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "Use the document schema that corresponds to the kind in the URL.",
                    required = true, content = @Content(mediaType = "application/json",
                    schema = @Schema(anyOf = {SuiteModel.Packet.class, SuiteModel.Station.class,
                            SuiteModel.Expectation.class, SuiteModel.Suite.class}))))
    SuiteStore.Revision create(@PathVariable String kind, @RequestParam(required = false) UUID groupId,
                               @RequestBody JsonNode document) {
        return groupId == null ? save(kind, null, document) : groups.createInGroup(kind, groupId, () -> save(kind, null, document));
    }

    @GetMapping(RESOURCES + "/groups")
    ResourceGroups.Catalog groups(@PathVariable String kind) {
        return groups.catalog(kind);
    }

    @PostMapping(RESOURCES + "/groups")
    @ResponseStatus(HttpStatus.CREATED)
    ResourceGroups.Group createGroup(@PathVariable String kind, @RequestBody ResourceGroups.Input input) {
        return groups.save(kind, null, input);
    }

    @PatchMapping(RESOURCES + "/groups/{id}")
    ResourceGroups.Group updateGroup(@PathVariable String kind, @PathVariable UUID id, @RequestBody JsonNode input) {
        synchronized (store) {
            var previous = groups.catalog(kind).groups().stream().filter(group -> group.id().equals(id)).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Group not found"));
            var update = store.model(input, ResourceGroups.Input.class);
            return groups.save(kind, id, new ResourceGroups.Input(input.has("name") ? update.name() : previous.name(),
                    input.has("parentId") ? update.parentId() : previous.parentId()));
        }
    }

    @DeleteMapping(RESOURCES + "/groups/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteGroup(@PathVariable String kind, @PathVariable UUID id) {
        groups.delete(kind, id);
    }

    @PutMapping(RESOURCES + "/{id}/group")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void moveResource(@PathVariable String kind, @PathVariable UUID id, @RequestBody ResourceGroups.Placement placement) {
        groups.move(kind, id, placement.groupId());
    }

    @PutMapping(RESOURCES + "/{id}")
    @Operation(summary = "Save a new resource revision",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "Send the complete document for the resource kind in the URL.",
                    required = true, content = @Content(mediaType = "application/json",
                    schema = @Schema(anyOf = {SuiteModel.Packet.class, SuiteModel.Station.class,
                            SuiteModel.Expectation.class, SuiteModel.Suite.class}))))
    SuiteStore.Revision revise(@PathVariable String kind, @PathVariable UUID id, @RequestBody JsonNode document) {
        return save(kind, id, document);
    }

    private SuiteStore.Revision save(String kind, UUID id, JsonNode document) {
        synchronized (store) {
            if (id != null && kind.equals("packets")
                    && id.toString().equalsIgnoreCase(document.path("innerPacket").path("id").asText())) {
                throw SuiteStore.bad("Choose a different packet to wrap");
            }
            model.validate(kind, document);
            return store.save(kind, id, document);
        }
    }

    @DeleteMapping("/packets/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deletePacket(@PathVariable UUID id) {
        store.deletePacket(id);
    }

    @DeleteMapping("/suites/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteSuite(@PathVariable UUID id) {
        store.deleteSuite(id);
    }

    @PostMapping("/suites/{id}/revisions/{revision}/duplicate")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Duplicate a saved suite revision",
            description = "Optionally copy the referenced packets, stations, and expectations to independent resources.")
    SuiteStore.Revision duplicateSuite(@PathVariable UUID id, @PathVariable int revision,
                                       @RequestBody ResourceBundles.DuplicateRequest request) {
        return bundles.duplicateSuite(id, revision, request);
    }

    @GetMapping(RESOURCES + "/{id}/revisions")
    List<SuiteStore.Revision> revisions(@PathVariable String kind, @PathVariable UUID id) {
        return store.history(kind, id);
    }

    @GetMapping(RESOURCES + "/{id}/revisions/{revision}")
    SuiteStore.Revision revision(@PathVariable String kind, @PathVariable UUID id, @PathVariable int revision) {
        return store.get(kind, new SuiteStore.Reference(id, revision));
    }

    @GetMapping("/packet-formats")
    List<PacketFormats.Format> packetFormats() {
        return PacketFormats.FORMATS;
    }

    @GetMapping("/response-fields")
    Map<ResponsePackets.Type, List<String>> responseFields() {
        return ResponsePackets.fieldsByType();
    }

    record Preview(SuiteModel.Profile profile, String source, SuiteStore.Reference station,
                   SuiteStore.Reference packet, JsonNode inlinePacket, Map<String, String> overrides) {}

    @PostMapping("/packets/preview")
    @Operation(summary = "Render a packet without sending it",
            description = "Supply either a saved packet reference or an inline packet document.")
    Map<String, Object> preview(@RequestBody Preview request) {
        var profile = request.profile() == null ? SuiteModel.Profile.TNC2 : request.profile();
        var step = model.resolveInjection(profile, request.source(), request.packet(), request.inlinePacket(),
                null, request.station(), request.overrides());
        var rendered = step.packet().materialize(Instant.now());
        byte[] monitor = PacketWire.monitor(step.source(), rendered);
        String display = new String(monitor, StandardCharsets.UTF_8);
        if (!Arrays.equals(monitor, display.getBytes(StandardCharsets.UTF_8))) {
            display = new String(monitor, StandardCharsets.ISO_8859_1);
        }
        return Map.of("monitor", display,
                "monitorBase64", Base64.getEncoder().encodeToString(monitor),
                "payloadBase64", Base64.getEncoder().encodeToString(rendered.bytes()));
    }

    @PostMapping("/runs")
    @Operation(summary = "Start a suite or open an idle session",
            description = "Omit suite and supply a profile to open an idle session. JSON runs return a transmit token.")
    ResponseEntity<Map<String, Object>> start(@RequestBody RunService.Start request, HttpServletRequest transport) throws IOException {
        if (request.profile() == SuiteModel.Profile.JSON) {
            JsonTransmission.requireSecureTransport(transport);
        }
        try {
            return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store").body(runs.start(request));
        } catch (java.net.BindException error) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "TCP endpoint is already in use", error);
        }
    }

    @GetMapping("/runs")
    List<RunSummary> runs() {
        return store.jdbc.query("""
                SELECT id, state, profile, suite_id, suite_revision, endpoint, created_at, interactive
                FROM test_run ORDER BY created_at DESC
                """, (rs, row) -> new RunSummary(rs.getObject(1, UUID.class), rs.getString(2),
                rs.getString(3), rs.getObject(4, UUID.class), rs.getObject(5, Integer.class), rs.getString(6),
                rs.getString(7), rs.getBoolean(8)));
    }

    record RunSummary(UUID id, String state, String profile, UUID suiteId, Integer suiteRevision, String endpoint,
                      String createdAt, boolean interactive) {}

    record RunDetails(UUID id, String state, String profile, UUID suiteId, Integer suiteRevision, String endpoint,
                      String createdAt, JsonNode snapshot, boolean interactive) {}

    @GetMapping("/runs/{id}")
    RunDetails run(@PathVariable UUID id) {
        return store.jdbc.query("""
                SELECT id, state, profile, suite_id, suite_revision, endpoint, created_at, snapshot, interactive
                FROM test_run WHERE id = ?
                """, (rs, row) -> new RunDetails(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getObject(4, UUID.class), rs.getObject(5, Integer.class), rs.getString(6), rs.getString(7),
                store.parse(rs.getString(8)), rs.getBoolean(9)), id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Run not found"));
    }

    @PostMapping("/runs/{id}/executions")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Map<String, UUID> enqueue(@PathVariable UUID id, @RequestBody RunService.Injection request) {
        return Map.of("executionId", runs.inject(id, request));
    }

    record Event(long sequence, String occurredAt, String kind, JsonNode detail, String wireBase64) {}

    private RowMapper<Event> eventRow() {
        return (rs, row) -> new Event(rs.getLong(1), rs.getString(2), rs.getString(3),
                store.parse(rs.getString(4)), rs.getString(5));
    }

    @GetMapping("/runs/{id}/events")
    @Operation(summary = "Read run transcript events", description = "Returns up to 500 events after the supplied sequence number.")
    List<Event> events(@PathVariable UUID id, @RequestParam(defaultValue = "0") long after) {
        return store.jdbc.query("""
                SELECT sequence, occurred_at, kind, detail, wire_base64
                FROM run_event WHERE run_id = ? AND sequence > ? ORDER BY sequence LIMIT 500
                """, eventRow(), id, after);
    }

    @GetMapping(value = "/runs/{id}/report", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Download a JSON run report",
            description = "Includes the run, resolved snapshot, assertion totals, and complete transcript with assertion details.")
    ResponseEntity<StreamingResponseBody> report(@PathVariable UUID id) {
        RunDetails run = run(id);
        long through = store.jdbc.queryForObject(
                "SELECT COALESCE(MAX(sequence), 0) FROM run_event WHERE run_id = ?", Long.class, id);
        String disposition = ContentDisposition.attachment().filename("aprs-run-" + id + ".json").build().toString();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .header("Content-Disposition", disposition).body(output -> writeReport(output, run, through));
    }

    private void writeReport(OutputStream output, RunDetails run, long through) throws IOException {
        var totals = new LinkedHashMap<>(Map.of("PASS", 0L, "FAIL", 0L, "SKIPPED", 0L));
        var mapper = eventRow();
        try (var writer = store.json.getFactory().createGenerator(output)) {
            writer.writeStartObject();
            writer.writeObjectField("run", run);
            writer.writeNumberField("throughSequence", through);
            writer.writeArrayFieldStart("transcript");
            store.jdbc.query("""
                    SELECT sequence, occurred_at, kind, detail, wire_base64 FROM run_event
                    WHERE run_id = ? AND sequence <= ? ORDER BY sequence
                    """, rs -> {
                Event event = mapper.mapRow(rs, 0);
                if (event.kind().equals("ASSERTION")) {
                    totals.computeIfPresent(event.detail().path("result").asText(), (key, count) -> count + 1);
                }
                try {
                    writer.writeObject(event);
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            }, run.id(), through);
            writer.writeEndArray();
            writer.writeObjectField("assertionTotals", totals);
            writer.writeEndObject();
        } catch (UncheckedIOException error) {
            throw error.getCause();
        }
    }

    @PostMapping("/runs/{id}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void stop(@PathVariable UUID id) {
        runs.stop(id);
    }

    @DeleteMapping("/runs/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        runs.delete(id);
    }

    @GetMapping(value = "/aprs/stream", produces = "application/x-ndjson")
    @Operation(summary = "Open the live APRS JSON stream",
            description = "Streams newline-delimited JSON for a run using the JSON profile.")
    ResponseEntity<StreamingResponseBody> stream(@RequestParam UUID run) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON)
                .header("Cache-Control", "no-store").body(runs.stream(run));
    }

    @GetMapping("/aprs/feeds")
    @Operation(summary = "Discover active HTTP NDJSON feeds")
    ResponseEntity<?> feeds() {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(runs.jsonFeeds());
    }

    @GetMapping(value = "/aprs/feeds/{id}/stream", produces = "application/x-ndjson")
    @Operation(summary = "Open a discovered feed")
    ResponseEntity<StreamingResponseBody> feed(@PathVariable UUID id) {
        return stream(id);
    }

    @PostMapping("/aprs/tx")
    @Operation(summary = "Submit a client packet", description = "Requires the run's transmit token as a Bearer credential.")
    ResponseEntity<Map<String, Object>> transmit(@RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @RequestBody JsonNode request, HttpServletRequest transport) {
        JsonTransmission.requireSecureTransport(transport);
        var result = runs.transmitJson(authorization, request);
        return ResponseEntity.status(result.httpStatus()).header("Cache-Control", "no-store").body(result.body());
    }

    @GetMapping("/aprs/tx/{requestId}")
    @Operation(summary = "Look up a transmit result", description = "Requires the same Bearer credential used to submit the packet.")
    ResponseEntity<Map<String, Object>> transmitStatus(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String requestId, HttpServletRequest transport) {
        JsonTransmission.requireSecureTransport(transport);
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(runs.jsonTransmitStatus(authorization, requestId));
    }
}
