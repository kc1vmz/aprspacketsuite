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

import static com.kc1vmz.aprs.suite.PacketWire.ascii;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class TncSession {
    private final InputStream input;
    private final OutputStream output;
    private boolean echo;
    private boolean converse;
    private boolean discardConverseLine;
    private volatile boolean monitoring;
    private String source = "NOCALL";
    private String route = "APRS";

    TncSession(InputStream input, OutputStream output) {
        this.input = input;
        this.output = output;
    }

    void start() throws IOException {
        write("APRSPacketSuite TNC2\r\ncmd:");
    }

    boolean monitoring() {
        return monitoring;
    }

    PacketWire.Received receive() throws IOException {
        var line = new ByteArrayOutputStream();
        while (line.size() < 4096) {
            int value = input.read();
            if (value < 0) {
                if (converse && line.size() > 0) {
                    return PacketWire.invalid(line.toByteArray(), "TNC2", "Converse packet ended without CR or LF");
                }
                throw new EOFException();
            }
            if (discardConverseLine && value != 3) {
                if (value == '\r' || value == '\n') discardConverseLine = false;
                continue;
            }
            if (value == 3) {
                discardConverseLine = false;
                converse = false;
                line.reset();
                write("\r\ncmd:");
            } else if (value == '\r' || value == '\n') {
                if (line.size() == 0) {
                    continue;
                }
                String text = line.toString(StandardCharsets.ISO_8859_1);
                if (converse) {
                    line.write(value);
                    return new PacketWire.Received(line.toByteArray(), source + ">" + route + ":" + text);
                }
                command(text.strip().toUpperCase(Locale.ROOT));
                line.reset();
            } else {
                line.write(value);
                if (echo) {
                    synchronized (output) {
                        output.write(value);
                        output.flush();
                    }
                }
            }
        }
        if (!converse) throw new IOException("TNC input line exceeds limit");
        discardConverseLine = true;
        return PacketWire.invalid(line.toByteArray(), "TNC2", "Converse packet exceeds 4096 bytes; recorded prefix only");
    }

    private void command(String text) throws IOException {
        String[] words = text.split("\\s+", 2);
        String argument = words.length == 2 ? words[1] : "";
        String result = switch (words[0]) {
            case "ECHO" -> {
                if (argument.isEmpty()) {
                    yield "ECHO " + (echo ? "ON" : "OFF");
                }
                if (!argument.equals("ON") && !argument.equals("OFF")) {
                    yield "?bad argument";
                }
                echo = argument.equals("ON");
                yield "";
            }
            case "M", "MONITOR" -> {
                if (argument.isEmpty()) {
                    yield "MONITOR " + (monitoring ? "ON" : "OFF");
                }
                if (!argument.equals("ON") && !argument.equals("OFF")) {
                    yield "?bad argument";
                }
                monitoring = argument.equals("ON");
                yield "";
            }
            case "MYCALL" -> {
                if (argument.isEmpty()) {
                    yield "MYCALL " + source;
                }
                if (!argument.matches("[A-Z0-9]{1,6}(-([0-9]|1[0-5]))?")) {
                    yield "?bad callsign";
                }
                source = argument;
                yield "";
            }
            case "UNPROTO" -> {
                if (argument.isEmpty()) {
                    yield "UNPROTO " + route;
                }
                String normalized = argument.replaceFirst("\\s+VIA\\s+", ",").replaceAll("\\s*,\\s*", ",");
                if (!normalized.matches("[A-Z0-9-]+(,[A-Z0-9-]+)*")) {
                    yield "?bad path";
                }
                route = normalized;
                yield "";
            }
            case "K", "CONV", "CONVERS", "CONVERSE" -> {
                converse = true;
                yield "";
            }
            default -> "?unknown command";
        };
        write("\r\n" + (result.isEmpty() ? "" : result + "\r\n") + (converse ? "" : "cmd:"));
    }

    private void write(String text) throws IOException {
        synchronized (output) {
            output.write(ascii(text));
            output.flush();
        }
    }
}
