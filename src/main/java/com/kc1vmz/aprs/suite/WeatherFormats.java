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

import static com.kc1vmz.aprs.suite.PacketFormats.coordinate;
import static com.kc1vmz.aprs.suite.PacketFormats.pattern;
import static com.kc1vmz.aprs.suite.PacketFormats.text;
import static com.kc1vmz.aprs.suite.PacketFormats.timestamp;
import static com.kc1vmz.aprs.suite.SuiteStore.bad;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.List;

final class WeatherFormats {
    private static final DateTimeFormatter MONTH_DAY_UTC = DateTimeFormatter.ofPattern("MMddHHmm", Locale.ROOT)
            .withZone(ZoneOffset.UTC);
    private static final Map<String, String> RAW = Map.of(
            "ultimeter-packet", "!!006B005803500000----03E9--------002105140000005D",
            "ultimeter-logging", "$ULTW0031003702CE0069----000086A00001----011901CC00000005",
            "peet-u2-hash", "#50B7500820082",
            "peet-u2-star", "*7007600000000");
    static final List<String> RAW_FIELDS = List.of("rawWindSpeed", "rawWindDirection", "rawTemperature", "rawRain",
            "rawPressure", "rawHumidity", "rawDayOfYear", "rawMinuteOfDay", "rawRainToday", "rawAverageWind",
            "rawIndoorTemperature", "rawIndoorHumidity", "rawPressureDelta", "rawPressureCorrectionLow",
            "rawPressureCorrectionHigh", "rawRainUpper", "rawRainLower");

    private WeatherFormats() {}

    static String render(String id, Map<String, String> fields, Instant now) {
        return switch (id) {
            case "weather" -> PositionFormats.positionPrefix(fields, now, false)
                    + location(fields, "_") + positionedWind(fields) + readings(fields);
            case "weather-compressed" -> PositionFormats.positionPrefix(fields, now, false) + compressedWeather(fields);
            case "weather-object" -> objectPrefix(fields, now) + location(fields, "_")
                    + positionedWind(fields) + readings(fields);
            case "weather-object-compressed" -> objectPrefix(fields, now) + compressedWeather(fields);
            case "weather-positionless" -> "_" + monthDay(fields.get("weatherTime"), now)
                    + "c" + measurement(fields, "windDirection", 0, 360, 3, "...")
                    + "s" + measurement(fields, "windSpeed", 0, 999, 3, "...") + readings(fields);
            case "weather-storm" -> storm(fields, now);
            case "weather-raw" -> raw(fields);
            case "weather-ultimeter-logging", "weather-ultimeter-packet" ->
                    ultimeter2000(fields, id.equals("weather-ultimeter-packet"));
            case "weather-ultimeter-ii-mph", "weather-ultimeter-ii-kph" ->
                    ultimeterII(fields, id.equals("weather-ultimeter-ii-kph"));
            default -> throw bad("Unsupported weather format");
        };
    }

    private static String compressedWeather(Map<String, String> fields) {
        return PositionFormats.compressedLocation(fields, "_") + compressedWind(fields) + readings(fields);
    }

    private static String objectPrefix(Map<String, String> fields, Instant now) {
        String name = text(fields, "objectName", 9, true);
        return ";%-9s*".formatted(name) + timestamp(fields.get("timestamp"), now);
    }

    private static String location(Map<String, String> fields, String symbol) {
        return coordinate(fields.get("latitude"), true)
                + pattern(fields.get("symbolTable"), "[/\\\\0-9A-Z]", "Symbol table")
                + coordinate(fields.get("longitude"), false) + symbol;
    }

    private static String positionedWind(Map<String, String> fields) {
        return measurement(fields, "windDirection", 0, 360, 3, "...")
                + "/" + measurement(fields, "windSpeed", 0, 999, 3, "...");
    }

    private static String compressedWind(Map<String, String> fields) {
        String direction = measurement(fields, "windDirection", 0, 360, 3, "...");
        String speed = fields.getOrDefault("windSpeed", "");
        if (direction.equals("...") && unknown(speed)) {
            return "   ";
        }
        if (direction.equals("...") || unknown(speed)) {
            throw bad("Compressed weather needs both wind direction and speed, or both unknown");
        }
        double knots = Double.parseDouble(pattern(speed, "[0-9]{1,3}(?:\\.[0-9]{1,2})?", "Wind speed"));
        return PositionFormats.compressedMotion(Integer.parseInt(direction), knots);
    }

    private static String readings(Map<String, String> fields) {
        StringBuilder data = new StringBuilder()
                .append('g').append(measurement(fields, "gust", 0, 999, 3, "..."))
                .append('t').append(measurement(fields, "temperature", -99, 999, 3, "..."));
        appendMeasurement(data, fields, "rainHour", 'r', 3, 999);
        appendMeasurement(data, fields, "rain24Hours", 'p', 3, 999);
        appendMeasurement(data, fields, "rainMidnight", 'P', 3, 999);
        String humidity = fields.getOrDefault("humidity", "");
        if (!humidity.isEmpty()) {
            data.append('h').append(humidity.equals("100") ? "00" : measurement(fields, "humidity", 1, 99, 2, ""));
        }
        appendMeasurement(data, fields, "pressure", 'b', 5, 99999);
        appendIrradiance(data, fields);
        String snowfall = fields.getOrDefault("snowfall", "");
        if (!snowfall.isEmpty()) {
            String amount = snowfall.matches("[0-9]\\.[0-9]") ? snowfall
                    : measurement(fields, "snowfall", 0, 999, 3, "");
            data.append('s').append(amount);
        }
        appendMeasurement(data, fields, "rainCounter", '#', 3, 999);
        String software = fields.getOrDefault("softwareCode", "");
        String unit = fields.getOrDefault("weatherUnit", "");
        if (!software.isEmpty() || !unit.isEmpty()) {
            data.append(pattern(software, "[A-Za-z0-9]", "Weather software code"))
                    .append(pattern(unit, "[A-Za-z0-9]{2,4}", "Weather unit"));
        }
        return data.append(text(fields, "comment", 32, false)).toString();
    }

    private static void appendIrradiance(StringBuilder data, Map<String, String> fields) {
        String irradiance = fields.getOrDefault("solarIrradiance", "");
        if (irradiance.isEmpty()) {
            return;
        }
        if (!fields.getOrDefault("rainHour", "").isEmpty() && !fields.getOrDefault("rain24Hours", "").isEmpty()
                && !fields.getOrDefault("rainMidnight", "").isEmpty()) {
            throw bad("Leave one rainfall field blank to include solar irradiance");
        }
        String reading = measurement(fields, "solarIrradiance", 0, 1999, 4, "");
        if (reading.equals("....")) {
            data.append("L...");
        } else {
            data.append(reading.charAt(0) == '1' ? 'l' : 'L').append(reading.substring(1));
        }
    }

    static String monthDay(String value, Instant now) {
        if ("now".equals(value)) {
            return MONTH_DAY_UTC.format(now);
        }
        String result = pattern(value, "[0-9]{8}", "Weather time (MMDDHHMM)");
        int month = Integer.parseInt(result.substring(0, 2));
        int day = Integer.parseInt(result.substring(2, 4));
        int hour = Integer.parseInt(result.substring(4, 6));
        int minute = Integer.parseInt(result.substring(6, 8));
        try {
            LocalDate.of(2000, month, day);
        } catch (java.time.DateTimeException error) {
            throw bad("Weather time contains an invalid month or day");
        }
        if (hour > 23 || minute > 59) {
            throw bad("Weather time contains an invalid hour or minute");
        }
        return result;
    }

    private static String storm(Map<String, String> fields, Instant now) {
        String track = pattern(fields.getOrDefault("stormPosition", "current"), "current|predicted", "Storm position");
        String located = coordinate(fields.get("latitude"), true)
                + (track.equals("current") ? "\\" : "/") + coordinate(fields.get("longitude"), false) + "@";
        StringBuilder report = new StringBuilder(objectPrefix(fields, now)).append(located)
                .append(required(fields, "stormDirection", 0, 360, 3)).append('/')
                .append(required(fields, "stormSpeed", 0, 999, 3)).append('/')
                .append(pattern(fields.get("stormType"), "TD|TS|HC", "Storm type"))
                .append('/').append(required(fields, "stormWind", 0, 999, 3))
                .append('^').append(required(fields, "stormGust", 0, 999, 3))
                .append('/').append(required(fields, "stormPressure", 0, 9999, 4))
                .append('>').append(required(fields, "hurricaneRadius", 0, 999, 3))
                .append('&').append(required(fields, "tropicalRadius", 0, 999, 3));
        appendMeasurement(report, fields, "galeRadius", '%', 3, 999);
        return report.toString();
    }

    private static String raw(Map<String, String> fields) {
        String frame = RAW.get(fields.getOrDefault("rawWeatherSample", ""));
        if (frame == null) {
            throw bad("Choose a legacy weather sample");
        }
        return frame;
    }

    private static String ultimeterII(Map<String, String> fields, boolean metric) {
        int direction = rawDirection(fields, 16);
        if (direction < 0) throw bad("Provide an Ultimeter II wind direction");
        int speed = rawInteger(fields, "rawWindSpeed", 0, 255, 0);
        int temperature = rawInteger(fields, "rawTemperature", -56, 199, 0) + 56;
        return String.format(Locale.ROOT, "%c%1X%02X%02X%04X%04X", metric ? '#' : '*', direction, speed, temperature,
                rawInteger(fields, "rawRainUpper", 0, 65535, 0), rawInteger(fields, "rawRainLower", 0, 65535, 0));
    }

    private static String ultimeter2000(Map<String, String> fields, boolean packetMode) {
        int direction = rawDirection(fields, 256);
        var frame = new StringBuilder(packetMode ? "$ULTW" : "!!")
                .append(rawWord(fields, "rawWindSpeed", 0, 65535, 1))
                .append(direction < 0 ? "----" : String.format(Locale.ROOT, "%04X", direction))
                .append(rawWord(fields, "rawTemperature", -32768, 32767, 1))
                .append(rawWord(fields, "rawRain", 0, 65535, 2))
                .append(rawWord(fields, "rawPressure", 0, 65535, 1));
        if (packetMode) {
            frame.append(rawWord(fields, "rawPressureDelta", -32768, 32767, 1))
                    .append(rawWord(fields, "rawPressureCorrectionLow", 0, 65535, 0))
                    .append(rawWord(fields, "rawPressureCorrectionHigh", 0, 65535, 0))
                    .append(rawWord(fields, "rawHumidity", 0, 1000, 1));
        } else {
            frame.append(rawWord(fields, "rawIndoorTemperature", -32768, 32767, 1))
                    .append(rawWord(fields, "rawHumidity", 0, 1000, 1))
                    .append(rawWord(fields, "rawIndoorHumidity", 0, 1000, 1));
        }
        String day = fields.getOrDefault("rawDayOfYear", "");
        frame.append(unknown(day) ? "----" :
                        String.format(Locale.ROOT, "%04X", rawInteger(fields, "rawDayOfYear", 1, 366, 0) - 1))
                .append(rawWord(fields, "rawMinuteOfDay", 0, 1439, 0));
        String today = fields.getOrDefault("rawRainToday", "");
        String average = fields.getOrDefault("rawAverageWind", "");
        if (!today.isEmpty() || !average.isEmpty()) frame.append(rawWord(fields, "rawRainToday", 0, 65535, 2));
        if (!average.isEmpty()) frame.append(rawWord(fields, "rawAverageWind", 0, 65535, 1));
        return frame.toString();
    }

    private static int rawDirection(Map<String, String> fields, int steps) {
        if (unknown(fields.getOrDefault("rawWindDirection", ""))) return -1;
        int angle = rawInteger(fields, "rawWindDirection", 0, 360, 0);
        return (int) Math.round(angle * steps / 360.0) % steps;
    }

    private static String rawWord(Map<String, String> fields, String key, int min, int max, int decimals) {
        if (unknown(fields.getOrDefault(key, ""))) return "----";
        return String.format(Locale.ROOT, "%04X", rawInteger(fields, key, min, max, decimals) & 0xffff);
    }

    private static int rawInteger(Map<String, String> fields, String key, int min, int max, int decimals) {
        String regex = decimals == 0 ? "-?[0-9]{1,5}" : "-?[0-9]{1,5}(?:\\.[0-9]{1," + decimals + "})?";
        int number = new BigDecimal(pattern(fields.get(key), regex, key)).movePointRight(decimals).intValueExact();
        if (number < min || number > max) throw bad("Reading out of range: " + key);
        return number;
    }

    static boolean decodeRaw(String payload, Map<String, String> fields) {
        if (payload.matches("[*#][0-9A-Fa-f]{13}")) {
            boolean metric = payload.charAt(0) == '#';
            fields.put("format", metric ? "ultimeter-ii-kph" : "ultimeter-ii-mph");
            fields.put("windSpeedUnit", metric ? "km/h" : "mph");
            rawDirection(fields, Integer.parseInt(payload.substring(1, 2), 16), 16);
            fields.put("rawWindSpeed", Integer.toString(Integer.parseInt(payload.substring(2, 4), 16)));
            fields.put("rawTemperature", Integer.toString(Integer.parseInt(payload.substring(4, 6), 16) - 56));
            fields.put("rawRainUpper", Integer.toString(Integer.parseInt(payload.substring(6, 10), 16)));
            fields.put("rawRainLower", Integer.toString(Integer.parseInt(payload.substring(10, 14), 16)));
            return true;
        }
        boolean packetMode = payload.startsWith("$ULTW");
        if (!packetMode && !payload.startsWith("!!")) return false;
        String body = payload.substring(packetMode ? 5 : 2);
        int minimumWords = packetMode ? 11 : 10;
        if (!body.matches("(?:[0-9A-Fa-f]{4}|----){" + minimumWords + "," + (minimumWords + 2) + "}")) return false;
        fields.put("format", packetMode ? "ultimeter-packet" : "ultimeter-logging");
        fields.put("windSpeedUnit", "km/h");
        readRawWord(fields, body, 0, "rawWindSpeed", 1, false);
        String directionWord = body.substring(4, 8);
        if (directionWord.equals("----")) fields.put("rawWindDirection", "unknown");
        else rawDirection(fields, Integer.parseInt(directionWord.substring(2), 16), 256);
        readRawWord(fields, body, 2, "rawTemperature", 1, true);
        readRawWord(fields, body, 3, "rawRain", 2, false);
        readRawWord(fields, body, 4, "rawPressure", 1, false);
        if (packetMode) {
            readRawWord(fields, body, 5, "rawPressureDelta", 1, true);
            readRawWord(fields, body, 6, "rawPressureCorrectionLow", 0, false);
            readRawWord(fields, body, 7, "rawPressureCorrectionHigh", 0, false);
            readRawWord(fields, body, 8, "rawHumidity", 1, false);
        } else {
            readRawWord(fields, body, 5, "rawIndoorTemperature", 1, true);
            readRawWord(fields, body, 6, "rawHumidity", 1, false);
            readRawWord(fields, body, 7, "rawIndoorHumidity", 1, false);
        }
        int day = minimumWords - 2;
        readRawWord(fields, body, day, "rawDayOfYear", 0, false);
        if (!fields.get("rawDayOfYear").equals("unknown")) {
            fields.computeIfPresent("rawDayOfYear", (key, value) -> Integer.toString(Integer.parseInt(value) + 1));
        }
        readRawWord(fields, body, day + 1, "rawMinuteOfDay", 0, false);
        readRawWord(fields, body, day + 2, "rawRainToday", 2, false);
        readRawWord(fields, body, day + 3, "rawAverageWind", 1, false);
        return true;
    }

    private static void readRawWord(Map<String, String> fields, String body, int index, String key,
                                    int decimals, boolean signed) {
        int start = index * 4;
        if (start >= body.length()) return;
        String word = body.substring(start, start + 4);
        if (word.equals("----")) {
            fields.put(key, "unknown");
            return;
        }
        int value = Integer.parseInt(word, 16);
        fields.put(key, BigDecimal.valueOf(signed ? (short) value : value, decimals).stripTrailingZeros().toPlainString());
    }

    private static void rawDirection(Map<String, String> fields, int value, int steps) {
        fields.put("rawWindDirection", BigDecimal.valueOf(value * 360L).divide(BigDecimal.valueOf(steps))
                .stripTrailingZeros().toPlainString());
    }

    private static void appendMeasurement(StringBuilder report, Map<String, String> fields, String key,
                                          char prefix, int width, int max) {
        if (!fields.getOrDefault(key, "").isEmpty()) {
            report.append(prefix).append(measurement(fields, key, 0, max, width, ""));
        }
    }

    private static String required(Map<String, String> fields, String key, int min, int max, int width) {
        if (unknown(fields.getOrDefault(key, ""))) {
            throw bad("Provide " + key);
        }
        return measurement(fields, key, min, max, width, "");
    }

    private static String measurement(Map<String, String> fields, String key, int min, int max, int width,
                                      String blank) {
        String value = fields.getOrDefault(key, "");
        if (value.isEmpty()) {
            return blank;
        }
        if (unknown(value)) {
            return ".".repeat(width);
        }
        int number = Integer.parseInt(pattern(value, "-?[0-9]{1,5}", key));
        if (number < min || number > max) {
            throw bad(key + " must be between " + min + " and " + max);
        }
        return String.format(Locale.ROOT, "%0" + width + "d", number);
    }

    private static boolean unknown(String value) {
        return value.isEmpty() || value.equalsIgnoreCase("unknown") || value.matches("\\.+");
    }
}
