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

import static com.kc1vmz.aprs.suite.SuiteStore.bad;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import org.springframework.stereotype.Component;

@Component
class SuiteModel {
    enum Profile { KISS, TNC2, TNC2_COMMAND, APRS_IS, JSON }
    enum Policy { REQUIRED, OPTIONAL, FORBIDDEN }
    enum Match { EXACT, ACK, REJ, MESSAGE, PACKET, MULTIPLE_PACKETS }
    enum Conformance { SPEC_COMPLIANT, OBSERVED_DEVIATION, MALFORMED }
    enum StepType { SEND, WAIT, GOTO }

    record Packet(String name, String type, String variant, Conformance conformance,
                  String description, String destination, String path, String payload, String payloadBase64,
                  Set<Profile> profiles, Map<Profile, String> wireBase64, String format, Integer formatVersion,
                  Map<String, String> fields, Set<String> stationFields, SuiteStore.Reference innerPacket,
                  SuiteStore.Reference innerStation, WrappedPacket wrapped) {
        byte[] wire(Profile profile) {
            if (wireBase64 == null || !wireBase64.containsKey(profile)) {
                return null;
            }
            try {
                byte[] bytes = Base64.getDecoder().decode(wireBase64.get(profile));
                if (bytes.length > 0 && bytes.length <= 16384) {
                    return bytes;
                }
            } catch (IllegalArgumentException | NullPointerException ignored) {
                // Report invalid fixture data through the resource validation API.
            }
            throw bad("Wire overrides must contain 1–16384 Base64-encoded bytes");
        }

        byte[] bytes() {
            if ((payload == null) == (payloadBase64 == null)) {
                throw bad("Specify exactly one of payload or payloadBase64");
            }
            try {
                return payload == null ? Base64.getDecoder().decode(payloadBase64)
                        : payload.getBytes(StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw bad("Invalid Base64 payload");
            }
        }

        boolean structured() {
            return format != null;
        }

        Packet materialize(Instant instant) {
            if (!structured()) {
                return this;
            }
            if (wrapped != null) {
                var payload = new ByteArrayOutputStream();
                payload.write('}');
                payload.writeBytes(PacketWire.monitor(wrapped.source(), wrapped.packet().materialize(instant)));
                if (payload.size() > 256) {
                    throw bad("Third-party information field must fit in 256 bytes");
                }
                return withValues(destination, path, fields, null,
                        Base64.getEncoder().encodeToString(payload.toByteArray()));
            }
            var values = new LinkedHashMap<>(fields);
            if (!values.getOrDefault("timestamp", "").isEmpty()) {
                values.put("timestamp", PacketFormats.timestamp(values.get("timestamp"), instant));
            }
            if ("now".equals(values.get("weatherTime"))) {
                values.put("weatherTime", WeatherFormats.monthDay("now", instant));
            }
            if ("now".equals(values.get("nmeaTime"))) {
                values.put("nmeaTime", DateTimeFormatter.ofPattern("HH:mm:ss", java.util.Locale.ROOT)
                        .withZone(ZoneOffset.UTC).format(instant));
            }
            if ("now".equals(values.get("nmeaDate"))) {
                values.put("nmeaDate", instant.atOffset(ZoneOffset.UTC).toLocalDate().toString());
            }
            var definition = PacketFormats.get(format, formatVersion);
            if (format.equals("user-defined")) {
                String encoded = Base64.getEncoder().encodeToString(PacketFormats.userDefined(values));
                return withValues(destination, path, values, null, encoded);
            }
            String rendered = PacketFormats.render(definition, values, instant);
            String target = definition.generatedDestination() ? PacketFormats.generatedDestination(definition, values) : destination;
            return withValues(target, path, values, rendered, null);
        }

        Packet withValues(String destination, String path, Map<String, String> values, String rendered, String encoded) {
            return new Packet(name, type, variant, conformance, description, destination, path, rendered, encoded,
                    profiles, wireBase64, format, formatVersion, values, Set.of(), innerPacket, innerStation, wrapped);
        }

        Packet withWrapped(SuiteStore.Reference reference, WrappedPacket value) {
            return new Packet(name, type, variant, conformance, description, destination, path, null, null,
                    profiles, wireBase64, format, formatVersion, fields, Set.of(), reference, innerStation, value);
        }
    }

    record WrappedPacket(String source, Packet packet) {}
    record Station(String name, String callsign, Map<String, String> defaults) {}
    record PacketCriteria(ResponsePackets.Type packetType, String from, String to, Map<String, String> fields) {}
    record Expectation(String name, Policy policy, Match match, long timeoutMillis,
                       String from, String to, String messageId, String exact, boolean usePacketMessageId,
                       ResponsePackets.Type packetType, Map<String, String> fields, List<PacketCriteria> packets) {}
    record Step(int station, long delayMillis, SuiteStore.Reference packet, SuiteStore.Reference expectation,
                SuiteStore.Reference reply, Map<String, String> overrides, Map<String, String> replyOverrides,
                StepType type, UUID stepId, Integer waitSeconds, UUID targetStepId, Integer jumps) {
        StepType kind() {
            return type == null ? StepType.SEND : type;
        }
    }
    record Suite(String name, String description, int stationCount, List<SuiteStore.Reference> stations,
                 List<Step> steps) {}
    record ResolvedStep(String source, long delayMillis, Packet packet, Expectation expectation, Packet reply,
                        Step references, Integer targetIndex) {}
    record Plan(String name, List<String> stations, List<ResolvedStep> steps) {}

    private final SuiteStore store;

    SuiteModel(SuiteStore store) {
        this.store = store;
    }

    void validate(String kind, JsonNode document) {
        if (!document.isObject() || !document.path("name").isTextual() || document.path("name").asText().isBlank()) {
            throw bad("A resource requires a name");
        }
        switch (kind) {
            case "packets" -> validatePacket(store.model(document, Packet.class), store::resolveReference);
            case "stations" -> {
                Station station = store.model(document, Station.class);
                address(station.callsign());
                validateKeys(station.defaults(), PacketFormats.STATION_FIELDS, "station default");
                if (station.defaults() != null) {
                    validateRoute(station.defaults().get("destination"), station.defaults().get("path"));
                }
            }
            case "expectations" -> validateExpectation(store.model(document, Expectation.class));
            case "suites" -> resolve(store.model(document, Suite.class), null);
            default -> throw bad("Unknown resource type");
        }
    }

    Plan resolve(Suite suite, Profile profile) {
        synchronized (store) {
            return resolve(suite, profile, store::resolveReference);
        }
    }

    Plan resolve(Suite suite, Profile profile, BiFunction<String, SuiteStore.Reference, SuiteStore.Revision> lookup) {
        if (suite.stationCount() < 1 || suite.stationCount() > 100 || suite.steps() == null
                || suite.steps().size() > 500) {
            throw bad("Provide 1–100 stations and up to 500 steps");
        }
        if (profile != null && suite.steps().isEmpty()) {
            throw bad("Add a step before running this suite");
        }
        List<Station> stations = new ArrayList<>();
        if (suite.stations() != null) {
            for (var reference : suite.stations()) {
                stations.add(store.model(lookup.apply("stations", reference).document(), Station.class));
            }
        }
        if (stations.size() > suite.stationCount()) {
            throw bad("The station roster exceeds stationCount");
        }
        Set<String> identities = new HashSet<>(stations.stream().map(Station::callsign).toList());
        if (identities.size() != stations.size()) {
            throw bad("Station callsigns must be unique");
        }
        for (int number = 1; stations.size() < suite.stationCount(); number++) {
            String callsign = "N0T%03d".formatted(number);
            if (identities.add(callsign)) {
                stations.add(new Station(callsign, callsign, null));
            }
        }
        List<ResolvedStep> steps = new ArrayList<>();
        Map<UUID, Integer> positions = new LinkedHashMap<>();
        for (Step step : suite.steps()) {
            int index = steps.size();
            if (step == null) {
                throw bad("Step " + (index + 1) + " is missing");
            }
            if (step.stepId() != null && positions.putIfAbsent(step.stepId(), index) != null) {
                throw bad("Step IDs must be unique");
            }
            if (step.kind() != StepType.SEND) {
                steps.add(resolveControlStep(step, index, positions));
                continue;
            }
            if (step.station() < 1 || step.station() > stations.size()
                    || step.delayMillis() < 0 || step.delayMillis() > 300_000) {
                throw bad("Each step needs a valid 1-based station and delay of up to five minutes");
            }
            var packetRevision = lookup.apply("packets", step.packet());
            Packet packet = store.model(packetRevision.document(), Packet.class);
            Expectation expectation = step.expectation() == null ? null
                    : store.model(lookup.apply("expectations", step.expectation()).document(), Expectation.class);
            var replyRevision = step.reply() == null ? null : lookup.apply("packets", step.reply());
            Packet reply = replyRevision == null ? null : store.model(replyRevision.document(), Packet.class);
            Station station = stations.get(step.station() - 1);
            String source = station.callsign();
            packet = prepare(profile, source, packet, station, step.overrides(), lookup);
            expectation = correlate(expectation, packet, source);
            if (reply != null) {
                if (expectation == null || expectation.policy() == Policy.FORBIDDEN) {
                    throw bad("A scripted reply requires a required or optional response expectation");
                }
                reply = prepare(profile, source, reply, station, step.replyOverrides(), lookup);
            }
            var references = new Step(step.station(), step.delayMillis(), reference(packetRevision), step.expectation(),
                    replyRevision == null ? null : reference(replyRevision), step.overrides(), step.replyOverrides(),
                    StepType.SEND, step.stepId(), null, null, null);
            steps.add(new ResolvedStep(source, step.delayMillis(), packet, expectation, reply, references, null));
        }
        return new Plan(suite.name(), stations.stream().map(Station::callsign).toList(), steps);
    }

    private static ResolvedStep resolveControlStep(Step step, int index, Map<UUID, Integer> positions) {
        if (step.packet() != null || step.expectation() != null || step.reply() != null || step.station() != 0
                || step.delayMillis() != 0 || step.overrides() != null || step.replyOverrides() != null) {
            throw bad("Step " + (index + 1) + " cannot combine packet and control settings");
        }
        if (step.kind() == StepType.WAIT) {
            if (step.waitSeconds() == null || step.waitSeconds() < 1 || step.waitSeconds() > 900
                    || step.targetStepId() != null || step.jumps() != null) {
                throw bad("Wait step " + (index + 1) + " needs a duration from 1 to 900 seconds");
            }
            return new ResolvedStep(null, step.waitSeconds() * 1000L, null, null, null, step, null);
        }
        Integer target = positions.get(step.targetStepId());
        if (target == null || target >= index || step.waitSeconds() != null) {
            throw bad("Go to step " + (index + 1) + " must target an earlier step");
        }
        if (step.jumps() != null && (step.jumps() < 1 || step.jumps() > 1000)) {
            throw bad("Go to step " + (index + 1) + " needs a jump count from 1 to 1000");
        }
        return new ResolvedStep(null, 0, null, null, null, step, target);
    }

    private static SuiteStore.Reference reference(SuiteStore.Revision revision) {
        return new SuiteStore.Reference(revision.id(), revision.revision());
    }

    ResolvedStep resolveInjection(Profile profile, String source, SuiteStore.Reference fixture, JsonNode document,
                                  SuiteStore.Reference expectationReference, SuiteStore.Reference stationReference,
                                  Map<String, String> overrides) {
        Station station = stationReference == null ? null : resource("stations", stationReference, Station.class);
        if (source == null && station != null) {
            source = station.callsign();
        }
        address(source);
        if ((fixture == null) == (document == null)) {
            throw bad("Provide either a packet revision or an inline packet");
        }
        Packet packet;
        if (fixture != null) {
            packet = resource("packets", fixture, Packet.class);
        } else {
            validate("packets", document);
            packet = store.model(document, Packet.class);
        }
        packet = prepare(profile, source, packet, station, overrides, store::resolveReference);
        Expectation expectation = expectationReference == null ? null
                : resource("expectations", expectationReference, Expectation.class);
        return new ResolvedStep(source, 0, packet, correlate(expectation, packet, source), null,
                new Step(1, 0, fixture, expectationReference, null, overrides, null, StepType.SEND,
                        null, null, null, null), null);
    }

    private Packet prepare(Profile profile, String source, Packet packet, Station station, Map<String, String> overrides,
                           BiFunction<String, SuiteStore.Reference, SuiteStore.Revision> lookup) {
        if (packet.structured()) {
            Map<String, String> defaults = station == null || station.defaults() == null ? Map.of() : station.defaults();
            packet = resolveFields(packet, defaults, overrides);
            if (TelemetryFormats.metadata(packet.format()) && packet.fields().getOrDefault("addressee", "").isEmpty()) {
                packet.fields().put("addressee", profile == Profile.KISS ? source.toUpperCase(Locale.ROOT) : source);
            }
            if ("third-party".equals(packet.format())) {
                packet = prepareWrapper(packet, source, profile, lookup);
            }
            validateRoute(packet.destination(), packet.path());
        } else if (overrides != null && !overrides.isEmpty()) {
            throw bad("Field overrides require a structured packet");
        }
        if (profile != null && packet.profiles() != null && !packet.profiles().contains(profile)) {
            throw bad("Packet " + packet.name() + " is unavailable for " + profile);
        }
        if (profile == Profile.APRS_IS && "query-general".equals(packet.format())) {
            throw bad("General APRS queries are RF-only; choose KISS, TNC2 or a JSON RF replay");
        }
        Packet rendered = packet.materialize(Instant.now());
        if (("user-defined".equals(packet.format()) || packet.wrapped() != null)
                && (profile == Profile.TNC2 || profile == Profile.TNC2_COMMAND
                || profile == Profile.APRS_IS)) {
            for (byte value : rendered.bytes()) {
                if (value == '\r' || value == '\n') {
                    throw bad("Packet data containing CR or LF requires KISS or JSON");
                }
            }
        }
        if (profile == Profile.KISS && packet.wire(profile) == null) {
            PacketWire.kiss(source, rendered);
        }
        return packet;
    }

    private Packet prepareWrapper(Packet wrapper, String gateway, Profile profile,
                                  BiFunction<String, SuiteStore.Reference, SuiteStore.Revision> lookup) {
        var revision = lookup.apply("packets", wrapper.innerPacket());
        Packet inner = store.model(revision.document(), Packet.class);
        if ("third-party".equals(inner.format()) || (inner.wireBase64() != null && !inner.wireBase64().isEmpty())) {
            throw bad("Choose an inner packet without a third-party wrapper or wire override");
        }
        Station innerStation = wrapper.innerStation() == null ? null
                : store.model(lookup.apply("stations", wrapper.innerStation()).document(), Station.class);
        String source = wrapper.fields().getOrDefault("innerSource", "");
        if (source.isEmpty() && innerStation != null) {
            source = innerStation.callsign();
        }
        address(source);
        if (source.length() > 9) {
            throw bad("Inner source must be at most nine characters");
        }
        inner = prepare(null, source, inner, innerStation, null, lookup);
        String path = switch (wrapper.fields().getOrDefault("innerPathMode", "gateway")) {
            case "gateway" -> "TCPIP," + (profile == Profile.KISS ? gateway.toUpperCase(Locale.ROOT) : gateway) + "*";
            case "fixture" -> inner.path();
            case "custom" -> wrapper.fields().getOrDefault("innerPath", "");
            default -> throw bad("Choose a valid inner path mode");
        };
        validateRoute(inner.destination(), path);
        inner = inner.withValues(inner.destination(), path, inner.fields(), inner.payload(), inner.payloadBase64());
        byte[] information = inner.materialize(Instant.now()).bytes();
        if (information.length == 0 || information[0] == '}') {
            throw bad("A third-party packet cannot be wrapped again");
        }
        return wrapper.withWrapped(reference(revision), new WrappedPacket(source, inner));
    }

    private static Packet resolveFields(Packet packet, Map<String, String> defaults, Map<String, String> overrides) {
        var format = PacketFormats.get(packet.format(), packet.formatVersion());
        Set<String> keys = new HashSet<>(format.fields().stream().map(PacketFormats.Field::key).toList());
        keys.add("path");
        if (!format.generatedDestination()) {
            keys.add("destination");
        }
        validateKeys(overrides, keys, "override");
        var values = new LinkedHashMap<String, String>();
        values.put("destination", packet.destination() == null ? "APRS" : packet.destination());
        values.put("path", packet.path() == null ? "" : packet.path());
        if (packet.fields() != null) {
            values.putAll(packet.fields());
        }
        for (String key : packet.stationFields() == null ? Set.<String>of() : packet.stationFields()) {
            if (overrides != null && overrides.containsKey(key)) {
                continue;
            }
            if (!defaults.containsKey(key)) {
                throw bad("Station has no default for " + key);
            }
            values.put(key, defaults.get(key));
        }
        if (overrides != null) {
            values.putAll(overrides);
        }
        String destination = values.remove("destination");
        String path = values.remove("path");
        return packet.withValues(destination, path, values, null, null);
    }

    private static Expectation correlate(Expectation expectation, Packet packet, String source) {
        if (expectation == null || !expectation.usePacketMessageId()) {
            return expectation;
        }
        if (!packet.structured() || !Set.of("message-numbered", "message-reply-ack").contains(packet.format())) {
            throw bad("Deriving the response ID requires a structured numbered message");
        }
        return new Expectation(expectation.name(), expectation.policy(), expectation.match(), expectation.timeoutMillis(),
                expectation.from() == null ? packet.fields().get("addressee") : expectation.from(),
                expectation.to() == null ? source : expectation.to(),
                packet.fields().get("messageId"), expectation.exact(), true, expectation.packetType(), expectation.fields(), null);
    }

    private <T> T resource(String kind, SuiteStore.Reference reference, Class<T> type) {
        return store.model(store.get(kind, reference).document(), type);
    }

    void validatePacket(Packet packet, BiFunction<String, SuiteStore.Reference, SuiteStore.Revision> lookup) {
        if (packet.type() == null || packet.type().isBlank() || packet.description() == null
                || packet.description().isBlank() || packet.conformance() == null) {
            throw bad("Provide type, conformance and description");
        }
        if (packet.wrapped() != null || (!"third-party".equals(packet.format())
                && (packet.innerPacket() != null || packet.innerStation() != null))) {
            throw bad("Provide inner references only on a third-party fixture");
        }
        if (packet.structured()) {
            validateStructured(packet, lookup);
            return;
        }
        address(packet.destination());
        validateRoute(packet.destination(), packet.path());
        byte[] bytes = packet.bytes();
        if (packet.wireBase64() != null) {
            if (packet.wireBase64().containsKey(Profile.JSON)) {
                throw bad("JSON wire records are generated by the run");
            }
            packet.wireBase64().keySet().forEach(packet::wire);
        }
        if (bytes.length == 0 || bytes.length > 4096) {
            throw bad("Payload must contain 1–4096 bytes");
        }
        for (byte value : bytes) {
            if (value == '\r' || value == '\n') {
                throw bad("Packet payloads must fit on one monitor line");
            }
        }
    }

    private void validateStructured(Packet packet, BiFunction<String, SuiteStore.Reference, SuiteStore.Revision> lookup) {
        var format = PacketFormats.get(packet.format(), packet.formatVersion());
        if (!format.type().equals(packet.type()) || packet.payload() != null || packet.payloadBase64() != null
                || packet.wireBase64() != null || packet.conformance() != Conformance.SPEC_COMPLIANT) {
            throw bad("Structured fixtures require the format's packet type and spec-compliant fields without raw bytes");
        }
        Set<String> keys = new HashSet<>(format.fields().stream().map(PacketFormats.Field::key).toList());
        validateKeys(packet.fields(), keys, "packet field");
        keys.add("path");
        if (!format.generatedDestination()) {
            keys.add("destination");
        }
        if (packet.stationFields() != null && (!keys.containsAll(packet.stationFields())
                || !PacketFormats.STATION_FIELDS.containsAll(packet.stationFields()))) {
            throw bad("This format does not support one of the selected station fields");
        }
        var defaults = Map.of("latitude", "0", "longitude", "0", "symbolTable", "/", "symbol", ">",
                "destination", "APRS", "path", "");
        Packet resolved = resolveFields(packet, defaults, null);
        validateRoute(resolved.destination(), resolved.path());
        if ("third-party".equals(packet.format())) {
            resolved = prepareWrapper(resolved, "N0T001", null, lookup);
        }
        resolved.materialize(Instant.now());
    }

    private static void validateKeys(Map<String, String> values, Set<String> allowed, String label) {
        if (values == null) {
            return;
        }
        for (var entry : values.entrySet()) {
            if (!allowed.contains(entry.getKey()) || entry.getValue() == null) {
                throw bad("Invalid " + label + ": " + entry.getKey());
            }
        }
    }

    private static void validateRoute(String destination, String path) {
        if (destination != null) {
            address(destination);
        }
        if (path != null && !path.isEmpty()) {
            for (String hop : path.split(",", -1)) {
                address(hop.endsWith("*") ? hop.substring(0, hop.length() - 1) : hop);
            }
        }
    }

    private static void validateExpectation(Expectation expectation) {
        if (expectation.policy() == null || expectation.match() == null || expectation.timeoutMillis() < 1
                || expectation.timeoutMillis() > 300_000) {
            throw bad("Provide a policy, match type and timeout of 1–300000 milliseconds");
        }
        if (expectation.match() == Match.EXACT && (expectation.exact() == null || expectation.exact().isEmpty())) {
            throw bad("An EXACT expectation needs an exact monitor line");
        }
        if (expectation.match() == Match.PACKET) {
            ResponsePackets.validate(expectation.packetType(), expectation.fields());
        }
        if (expectation.match() == Match.MULTIPLE_PACKETS) {
            if (expectation.packets() == null || expectation.packets().size() < 2 || expectation.packets().size() > 32) {
                throw bad("Provide 2–32 packet criteria for a multiple-packet expectation");
            }
            for (PacketCriteria criteria : expectation.packets()) {
                if (criteria == null) {
                    throw bad("Each packet criterion must specify a response packet type");
                }
                ResponsePackets.validate(criteria.packetType(), criteria.fields());
            }
        } else if (expectation.packets() != null && !expectation.packets().isEmpty()) {
            throw bad("Packet criteria lists require a multiple-packet expectation");
        }
        if (expectation.usePacketMessageId() && expectation.match() != Match.ACK && expectation.match() != Match.REJ) {
            throw bad("Deriving the response ID requires an ACK or REJ expectation");
        }
    }

    private static void address(String value) {
        if (value == null || !value.matches("[A-Za-z0-9]{1,9}(?:-[A-Za-z0-9]{1,2})?")) {
            throw bad("Invalid APRS address: " + value);
        }
    }
}
