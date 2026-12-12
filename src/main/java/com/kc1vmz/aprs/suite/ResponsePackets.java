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

import static com.kc1vmz.aprs.suite.PacketFormats.pattern;
import static com.kc1vmz.aprs.suite.SuiteStore.bad;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

final class ResponsePackets {
    enum Type { POSITION, STATUS, WEATHER, CAPABILITIES, TRACE, OBJECT, ITEM, MESSAGE, BULLETIN, ACK }
    record Decoded(Type type, Map<String, String> fields) {}
    record Difference(String field, String expected, String observed) {}
    record Observation(String monitor, long sequence) {}

    static final class PacketMatches {
        private record Candidate(Observation response, Decoded decoded) {}

        private final List<SuiteModel.PacketCriteria> criteria;
        private final Candidate[] assigned;

        PacketMatches(List<SuiteModel.PacketCriteria> criteria) {
            this.criteria = criteria;
            assigned = new Candidate[criteria.size()];
        }

        boolean accept(Observation response) {
            Decoded decoded = decode(response.monitor());
            if (decoded == null) return false;
            assign(new Candidate(response, decoded), new boolean[assigned.length]);
            for (Candidate candidate : assigned) {
                if (candidate == null) return false;
            }
            return true;
        }

        List<String> observed() {
            var packets = new ArrayList<String>(assigned.length);
            for (Candidate candidate : assigned) {
                packets.add(candidate == null ? null : candidate.response().monitor());
            }
            return packets;
        }

        List<Long> observedSequences() {
            var sequences = new ArrayList<Long>(assigned.length);
            for (Candidate candidate : assigned) {
                sequences.add(candidate == null ? null : candidate.response().sequence());
            }
            return sequences;
        }

        // Reassign an earlier packet when it also fits another criterion.
        private boolean assign(Candidate packet, boolean[] visited) {
            for (int index = 0; index < assigned.length; index++) {
                if (visited[index] || !matches(criteria.get(index), packet.decoded())) continue;
                visited[index] = true;
                if (assigned[index] == null || assign(assigned[index], visited)) {
                    assigned[index] = packet;
                    return true;
                }
            }
            return false;
        }
    }

    private static final Pattern HEADER = Pattern.compile(
            "^([A-Za-z0-9]+(?:-[A-Za-z0-9]{1,2})?)>([A-Za-z0-9]+(?:-[A-Za-z0-9]{1,2})?)(?:,([^:]+))?:");
    private static final Pattern TIMESTAMP = Pattern.compile("^[0-9]{6}[zh/]");
    private static final Pattern OBJECT_HEADER = Pattern.compile("^;([ -~]{9})([*_])([0-9]{6}[zh/])");
    private static final Pattern ITEM_HEADER = Pattern.compile("^\\)([ -~&&[^!_]]{3,9})([!_])");
    private static final Pattern SIGNPOST = Pattern.compile("^\\{([!-~&&[^{}]]{1,3})}");
    private static final Pattern AREA = Pattern.compile("^([0-9])([0-9]{2})(/[0-9]|1[0-5])([0-9]{2})");
    private static final Pattern AREA_CORRIDOR = Pattern.compile("^\\{([0-9]{1,3})}");
    private static final Pattern RADIO_EXTENSION = Pattern.compile("^(?:(PHG|DFS)([0-9])([0-9])([0-9])([0-8])|RNG([0-9]{4}))");
    private static final Pattern BEARING = Pattern.compile("^/([0-9]{3})/([0-9])([0-9])([0-9])");
    private static final Pattern MESSAGE_ID = Pattern.compile("\\{([A-Za-z0-9]{1,5})(?:}[A-Za-z0-9]{0,5})?$");
    private static final Pattern HEARD_STATS = Pattern.compile("^([A-Z0-9]{1,6}(?:-[0-9]{1,2})?) +HEARD: *(.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BULLETIN_ADDRESS = Pattern.compile("BLN(?:([0-9])([A-Za-z0-9-]{0,5})|([A-Z]))");
    private static final Pattern NWS_ADDRESS = Pattern.compile("NWS([-_])([A-Z0-9]{1,5})");
    private static final Pattern NWS_TEXT = Pattern.compile("([0-9]{6}z),([^,]+),([^{}]+)(?:\\{([A-Za-z0-9]{1,5}))?");
    private static final Pattern MIC_E_LOCATOR = Pattern.compile("^(?:([!-{]{3})})?([A-Ra-r]{2}[0-9]{2}(?:[A-Xa-x]{2})?)/G(?: |$)");
    private static final Pattern UNCOMPRESSED = Pattern.compile(
            "^([0-9]{2})([0-9 ]{2}\\.[0-9 ]{2})([NS])([/\\\\0-9A-Z])"
                    + "([0-9]{3})([0-9 ]{2}\\.[0-9 ]{2})([EW])([!-~])");
    private static final Pattern COMPRESSED = Pattern.compile("^([/\\\\A-Za-j])([!-{]{4})([!-{]{4})([!-~])([ -{]{3})");
    private static final Pattern LOCATOR = Pattern.compile("^([A-Ra-r]{2}[0-9]{2}(?:[A-Xa-x]{2})?)([/\\\\0-9A-Z])([!-~])(?: |$)");
    private static final Pattern WIND = Pattern.compile("^([0-9.]{3})/([0-9.]{3})");
    private static final Pattern WEATHER_CORE = Pattern.compile("^g[0-9.]{3}t[-0-9.]{3}");
    private static final Pattern ALTITUDE = Pattern.compile("/A=(-[0-9]{5}|[0-9]{6})");
    private static final Pattern POSITIONLESS = Pattern.compile("^([0-9]{8})c([0-9.]{3})s([0-9.]{3})");
    private static final Pattern WEATHER_READING = Pattern.compile(
            "^(g[0-9.]{3}|t[-0-9.]{3}|[rpPLl#][0-9.]{3}|h[0-9.]{2}|b[0-9.]{5}|s[0-9.]{3})");
    private static final Pattern CAPABILITY = Pattern.compile("^([A-Z][A-Z0-9_]*)(?:=([!-+\\--~]+))?$");

    private static final List<String> HEADER_FIELDS = List.of("source", "destination", "path", "dti", "gatewaySource");
    private static final List<String> POSITION_FIELDS = List.of("format", "timestamp", "latitude", "longitude",
            "symbolTable", "symbol", "ambiguity", "course", "speed", "altitudeFeet", "comment",
            "radioRangeMiles", "powerWatts", "antennaHeightFeet", "antennaGainDbi", "antennaDirection",
            "signalStrength", "bearing", "dfHits", "dfRangeCode", "dfQuality");
    private static final List<String> STATION_POSITION_FIELDS = combine(POSITION_FIELDS,
            List.of("messaging", "micEDevice", "micEFix", "locator", "symbolSource"));
    private static final List<String> AREA_FIELDS = List.of("areaShape", "areaColor", "areaLatitudeOffset",
            "areaLongitudeOffset", "areaCorridorMiles");
    private static final List<String> WEATHER_FIELDS = List.of("weatherTime", "windDirection", "windSpeed", "windSpeedUnit",
            "gust", "temperature", "rainHour", "rain24Hours", "rainMidnight", "humidity", "pressure", "solarIrradiance",
            "snowfall", "rainCounter", "objectName");

    private ResponsePackets() {}

    static Map<Type, List<String>> fieldsByType() {
        return Map.of(
                Type.POSITION, combine(HEADER_FIELDS, STATION_POSITION_FIELDS),
                Type.STATUS, combine(HEADER_FIELDS, List.of("timestamp", "statusText", "locator", "symbolTable", "symbol")),
                Type.WEATHER, combine(combine(HEADER_FIELDS, STATION_POSITION_FIELDS), combine(WEATHER_FIELDS, WeatherFormats.RAW_FIELDS)),
                Type.OBJECT, combine(combine(HEADER_FIELDS, List.of("objectName", "objectState", "signpostLabel")),
                        combine(POSITION_FIELDS, AREA_FIELDS)),
                Type.ITEM, combine(combine(HEADER_FIELDS, List.of("itemName", "itemState", "signpostLabel")),
                        combine(POSITION_FIELDS.stream().filter(key -> !key.equals("timestamp")).toList(), AREA_FIELDS)),
                Type.MESSAGE, combine(HEADER_FIELDS,
                        List.of("addressee", "messageText", "messageId", "directStations", "heardCallsign", "heardCounts")),
                Type.ACK, combine(HEADER_FIELDS, List.of("addressee", "messageId")),
                Type.BULLETIN, combine(HEADER_FIELDS, List.of("addressee", "bulletinKind", "bulletinId", "bulletinGroup",
                        "announcementId", "bulletinText", "nwsCategory", "nwsExpiry", "nwsAdvisory", "nwsAreas", "nwsReference")),
                Type.CAPABILITIES, combine(HEADER_FIELDS, List.of("IGATE", "MSG_CNT", "LOC_CNT")),
                Type.TRACE, combine(HEADER_FIELDS, List.of("addressee", "traceSource", "traceDestination", "tracePath")));
    }

    private static List<String> combine(List<String> first, List<String> second) {
        var values = new ArrayList<>(first);
        values.addAll(second);
        return List.copyOf(values);
    }

    static void validate(Type type, Map<String, String> expected) {
        if (type == null) {
            throw bad("Choose a response packet type");
        }
        if (expected == null) {
            return;
        }
        for (var entry : expected.entrySet()) {
            String key = entry.getKey();
            if (entry.getValue() == null || (!fieldsByType().get(type).contains(key)
                    && !(type == Type.CAPABILITIES && key.matches("[A-Z][A-Z0-9_]*")))) {
                throw bad("Unknown response field for " + type + ": " + key);
            }
            if (isCoordinate(key)) {
                PacketFormats.decimalCoordinate(entry.getValue(), key.equals("latitude"));
            }
        }
    }

    static boolean matches(SuiteModel.PacketCriteria criteria, Decoded decoded) {
        return differences(criteria, decoded).isEmpty();
    }

    static List<Difference> differences(SuiteModel.PacketCriteria criteria, Decoded decoded) {
        var differences = new ArrayList<Difference>();
        Type actualType = decoded == null ? null : decoded.type();
        Map<String, String> actual = decoded == null ? Map.of() : decoded.fields();
        boolean weatherObject = actualType == Type.WEATHER && ";".equals(actual.get("dti"));
        boolean bulletinMessage = actualType == Type.BULLETIN && criteria.packetType() == Type.MESSAGE;
        if (actualType != criteria.packetType() && !(weatherObject && criteria.packetType() == Type.OBJECT)
                && !bulletinMessage) {
            differences.add(new Difference("packetType", criteria.packetType().name(), actualType == null ? null : actualType.name()));
        }
        addressDifference(differences, "source", criteria.from(), actual.get("source"));
        addressDifference(differences, "addressee", criteria.to(), actual.get("addressee"));
        if (criteria.fields() != null) {
            criteria.fields().forEach((field, expected) -> {
                if (!equal(field, expected, actual.get(field))) {
                    differences.add(new Difference(field, expected, actual.get(field)));
                }
            });
        }
        return differences;
    }

    static void addressDifference(List<Difference> differences, String field, String expected, String observed) {
        if (expected != null && !expected.equalsIgnoreCase(observed)) {
            differences.add(new Difference(field, expected, observed));
        }
    }

    private static boolean equal(String key, String expected, String actual) {
        if (actual == null) {
            return false;
        }
        if (isCoordinate(key)) {
            return Math.abs(Double.parseDouble(expected) - Double.parseDouble(actual)) <= 0.00017;
        }
        if (key.equals("statusText") || key.equals("comment") || key.equals("symbolTable") || key.equals("symbol")
                || key.equals("dti") || key.equals("objectName") || key.equals("itemName")
                || key.equals("signpostLabel") || key.equals("messageText") || key.equals("messageId")
                || key.equals("bulletinText") || key.equals("nwsReference")) {
            return expected.equals(actual);
        }
        if (expected.matches("-?[0-9]+(?:\\.[0-9]+)?") && actual.matches("-?[0-9]+(?:\\.[0-9]+)?")) {
            return new BigDecimal(expected).compareTo(new BigDecimal(actual)) == 0;
        }
        return expected.equalsIgnoreCase(actual);
    }

    private static boolean isCoordinate(String key) {
        return key.equals("latitude") || key.equals("longitude");
    }

    static String renderCapabilities(Map<String, String> fields) {
        List<String> tokens = new ArrayList<>();
        String igate = pattern(fields.getOrDefault("igate", "true"), "true|false", "IGate capability");
        if (igate.equals("true")) {
            tokens.add("IGATE");
        }
        appendCount(tokens, fields.get("msgCount"), "MSG_CNT");
        appendCount(tokens, fields.get("locCount"), "LOC_CNT");
        String additional = fields.getOrDefault("otherCapabilities", "");
        if (!additional.isBlank()) {
            for (String token : additional.split(",", -1)) {
                tokens.add(token.strip());
            }
        }
        String body = String.join(",", tokens);
        if (body.length() > 255 || readCapabilities(body) == null) {
            throw bad("Provide unique capability tokens or TOKEN=VALUE pairs (up to 255 bytes)");
        }
        return "<" + body;
    }

    private static void appendCount(List<String> tokens, String value, String token) {
        if (value != null && !value.isEmpty()) {
            tokens.add(token + "=" + pattern(value, "[0-9]{1,10}", token));
        }
    }

    private static Map<String, String> readCapabilities(String body) {
        var tokens = new LinkedHashMap<String, String>();
        for (String token : body.split(",", -1)) {
            var entry = CAPABILITY.matcher(token.strip());
            if (!entry.matches()) {
                return null;
            }
            String key = entry.group(1);
            String value = entry.group(2);
            if ((key.equals("MSG_CNT") || key.equals("LOC_CNT")) && (value == null || !value.matches("[0-9]+"))) {
                return null;
            }
            if (tokens.putIfAbsent(key, value == null ? "true" : value) != null) {
                return null;
            }
        }
        return tokens;
    }

    static Decoded decode(String monitor) {
        return decode(monitor, true);
    }

    private static Decoded decode(String monitor, boolean allowWrapper) {
        if (monitor == null) {
            return null;
        }
        var header = HEADER.matcher(monitor);
        if (!header.find() || header.end() == monitor.length()) {
            return null;
        }
        String payload = monitor.substring(header.end());
        if (allowWrapper && payload.startsWith("}")) {
            Decoded inner = decode(payload.substring(1), false);
            if (inner == null) return null;
            var fields = new LinkedHashMap<>(inner.fields());
            fields.put("gatewaySource", header.group(1));
            return new Decoded(inner.type(), Collections.unmodifiableMap(fields));
        }
        var fields = new LinkedHashMap<String, String>();
        fields.put("source", header.group(1));
        fields.put("destination", header.group(2));
        fields.put("path", header.group(3) == null ? "" : header.group(3));
        fields.put("dti", payload.substring(0, 1));
        Type type = switch (payload.charAt(0)) {
            case '>' -> status(payload.substring(1), fields);
            case '<' -> {
                var capabilities = readCapabilities(payload.substring(1));
                if (capabilities == null) yield null;
                fields.putAll(capabilities);
                yield Type.CAPABILITIES;
            }
            case ':' -> message(payload, fields);
            case '_' -> positionless(payload.substring(1), fields);
            case ';' -> object(payload, fields);
            case ')' -> item(payload, fields);
            case '!' -> WeatherFormats.decodeRaw(payload, fields) ? Type.WEATHER : positioned(payload, fields);
            case '=', '/', '@' -> positioned(payload, fields);
            case '\u0060', '\'' -> micE(payload, header.group(2), fields);
            case '$' -> WeatherFormats.decodeRaw(payload, fields) ? Type.WEATHER : nmea(payload, fields);
            case '*', '#' -> WeatherFormats.decodeRaw(payload, fields) ? Type.WEATHER : null;
            default -> null;
        };
        if (type == Type.POSITION) resolvePositionSymbol(fields);
        return type == null ? null : new Decoded(type, Collections.unmodifiableMap(fields));
    }

    private static void resolvePositionSymbol(Map<String, String> fields) {
        if (fields.containsKey("symbol")) {
            fields.put("symbolSource", "information");
            return;
        }
        String symbol = PositionFormats.destinationSymbol(fields.get("destination"));
        String source = "destination";
        if (symbol == null) {
            symbol = PositionFormats.sourceSymbol(fields.get("source"));
            source = "source";
        }
        if (symbol != null) {
            fields.put("symbolSource", source);
            fields.put("symbolTable", symbol.substring(0, 1));
            fields.put("symbol", symbol.substring(1));
        }
    }

    private static Type object(String payload, Map<String, String> fields) {
        var header = OBJECT_HEADER.matcher(payload);
        if (!header.find()) return null;
        boolean live = header.group(2).equals("*");
        String body = payload.substring(header.end());
        fields.put("timestamp", header.group(3));
        fields.put("objectName", header.group(1).stripTrailing());
        fields.put("objectState", live ? "live" : "killed");
        if (live) {
            var position = new LinkedHashMap<String, String>();
            Type type = decodePosition(body, position);
            if (type != null) {
                fields.putAll(position);
                return type == Type.WEATHER ? Type.WEATHER : Type.OBJECT;
            }
        }
        return decodePosition(body, fields, false) == null ? null : Type.OBJECT;
    }

    private static Type item(String payload, Map<String, String> fields) {
        var header = ITEM_HEADER.matcher(payload);
        if (!header.find()) return null;
        fields.put("itemName", header.group(1));
        fields.put("itemState", header.group(2).equals("!") ? "live" : "killed");
        return decodePosition(payload.substring(header.end()), fields, false) == null ? null : Type.ITEM;
    }

    private static Type status(String body, Map<String, String> fields) {
        var time = TIMESTAMP.matcher(body);
        if (time.find() && time.group().endsWith("z")) {
            fields.put("timestamp", time.group());
            body = body.substring(time.end());
        } else {
            var locator = LOCATOR.matcher(body);
            if (locator.find()) {
                fields.put("locator", locator.group(1));
                fields.put("symbolTable", locator.group(2));
                fields.put("symbol", locator.group(3));
                body = body.substring(locator.end());
            }
        }
        fields.put("statusText", displayText(body));
        return Type.STATUS;
    }

    private static String displayText(String body) {
        byte[] bytes = body.getBytes(StandardCharsets.ISO_8859_1);
        String unicode = new String(bytes, StandardCharsets.UTF_8);
        return Arrays.equals(bytes, unicode.getBytes(StandardCharsets.UTF_8)) ? unicode : body;
    }

    private static Type message(String body, Map<String, String> fields) {
        if (body.length() < 12 || body.charAt(10) != ':') {
            return null;
        }
        String addressee = body.substring(1, 10).stripTrailing();
        if (addressee.isEmpty()) return null;
        fields.put("addressee", addressee);
        String text = body.substring(11);
        var bulletin = BULLETIN_ADDRESS.matcher(addressee);
        if (bulletin.matches()) {
            if (bulletin.group(3) != null) {
                fields.put("bulletinKind", "announcement");
                fields.put("announcementId", bulletin.group(3));
            } else {
                String group = bulletin.group(2);
                fields.put("bulletinKind", group.isEmpty() ? "general" : "group");
                fields.put("bulletinId", bulletin.group(1));
                if (!group.isEmpty()) fields.put("bulletinGroup", group);
            }
            fields.put("bulletinText", displayText(text));
            readMessageText(text, fields);
            return Type.BULLETIN;
        }
        var nws = NWS_ADDRESS.matcher(addressee);
        var alert = NWS_TEXT.matcher(text);
        if (nws.matches() && alert.matches()) {
            fields.put("bulletinKind", nws.group(1).equals("_") ? "nws-compressed" : "nws");
            fields.put("nwsCategory", nws.group(2));
            fields.put("nwsExpiry", alert.group(1));
            fields.put("nwsAdvisory", alert.group(2));
            fields.put("nwsAreas", alert.group(3));
            if (alert.group(4) != null) fields.put("nwsReference", alert.group(4));
            readMessageText(text, fields);
            return Type.BULLETIN;
        }
        String embedded = text.startsWith("PATH=") ? text.substring(5) : text;
        var route = HEADER.matcher(embedded);
        if (route.find() && route.end() == embedded.length()) {
            fields.put("traceSource", route.group(1));
            fields.put("traceDestination", route.group(2));
            fields.put("tracePath", route.group(3) == null ? "" : route.group(3));
            return Type.TRACE;
        }
        if (text.matches("ack[A-Za-z0-9]{1,5}(?:}[A-Za-z0-9]{0,5})?")) {
            fields.put("messageId", text.substring(3).split("}", 2)[0]);
            return Type.ACK;
        }
        if (text.matches("rej[A-Za-z0-9]{1,5}(?:}[A-Za-z0-9]{0,5})?")) return null;
        text = readMessageText(text, fields);
        if (text.regionMatches(true, 0, "Directs=", 0, 8)) {
            fields.put("directStations", text.substring(8).strip().replaceAll(" +", " "));
        }
        var heard = HEARD_STATS.matcher(text);
        if (heard.matches()) {
            fields.put("heardCallsign", heard.group(1));
            fields.put("heardCounts", heard.group(2).strip().replaceAll(" +", " "));
        }
        return Type.MESSAGE;
    }

    private static String readMessageText(String text, Map<String, String> fields) {
        var id = MESSAGE_ID.matcher(text);
        if (id.find()) {
            fields.put("messageId", id.group(1));
            text = text.substring(0, id.start());
        }
        fields.put("messageText", displayText(text));
        return text;
    }

    private static Type positionless(String body, Map<String, String> fields) {
        var report = POSITIONLESS.matcher(body);
        if (!report.find()) {
            return null;
        }
        fields.put("weatherTime", report.group(1));
        fields.put("format", "positionless");
        wind(fields, report.group(2), report.group(3), "mph");
        return weather(body.substring(report.end()), fields);
    }

    private static Type positioned(String payload, Map<String, String> fields) {
        char dti = payload.charAt(0);
        String body = payload.substring(1);
        fields.put("messaging", Boolean.toString(dti == '=' || dti == '@'));
        if (dti == '/' || dti == '@') {
            var time = TIMESTAMP.matcher(body);
            if (!time.find()) return null;
            fields.put("timestamp", time.group());
            body = body.substring(time.end());
        }
        return decodePosition(body, fields);
    }

    static boolean validPosition(String body, boolean recognizeWeather) {
        return decodePosition(body, new LinkedHashMap<>(), recognizeWeather) != null;
    }

    private static Type decodePosition(String body, Map<String, String> fields) {
        return decodePosition(body, fields, true);
    }

    private static Type decodePosition(String body, Map<String, String> fields, boolean recognizeWeather) {
        var uncompressed = UNCOMPRESSED.matcher(body);
        if (uncompressed.find()) {
            fields.put("format", "uncompressed");
            int ambiguity = (int) uncompressed.group(2).chars().filter(value -> value == ' ').count();
            fields.put("ambiguity", Integer.toString(ambiguity));
            if (ambiguity == 0 && !uncompressed.group(6).contains(" ")) {
                if (!coordinate(fields, "latitude", uncompressed.group(1), uncompressed.group(2), uncompressed.group(3), 90)
                        || !coordinate(fields, "longitude", uncompressed.group(5), uncompressed.group(6), uncompressed.group(7), 180)) {
                    return null;
                }
            }
            fields.put("symbolTable", uncompressed.group(4));
            fields.put("symbol", uncompressed.group(8));
            String comment = body.substring(uncompressed.end());
            var wind = WIND.matcher(comment);
            if (recognizeWeather && fields.get("symbol").equals("_")) {
                if (!wind.find()) return null;
                wind(fields, wind.group(1), wind.group(2), "knots");
                return weather(comment.substring(wind.end()), fields);
            }
            if (wind.find()) {
                putNumber(fields, "course", wind.group(1), 0);
                putNumber(fields, "speed", wind.group(2), 0);
                comment = comment.substring(wind.end());
                if ("/".equals(fields.get("symbolTable")) && "\\".equals(fields.get("symbol"))) {
                    var bearing = BEARING.matcher(comment);
                    if (bearing.find()) {
                        putNumber(fields, "bearing", bearing.group(1), 0);
                        fields.put("dfHits", bearing.group(2));
                        fields.put("dfRangeCode", bearing.group(3));
                        fields.put("dfQuality", bearing.group(4));
                        comment = comment.substring(bearing.end());
                    }
                }
            } else {
                comment = readRadioExtension(comment, fields);
            }
            readPositionComment(comment, fields);
            altitude(comment, fields);
            return Type.POSITION;
        }
        var compressed = COMPRESSED.matcher(body);
        if (!compressed.find()) return null;
        fields.put("format", "compressed");
        fields.put("ambiguity", "0");
        double latitude = 90 - base91(compressed.group(2)) / 380926.0;
        double longitude = base91(compressed.group(3)) / 190463.0 - 180;
        if (Math.abs(latitude) > 90 || Math.abs(longitude) > 180) return null;
        fields.put("latitude", Double.toString(latitude));
        fields.put("longitude", Double.toString(longitude));
        char table = compressed.group(1).charAt(0);
        fields.put("symbolTable", String.valueOf(table >= 'a' && table <= 'j' ? (char) ('0' + table - 'a') : table));
        fields.put("symbol", compressed.group(4));
        String motion = compressed.group(5);
        String comment = body.substring(compressed.end());
        boolean weather = recognizeWeather && fields.get("symbol").equals("_");
        int course = motion.charAt(0) - 33;
        int speed = motion.charAt(1) - 33;
        int indicator = motion.charAt(2) - 33;
        if (!weather && course >= 0 && speed >= 0 && indicator >= 0 && indicator <= 63 && (indicator & 24) == 16) {
            fields.put("altitudeFeet", Long.toString(Math.round(Math.pow(1.002, course * 91 + speed))));
        } else if (!weather && course == 90 && speed >= 0 && indicator >= 0 && indicator <= 63) {
            fields.put("radioRangeMiles", Long.toString(Math.round(2 * Math.pow(1.08, speed))));
        } else if (course >= 0 && course < 90 && speed >= 0 && indicator >= 0 && indicator <= 63) {
            fields.put(weather ? "windDirection" : "course", Integer.toString(course * 4));
            fields.put(weather ? "windSpeed" : "speed",
                    Double.toString(Math.round((Math.pow(1.08, speed) - 1) * 10) / 10.0));
            if (weather) fields.put("windSpeedUnit", "knots");
        } else if (weather && motion.charAt(0) == ' ') {
            wind(fields, "...", "...", "knots");
        }
        if (weather) {
            return weather(comment, fields);
        }
        readPositionComment(comment, fields);
        altitude(comment, fields);
        return Type.POSITION;
    }

    private static String readRadioExtension(String comment, Map<String, String> fields) {
        var extension = RADIO_EXTENSION.matcher(comment);
        if (!extension.find()) return comment;
        if (extension.group(6) != null) {
            putNumber(fields, "radioRangeMiles", extension.group(6), 0);
        } else {
            int powerOrStrength = Integer.parseInt(extension.group(2));
            if (extension.group(1).equals("PHG")) {
                fields.put("powerWatts", Integer.toString(powerOrStrength * powerOrStrength));
            } else {
                fields.put("signalStrength", extension.group(2));
            }
            fields.put("antennaHeightFeet", Integer.toString(10 << Integer.parseInt(extension.group(3))));
            fields.put("antennaGainDbi", extension.group(4));
            fields.put("antennaDirection", Integer.toString(45 * Integer.parseInt(extension.group(5))));
        }
        return comment.substring(extension.end());
    }

    private static void readPositionComment(String comment, Map<String, String> fields) {
        if ("\\".equals(fields.get("symbolTable")) && "m".equals(fields.get("symbol"))) {
            var label = SIGNPOST.matcher(comment);
            if (label.find()) {
                fields.put("signpostLabel", label.group(1));
                comment = comment.substring(label.end());
            }
        }
        if ("\\".equals(fields.get("symbolTable")) && "l".equals(fields.get("symbol"))) {
            var area = AREA.matcher(comment);
            if (area.find()) {
                String shape = area.group(1);
                fields.put("areaShape", shape);
                fields.put("areaLatitudeOffset", area.group(2));
                fields.put("areaColor", area.group(3));
                fields.put("areaLongitudeOffset", area.group(4));
                comment = comment.substring(area.end());
                var corridor = AREA_CORRIDOR.matcher(comment);
                if (("1".equals(shape) || "6".equals(shape)) && corridor.find()) {
                    fields.put("areaCorridorMiles", corridor.group(1));
                    comment = comment.substring(corridor.end());
                }
            }
        }
        fields.put("comment", displayText(comment));
    }

    private static boolean coordinate(Map<String, String> fields, String key, String degrees,
                                      String minutes, String hemisphere, int max) {
        int whole = Integer.parseInt(degrees);
        double fraction = Double.parseDouble(minutes);
        if (whole > max || fraction >= 60 || (whole == max && fraction != 0)) return false;
        double value = whole + fraction / 60;
        if (hemisphere.equals("S") || hemisphere.equals("W")) value = -value;
        fields.put(key, Double.toString(value));
        return true;
    }

    private static int base91(String encoded) {
        int value = 0;
        for (int index = 0; index < encoded.length(); index++) {
            value = value * 91 + encoded.charAt(index) - 33;
        }
        return value;
    }

    private static void wind(Map<String, String> fields, String direction, String speed, String units) {
        putNumber(fields, "windDirection", direction, 0);
        putNumber(fields, "windSpeed", speed, 0);
        fields.put("windSpeedUnit", units);
    }

    private static Type weather(String body, Map<String, String> fields) {
        if (!WEATHER_CORE.matcher(body).find()) {
            return null;
        }
        var reading = WEATHER_READING.matcher(body);
        int index = 0;
        while (reading.region(index, body.length()).find()) {
            String token = reading.group();
            String key = switch (token.charAt(0)) {
                case 'g' -> "gust";
                case 't' -> "temperature";
                case 'r' -> "rainHour";
                case 'p' -> "rain24Hours";
                case 'P' -> "rainMidnight";
                case 'h' -> "humidity";
                case 'b' -> "pressure";
                case 'L', 'l' -> "solarIrradiance";
                case 's' -> "snowfall";
                default -> "rainCounter";
            };
            String value = token.substring(1);
            int offset = token.charAt(0) == 'l' ? 1000 : token.equals("h00") ? 100 : 0;
            putNumber(fields, key, value, offset);
            index = reading.end();
        }
        fields.put("comment", displayText(body.substring(index)));
        return Type.WEATHER;
    }

    private static void altitude(String comment, Map<String, String> fields) {
        var altitude = ALTITUDE.matcher(comment);
        if (altitude.find()) putNumber(fields, "altitudeFeet", altitude.group(1), 0);
    }

    private static void putNumber(Map<String, String> fields, String key, String value, int offset) {
        if (value.matches("-?[0-9]+(?:\\.[0-9]+)?")) {
            fields.put(key, new BigDecimal(value).add(BigDecimal.valueOf(offset)).stripTrailingZeros().toPlainString());
        } else if (value.matches("\\.+")) {
            fields.put(key, "unknown");
        }
    }

    private static Type micE(String payload, String destination, Map<String, String> fields) {
        String address = destination.split("-", 2)[0];
        if (!address.matches("[0-9A-LP-Z]{3}[0-9LP-Z]{3}") || payload.length() < 9) return null;
        if (payload.charAt(1) < 38 || payload.charAt(1) > 127
                || payload.substring(2, 7).chars().anyMatch(value -> value < 28 || value > 127)) return null;
        StringBuilder digits = new StringBuilder();
        int ambiguity = 0;
        for (int index = 0; index < 6; index++) {
            char value = address.charAt(index);
            if (value == 'K' || value == 'L' || value == 'Z') {
                ambiguity++;
                digits.append('0');
            } else {
                if (ambiguity != 0) return null;
                digits.append((char) ('0' + (value >= 'P' ? value - 'P' : value >= 'A' ? value - 'A' : value - '0')));
            }
        }
        int longitude = payload.charAt(1) - 28 + (address.charAt(4) >= 'P' ? 100 : 0);
        if (longitude >= 190) longitude -= 190;
        else if (longitude >= 180) longitude -= 80;
        int minutes = (payload.charAt(2) - 28) % 60;
        int hundredths = payload.charAt(3) - 28;
        if (longitude < 0 || longitude >= 180 || minutes < 0 || hundredths < 0 || hundredths > 99) return null;
        fields.put("format", "mic-e");
        fields.put("ambiguity", Integer.toString(ambiguity));
        fields.put("symbol", payload.substring(7, 8));
        fields.put("symbolTable", payload.substring(8, 9));
        if (ambiguity == 0) {
            String latMinutes = digits.substring(2, 4) + "." + digits.substring(4);
            if (!coordinate(fields, "latitude", digits.substring(0, 2), latMinutes,
                    address.charAt(3) >= 'P' ? "N" : "S", 90)) return null;
            double lon = longitude + (minutes + hundredths / 100.0) / 60;
            fields.put("longitude", Double.toString(address.charAt(5) >= 'P' ? -lon : lon));
        }
        int speed = (payload.charAt(4) - 28) * 10 + (payload.charAt(5) - 28) / 10;
        int course = (payload.charAt(5) - 28) % 10 * 100 + payload.charAt(6) - 28;
        if (speed >= 800) speed -= 800;
        if (course >= 400) course -= 400;
        if (speed < 0 || speed >= 800 || course < 0 || course > 360) return null;
        fields.put("speed", Integer.toString(speed));
        fields.put("course", Integer.toString(course));
        String comment = payload.substring(9);
        boolean d700 = comment.startsWith("]");
        boolean d7 = comment.startsWith(">");
        fields.put("micEFix", d700 || payload.charAt(0) == '\u0060' ? "current" : "old");
        if (d700 || d7) {
            fields.put("micEDevice", d700 ? "tm-d700" : "th-d7");
            comment = comment.substring(1);
        }
        var locator = MIC_E_LOCATOR.matcher(comment);
        if (locator.find()) {
            fields.put("locator", locator.group(2).toUpperCase(Locale.ROOT));
            if (locator.group(1) != null) {
                fields.put("altitudeFeet", Long.toString(Math.round((base91(locator.group(1)) - 10000) / .3048)));
            }
            comment = comment.substring(locator.end());
        }
        fields.put("comment", displayText(comment));
        return Type.POSITION;
    }

    private static Type nmea(String body, Map<String, String> fields) {
        String[] columns = body.split("\\*", 2)[0].split(",", -1);
        String sentence = columns[0];
        int offset;
        if (sentence.matches("\\$[A-Z]{2}GGA") && columns.length > 6 && !columns[6].equals("0")) offset = 2;
        else if (sentence.matches("\\$[A-Z]{2}RMC") && columns.length > 6 && columns[2].equals("A")) offset = 3;
        else if (sentence.matches("\\$[A-Z]{2}GLL") && columns.length > 6 && columns[6].equals("A")) offset = 1;
        else return null;
        if (!columns[offset].matches("[0-9]{4}(?:\\.[0-9]+)?") || !columns[offset + 1].matches("[NS]")
                || !columns[offset + 2].matches("[0-9]{5}(?:\\.[0-9]+)?") || !columns[offset + 3].matches("[EW]")) {
            return null;
        }
        if (!coordinate(fields, "latitude", columns[offset].substring(0, 2), columns[offset].substring(2), columns[offset + 1], 90)
                || !coordinate(fields, "longitude", columns[offset + 2].substring(0, 3),
                        columns[offset + 2].substring(3), columns[offset + 3], 180)) return null;
        fields.put("format", "nmea");
        return Type.POSITION;
    }
}
