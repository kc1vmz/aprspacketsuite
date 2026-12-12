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

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Component
class ResourceGroups {
    static final List<String> KINDS = List.of("suites", "stations", "packets", "expectations");

    record Group(UUID id, String name, UUID parentId) {}
    record Input(String name, UUID parentId) {}
    record Placement(UUID groupId) {}
    record Catalog(List<Group> groups, Map<UUID, UUID> memberships) {}
    record GroupPath(String kind, List<String> path) {}

    private final SuiteStore store;
    private final TransactionTemplate transactions;

    ResourceGroups(SuiteStore store, PlatformTransactionManager manager) {
        this.store = store;
        this.transactions = new TransactionTemplate(manager);
    }

    static void checkKind(String kind) {
        if (kind == null || !KINDS.contains(kind)) throw bad("Unsupported resource type for groups");
    }

    Catalog catalog(String kind) {
        checkKind(kind);
        synchronized (store) {
            var memberships = new LinkedHashMap<UUID, UUID>();
            store.jdbc.query("""
                    SELECT resource_id, group_id FROM resource_group_membership WHERE kind = ? ORDER BY resource_id
                    """, rs -> {
                memberships.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class));
            }, kind);
            return new Catalog(store.jdbc.query("""
                    SELECT id, name, parent_id FROM resource_group WHERE kind = ? ORDER BY LOWER(name), id
                    """, (rs, row) -> new Group(rs.getObject(1, UUID.class), rs.getString(2),
                    rs.getObject(3, UUID.class)), kind), memberships);
        }
    }

    Group save(String kind, UUID id, Input input) {
        checkKind(kind);
        synchronized (store) {
            var groups = catalog(kind).groups();
            var indexed = index(groups);
            if (id != null && !indexed.containsKey(id)) throw missing();
            String name = validateName(input.name());
            UUID parent = input.parentId();
            while (parent != null) {
                if (parent.equals(id)) throw bad("A group cannot be moved into itself or a descendant");
                Group ancestor = indexed.get(parent);
                if (ancestor == null) throw missing();
                parent = ancestor.parentId();
            }
            for (Group group : groups) {
                if (!group.id().equals(id) && Objects.equals(group.parentId(), input.parentId())
                        && sameName(group.name(), name)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "A group with this name already exists here");
                }
            }
            if (id == null) {
                id = UUID.randomUUID();
                store.jdbc.update("INSERT INTO resource_group (id, kind, name, parent_id) VALUES (?, ?, ?, ?)",
                        id, kind, name, input.parentId());
            } else {
                store.jdbc.update("UPDATE resource_group SET name = ?, parent_id = ? WHERE kind = ? AND id = ?",
                        name, input.parentId(), kind, id);
            }
            return new Group(id, name, input.parentId());
        }
    }

    void delete(String kind, UUID id) {
        synchronized (store) {
            Catalog catalog = catalog(kind);
            if (catalog.groups().stream().noneMatch(group -> group.id().equals(id))) throw missing();
            if (catalog.groups().stream().anyMatch(group -> id.equals(group.parentId()))
                    || catalog.memberships().containsValue(id)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Only empty groups can be deleted");
            }
            store.jdbc.update("DELETE FROM resource_group WHERE kind = ? AND id = ?", kind, id);
        }
    }

    void move(String kind, UUID resource, UUID group) {
        synchronized (store) {
            checkKind(kind);
            if (store.history(kind, resource).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Resource not found");
            }
            if (group == null) {
                store.jdbc.update("DELETE FROM resource_group_membership WHERE kind = ? AND resource_id = ?", kind, resource);
            } else {
                requireGroup(kind, group);
                store.jdbc.update("""
                        MERGE INTO resource_group_membership (kind, resource_id, group_id)
                        KEY (kind, resource_id) VALUES (?, ?, ?)
                        """, kind, resource, group);
            }
        }
    }

    SuiteStore.Revision createInGroup(String kind, UUID group, Supplier<SuiteStore.Revision> create) {
        synchronized (store) {
            return transactions.execute(transaction -> {
                requireGroup(kind, group);
                SuiteStore.Revision revision = create.get();
                move(kind, revision.id(), group);
                return revision;
            });
        }
    }

    List<SuiteStore.Revision> members(String kind, String groupId) {
        synchronized (store) {
            Catalog catalog = catalog(kind);
            UUID group = null;
            if (!"root".equals(groupId)) {
                try {
                    group = UUID.fromString(groupId);
                } catch (IllegalArgumentException error) {
                    throw bad("Choose a group ID or root");
                }
                requireGroup(kind, group);
            }
            UUID selected = group;
            return store.list(kind).stream()
                    .filter(resource -> Objects.equals(catalog.memberships().get(resource.id()), selected)).toList();
        }
    }

    private void requireGroup(String kind, UUID group) {
        checkKind(kind);
        if (catalog(kind).groups().stream().noneMatch(entry -> entry.id().equals(group))) throw missing();
    }

    UUID ensurePath(GroupPath folder) {
        UUID parent = null;
        for (String name : folder.path()) {
            UUID current = parent;
            parent = catalog(folder.kind()).groups().stream()
                    .filter(group -> Objects.equals(group.parentId(), current) && sameName(group.name(), name))
                    .map(Group::id).findFirst()
                    .orElseGet(() -> save(folder.kind(), null, new Input(name, current)).id());
        }
        return parent;
    }

    static Map<UUID, Group> index(List<Group> groups) {
        var index = new LinkedHashMap<UUID, Group>();
        for (Group group : groups) index.put(group.id(), group);
        return index;
    }

    static List<String> path(Map<UUID, Group> index, UUID id) {
        var path = new ArrayDeque<String>();
        while (id != null) {
            Group group = index.get(id);
            path.addFirst(group.name());
            id = group.parentId();
        }
        return List.copyOf(path);
    }

    static GroupPath validatePath(GroupPath path) {
        if (path == null || path.path() == null || path.path().isEmpty()) throw bad("Group path is missing");
        checkKind(path.kind());
        return new GroupPath(path.kind(), path.path().stream().map(ResourceGroups::validateName).toList());
    }

    private static String validateName(String name) {
        if (name == null || name.isBlank() || name.strip().length() > 160 || name.chars().anyMatch(Character::isISOControl)) {
            throw bad("Enter a group name of 1–160 characters");
        }
        return name.strip();
    }

    private static boolean sameName(String first, String second) {
        return first.toLowerCase(Locale.ROOT).equals(second.toLowerCase(Locale.ROOT));
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Group not found in this resource type");
    }
}
