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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Component
class SuiteStore {
    record Revision(UUID id, int revision, JsonNode document) {}
    record Reference(UUID id, int revision) {}

    final JdbcTemplate jdbc;
    final ObjectMapper json;
    private final TransactionTemplate transactions;

    SuiteStore(JdbcTemplate jdbc, ObjectMapper json, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.json = json;
        this.transactions = new TransactionTemplate(transactionManager);
        jdbc.update("UPDATE test_run SET state = 'INTERRUPTED' WHERE state IN ('WAITING', 'RUNNING')");
    }

    List<Revision> list(String kind) {
        return jdbc.query("""
                SELECT id, revision, document FROM resource_revision r
                WHERE kind = ? AND revision = (SELECT MAX(revision) FROM resource_revision
                    WHERE kind = r.kind AND id = r.id)
                ORDER BY id
                """, (rs, row) -> new Revision(rs.getObject(1, UUID.class), rs.getInt(2), parse(rs.getString(3))), kind);
    }

    Revision get(String kind, Reference reference) {
        if (reference == null || reference.id() == null || reference.revision() < 1) {
            throw bad("A resource reference requires an id and positive revision");
        }
        return jdbc.query("SELECT document FROM resource_revision WHERE kind = ? AND id = ? AND revision = ?",
                (rs, row) -> new Revision(reference.id(), reference.revision(), parse(rs.getString(1))),
                kind, reference.id(), reference.revision()).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Revision not found"));
    }

    List<Revision> history(String kind, UUID id) {
        return jdbc.query("SELECT revision, document FROM resource_revision WHERE kind = ? AND id = ? ORDER BY revision DESC",
                (rs, row) -> new Revision(id, rs.getInt(1), parse(rs.getString(2))), kind, id);
    }

    Revision resolveReference(String kind, Reference reference) {
        if ("packets".equals(kind) && reference != null && reference.id() != null && reference.revision() == 0) {
            return jdbc.query("""
                    SELECT revision, document FROM resource_revision
                    WHERE kind = 'packets' AND id = ? ORDER BY revision DESC LIMIT 1
                    """, (rs, row) -> new Revision(reference.id(), rs.getInt(1), parse(rs.getString(2))),
                    reference.id()).stream().findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Packet not found"));
        }
        return get(kind, reference);
    }

    synchronized Revision save(String kind, UUID id, JsonNode document) {
        int revision = 1;
        if (id == null) {
            id = UUID.randomUUID();
        } else {
            List<Revision> history = history(kind, id);
            if (history.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Resource not found");
            }
            revision = history.getFirst().revision() + 1;
        }
        return insert(kind, new Revision(id, revision, document));
    }

    Revision insert(String kind, Revision revision) {
        jdbc.update("INSERT INTO resource_revision (kind,id,revision,document) VALUES (?,?,?,?)",
                kind, revision.id(), revision.revision(), revision.document().toString());
        return revision;
    }

    synchronized void deleteSuite(UUID id) {
        transactions.executeWithoutResult(transaction -> {
            if (jdbc.update("DELETE FROM resource_revision WHERE kind = 'suites' AND id = ?", id) == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Suite not found");
            }
            jdbc.update("DELETE FROM resource_group_membership WHERE kind = 'suites' AND resource_id = ?", id);
        });
    }

    synchronized void deletePacket(UUID id) {
        transactions.executeWithoutResult(transaction -> {
            List<String> packetDocuments = jdbc.queryForList("""
                    SELECT document FROM resource_revision WHERE kind = 'packets' AND id <> ?
                    """, String.class, id);
            for (String document : packetDocuments) {
                JsonNode packet = parse(document);
                if (id.toString().equalsIgnoreCase(packet.path("innerPacket").path("id").asText())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Packet is used by third-party fixture “" + packet.path("name").asText() + "”");
                }
            }
            int removed = jdbc.update("DELETE FROM resource_revision WHERE kind = 'packets' AND id = ?", id);
            if (removed == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Packet not found");
            }
            jdbc.update("DELETE FROM resource_group_membership WHERE kind = 'packets' AND resource_id = ?", id);
            List<Revision> suites = jdbc.query("""
                    SELECT id, revision, document FROM resource_revision WHERE kind = 'suites'
                    """, (rs, row) -> new Revision(rs.getObject(1, UUID.class), rs.getInt(2), parse(rs.getString(3))));
            for (Revision suite : suites) {
                if (removePacketReferences(suite.document(), id.toString())) {
                    jdbc.update("UPDATE resource_revision SET document = ? WHERE kind = 'suites' AND id = ? AND revision = ?",
                            suite.document().toString(), suite.id(), suite.revision());
                }
            }
        });
    }

    private static boolean removePacketReferences(JsonNode suite, String packetId) {
        if (!(suite.path("steps") instanceof ArrayNode steps)) {
            return false;
        }
        boolean changed = false;
        for (int index = steps.size() - 1; index >= 0; index--) {
            JsonNode step = steps.get(index);
            if (packetId.equalsIgnoreCase(step.path("packet").path("id").asText())) {
                steps.remove(index);
                changed = true;
            } else if (step instanceof ObjectNode object && packetId.equalsIgnoreCase(step.path("reply").path("id").asText())) {
                object.remove(List.of("reply", "replyOverrides"));
                changed = true;
            }
        }
        return changed;
    }

    void event(UUID run, String kind, Map<String, ?> detail, byte[] wire) {
        jdbc.update("INSERT INTO run_event (run_id,kind,detail,wire_base64) VALUES (?,?,?,?)",
                run, kind, json.valueToTree(detail).toString(),
                wire == null ? null : Base64.getEncoder().encodeToString(wire));
    }

    long responseEvent(UUID run, String kind, Map<String, ?> detail, byte[] wire) {
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(
                    "INSERT INTO run_event (run_id,kind,detail,wire_base64) VALUES (?,?,?,?)", new String[]{"SEQUENCE"});
            statement.setObject(1, run);
            statement.setString(2, kind);
            statement.setString(3, json.valueToTree(detail).toString());
            statement.setString(4, wire == null ? null : Base64.getEncoder().encodeToString(wire));
            return statement;
        }, key);
        return java.util.Objects.requireNonNull(key.getKey()).longValue();
    }

    JsonNode parse(String value) {
        try {
            return json.readTree(value);
        } catch (Exception e) {
            throw new IllegalStateException("Invalid stored JSON", e);
        }
    }

    <T> T model(JsonNode value, Class<T> type) {
        try {
            return json.treeToValue(value, type);
        } catch (Exception e) {
            throw bad("Invalid " + type.getSimpleName() + " document");
        }
    }

    static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
