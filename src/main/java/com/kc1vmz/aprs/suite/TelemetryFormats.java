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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class TelemetryFormats {
    private static final int[] LABEL_LIMITS = {7, 6, 5, 5, 4, 5, 4, 3, 3, 3, 2, 2, 2};
    private static final String DECIMAL = "-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)";

    private TelemetryFormats() {}

    static boolean metadata(String format) {
        return switch (format) {
            case "telemetry-parm", "telemetry-unit", "telemetry-eqns", "telemetry-bits" -> true;
            default -> false;
        };
    }

    static String report(String format, Map<String, String> fields) {
        String sequence;
        if (format.equals("telemetry-mic")) {
            String comma = pattern(fields.getOrDefault("micSeparator", "false"), "true|false", "MIC separator");
            sequence = comma.equals("true") ? "MIC," : "MIC";
        } else {
            sequence = threeDigits(integer(fields.get("telemetrySequence"), "Sequence number", 999)) + ",";
        }
        List<String> readings = new ArrayList<>(5);
        for (int channel = 1; channel <= 5; channel++) {
            String key = "analog" + channel;
            String value = fields.getOrDefault(key, "0");
            readings.add(format.equals("telemetry-decimal") ? decimal(value, "Analog channel " + channel)
                    : threeDigits(integer(value, "Analog channel " + channel, 999)));
        }
        String body = "T#" + sequence + String.join(",", readings) + "," + bits(fields, "0");
        return body + text(fields, "comment", 256 - body.length(), false);
    }

    static String metadataMessage(String format, Map<String, String> fields) {
        String configured = fields.getOrDefault("addressee", "");
        String addressee = configured.isEmpty() ? "N0CALL" : configured;
        String body = switch (format) {
            case "telemetry-parm" -> "PARM." + labels(fields);
            case "telemetry-unit" -> "UNIT." + labels(fields);
            case "telemetry-eqns" -> "EQNS." + equations(fields);
            case "telemetry-bits" -> "BITS." + bits(fields, "1") + project(fields);
            default -> throw bad("Unsupported telemetry metadata");
        };
        if (body.length() > 67) {
            throw bad("Telemetry metadata must fit in 67 APRS message bytes");
        }
        return PacketFormats.addressee(addressee) + body;
    }

    private static String labels(Map<String, String> fields) {
        List<String> labels = new ArrayList<>(LABEL_LIMITS.length);
        int last = 0;
        for (int index = 0; index < LABEL_LIMITS.length; index++) {
            String key = index < 5 ? "analog" + (index + 1) : "digital" + (index - 4);
            String value = text(fields, key, LABEL_LIMITS[index], false);
            if (value.matches(".*[,{|~].*")) {
                throw bad(key + " contains a reserved delimiter");
            }
            labels.add(value);
            if (!value.isEmpty()) {
                last = index + 1;
            }
        }
        if (last == 0) {
            throw bad("Specify at least one telemetry channel label");
        }
        return String.join(",", labels.subList(0, last));
    }

    private static String equations(Map<String, String> fields) {
        List<String> coefficients = new ArrayList<>(15);
        for (int channel = 1; channel <= 5; channel++) {
            for (String coefficient : List.of("a", "b", "c")) {
                String key = coefficient + channel;
                String fallback = coefficient.equals("b") ? "1" : "0";
                String value = fields.getOrDefault(key, "");
                coefficients.add(decimal(value.isEmpty() ? fallback : value, key));
            }
        }
        return String.join(",", coefficients);
    }

    private static String project(Map<String, String> fields) {
        String title = text(fields, "projectTitle", 23, false);
        if (title.matches(".*[{|~].*")) {
            throw bad("Project title contains a reserved delimiter");
        }
        return title.isEmpty() ? "" : "," + title;
    }

    static String commentExtension(Map<String, String> fields) {
        String sequence = fields.getOrDefault("telemetrySequence", "");
        List<String> analog = new ArrayList<>(5);
        boolean hasDigital = false;
        for (int channel = 1; channel <= 8; channel++) {
            hasDigital |= !fields.getOrDefault("digital" + channel, "").isEmpty();
        }
        int lastAnalog = 0;
        for (int channel = 1; channel <= 5; channel++) {
            String value = fields.getOrDefault("analog" + channel, "");
            analog.add(value);
            if (!value.isEmpty()) {
                lastAnalog = channel;
            }
        }
        if (sequence.isEmpty() && lastAnalog == 0 && !hasDigital) {
            return "";
        }
        if (lastAnalog == 0 || (hasDigital && lastAnalog != 5)
                || analog.subList(0, lastAnalog).stream().anyMatch(String::isEmpty)) {
            throw bad("Base-91 telemetry needs consecutive analog channels from A1 and all five if digital bits are used");
        }
        var extension = new StringBuilder("|")
                .append(PositionFormats.base91(integer(sequence, "Telemetry sequence", 8280), 2));
        for (int channel = 0; channel < lastAnalog; channel++) {
            extension.append(PositionFormats.base91(integer(analog.get(channel), "Analog channel " + (channel + 1), 8280), 2));
        }
        if (hasDigital) {
            String bits = bits(fields, "0");
            int value = 0;
            for (int channel = 0; channel < 8; channel++) {
                value |= (bits.charAt(channel) - '0') << channel;
            }
            extension.append(PositionFormats.base91(value, 2));
        }
        return extension.append('|').toString();
    }

    private static String bits(Map<String, String> fields, String fallback) {
        var value = new StringBuilder(8);
        for (int channel = 1; channel <= 8; channel++) {
            String bit = fields.getOrDefault("digital" + channel, "");
            value.append(bit.isEmpty() ? fallback : pattern(bit, "[01]", "Digital channel " + channel));
        }
        return value.toString();
    }

    private static int integer(String value, String label, int max) {
        int result = Integer.parseInt(pattern(value, "[0-9]{1,4}", label));
        if (result > max) {
            throw bad(label + " must be between 0 and " + max);
        }
        return result;
    }

    private static String decimal(String value, String label) {
        if (value.length() > 32) {
            throw bad(label + " is too long");
        }
        return pattern(value, DECIMAL, label);
    }

    private static String threeDigits(int value) {
        return String.format(Locale.ROOT, "%03d", value);
    }
}
