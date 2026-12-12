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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class SuiteBuilder {
    private static final int MAX_STEPS = 500;
    private static final int MAX_WAIT = 900;
    private static final int MAX_JUMPS = 1000;
    private static final double EARTH_RADIUS_NAUTICAL_MILES = 3440.065;

    enum Template { WEATHER, MOVING, REPEATER, MESSAGE_EXCHANGE }

    record Location(String latitude, String longitude) {}
    record Weather(String temperature, String nextTemperature, String windDirection, String windSpeed) {}
    record Motion(Integer course, Integer speed) {}
    record Repeater(String objectName, String frequencyMHz, String toneHz, String offsetKHz) {}
    record Exchange(String send, String reply) {}
    record Messages(String client, Integer replyTimeoutSeconds, boolean requireAck, List<Exchange> exchanges) {}
    record Request(Template template, String name, String callsign, UUID groupId, Location location,
                   Integer dutySeconds, Integer runSeconds, Weather weather, Motion motion, Repeater repeater,
                   Messages messages) {}
    record Preview(String name, int transmissions, Long plannedSeconds, List<ResourcePreview> resources,
                   List<String> steps) {}
    record ResourcePreview(String kind, String name) {}
    private record Resource(String kind, SuiteStore.Revision revision) {}
    private record Draft(Preview preview, List<Resource> resources, SuiteStore.Revision suite) {}

    private final SuiteStore store;
    private final SuiteModel model;
    private final ResourceGroups groups;
    private final TransactionTemplate transactions;

    SuiteBuilder(SuiteStore store, SuiteModel model, ResourceGroups groups, PlatformTransactionManager manager) {
        this.store = store;
        this.model = model;
        this.groups = groups;
        transactions = new TransactionTemplate(manager);
    }

    Preview preview(Request request) {
        return draft(request).preview();
    }

    SuiteStore.Revision create(Request request) {
        Draft draft = draft(request);
        synchronized (store) {
            return transactions.execute(transaction -> {
                var folders = new HashMap<String, UUID>();
                for (Resource resource : draft.resources()) {
                    UUID folder = folders.computeIfAbsent(resource.kind(), kind ->
                            groups.ensurePath(new ResourceGroups.GroupPath(kind, List.of(draft.preview().name()))));
                    store.insert(resource.kind(), resource.revision());
                    groups.move(resource.kind(), resource.revision().id(), folder);
                }
                if (request.groupId() == null) return store.insert("suites", draft.suite());
                return groups.createInGroup("suites", request.groupId(), () -> store.insert("suites", draft.suite()));
            });
        }
    }

    private Draft draft(Request request) {
        if (request.template() == null) throw bad("Choose a suite template");
        String name = ResourceGroups.validatePath(new ResourceGroups.GroupPath("suites",
                java.util.Collections.singletonList(request.name()))).path().getFirst();
        if (request.groupId() != null && groups.catalog("suites").groups().stream()
                .noneMatch(group -> group.id().equals(request.groupId()))) {
            throw bad("Choose an existing Suites group or the root");
        }
        String source = callsign(request.callsign(), "Transmitting callsign");
        var plan = new PlanBuilder(name);
        SuiteStore.Reference station = plan.resource("stations", new SuiteModel.Station(source, source, Map.of()));
        long cycles;
        Long plannedSeconds;
        if (request.template() == Template.MESSAGE_EXCHANGE) {
            exchanges(plan, source, request.messages());
            cycles = plan.steps.size();
            plannedSeconds = null;
        } else {
            int duty = requiredRange(request.dutySeconds(), 1, Integer.MAX_VALUE, "Duty cycle");
            int duration = requiredRange(request.runSeconds(), 1, Integer.MAX_VALUE, "Run duration");
            cycles = Math.max(1L, Math.round((double) duration / duty));
            plannedSeconds = cycles * duty;
            int waitSteps = (int) ((duty + (long) MAX_WAIT - 1) / MAX_WAIT);
            long requiredSteps = switch (request.template()) {
                case WEATHER -> cycles == 1 ? 1L + waitSteps : (2 + cycles % 2) * (1L + waitSteps) + (cycles >= 4 ? 1 : 0);
                case REPEATER -> 1L + waitSteps + (cycles > 1 ? 1 : 0);
                case MOVING -> cycles * (1L + waitSteps);
                case MESSAGE_EXCHANGE -> throw new IllegalStateException();
            };
            if (requiredSteps > MAX_STEPS
                    || (request.template() == Template.REPEATER && cycles > MAX_JUMPS + 1)
                    || (request.template() == Template.WEATHER && cycles / 2 > MAX_JUMPS + 1)) {
                throw bad("This schedule exceeds the suite step or jump limit. Shorten the run or adjust the duty cycle.");
            }
            var location = location(request.location());
            switch (request.template()) {
                case WEATHER -> weather(plan, location, duty, (int) cycles, request.weather());
                case MOVING -> moving(plan, location, duty, (int) cycles, request.motion());
                case REPEATER -> repeater(plan, location, duty, (int) cycles, request.repeater());
                case MESSAGE_EXCHANGE -> throw new IllegalStateException();
            }
        }

        var suite = new SuiteModel.Suite(name, "Built from the " + templateName(request.template()) + " template.",
                1, List.of(station), List.copyOf(plan.steps));
        model.resolve(suite, null, plan::lookup);
        var preview = new Preview(name, (int) cycles, plannedSeconds, List.copyOf(plan.previews), List.copyOf(plan.labels));
        return new Draft(preview, List.copyOf(plan.resources.values()),
                new SuiteStore.Revision(UUID.randomUUID(), 1, store.json.valueToTree(suite)));
    }

    private static void weather(PlanBuilder plan, Map<String, String> location, int duty, int cycles, Weather weather) {
        if (weather == null) throw bad("Provide weather readings");
        Map<String, String> firstFields = weatherFields(location, weather, weather.temperature());
        var first = plan.packet("Weather reading 1", "weather", firstFields);
        UUID firstStep = plan.send(first, null);
        plan.waitFor(duty);
        if (cycles == 1) return;
        var second = plan.packet("Weather reading 2", "weather", weatherFields(location, weather, weather.nextTemperature()));
        plan.send(second, null);
        plan.waitFor(duty);
        plan.loop(firstStep, cycles / 2 - 1);
        if (cycles % 2 != 0) {
            plan.send(first, null);
            plan.waitFor(duty);
        }
    }

    private static Map<String, String> weatherFields(Map<String, String> location, Weather weather, String temperature) {
        if (temperature == null || temperature.isBlank()) throw bad("Provide a temperature for each weather reading");
        var fields = new LinkedHashMap<>(location);
        fields.put("temperature", temperature);
        putOptional(fields, "windDirection", weather.windDirection());
        putOptional(fields, "windSpeed", weather.windSpeed());
        return fields;
    }

    private static void moving(PlanBuilder plan, Map<String, String> location, int duty, int cycles, Motion motion) {
        if (motion == null) throw bad("Provide a course and speed");
        int course = requiredRange(motion.course(), 0, 360, "Course");
        int speed = requiredRange(motion.speed(), 1, 999, "Speed");
        double latitude = Math.toRadians(Double.parseDouble(location.get("latitude")));
        double longitude = Math.toRadians(Double.parseDouble(location.get("longitude")));
        double courseRadians = Math.toRadians(course);
        for (int index = 0; index < cycles; index++) {
            double distance = speed * (double) duty * index / 3600 / EARTH_RADIUS_NAUTICAL_MILES;
            // Compute every fix from the same origin and course along a great circle.
            double north = Math.asin(Math.clamp(Math.sin(latitude) * Math.cos(distance)
                    + Math.cos(latitude) * Math.sin(distance) * Math.cos(courseRadians), -1, 1));
            double east = longitude + Math.atan2(Math.sin(courseRadians) * Math.sin(distance) * Math.cos(latitude),
                    Math.cos(distance) - Math.sin(latitude) * Math.sin(north));
            double longitudeDegrees = (Math.toDegrees(east) + 540) % 360 - 180;
            var fields = Map.of("latitude", decimalDegrees(Math.toDegrees(north)), "longitude", decimalDegrees(longitudeDegrees),
                    "symbolTable", "/", "symbol", ">", "course", Integer.toString(course), "speed", Integer.toString(speed));
            plan.send(plan.packet("Position " + (index + 1), "position", fields), null);
            plan.waitFor(duty);
        }
    }

    private static String decimalDegrees(double value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    private static void repeater(PlanBuilder plan, Map<String, String> location, int duty, int cycles, Repeater repeater) {
        if (repeater == null) throw bad("Provide the repeater details");
        var fields = new LinkedHashMap<>(location);
        fields.put("symbol", "r");
        fields.put("objectName", PacketFormats.pattern(repeater.objectName(), "[ -~]{1,9}", "Repeater Object name"));
        fields.put("timestamp", "now");
        fields.put("frequencyMHz", PacketFormats.pattern(repeater.frequencyMHz(), "[0-9]{1,3}(?:\\.[0-9]{1,3})?", "Frequency (MHz)"));
        putOptional(fields, "toneHz", repeater.toneHz());
        putOptional(fields, "offsetKHz", repeater.offsetKHz());
        UUID first = plan.send(plan.packet("Repeater advertisement", "object-live", fields), null);
        plan.waitFor(duty);
        plan.loop(first, cycles - 1);
    }

    private static void exchanges(PlanBuilder plan, String source, Messages messages) {
        if (messages == null || messages.exchanges() == null || messages.exchanges().isEmpty()
                || messages.exchanges().size() > MAX_STEPS) {
            throw bad("Provide 1–500 message exchanges");
        }
        String client = callsign(messages.client(), "Client callsign");
        if (source.equals(client)) throw bad("Use different transmitting and client callsigns");
        int timeout = requiredRange(messages.replyTimeoutSeconds(), 1, 300, "Reply timeout") * 1000;
        for (int index = 0; index < messages.exchanges().size(); index++) {
            Exchange exchange = messages.exchanges().get(index);
            if (exchange == null) throw bad("Provide text for every exchange");
            String send = PacketFormats.pattern(exchange.send(), "[ -~&&[^{}|~]]{1,67}", "Outbound message");
            String reply = PacketFormats.pattern(exchange.reply(), "[ -~&&[^{}|~]]{1,67}", "Expected reply");
            if (send.isBlank() || reply.isBlank()) throw bad("Message and reply text cannot be blank");
            int number = index + 1;
            String messageId = Integer.toString(number);
            var packetFields = new LinkedHashMap<>(Map.of("addressee", client, "text", send));
            SuiteModel.Expectation expectation;
            if (messages.requireAck()) {
                packetFields.put("messageId", messageId);
                expectation = new SuiteModel.Expectation("ACK and reply " + number, SuiteModel.Policy.REQUIRED,
                        SuiteModel.Match.MULTIPLE_PACKETS, timeout, null, null, null, null, false, null, null,
                        List.of(new SuiteModel.PacketCriteria(ResponsePackets.Type.ACK, client, source, Map.of("messageId", messageId)),
                                new SuiteModel.PacketCriteria(ResponsePackets.Type.MESSAGE, client, source, Map.of("messageText", reply))));
            } else {
                expectation = new SuiteModel.Expectation("Reply " + number, SuiteModel.Policy.REQUIRED,
                        SuiteModel.Match.PACKET, timeout, client, source, null, null, false,
                        ResponsePackets.Type.MESSAGE, Map.of("messageText", reply), null);
            }
            var packet = plan.packet("Message " + number, messages.requireAck() ? "message-numbered" : "message", packetFields);
            plan.send(packet, plan.resource("expectations", expectation));
        }
    }

    private static Map<String, String> location(Location location) {
        if (location == null) throw bad("Provide a starting location");
        return Map.of("latitude", PacketFormats.decimalCoordinate(location.latitude(), true).toPlainString(),
                "longitude", PacketFormats.decimalCoordinate(location.longitude(), false).toPlainString(), "symbolTable", "/");
    }

    private static void putOptional(Map<String, String> fields, String key, String value) {
        if (value != null && !value.isBlank()) fields.put(key, value.strip());
    }

    private static String callsign(String value, String label) {
        String callsign = PacketFormats.pattern(value == null ? null : value.strip().toUpperCase(Locale.ROOT),
                "[A-Z0-9]{1,6}(?:-(?:[0-9]|1[0-5]))?", label + " (1–6 characters with optional SSID 0–15)");
        return callsign.endsWith("-0") ? callsign.substring(0, callsign.length() - 2) : callsign;
    }

    private static int requiredRange(Integer value, int minimum, int maximum, String name) {
        if (value == null || value < minimum || value > maximum) throw bad(name + " must be between " + minimum + " and " + maximum);
        return value;
    }

    private static String templateName(Template template) {
        return switch (template) {
            case WEATHER -> "weather station";
            case MOVING -> "moving station";
            case REPEATER -> "repeater advertisement";
            case MESSAGE_EXCHANGE -> "message exchange";
        };
    }

    private final class PlanBuilder {
        private final Map<UUID, Resource> resources = new LinkedHashMap<>();
        private final List<ResourcePreview> previews = new ArrayList<>();
        private final List<SuiteModel.Step> steps = new ArrayList<>();
        private final List<String> labels = new ArrayList<>();
        private final String suiteName;

        PlanBuilder(String suiteName) {
            this.suiteName = suiteName;
        }

        SuiteStore.Reference resource(String kind, Object value) {
            var document = (com.fasterxml.jackson.databind.node.ObjectNode) store.json.valueToTree(value);
            String name = suiteName + " · " + document.path("name").asText();
            document.put("name", name);
            model.validate(kind, document);
            var revision = new SuiteStore.Revision(UUID.randomUUID(), 1, document);
            resources.put(revision.id(), new Resource(kind, revision));
            previews.add(new ResourcePreview(kind, name));
            return new SuiteStore.Reference(revision.id(), revision.revision());
        }

        SuiteStore.Reference packet(String name, String formatId, Map<String, String> fields) {
            var format = PacketFormats.get(formatId, 1);
            return resource("packets", new SuiteModel.Packet(name, format.type(), format.label(),
                    SuiteModel.Conformance.SPEC_COMPLIANT, name, "APRS", "", null, null, null, null,
                    formatId, format.version(), fields, null, null, null, null));
        }

        SuiteStore.Revision lookup(String kind, SuiteStore.Reference reference) {
            var resource = resources.get(reference.id());
            if (resource == null || !resource.kind().equals(kind) || reference.revision() != 1) {
                throw new IllegalStateException("Builder generated an invalid resource reference");
            }
            return resource.revision();
        }

        UUID send(SuiteStore.Reference packet, SuiteStore.Reference expectation) {
            UUID stepId = UUID.randomUUID();
            steps.add(new SuiteModel.Step(1, 0, packet, expectation, null, null, null,
                    SuiteModel.StepType.SEND, stepId, null, null, null));
            String label = "Send " + lookup("packets", packet).document().path("description").asText();
            labels.add(expectation == null ? label : label + " and check the response");
            return stepId;
        }

        void waitFor(int seconds) {
            for (int remaining = seconds; remaining > 0; remaining -= MAX_WAIT) {
                int duration = Math.min(remaining, MAX_WAIT);
                steps.add(new SuiteModel.Step(0, 0, null, null, null, null, null,
                        SuiteModel.StepType.WAIT, UUID.randomUUID(), duration, null, null));
                labels.add("Wait " + duration + " seconds");
            }
        }

        void loop(UUID target, int jumps) {
            if (jumps <= 0) return;
            steps.add(new SuiteModel.Step(0, 0, null, null, null, null, null,
                    SuiteModel.StepType.GOTO, UUID.randomUUID(), null, target, jumps));
            labels.add("Go to step 1 · " + jumps + (jumps == 1 ? " repeat" : " repeats"));
        }
    }
}
