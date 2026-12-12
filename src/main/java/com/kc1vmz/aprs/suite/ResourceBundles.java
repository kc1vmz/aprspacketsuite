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
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
class ResourceBundles {
    private static final String FORMAT = "APRSPacketSuite";
    private static final int VERSION = 1;
    private static final List<String> KINDS = List.of("packets", "stations", "expectations", "suites");

    record Key(String kind, UUID id) {}
    record Revision(int revision, JsonNode document) {}
    record Resource(String kind, UUID id, List<Revision> revisions, List<String> groupPath) {
        Resource(String kind, UUID id, List<Revision> revisions) {
            this(kind, id, revisions, null);
        }
        Key key() {
            return new Key(kind, id);
        }

        String name() {
            return revisions.getLast().document().path("name").asText();
        }
    }

    record Bundle(String format, int version, List<Resource> resources, List<ResourceGroups.GroupPath> groups) {}
    record ImportRequest(Bundle bundle, List<Key> selected, UUID review, boolean includeGroups) {}
    record DuplicateRequest(String name, UUID groupId, boolean copyDependencies) {}
    enum Action { CREATE, COPY, REUSE }
    record Entry(Key resource, String name, int revisionCount, Action action, UUID destinationId, Set<Key> requiredBy) {}
    record Review(UUID review, List<Entry> entries, List<ResourceGroups.GroupPath> groups) {}
    private record Plan(Review review, List<Resource> inserts, Map<Key, ResourceGroups.GroupPath> placements) {}

    private final SuiteStore store;
    private final SuiteModel model;
    private final TransactionTemplate transactions;
    private final ResourceGroups resourceGroups;

    ResourceBundles(SuiteStore store, SuiteModel model, PlatformTransactionManager manager, ResourceGroups resourceGroups) {
        this.store = store;
        this.model = model;
        this.transactions = new TransactionTemplate(manager);
        this.resourceGroups = resourceGroups;
    }

    SuiteStore.Revision duplicateSuite(UUID id, int revision, DuplicateRequest request) {
        if (request.name() == null || request.name().isBlank() || request.name().strip().length() > 160) {
            throw bad("Enter a suite name of 1–160 characters");
        }
        String name = request.name().strip();
        synchronized (store) {
            return transactions.execute(transaction -> {
                var source = store.get("suites", new SuiteStore.Reference(id, revision));
                ObjectNode document = source.document().deepCopy();
                document.put("name", name);
                if (request.copyDependencies()) {
                    copyDependencies(document, name);
                }
                model.validate("suites", document);
                if (request.groupId() == null) return store.save("suites", null, document);
                return resourceGroups.createInGroup("suites", request.groupId(), () -> store.save("suites", null, document));
            });
        }
    }

    private void copyDependencies(ObjectNode suite, String name) {
        var dependencies = new LinkedHashMap<Key, TreeMap<Integer, SuiteStore.Revision>>();
        var pending = new ArrayDeque<Map.Entry<String, JsonNode>>();
        pending.add(Map.entry("suites", suite));
        while (!pending.isEmpty()) {
            var document = pending.removeFirst();
            forEachReference(document.getKey(), document.getValue(), (kind, ref) -> {
                var source = store.resolveReference(kind, store.model(ref, SuiteStore.Reference.class));
                var key = new Key(kind, source.id());
                var revisions = dependencies.computeIfAbsent(key, ignored -> new TreeMap<>());
                if (revisions.putIfAbsent(source.revision(), source) == null) {
                    pending.addLast(Map.entry(kind, source.document()));
                }
            });
        }

        var targets = new LinkedHashMap<Key, UUID>();
        dependencies.keySet().forEach(key -> targets.put(key, UUID.randomUUID()));
        ReferenceVisitor rewrite = (kind, ref) -> {
            var source = store.model(ref, SuiteStore.Reference.class);
            var key = new Key(kind, source.id());
            var reference = (ObjectNode) ref;
            reference.put("id", targets.get(key).toString());
            if (source.revision() > 0) {
                reference.put("revision", dependencies.get(key).headMap(source.revision()).size() + 1);
            }
        };

        var folders = new HashMap<String, UUID>();
        dependencies.forEach((key, revisions) -> {
            UUID target = targets.get(key);
            int number = 0;
            for (var source : revisions.values()) {
                JsonNode copy = source.document().deepCopy();
                forEachReference(key.kind(), copy, rewrite);
                store.insert(key.kind(), new SuiteStore.Revision(target, ++number, copy));
            }
            UUID folder = folders.computeIfAbsent(key.kind(), kind -> resourceGroups.ensurePath(
                    ResourceGroups.validatePath(new ResourceGroups.GroupPath(kind, List.of(name)))));
            resourceGroups.move(key.kind(), target, folder);
        });
        forEachReference("suites", suite, rewrite);
    }

    Bundle export() {
        synchronized (store) {
            return exportSnapshot();
        }
    }

    private Bundle exportSnapshot() {
        var grouped = new LinkedHashMap<Key, List<Revision>>();
        store.jdbc.query("SELECT kind, id, revision, document FROM resource_revision ORDER BY kind, id, revision", rs -> {
            var key = new Key(rs.getString(1), rs.getObject(2, UUID.class));
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>())
                    .add(new Revision(rs.getInt(3), store.parse(rs.getString(4))));
        });
        var folders = new ArrayList<ResourceGroups.GroupPath>();
        var paths = new HashMap<Key, List<String>>();
        for (String kind : ResourceGroups.KINDS) {
            var catalog = resourceGroups.catalog(kind);
            var index = ResourceGroups.index(catalog.groups());
            for (UUID id : index.keySet()) {
                folders.add(new ResourceGroups.GroupPath(kind, ResourceGroups.path(index, id)));
            }
            catalog.memberships().forEach((resource, group) ->
                    paths.put(new Key(kind, resource), ResourceGroups.path(index, group)));
        }
        return new Bundle(FORMAT, VERSION, grouped.entrySet().stream().map(entry ->
                new Resource(entry.getKey().kind(), entry.getKey().id(), entry.getValue(), paths.get(entry.getKey()))).toList(), folders);
    }

    Review review(ImportRequest request) {
        synchronized (store) {
            return plan(request).review();
        }
    }

    Review commit(ImportRequest request) {
        synchronized (store) {
            return transactions.execute(transaction -> {
                Plan plan = plan(request);
                if (!plan.review().review().equals(request.review())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Import changed; review it again");
                }
                for (Resource resource : plan.inserts()) {
                    store.jdbc.batchUpdate("""
                            INSERT INTO resource_revision (kind, id, revision, document) VALUES (?, ?, ?, ?)
                            """, resource.revisions().stream().map(revision -> new Object[]{
                            resource.kind(), resource.id(), revision.revision(), revision.document().toString()}).toList());
                }
                var folderIds = new HashMap<ResourceGroups.GroupPath, UUID>();
                for (var folder : plan.review().groups()) {
                    folderIds.put(folder, resourceGroups.ensurePath(folder));
                }
                plan.placements().forEach((key, folder) -> resourceGroups.move(key.kind(), key.id(), folderIds.get(folder)));
                return plan.review();
            });
        }
    }

    private Plan plan(ImportRequest request) {
        Map<Key, Resource> indexed = index(request.bundle());
        var folders = new LinkedHashSet<ResourceGroups.GroupPath>();
        if (request.includeGroups() && request.bundle().groups() != null) {
            request.bundle().groups().forEach(folder -> folders.add(ResourceGroups.validatePath(folder)));
        }
        List<Key> requested = request.selected() == null ? List.of() : request.selected();
        if (requested.isEmpty() && folders.isEmpty()) {
            throw bad("Select at least one resource or include groups");
        }
        Map<Key, Set<Key>> selected = new LinkedHashMap<>();
        for (Key key : requested) {
            if (!indexed.containsKey(key)) {
                throw bad("Selected resource is missing from the file: " + key);
            }
            selected.putIfAbsent(key, new LinkedHashSet<>());
        }
        var pending = new ArrayDeque<>(selected.keySet());
        var dependencies = new HashMap<Key, Set<Key>>();
        while (!pending.isEmpty()) {
            Key key = pending.removeFirst();
            Resource resource = indexed.get(key);
            var required = new LinkedHashSet<Key>();
            dependencies.put(key, required);
            for (Revision revision : resource.revisions()) {
                forEachReference(resource.kind(), revision.document(), (kind, ref) -> {
                    var reference = store.model(ref, SuiteStore.Reference.class);
                    lookup(indexed, kind, reference, resource.name(), revision.revision());
                    var dependency = new Key(kind, reference.id());
                    required.add(dependency);
                    if (!selected.containsKey(dependency)) {
                        selected.put(dependency, new LinkedHashSet<>());
                        pending.addLast(dependency);
                    }
                    selected.get(dependency).add(key);
                });
            }
        }

        var keys = new ArrayList<>(selected.keySet());
        keys.sort(Comparator.comparingInt((Key key) -> KINDS.indexOf(key.kind())).thenComparing(Key::id));
        var ordered = new LinkedHashSet<Key>();
        var visiting = new LinkedHashSet<Key>();
        for (Key key : keys) {
            order(key, dependencies, visiting, ordered);
        }
        var mapped = new HashMap<Key, UUID>();
        var targets = new LinkedHashSet<Key>();
        var entries = new ArrayList<Entry>();
        var inserts = new ArrayList<Resource>();
        var reviewedResources = new ArrayList<Resource>();
        var placements = new LinkedHashMap<Key, ResourceGroups.GroupPath>();
        var catalogs = new LinkedHashMap<String, ResourceGroups.Catalog>();
        ResourceGroups.KINDS.forEach(kind -> catalogs.put(kind, resourceGroups.catalog(kind)));
        for (Key key : ordered) {
            Resource source = indexed.get(key);
            validate(source, indexed);
            List<Revision> revisions = source.revisions();
            if (!dependencies.get(key).isEmpty()) {
                revisions = remap(key.kind(), revisions, mapped);
            }
            UUID target = key.id();
            List<Revision> existing = local(key);
            Action action = Action.CREATE;
            if (!existing.isEmpty() && !existing.equals(revisions)) {
                target = copyId(key, revisions, indexed.keySet(), targets);
                existing = local(new Key(key.kind(), target));
                action = Action.COPY;
            }
            if (!existing.isEmpty()) {
                action = Action.REUSE;
            }
            targets.add(new Key(key.kind(), target));
            mapped.put(key, target);
            Resource resolved = new Resource(key.kind(), target, revisions);
            if (source.groupPath() != null && !source.groupPath().isEmpty()) {
                var folder = new ResourceGroups.GroupPath(key.kind(), source.groupPath());
                folders.add(folder);
                if (!catalogs.get(key.kind()).memberships().containsKey(target)) {
                    placements.put(resolved.key(), folder);
                }
            }
            reviewedResources.add(resolved);
            entries.add(new Entry(key, source.name(), revisions.size(), action, target, selected.get(key)));
            if (action != Action.REUSE) {
                inserts.add(resolved);
            }
        }
        List<ResourceGroups.GroupPath> reviewedGroups = List.copyOf(folders);
        UUID token = fingerprint(store.json.valueToTree(List.of(entries, reviewedResources, reviewedGroups,
                catalogs, placements)).toString());
        return new Plan(new Review(token, entries, reviewedGroups), inserts, placements);
    }

    private static void order(Key key, Map<Key, Set<Key>> dependencies, Set<Key> visiting, Set<Key> ordered) {
        if (ordered.contains(key)) {
            return;
        }
        if (visiting.size() >= 64 || !visiting.add(key)) {
            throw bad("Import contains a circular or excessively deep packet dependency");
        }
        for (Key dependency : dependencies.get(key)) {
            order(dependency, dependencies, visiting, ordered);
        }
        visiting.remove(key);
        ordered.add(key);
    }

    private Map<Key, Resource> index(Bundle bundle) {
        if (bundle == null || !FORMAT.equals(bundle.format()) || bundle.version() != VERSION || bundle.resources() == null) {
            throw bad("Expected an APRSPacketSuite export file with version 1");
        }
        var resources = new LinkedHashMap<Key, Resource>();
        for (Resource resource : bundle.resources()) {
            if (resource == null || resource.kind() == null || !KINDS.contains(resource.kind()) || resource.id() == null
                    || resource.revisions() == null || resource.revisions().isEmpty()) {
                throw bad("Each resource needs a supported kind, an ID and at least one revision");
            }
            var numbers = new LinkedHashSet<Integer>();
            for (Revision revision : resource.revisions()) {
                if (revision == null || revision.revision() < 1 || !numbers.add(revision.revision())
                        || revision.document() == null || !revision.document().isObject()
                        || !revision.document().path("name").isTextual() || revision.document().path("name").asText().isBlank()) {
                    throw bad("Invalid or duplicate revision in " + resource.key());
                }
            }
            var sorted = resource.revisions().stream().sorted(Comparator.comparingInt(Revision::revision)).toList();
            List<String> groupPath = resource.groupPath();
            if (groupPath != null && !groupPath.isEmpty()) {
                groupPath = ResourceGroups.validatePath(new ResourceGroups.GroupPath(resource.kind(), groupPath)).path();
            }
            if (resources.putIfAbsent(resource.key(), new Resource(resource.kind(), resource.id(), sorted, groupPath)) != null) {
                throw bad("Duplicate resource in import file: " + resource.key());
            }
        }
        return resources;
    }

    private void validate(Resource resource, Map<Key, Resource> indexed) {
        for (Revision revision : resource.revisions()) {
            switch (resource.kind()) {
                case "packets" -> model.validatePacket(store.model(revision.document(), SuiteModel.Packet.class),
                        (kind, reference) -> lookup(indexed, kind, reference, resource.name(), revision.revision()));
                case "suites" -> model.resolve(store.model(revision.document(), SuiteModel.Suite.class), null,
                        (kind, reference) -> lookup(indexed, kind, reference, resource.name(), revision.revision()));
                default -> model.validate(resource.kind(), revision.document());
            }
        }
    }

    private static SuiteStore.Revision lookup(Map<Key, Resource> indexed, String kind, SuiteStore.Reference reference,
                                   String suiteName, int revision) {
        Resource resource = reference == null ? null : indexed.get(new Key(kind, reference.id()));
        if (resource != null) {
            if (kind.equals("packets") && reference.revision() == 0) {
                Revision latest = resource.revisions().getLast();
                return new SuiteStore.Revision(resource.id(), latest.revision(), latest.document());
            }
            for (Revision candidate : resource.revisions()) {
                if (candidate.revision() == reference.revision()) {
                    return new SuiteStore.Revision(resource.id(), candidate.revision(), candidate.document());
                }
            }
        }
        throw bad("Suite “" + suiteName + "” revision " + revision + " references a missing " + kind + " revision: "
                + reference);
    }

    @FunctionalInterface
    private interface ReferenceVisitor {
        void accept(String kind, JsonNode reference);
    }

    private static void forEachReference(String kind, JsonNode document, ReferenceVisitor visit) {
        if (kind.equals("packets") && "third-party".equals(document.path("format").asText())) {
            visit.accept("packets", document.path("innerPacket"));
            if (document.hasNonNull("innerStation")) {
                visit.accept("stations", document.path("innerStation"));
            }
        }
        if (!kind.equals("suites")) {
            return;
        }
        for (JsonNode station : document.path("stations")) {
            visit.accept("stations", station);
        }
        for (JsonNode step : document.path("steps")) {
            if (List.of("WAIT", "GOTO").contains(step.path("type").asText())) {
                continue;
            }
            visit.accept("packets", step.path("packet"));
            for (String field : List.of("reply", "expectation")) {
                if (step.hasNonNull(field)) {
                    visit.accept(field.equals("reply") ? "packets" : "expectations", step.path(field));
                }
            }
        }
    }

    private List<Revision> remap(String resourceKind, List<Revision> revisions, Map<Key, UUID> targets) {
        return revisions.stream().map(revision -> {
            JsonNode document = revision.document().deepCopy();
            forEachReference(resourceKind, document, (kind, ref) -> {
                var reference = store.model(ref, SuiteStore.Reference.class);
                UUID target = targets.get(new Key(kind, reference.id()));
                if (!reference.id().equals(target)) {
                    ((ObjectNode) ref).put("id", target.toString());
                }
            });
            return new Revision(revision.revision(), document);
        }).toList();
    }

    private List<Revision> local(Key key) {
        return store.history(key.kind(), key.id()).reversed().stream()
                .map(revision -> new Revision(revision.revision(), revision.document())).toList();
    }

    private UUID copyId(Key original, List<Revision> revisions, Set<Key> sourceKeys, Set<Key> targets) {
        for (int attempt = 0; ; attempt++) {
            UUID id = fingerprint(original + ":" + revisions.hashCode() + ":" + attempt);
            var candidate = new Key(original.kind(), id);
            if (sourceKeys.contains(candidate) || targets.contains(candidate)) {
                continue;
            }
            List<Revision> local = local(candidate);
            if (local.isEmpty() || local.equals(revisions)) {
                return id;
            }
        }
    }

    private static UUID fingerprint(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }
}
