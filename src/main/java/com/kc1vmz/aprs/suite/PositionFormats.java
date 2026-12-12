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
import static com.kc1vmz.aprs.suite.PacketFormats.text;
import static com.kc1vmz.aprs.suite.SuiteStore.bad;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;

final class PositionFormats {
    private static final DateTimeFormatter UTC_TIME = DateTimeFormatter.ofPattern("HHmmss", Locale.ROOT);
    private static final DateTimeFormatter UTC_DATE = DateTimeFormatter.ofPattern("ddMMyy", Locale.ROOT);

    private PositionFormats() {}

    static String position(String id, Map<String, String> fields, Instant now) {
        boolean compressed = id.equals("position-compressed");
        return positionPrefix(fields, now, id.equals("position-timed"))
                + (compressed ? compressed(fields) : uncompressed(fields));
    }

    static String gpsDestination(Map<String, String> fields) {
        String value = pattern(fields.get("gpsSymbolAddress"), "(?:GPS|SPC|SYM)[A-Z0-9]{2}[A-Z0-9_]?",
                "GPS symbol destination");
        if (destinationSymbol(value) == null) throw bad("Choose a recognized GPS symbol destination");
        return value.endsWith("_") ? value.substring(0, 5) : value;
    }

    static String destinationSymbol(String destination) {
        String target = destination.split("-", 2)[0].toUpperCase(Locale.ROOT);
        if (target.matches("GPS[CE][0-9]{2}")) {
            int code = Integer.parseInt(target.substring(4));
            if (code < 1 || code > 94) return null;
            return new String(new char[]{target.charAt(3) == 'C' ? '/' : '\\', (char) (' ' + code)});
        }
        if (!target.matches("(?:GPS|SPC|SYM)[A-Z0-9]{2}[A-Z0-9_]?")) return null;
        char group = target.charAt(3);
        char letter = target.charAt(4);
        boolean alternate = "ONDASQ".indexOf(group) >= 0;
        int code = switch (group) {
            case 'B', 'O' -> letter >= 'B' && letter <= 'P' ? '!' + letter - 'B' : -1;
            case 'P', 'A' -> letter >= '0' && letter <= '9' || letter >= 'A' && letter <= 'Z' ? letter : -1;
            case 'M', 'N' -> letter >= 'R' && letter <= 'X' ? ':' + letter - 'R' : -1;
            case 'H', 'D' -> letter >= 'S' && letter <= 'X' ? '[' + letter - 'S' : -1;
            case 'L', 'S' -> letter >= 'A' && letter <= 'Z' ? 'a' + letter - 'A' : -1;
            case 'J', 'Q' -> letter >= '1' && letter <= '4' ? '{' + letter - '1' : -1;
            default -> -1;
        };
        char overlay = target.length() == 6 ? target.charAt(5) : '_';
        if (code < 0 || (!alternate && overlay != '_')) return null;
        char table = alternate ? (overlay == '_' ? '\\' : overlay) : '/';
        return new String(new char[]{table, (char) code});
    }

    static String sourceSymbol(String source) {
        int separator = source.lastIndexOf('-');
        if (separator < 0 || !source.substring(separator + 1).matches("[0-9]{1,2}")) return null;
        int ssid = Integer.parseInt(source.substring(separator + 1));
        // Source SSID fallback icons from the APRS protocol reference.
        String codes = " aUfbYX's><OjRkv";
        return ssid > 0 && ssid <= 15 ? "/" + codes.charAt(ssid) : null;
    }

    static String radioPosition(String id, Map<String, String> fields, Instant now) {
        String prefix = positionPrefix(fields, now, false);
        if (id.equals("position-compressed-range")) {
            double miles = decimal(fields, "radioRangeMiles", 2, 2 * Math.pow(1.08, 90), 0).doubleValue();
            if (miles == 0) throw bad("Provide a radio range");
            int range = (int) Math.round(Math.log(miles / 2) / Math.log1p(.08));
            return prefix + compressedLocation(fields, symbol(fields)) + "{" + base91(range, 1) + "!"
                    + text(fields, "comment", 40, false);
        }
        boolean bearingReport = id.equals("position-bearing");
        String extension = bearingReport ? bearingExtension(fields) : radioExtension(id.substring("position-".length()), fields);
        return prefix + PacketFormats.coordinate(fields.get("latitude"), true) + (bearingReport ? "/" : table(fields))
                + PacketFormats.coordinate(fields.get("longitude"), false) + (bearingReport ? "\\" : symbol(fields))
                + extension + text(fields, "comment", 43 - extension.length(), false);
    }

    static String reportExtension(Map<String, String> fields) {
        return switch (fields.getOrDefault("dataExtension", "none")) {
            case "none" -> "";
            case "course-speed" -> courseSpeed(fields);
            case "phg", "range", "dfs" -> radioExtension(fields.get("dataExtension"), fields);
            default -> throw bad("Unsupported Object or Item data extension");
        };
    }

    private static String radioExtension(String type, Map<String, String> fields) {
        return switch (type) {
            case "phg" -> "PHG" + powerCode(fields) + antennaCodes(fields);
            case "range" -> uncompressedRange(fields);
            case "dfs" -> "DFS" + digit(fields, "signalStrength") + antennaCodes(fields);
            default -> throw bad("Unsupported radio report");
        };
    }

    private static String uncompressedRange(Map<String, String> fields) {
        int miles = integer(fields, "radioRangeMiles", 0, 9999, -1);
        if (miles < 0) throw bad("Provide a radio range");
        return String.format(Locale.ROOT, "RNG%04d", miles);
    }

    private static int powerCode(Map<String, String> fields) {
        int power = integer(fields, "powerWatts", 0, 81, -1);
        int code = (int) Math.sqrt(power);
        if (code * code != power) throw bad("Choose a supported PHG power");
        return code;
    }

    private static String antennaCodes(Map<String, String> fields) {
        int height = integer(fields, "antennaHeightFeet", 10, 5120, 0);
        if (height == 0) throw bad("Choose a supported antenna height");
        int heightCode = Integer.numberOfTrailingZeros(height / 10);
        if ((10 << heightCode) != height) throw bad("Choose a supported antenna height");
        int direction = integer(fields, "antennaDirection", 0, 360, -1);
        if (direction % 45 != 0) throw bad("Choose a supported antenna direction");
        return "%d%d%d".formatted(heightCode, digit(fields, "antennaGainDbi"), direction / 45);
    }

    private static int digit(Map<String, String> fields, String key) {
        return Integer.parseInt(pattern(fields.get(key), "[0-9]", key));
    }

    private static String bearingExtension(Map<String, String> fields) {
        if (hasMotion(fields)) requireMotion(fields);
        int course = integer(fields, "course", 0, 360, 0);
        int speed = integer(fields, "speed", 0, 999, 0);
        int bearing = integer(fields, "bearing", 0, 360, -1);
        if (bearing < 0) throw bad("Provide a bearing");
        return String.format(Locale.ROOT, "%03d/%03d/%03d/%d%d%d", course, speed, bearing,
                digit(fields, "dfHits"), digit(fields, "dfRangeCode"), digit(fields, "dfQuality"));
    }

    static String positionPrefix(Map<String, String> fields, Instant now, boolean timestampRequired) {
        String time = fields.getOrDefault("timestamp", "");
        boolean hasTime = timestampRequired || !time.isEmpty();
        String capability = fields.getOrDefault("messaging", "");
        boolean messaging = !capability.isEmpty() && pattern(capability, "true|false", "Messaging capability").equals("true");
        char type = hasTime ? (messaging ? '@' : '/') : (messaging ? '=' : '!');
        String timestamp = hasTime ? PacketFormats.timestamp(time, now) : "";
        return type + timestamp;
    }

    private static String uncompressed(Map<String, String> fields) {
        int ambiguity = integer(fields, "ambiguity", 0, 4, 0);
        String latitude = ambiguous(PacketFormats.coordinate(fields.get("latitude"), true), ambiguity);
        String longitude = ambiguous(PacketFormats.coordinate(fields.get("longitude"), false), ambiguity);
        String extension = "";
        if (hasMotion(fields)) {
            extension = courseSpeed(fields);
        }
        String telemetry = TelemetryFormats.commentExtension(fields);
        return latitude + table(fields) + longitude + symbol(fields) + extension
                + commentWithAltitude(fields, 43 - extension.length() - telemetry.length()) + telemetry;
    }

    private static String courseSpeed(Map<String, String> fields) {
        requireMotion(fields);
        return String.format(Locale.ROOT, "%03d/%03d",
                integer(fields, "course", 0, 360, 0), integer(fields, "speed", 0, 999, 0));
    }

    private static String ambiguous(String coordinate, int digits) {
        char[] chars = coordinate.toCharArray();
        for (int index = chars.length - 2; digits > 0; index--) {
            if (chars[index] != '.') {
                chars[index] = ' ';
                digits--;
            }
        }
        return new String(chars);
    }

    private static String compressed(Map<String, String> fields) {
        return compressed(fields, 40);
    }

    static String compressed(Map<String, String> fields, int commentLimit) {
        String extension = "   ";
        boolean encodedAltitude = false;
        if (hasMotion(fields)) {
            requireMotion(fields);
            int course = integer(fields, "course", 0, 360, 0);
            double speed = decimal(fields, "speed", 0, 999, 0).doubleValue();
            extension = compressedMotion(course, speed);
        } else if (specified(fields, "altitudeFeet")) {
            int altitude = integer(fields, "altitudeFeet", -99999, 999999, 0);
            if (altitude > 0) {
                int encoded = (int) Math.round(Math.log(altitude) / Math.log1p(.002));
                extension = base91(encoded, 2) + (char) (33 + 0x32);
                encodedAltitude = true;
            }
        }
        String telemetry = TelemetryFormats.commentExtension(fields);
        int limit = commentLimit - telemetry.length();
        String comment = encodedAltitude ? text(fields, "comment", limit, false) : commentWithAltitude(fields, limit);
        return compressedLocation(fields, symbol(fields)) + extension + comment + telemetry;
    }

    static String compressedLocation(Map<String, String> fields, String symbol) {
        BigDecimal latitude = PacketFormats.decimalCoordinate(fields.get("latitude"), true);
        BigDecimal longitude = PacketFormats.decimalCoordinate(fields.get("longitude"), false);
        int north = BigDecimal.valueOf(90).subtract(latitude).multiply(BigDecimal.valueOf(380926)).intValue();
        int east = BigDecimal.valueOf(180).add(longitude).multiply(BigDecimal.valueOf(190463)).intValue();
        char table = table(fields).charAt(0);
        if (table >= '0' && table <= '9') {
            table = (char) ('a' + table - '0');
        }
        return table + base91(north, 4) + base91(east, 4) + symbol;
    }

    static String compressedMotion(int course, double speed) {
        int encodedSpeed = (int) Math.round(Math.log1p(speed) / Math.log1p(.08));
        if (encodedSpeed > 90) {
            throw bad("Speed is too high for compressed position");
        }
        return base91(course % 360 / 4, 1) + base91(encodedSpeed, 1) + (char) (33 + 0x3a);
    }

    private static boolean hasMotion(Map<String, String> fields) {
        return specified(fields, "course") || specified(fields, "speed");
    }

    private static void requireMotion(Map<String, String> fields) {
        if (!specified(fields, "course") || !specified(fields, "speed")) {
            throw bad("Provide both course and speed");
        }
    }

    private static String commentWithAltitude(Map<String, String> fields, int maxLength) {
        String altitude = "";
        if (specified(fields, "altitudeFeet")) {
            altitude = "/A=" + String.format(Locale.ROOT, "%06d",
                    integer(fields, "altitudeFeet", -99999, 999999, 0));
        }
        return text(fields, "comment", maxLength - altitude.length(), false) + altitude;
    }

    static String micEDestination(Map<String, String> fields) {
        String latitude = PacketFormats.coordinate(fields.get("latitude"), true);
        int longitude = micELongitude(fields);
        int ambiguity = integer(fields, "ambiguity", 0, 4, 0);
        String status = pattern(fields.getOrDefault("micEStatus", "off-duty"),
                "off-duty|en-route|in-service|returning|committed|special|priority|emergency|custom-[0-6]",
                "Mic-E status");
        int bits = switch (status) {
            case "off-duty" -> 7;
            case "en-route" -> 6;
            case "in-service" -> 5;
            case "returning" -> 4;
            case "committed" -> 3;
            case "special" -> 2;
            case "priority" -> 1;
            case "emergency" -> 0;
            default -> 7 - (status.charAt(status.length() - 1) - '0');
        };
        String digits = latitude.substring(0, 4) + latitude.substring(5, 7);
        var destination = new StringBuilder(6);
        boolean[] flags = {(bits & 4) != 0, (bits & 2) != 0, (bits & 1) != 0,
                latitude.endsWith("N"), longitude < 10 || longitude >= 100,
                PacketFormats.decimalCoordinate(fields.get("longitude"), false).signum() < 0};
        for (int index = 0; index < digits.length(); index++) {
            boolean custom = index < 3 && status.startsWith("custom-");
            char encoded = index >= 6 - ambiguity
                    ? (flags[index] ? (custom ? 'K' : 'Z') : 'L')
                    : (char) (digits.charAt(index) - '0' + (flags[index] ? (custom ? 'A' : 'P') : '0'));
            destination.append(encoded);
        }
        return destination.toString();
    }

    private static int micELongitude(Map<String, String> fields) {
        int degrees = Integer.parseInt(PacketFormats.coordinate(fields.get("longitude"), false).substring(0, 3));
        if (degrees >= 180) {
            throw bad("Mic-E longitude must round to less than 180 degrees");
        }
        return degrees;
    }

    static String micE(String id, Map<String, String> fields) {
        String longitude = PacketFormats.coordinate(fields.get("longitude"), false);
        int degrees = micELongitude(fields);
        int minutes = Integer.parseInt(longitude.substring(3, 5));
        int hundredths = Integer.parseInt(longitude.substring(6, 8));
        int degreeByte = degrees < 10 ? degrees + 118 : degrees < 100 ? degrees + 28
                : degrees < 110 ? degrees + 8 : degrees - 72;
        int speed = integer(fields, "speed", 0, 799, 0);
        int course = integer(fields, "course", 0, 360, 0);
        String fix = pattern(fields.getOrDefault("micEFix", "current"), "current|old", "Mic-E fix");
        boolean d700 = id.equals("mic-e-tm-d700");
        var result = new StringBuilder().append(fix.equals("current") && !d700 ? '\u0060' : '\'')
                .append((char) degreeByte).append((char) (minutes + (minutes < 10 ? 88 : 28)))
                .append((char) (hundredths + 28))
                .append((char) (speed / 10 + (speed < 200 ? 108 : 28)))
                .append((char) (32 + speed % 10 * 10 + course / 100))
                .append((char) (28 + course % 100)).append(symbol(fields)).append(table(fields));
        if (id.equals("mic-e-th-d7")) result.append('>');
        if (d700) result.append(']');
        if (specified(fields, "altitudeMeters")) {
            result.append(base91(integer(fields, "altitudeMeters", -10000, 743570, 0) + 10000, 3)).append('}');
        }
        String telemetry = TelemetryFormats.commentExtension(fields);
        String locator = specified(fields, "locator") ? locator(fields) + "/G" : "";
        String separator = !locator.isEmpty() && (specified(fields, "comment") || !telemetry.isEmpty()) ? " " : "";
        String comment = text(fields, "comment", 40 - telemetry.length() - locator.length() - separator.length(), false);
        if (locator.isEmpty() && !comment.isEmpty() && result.length() == 9
                && (comment.charAt(0) == '\u0060' || comment.charAt(0) == '\'')) {
            throw bad("Mic-E comment starts with a reserved telemetry marker");
        }
        return result.append(locator).append(separator).append(comment).append(telemetry).toString();
    }

    static String maidenhead(Map<String, String> fields) {
        return "[" + locator(fields) + "]";
    }

    static String locator(Map<String, String> fields) {
        String locator = fields.getOrDefault("locator", "").toUpperCase(Locale.ROOT);
        return pattern(locator, "[A-R]{2}[0-9]{2}(?:[A-X]{2})?", "Maidenhead locator");
    }

    static String nmea(String id, Map<String, String> fields, Instant now) {
        String latitude = nmeaCoordinate(fields.get("latitude"), true);
        String longitude = nmeaCoordinate(fields.get("longitude"), false);
        String time = nmeaTime(fields.get("nmeaTime"), now);
        String location = latitude + "," + longitude;
        String sentence = switch (id) {
            case "nmea-gga" -> "GPGGA," + time + "," + location + ",1,"
                    + String.format(Locale.ROOT, "%02d", integer(fields, "satellites", 0, 99, 8)) + ","
                    + decimal(fields, "hdop", 0, 999, 1).toPlainString() + ","
                    + decimal(fields, "altitudeMeters", -10000, 99999, 0).toPlainString() + ",M,"
                    + decimal(fields, "geoidMeters", -10000, 10000, 0).toPlainString() + ",M,,";
            case "nmea-rmc" -> "GPRMC," + time + ",A," + location + ","
                    + decimal(fields, "speed", 0, 999, 0).toPlainString() + ","
                    + decimal(fields, "course", 0, 359.999, 0).toPlainString()
                    + "," + nmeaDate(fields.get("nmeaDate"), now) + ",,";
            case "nmea-gll" -> "GPGLL," + location + "," + time + ",A";
            default -> throw bad("Unsupported NMEA sentence");
        };
        int checksum = 0;
        for (int index = 0; index < sentence.length(); index++) {
            checksum ^= sentence.charAt(index);
        }
        return "$" + sentence + "*" + String.format(Locale.ROOT, "%02X", checksum);
    }

    private static String nmeaCoordinate(String value, boolean latitude) {
        BigDecimal decimal = PacketFormats.decimalCoordinate(value, latitude);
        int units = decimal.abs().multiply(BigDecimal.valueOf(600000)).setScale(0, RoundingMode.HALF_UP).intValueExact();
        int minutes = units % 600000;
        char hemisphere = latitude ? (decimal.signum() < 0 ? 'S' : 'N') : (decimal.signum() < 0 ? 'W' : 'E');
        return String.format(Locale.ROOT, latitude ? "%02d%02d.%04d,%c" : "%03d%02d.%04d,%c",
                units / 600000, minutes / 10000, minutes % 10000, hemisphere);
    }

    static String nmeaTime(String value, Instant now) {
        try {
            return ("now".equals(value) ? now.atOffset(ZoneOffset.UTC).toLocalTime()
                    : LocalTime.parse(pattern(value, "[0-9]{2}:[0-9]{2}:[0-9]{2}", "UTC time"))).format(UTC_TIME);
        } catch (DateTimeParseException error) {
            throw bad("Invalid NMEA UTC time");
        }
    }

    static String nmeaDate(String value, Instant now) {
        try {
            return ("now".equals(value) ? now.atOffset(ZoneOffset.UTC).toLocalDate()
                    : LocalDate.parse(pattern(value, "[0-9]{4}-[0-9]{2}-[0-9]{2}", "UTC date"))).format(UTC_DATE);
        } catch (DateTimeParseException error) {
            throw bad("Invalid NMEA UTC date");
        }
    }

    static String base91(int value, int length) {
        char[] result = new char[length];
        for (int index = length - 1; index >= 0; index--) {
            result[index] = (char) (33 + value % 91);
            value /= 91;
        }
        if (value != 0) {
            throw bad("Value exceeds the Base-91 field");
        }
        return new String(result);
    }

    private static boolean specified(Map<String, String> fields, String key) {
        return !fields.getOrDefault(key, "").isEmpty();
    }

    private static int integer(Map<String, String> fields, String key, int min, int max, int fallback) {
        if (!specified(fields, key)) {
            return fallback;
        }
        int value = Integer.parseInt(pattern(fields.get(key), "-?[0-9]{1,7}", key));
        if (value < min || value > max) {
            throw bad(key + " must be between " + min + " and " + max);
        }
        return value;
    }

    private static BigDecimal decimal(Map<String, String> fields, String key, double min, double max, int fallback) {
        if (!specified(fields, key)) {
            return BigDecimal.valueOf(fallback);
        }
        var value = new BigDecimal(pattern(fields.get(key), "-?[0-9]{1,7}(?:\\.[0-9]{1,4})?", key));
        if (value.compareTo(BigDecimal.valueOf(min)) < 0 || value.compareTo(BigDecimal.valueOf(max)) > 0) {
            throw bad(key + " must be between " + min + " and " + max);
        }
        return value;
    }

    private static String symbol(Map<String, String> fields) {
        return pattern(fields.get("symbol"), "[!-~]", "Symbol");
    }

    private static String table(Map<String, String> fields) {
        return pattern(fields.get("symbolTable"), "[/\\\\0-9A-Z]", "Symbol table");
    }
}
