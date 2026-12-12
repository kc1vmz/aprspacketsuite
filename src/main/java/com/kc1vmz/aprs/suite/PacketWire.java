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

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class PacketWire {
    private static final int FRAME_END = 0xc0;
    private static final int FRAME_ESCAPE = 0xdb;
    private static final int MAX_INPUT = 16384;

    private PacketWire() {}

    record Diagnostic(String layer, String message) {}

    record Received(byte[] wire, String monitor, Diagnostic diagnostic) {
        Received(byte[] wire, String monitor) {
            this(wire, monitor, null);
        }
    }

    static Received invalid(byte[] wire, String layer, String message) {
        return new Received(wire, null, new Diagnostic(layer, message));
    }

    static byte[] monitor(String source, SuiteModel.Packet packet) {
        String path = packet.path() == null || packet.path().isEmpty() ? "" : "," + packet.path();
        var bytes = new ByteArrayOutputStream();
        bytes.writeBytes(ascii(source + ">" + packet.destination() + path + ":"));
        bytes.writeBytes(packet.bytes());
        return bytes.toByteArray();
    }

    static byte[] line(byte[] packet) {
        var bytes = new ByteArrayOutputStream();
        bytes.writeBytes(packet);
        bytes.writeBytes(ascii("\r\n"));
        return bytes.toByteArray();
    }

    static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] kiss(String source, SuiteModel.Packet packet) {
        String[] hops = packet.path() == null || packet.path().isEmpty()
                ? new String[0] : packet.path().split(",");
        if (hops.length > 8) {
            throw bad("KISS supports at most eight AX.25 digipeaters");
        }
        var data = new ByteArrayOutputStream();
        data.write(0);
        encodeAddress(data, packet.destination(), false, true);
        encodeAddress(data, source, hops.length == 0, false);
        for (int index = 0; index < hops.length; index++) {
            encodeAddress(data, hops[index], index == hops.length - 1, hops[index].endsWith("*"));
        }
        data.write(0x03);
        data.write(0xf0);
        data.writeBytes(packet.bytes());
        var frame = new ByteArrayOutputStream();
        frame.write(FRAME_END);
        for (byte value : data.toByteArray()) {
            switch (Byte.toUnsignedInt(value)) {
                case FRAME_END -> frame.writeBytes(new byte[]{(byte) FRAME_ESCAPE, (byte) 0xdc});
                case FRAME_ESCAPE -> frame.writeBytes(new byte[]{(byte) FRAME_ESCAPE, (byte) 0xdd});
                default -> frame.write(value);
            }
        }
        frame.write(FRAME_END);
        return frame.toByteArray();
    }

    private static void encodeAddress(ByteArrayOutputStream data, String value, boolean last, boolean flag) {
        String[] parts = value.replace("*", "").toUpperCase(Locale.ROOT).split("-");
        if (!parts[0].matches("[A-Z0-9]{1,6}") || (parts.length > 1 && !parts[1].matches("[0-9]{1,2}"))) {
            throw bad("Invalid AX.25 address: " + value);
        }
        int ssid = parts.length == 1 ? 0 : Integer.parseInt(parts[1]);
        if (ssid > 15) {
            throw bad("AX.25 SSID must be between 0 and 15: " + value);
        }
        for (char character : "%-6s".formatted(parts[0]).toCharArray()) {
            data.write(character << 1);
        }
        data.write(0x60 | (ssid << 1) | (flag ? 0x80 : 0) | (last ? 1 : 0));
    }

    static final class LineReader {
        private boolean discardOversizedLine;

        Received read(InputStream input) throws IOException {
            var bytes = new ByteArrayOutputStream();
            while (bytes.size() < MAX_INPUT) {
                int value = input.read();
                if (value < 0) {
                    if (bytes.size() > 0) return invalid(bytes.toByteArray(), "TNC2", "Packet line ended without LF");
                    throw new EOFException();
                }
                if (discardOversizedLine) {
                    if (value == '\n') discardOversizedLine = false;
                    continue;
                }
                bytes.write(value);
                if (value == '\n') {
                    byte[] line = bytes.toByteArray();
                    int length = line.length - (line.length > 1 && line[line.length - 2] == '\r' ? 2 : 1);
                    return new Received(line, new String(line, 0, length, StandardCharsets.ISO_8859_1));
                }
            }
            discardOversizedLine = true;
            return invalid(bytes.toByteArray(), "TNC2", "Packet line exceeds 16384 bytes; recorded prefix only");
        }
    }

    static final class KissReader {
        private boolean delimiterSeen;
        private boolean discardOversizedFrame;

        Received read(InputStream input) throws IOException {
            var wire = new ByteArrayOutputStream();
            if (delimiterSeen) {
                wire.write(FRAME_END);
            }
            while (wire.size() < MAX_INPUT) {
                int value = input.read();
                if (value < 0) {
                    if (wire.size() > 1) {
                        return invalid(wire.toByteArray(), "KISS", "Frame ended without a closing FEND");
                    }
                    throw new EOFException();
                }
                if (discardOversizedFrame) {
                    if (value == FRAME_END) {
                        discardOversizedFrame = false;
                    }
                    continue;
                }
                if (!delimiterSeen && value != FRAME_END) {
                    continue;
                }
                delimiterSeen = true;
                if (value == FRAME_END && wire.size() == 1) {
                    continue;
                }
                wire.write(value);
                if (value == FRAME_END && wire.size() > 1) {
                    return decodeKiss(wire.toByteArray());
                }
            }
            discardOversizedFrame = true;
            return invalid(wire.toByteArray(), "KISS", "Frame exceeds 16384 bytes; recorded prefix only");
        }
    }

    private static Received decodeKiss(byte[] wire) {
        var unescaped = new ByteArrayOutputStream();
        for (int index = 1; index < wire.length - 1; index++) {
            int value = Byte.toUnsignedInt(wire[index]);
            if (value == FRAME_ESCAPE) {
                if (++index == wire.length - 1) {
                    return invalid(wire, "KISS", "FESC at end of frame");
                }
                value = switch (Byte.toUnsignedInt(wire[index])) {
                    case 0xdc -> FRAME_END;
                    case 0xdd -> FRAME_ESCAPE;
                    default -> -1;
                };
                if (value < 0) {
                    return invalid(wire, "KISS", "Invalid escape after FESC; expected TFEND or TFESC");
                }
            }
            unescaped.write(value);
        }
        byte[] data = unescaped.toByteArray();
        if (data[0] != 0) {
            return invalid(wire, "KISS", "Expected a data frame on port 0; got command byte 0x%02X".formatted(data[0]));
        }
        if (data.length < 17) {
            return invalid(wire, "AX.25", "Frame too short for destination, source, control and PID");
        }
        List<String> addresses = new ArrayList<>();
        int offset = 1;
        boolean last = false;
        while (!last && addresses.size() < 10 && offset + 7 <= data.length) {
            var callsign = new StringBuilder();
            for (int index = offset; index < offset + 6; index++) {
                int value = Byte.toUnsignedInt(data[index]);
                if ((value & 1) != 0) {
                    return invalid(wire, "AX.25", "Address character has its low bit set");
                }
                callsign.append((char) (value >> 1));
            }
            if (!callsign.toString().matches("[A-Z0-9]{1,6} *")) {
                return invalid(wire, "AX.25", "Address must be uppercase alphanumeric with trailing space padding");
            }
            int flags = Byte.toUnsignedInt(data[offset + 6]);
            int ssid = (flags >> 1) & 15;
            addresses.add(callsign.toString().stripTrailing() + (ssid == 0 ? "" : "-" + ssid)
                    + (addresses.size() >= 2 && (flags & 0x80) != 0 ? "*" : ""));
            last = (flags & 1) != 0;
            offset += 7;
        }
        if (!last || addresses.size() < 2) {
            return invalid(wire, "AX.25", "Invalid address chain or missing final address marker");
        }
        if (offset + 2 > data.length) {
            return invalid(wire, "AX.25", "Missing control field or PID");
        }
        if ((data[offset] & 0xef) != 3 || data[offset + 1] != (byte) 0xf0) {
            return invalid(wire, "AX.25", "Expected an APRS UI frame with PID 0xF0");
        }
        String path = addresses.size() == 2 ? "" : "," + String.join(",", addresses.subList(2, addresses.size()));
        String monitor = addresses.get(1) + ">" + addresses.get(0) + path + ":"
                + new String(data, offset + 2, data.length - offset - 2, StandardCharsets.ISO_8859_1);
        return new Received(wire, monitor);
    }

    static List<ResponsePackets.Difference> differences(SuiteModel.Expectation expected, String monitor) {
        if (expected.match() == SuiteModel.Match.EXACT) {
            return expected.exact().equals(monitor) ? List.of()
                    : List.of(new ResponsePackets.Difference("monitor", expected.exact(), monitor));
        }
        if (expected.match() == SuiteModel.Match.PACKET) {
            return ResponsePackets.differences(new SuiteModel.PacketCriteria(
                    expected.packetType(), expected.from(), expected.to(), expected.fields()), ResponsePackets.decode(monitor));
        }
        int header = monitor.indexOf(">");
        int payload = monitor.indexOf(":");
        if (header < 1 || payload < header || monitor.length() < payload + 12
                || monitor.charAt(payload + 1) != ':' || monitor.charAt(payload + 11) != ':') {
            return List.of(new ResponsePackets.Difference("messageType", expected.match().name(), null));
        }
        String from = monitor.substring(0, header);
        String to = monitor.substring(payload + 2, payload + 11).stripTrailing();
        String text = monitor.substring(payload + 12);
        boolean ack = text.matches("ack[A-Za-z0-9]{1,5}(?:}[A-Za-z0-9]{0,5})?");
        boolean rejection = text.matches("rej[A-Za-z0-9]{1,5}(?:}[A-Za-z0-9]{0,5})?");
        String type = ack ? "ACK" : rejection ? "REJ" : "MESSAGE";
        int marker = text.lastIndexOf('{');
        String id = ack || rejection ? text.substring(3).split("}", -1)[0]
                : marker < 0 ? "" : text.substring(marker + 1).split("}", -1)[0];
        var differences = new ArrayList<ResponsePackets.Difference>();
        if (!expected.match().name().equals(type)) {
            differences.add(new ResponsePackets.Difference("messageType", expected.match().name(), type));
        }
        ResponsePackets.addressDifference(differences, "source", expected.from(), from);
        ResponsePackets.addressDifference(differences, "addressee", expected.to(), to);
        if (expected.messageId() != null && !expected.messageId().equals(id)) {
            differences.add(new ResponsePackets.Difference("messageId", expected.messageId(), id.isEmpty() ? null : id));
        }
        return differences;
    }
}
