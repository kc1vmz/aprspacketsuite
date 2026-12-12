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
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class JsonTransmission {
    static final long STATUS_TTL_MS = TimeUnit.HOURS.toMillis(1);
    private static final int MAX_TNC2_BYTES = 4096;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Map<String, Client> clients = new ConcurrentHashMap<>();

    record Result(int httpStatus, Map<String, Object> body) {}

    record Rejection(String code, String reason) {}

    @FunctionalInterface
    interface Receiver {
        Rejection receive(UUID run, String requestId, PacketWire.Received packet);
    }

    private record Previous(String encoded, String text, JsonNode options, long created, Result result) {}

    private static final class Client {
        final UUID run;
        final long started = System.nanoTime();
        final Map<String, Previous> results = new LinkedHashMap<>();
        final ArrayDeque<Long> requests = new ArrayDeque<>();
        volatile long retiredAt;

        Client(UUID run) {
            this.run = run;
        }
    }

    String open(UUID run) {
        long cutoff = System.currentTimeMillis() - STATUS_TTL_MS;
        clients.values().removeIf(client -> client.retiredAt != 0 && client.retiredAt < cutoff);
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        clients.put(token, new Client(run));
        return token;
    }

    void close(String token) {
        Client client = token == null ? null : clients.get(token);
        if (client != null) client.retiredAt = System.currentTimeMillis();
    }

    Result submit(String authorization, JsonNode request, Receiver receiver) {
        Client client = authenticate(authorization);
        if (!request.isObject() || !"lora-aprs-json".equals(request.path("protocol").asText())
                || !"1".equals(request.path("protocol_version").asText())
                || !"1.0".equals(request.path("schema_version").asText())
                || !"tx_request".equals(request.path("event").asText())
                || request.has("sequence") || request.has("event_id")) {
            throw bad("Invalid TX envelope");
        }
        String requestId = request.path("request_id").asText();
        if (!request.path("request_id").isTextual() || !requestId.matches("[A-Za-z0-9-]{1,128}")) {
            throw bad("Invalid request_id");
        }
        UUID run;
        try {
            run = UUID.fromString(request.path("connection_id").asText());
        } catch (IllegalArgumentException error) {
            throw bad("connection_id must be a run UUID");
        }
        if (!client.run.equals(run)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Token does not allow transmission on this run");
        }

        JsonNode packet = request.path("packet");
        String encoded = packet.path("raw_tnc2_base64").asText();
        JsonNode text = packet.path("tnc2");
        JsonNode options = request.path("options");
        if (!packet.path("raw_tnc2_base64").isTextual() || encoded.length() > (MAX_TNC2_BYTES + 2) / 3 * 4) {
            throw bad("Provide Base64 TNC2 packet bytes up to 4096 bytes");
        }
        String tnc2 = text.isMissingNode() ? null : text.isTextual() ? text.asText() : "";
        synchronized (client) {
            long now = System.currentTimeMillis();
            client.results.values().removeIf(result -> result.created() < now - STATUS_TTL_MS);
            Previous previous = client.results.get(requestId);
            if (previous != null) {
                if (!encoded.equals(previous.encoded()) || !java.util.Objects.equals(tnc2, previous.text())
                        || !options.equals(previous.options())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Request ID was used for different content");
                }
                return previous.result();
            }
            if (client.retiredAt != 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Run is no longer active");
            }
            while (!client.requests.isEmpty() && client.requests.getFirst() <= now - 60_000) client.requests.removeFirst();
            if (client.requests.size() >= 60) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Limit is 60 new requests per minute");
            }
            client.requests.addLast(now);

            PacketWire.Received received = parsePacket(encoded, text, options);
            var result = result(client, requestId, receiver.receive(run, requestId, received));
            client.results.put(requestId, new Previous(encoded, tnc2, options, now, result));
            return result;
        }
    }

    Map<String, Object> status(String authorization, String requestId) {
        Client client = authenticate(authorization);
        synchronized (client) {
            Previous entry = client.results.get(requestId);
            if (entry == null || entry.created() < System.currentTimeMillis() - STATUS_TTL_MS) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown or expired request");
            }
            return entry.result().body();
        }
    }

    private Client authenticate(String authorization) {
        Client client = authorization == null || !authorization.matches("(?i)Bearer [A-Za-z0-9_-]{43}")
                ? null : clients.get(authorization.substring(7));
        if (client == null || (client.retiredAt != 0 && client.retiredAt < System.currentTimeMillis() - STATUS_TTL_MS)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired transmit token");
        }
        return client;
    }

    static void requireSecureTransport(HttpServletRequest request) {
        if (request.isSecure()) return;
        String host = request.getServerName();
        if ((host.equalsIgnoreCase("localhost") || host.matches("127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}")
                || host.equals("::1") || host.equals("[::1]")) && isLoopback(request.getRemoteAddr())) return;
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Remote transmission requires HTTPS");
    }

    private static boolean isLoopback(String address) {
        try {
            return address != null && address.matches("[0-9a-fA-F:.]+") && InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException error) {
            return false;
        }
    }

    private static PacketWire.Received parsePacket(String encoded, JsonNode text, JsonNode options) {
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException error) {
            return invalid(null, null, "Canonical packet Base64 is required");
        }
        String monitor = new String(raw, StandardCharsets.ISO_8859_1);
        if (raw.length > MAX_TNC2_BYTES || !Base64.getEncoder().encodeToString(raw).equals(encoded)) {
            return invalid(null, null, "Canonical packet Base64 up to 4096 bytes is required");
        }
        if (!text.isMissingNode() && (!text.isTextual() || !java.util.Arrays.equals(raw,
                text.textValue().getBytes(StandardCharsets.UTF_8)))) {
            return invalid(raw, monitor, "TNC2 text must match the packet bytes");
        }
        if (!options.isMissingNode() && (!options.isObject()
                || (options.has("append_rxt") && !options.path("append_rxt").equals(com.fasterxml.jackson.databind.node.BooleanNode.FALSE))
                || (options.has("priority") && !Set.of("low", "normal", "high").contains(options.path("priority").asText())))) {
            return invalid(raw, monitor, "Unsupported transmit options");
        }
        return new PacketWire.Received(raw, monitor);
    }

    private static PacketWire.Received invalid(byte[] bytes, String monitor, String message) {
        return new PacketWire.Received(bytes, monitor, new PacketWire.Diagnostic("HTTP TX", message));
    }

    private static Result result(Client client, String requestId, Rejection rejection) {
        var result = new LinkedHashMap<String, Object>();
        result.put("protocol", "lora-aprs-json");
        result.put("protocol_version", "1");
        result.put("schema_version", "1.0");
        result.put("event", "tx_result");
        result.put("boot_id", client.run.toString());
        result.put("uptime_ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - client.started));
        result.put("request_id", requestId);
        result.put("status", rejection == null ? "sent" : "rejected");
        if (rejection != null) {
            result.put("code", rejection.code());
            result.put("reason", rejection.reason());
        }
        return new Result(rejection == null ? 200 : 422, Map.copyOf(result));
    }
}
