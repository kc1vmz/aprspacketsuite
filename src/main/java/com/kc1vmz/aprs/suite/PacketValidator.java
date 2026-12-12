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

import java.time.MonthDay;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

final class PacketValidator {
    enum Severity { ERROR, WARNING }

    record Issue(Severity severity, String layer, String code, String field, String message) {}

    private static final Pattern ADDRESS = Pattern.compile("[A-Za-z0-9]{1,9}(?:-[A-Za-z0-9]{1,2})?");
    private static final Pattern OBJECT = Pattern.compile("^;([ -~]{9})([*_])");
    private static final Pattern ITEM = Pattern.compile("^\\)([ -~&&[^!_]]{3,9})([!_])");
    private static final Pattern COORDINATES = Pattern.compile(
            "^([0-9]{2})([0-9 ]{2}\\.[0-9 ]{2})[NS].([0-9]{3})([0-9 ]{2}\\.[0-9 ]{2})[EW].");
    private static final Pattern MESSAGE_ID = Pattern.compile("[A-Za-z0-9]{1,5}(?:}[A-Za-z0-9]{0,5})?");
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)");

    private final List<Issue> issues = new ArrayList<>();

    static List<Issue> validate(PacketWire.Received packet) {
        if (packet.diagnostic() != null) {
            var diagnostic = packet.diagnostic();
            return List.of(new Issue(Severity.ERROR, diagnostic.layer(), "WIRE_FORMAT", "wire", diagnostic.message()));
        }
        var validator = new PacketValidator();
        validator.monitor(packet.monitor(), "", false);
        return List.copyOf(validator.issues);
    }

    private void monitor(String line, String prefix, boolean wrapped) {
        int separator = line.indexOf(':');
        int arrow = line.indexOf('>');
        if (arrow <= 0 || separator <= arrow) {
            error("TNC2", "HEADER", prefix + "header", "Expected source>destination[,path]:information");
            return;
        }
        address(line.substring(0, arrow), prefix + "source", false);
        String[] route = line.substring(arrow + 1, separator).split(",", -1);
        address(route[0], prefix + "destination", false);
        for (int index = 1; index < route.length; index++) {
            address(route[index], prefix + "path[" + (index - 1) + "]", true);
        }
        String payload = line.substring(separator + 1);
        if (payload.length() > 256) {
            issues.add(new Issue(Severity.WARNING, "APRS", "INFORMATION_LENGTH", prefix + "information",
                    "Information field exceeds 256 bytes"));
        }
        if (payload.isEmpty()) {
            aprs("EMPTY_INFORMATION", prefix + "information", "Missing APRS information field");
        } else if (payload.charAt(0) != '{'
                && (payload.indexOf('\r') >= 0 || payload.indexOf('\n') >= 0 || payload.indexOf('\0') >= 0)) {
            aprs("INFORMATION_CONTROL", prefix + "information", "Information contains CR, LF or NUL");
        } else if (payload.charAt(0) == '}') {
            if (wrapped) {
                aprs("NESTED_THIRD_PARTY", prefix + "information", "Nested third-party packets are unsupported");
            } else {
                monitor(payload.substring(1), prefix + "inner.", true);
            }
        } else {
            payload(line, payload, prefix);
        }
    }

    private void address(String address, String field, boolean hop) {
        String value = hop && address.endsWith("*") ? address.substring(0, address.length() - 1) : address;
        if (!ADDRESS.matcher(value).matches()) {
            error("TNC2", "ADDRESS", field, "Expected an alphanumeric address with an optional one- or two-character suffix");
        }
    }

    private void payload(String monitor, String body, String prefix) {
        switch (body.charAt(0)) {
            case '!', '=' -> {
                if (!body.startsWith("!!")) position(body.substring(1), prefix, true);
                else decoded(monitor, prefix + "weather", "WEATHER", "Malformed raw weather report");
            }
            case '/', '@' -> {
                if (timestamp(body.substring(1), prefix + "timestamp")) position(body.substring(8), prefix, true);
            }
            case ';' -> {
                var name = OBJECT.matcher(body);
                if (!name.find() || name.group(1).isBlank()) {
                    aprs("OBJECT_NAME", prefix + "objectName", "Object name must occupy nine printable bytes before * or _");
                } else if (timestamp(body.substring(name.end()), prefix + "timestamp")) {
                    position(body.substring(name.end() + 7), prefix, name.group(2).equals("*"));
                }
            }
            case ')' -> {
                var name = ITEM.matcher(body);
                if (!name.find() || name.group(1).isBlank()) {
                    aprs("ITEM_NAME", prefix + "itemName", "Item requires a 3- to 9-byte name before ! or _");
                } else {
                    position(body.substring(name.end()), prefix, false);
                }
            }
            case ':' -> message(body, prefix);
            case '_' -> {
                if (body.length() < 9 || !weatherTime(body.substring(1, 9))) {
                    aprs("WEATHER_TIME", prefix + "weatherTime", "Expected a valid MMDDHHMM weather timestamp");
                }
                decoded(monitor, prefix + "weather", "WEATHER", "Malformed positionless weather fields");
            }
            case '*', '#' -> decoded(monitor, prefix + "weather", "WEATHER", "Malformed raw weather report");
            case '\u0060', '\'' -> decoded(monitor, prefix + "position", "MIC_E", "Invalid Mic-E destination or encoded position");
            case '$' -> nmea(body, monitor, prefix);
            case 'T' -> telemetry(body, prefix);
            case '{' -> {
                if (body.length() < 3 || !body.substring(1, 3).matches("[ -~]{2}")) {
                    aprs("USER_DEFINED_HEADER", prefix + "userDefined", "User-Defined packet requires a one-byte User ID and packet type");
                }
            }
            case '?' -> {
                if (!body.matches("\\?[A-Za-z0-9]+\\?.*")) {
                    aprs("QUERY", prefix + "query", "General query requires a query name between question marks");
                }
            }
            case '<' -> decoded(monitor, prefix + "capabilities", "CAPABILITIES", "Malformed station capabilities");
            case '>' -> {
                if (body.length() >= 8 && body.substring(1, 8).matches("[0-9]{6}z")) {
                    timestamp(body.substring(1), prefix + "timestamp");
                }
            }
            case '[' -> {
                if (!body.matches("\\[[A-Ra-r]{2}[0-9]{2}(?:[A-Xa-x]{2})?].*")) {
                    aprs("LOCATOR", prefix + "locator", "Expected a four- or six-character Maidenhead locator in brackets");
                }
            }
            default -> unsupported(prefix, body.charAt(0));
        }
    }

    private void position(String body, String prefix, boolean weather) {
        var coordinates = COORDINATES.matcher(body);
        if (coordinates.find()) {
            String latitude = ambiguity(coordinates.group(2));
            String longitude = ambiguity(coordinates.group(4));
            if (latitude == null || !latitude.equals(longitude)) {
                aprs("POSITION_AMBIGUITY", prefix + "position", "Latitude and longitude must obscure the same trailing minute digits");
            }
            coordinate(coordinates.group(1), coordinates.group(2), 90, prefix + "latitude");
            coordinate(coordinates.group(3), coordinates.group(4), 180, prefix + "longitude");
        }
        if (!ResponsePackets.validPosition(body, weather)
                && issues.stream().noneMatch(issue -> issue.field().equals(prefix + "position")
                        || issue.field().equals(prefix + "latitude") || issue.field().equals(prefix + "longitude"))) {
            aprs("POSITION", prefix + "position", "Expected a complete uncompressed or Base-91 position, with wind fields for weather");
        }
    }

    private static String ambiguity(String minutes) {
        String digits = minutes.replace(".", "");
        return digits.matches("[0-9]* *") ? digits.replaceAll("[0-9]", "0") : null;
    }

    private void coordinate(String degreesText, String minutesText, int limit, String field) {
        int degrees = Integer.parseInt(degreesText);
        double minutes = Double.parseDouble(minutesText.replace(' ', '0'));
        if (degrees > limit || minutes >= 60 || (degrees == limit && (minutes > 0 || minutesText.contains(" ")))) {
            aprs("COORDINATE_RANGE", field, "Coordinate is outside its valid degree or minute range");
        }
    }

    private boolean timestamp(String body, String field) {
        if (body.length() >= 7 && body.substring(0, 7).matches("[0-9]{6}[zh/]")) {
            int first = Integer.parseInt(body.substring(0, 2));
            int second = Integer.parseInt(body.substring(2, 4));
            int third = Integer.parseInt(body.substring(4, 6));
            if (body.charAt(6) == 'h' ? first < 24 && second < 60 && third < 60
                    : first >= 1 && first <= 31 && second < 24 && third < 60) return true;
        }
        aprs("TIMESTAMP", field, "Expected a valid DDHHMMz, DDHHMM/ or HHMMSSh timestamp");
        return false;
    }

    private static boolean weatherTime(String value) {
        if (!value.matches("[0-9]{8}")) return false;
        try {
            MonthDay.of(Integer.parseInt(value.substring(0, 2)), Integer.parseInt(value.substring(2, 4)));
        } catch (java.time.DateTimeException error) {
            return false;
        }
        return Integer.parseInt(value.substring(4, 6)) < 24 && Integer.parseInt(value.substring(6)) < 60;
    }

    private void message(String body, String prefix) {
        if (body.length() < 11 || body.charAt(10) != ':' || body.substring(1, 10).isBlank()
                || !body.substring(1, 10).matches("[ -~&&[^:]]{9}")) {
            aprs("MESSAGE_ADDRESSEE", prefix + "addressee", "Message requires a nine-byte, space-padded addressee followed by a colon");
            return;
        }
        String text = body.substring(11);
        int marker = text.lastIndexOf('{');
        if (text.equals("ack") || text.equals("rej")
                || (text.matches("(?:ack|rej)[^ ]*[0-9}][^ ]*") && !MESSAGE_ID.matcher(text.substring(3)).matches())) {
            aprs("MESSAGE_ID", prefix + "messageId", "ACK or REJ requires a valid message ID");
        } else if (marker >= 0 && !MESSAGE_ID.matcher(text.substring(marker + 1)).matches()) {
            aprs("MESSAGE_ID", prefix + "messageId", "Expected a one- to five-character message ID after {");
        }
        String content = marker < 0 ? text : text.substring(0, marker);
        if (content.startsWith("EQNS.")) {
            String[] coefficients = content.substring(5).split(",", -1);
            if (coefficients.length != 15 || !Arrays.stream(coefficients).allMatch(NUMBER.asMatchPredicate())) {
                aprs("TELEMETRY_EQNS", prefix + "equations", "EQNS requires fifteen numeric coefficients");
            }
        } else if (content.startsWith("BITS.") && !content.substring(5).matches("[01]{8}(?:,.*)?")) {
            aprs("TELEMETRY_BITS", prefix + "bits", "BITS requires eight binary digits before an optional project title");
        } else if (content.startsWith("PARM.") || content.startsWith("UNIT.")) {
            String labels = content.substring(5);
            if (labels.isEmpty() || labels.split(",", -1).length > 13) {
                aprs("TELEMETRY_LABELS", prefix + "labels", "Expected one to thirteen comma-separated telemetry labels");
            }
        }
    }

    private void telemetry(String body, String prefix) {
        if (!body.matches("^T#(?:[0-9]{3},|MIC,?).*")) {
            aprs("TELEMETRY_SEQUENCE", prefix + "sequence", "Expected a three-digit telemetry sequence or MIC");
            return;
        }
        int offset = body.startsWith("T#MIC") && !body.startsWith("T#MIC,") ? 5 : 6;
        String[] fields = body.substring(offset).split(",", 6);
        if (fields.length != 6) {
            aprs("TELEMETRY_FIELDS", prefix + "telemetry", "Expected five analog readings and eight digital bits");
            return;
        }
        for (int index = 0; index < 5; index++) {
            if (!NUMBER.matcher(fields[index]).matches()) {
                aprs("TELEMETRY_ANALOG", prefix + "analog" + (index + 1), "Expected a numeric analog reading");
            }
        }
        if (!fields[5].matches("[01]{8}.*")) {
            aprs("TELEMETRY_BITS", prefix + "bits", "Expected eight binary digits");
        }
    }

    private void nmea(String body, String monitor, String prefix) {
        if (body.startsWith("$ULTW")) {
            decoded(monitor, prefix + "weather", "WEATHER", "Malformed Ultimeter weather report");
            return;
        }
        if (!body.matches("\\$[A-Z]{2}(?:GGA|RMC|GLL)(?:,.*)?")) {
            unsupported(prefix, '$');
            return;
        }
        int separator = body.indexOf('*');
        int checksum = 0;
        if (separator >= 0) {
            for (int index = 1; index < separator; index++) checksum ^= body.charAt(index);
        }
        if (separator < 0 || !body.substring(separator + 1).equalsIgnoreCase("%02X".formatted(checksum))) {
            aprs("NMEA_CHECKSUM", prefix + "checksum", "NMEA sentence has a missing or incorrect checksum");
        }
        decoded(monitor, prefix + "position", "NMEA_POSITION", "NMEA sentence does not contain a usable position fix");
    }

    private void decoded(String monitor, String field, String code, String message) {
        if (ResponsePackets.decode(monitor) == null) aprs(code, field, message);
    }

    private void unsupported(String prefix, char identifier) {
        String name = identifier >= ' ' && identifier <= '~' ? "'" + identifier + "'" : "0x%02X".formatted((int) identifier);
        issues.add(new Issue(Severity.WARNING, "APRS", "UNVALIDATED_TYPE", prefix + "dataType",
                "No payload validation rule for APRS data type " + name));
    }

    private void aprs(String code, String field, String message) {
        error("APRS", code, field, message);
    }

    private void error(String layer, String code, String field, String message) {
        issues.add(new Issue(Severity.ERROR, layer, code, field, message));
    }
}
