--liquibase formatted sql

--changeset kc1vmz:initial-schema
CREATE TABLE resource_revision (
    kind VARCHAR(32) NOT NULL,
    id UUID NOT NULL,
    revision INTEGER NOT NULL,
    document CLOB NOT NULL,
    PRIMARY KEY (kind, id, revision)
);

CREATE TABLE test_run (
    id UUID PRIMARY KEY,
    state VARCHAR(32) NOT NULL,
    profile VARCHAR(32) NOT NULL,
    suite_id UUID,
    suite_revision INTEGER,
    snapshot CLOB NOT NULL,
    endpoint VARCHAR(512) NOT NULL,
    interactive BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE run_event (
    sequence BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES test_run(id),
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    kind VARCHAR(32) NOT NULL,
    detail CLOB NOT NULL,
    wire_base64 CLOB
);
CREATE INDEX run_event_run_idx ON run_event (run_id, sequence);

CREATE TABLE resource_group (
    id UUID PRIMARY KEY,
    kind VARCHAR(32) NOT NULL,
    name VARCHAR(160) NOT NULL,
    parent_id UUID,
    UNIQUE (kind, id),
    FOREIGN KEY (kind, parent_id) REFERENCES resource_group(kind, id)
);
CREATE INDEX resource_group_parent_idx ON resource_group (kind, parent_id);

CREATE TABLE resource_group_membership (
    kind VARCHAR(32) NOT NULL,
    resource_id UUID NOT NULL,
    group_id UUID NOT NULL,
    PRIMARY KEY (kind, resource_id),
    FOREIGN KEY (kind, group_id) REFERENCES resource_group(kind, id)
);
CREATE INDEX resource_group_membership_group_idx ON resource_group_membership (kind, group_id);

--changeset kc1vmz:initial-starter-data
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('packets','10000000-0000-4000-8000-000000000001',1,
    '{"name":"Uncompressed position","type":"POSITION","variant":"Uncompressed","description":"Position with symbol and comment","conformance":"SPEC_COMPLIANT","destination":"APRS","format":"position","formatVersion":1,"fields":{"latitude":"42.5","longitude":"-71.25","symbolTable":"/","symbol":">","comment":"Test station"}}');
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('packets','10000000-0000-4000-8000-000000000002',1,
    '{"name":"Timestamped position","type":"POSITION","variant":"Timestamped","description":"Position with a day/hour/minute timestamp","conformance":"SPEC_COMPLIANT","destination":"APRS","format":"position-timed","formatVersion":1,"fields":{"latitude":"42.5","longitude":"-71.25","symbolTable":"/","symbol":">","timestamp":"151234z","comment":"Timestamped station"}}');
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('packets','10000000-0000-4000-8000-000000000003',1,
    '{"name":"APRS message","type":"MESSAGE","variant":"Numbered","description":"Message to N0CALL requesting ACK 42","conformance":"SPEC_COMPLIANT","destination":"APRS","format":"message-numbered","formatVersion":1,"fields":{"addressee":"N0CALL","messageId":"42","text":"Packet suite check"}}');
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('packets','10000000-0000-4000-8000-000000000004',1,
    '{"name":"Message ACK","type":"MESSAGE","variant":"ACK","description":"Acknowledges message ID 42","conformance":"SPEC_COMPLIANT","destination":"APRS","format":"ack","formatVersion":1,"fields":{"addressee":"N0CALL","messageId":"42"}}');
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('packets','10000000-0000-4000-8000-000000000005',1,
    '{"name":"Message REJ","type":"MESSAGE","variant":"REJ","description":"Rejects message ID 42","conformance":"SPEC_COMPLIANT","destination":"APRS","format":"rej","formatVersion":1,"fields":{"addressee":"N0CALL","messageId":"42"}}');
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('packets','10000000-0000-4000-8000-000000000006',1,
    '{"name":"Active object","type":"OBJECT","variant":"Active","description":"Announces an active object named TEST OBJ","conformance":"SPEC_COMPLIANT","destination":"APRS","format":"object-live","formatVersion":1,"fields":{"latitude":"42.5","longitude":"-71.25","symbolTable":"/","symbol":">","objectName":"TEST OBJ","timestamp":"151234z","comment":"Test object"}}');
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('packets','10000000-0000-4000-8000-000000000007',1,
    '{"name":"Killed object","type":"OBJECT","variant":"Killed","description":"Marks TEST OBJ inactive","conformance":"SPEC_COMPLIANT","destination":"APRS","format":"object-killed","formatVersion":1,"fields":{"latitude":"42.5","longitude":"-71.25","symbolTable":"/","symbol":">","objectName":"TEST OBJ","timestamp":"151234z","comment":"Test object"}}');
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('packets','10000000-0000-4000-8000-000000000008',1,
    '{"name":"Positioned weather","type":"WEATHER","variant":"Positioned","description":"Weather observation with wind, temperature, rain, humidity and pressure","conformance":"SPEC_COMPLIANT","destination":"APRS","format":"weather","formatVersion":1,"fields":{"latitude":"42.5","longitude":"-71.25","symbolTable":"/","windDirection":"220","windSpeed":"5","gust":"10","temperature":"68","rainHour":"0","rain24Hours":"0","rainMidnight":"0","humidity":"50","pressure":"10132"}}');
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('packets','10000000-0000-4000-8000-000000000009',1,
    '{"name":"General bulletin","type":"BULLETIN","variant":"General","description":"General bulletin number 1","conformance":"SPEC_COMPLIANT","destination":"APRS","format":"bulletin","formatVersion":1,"fields":{"bulletinId":"1","text":"Packet suite bulletin"}}');

INSERT INTO resource_revision (kind,id,revision,document) VALUES ('expectations','10000000-0000-4000-8000-000000000101',1,
    '{"name":"ACK for message 42","policy":"REQUIRED","match":"ACK","timeoutMillis":5000,"from":"N0CALL","to":"N0T001","messageId":"42"}');
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('suites','10000000-0000-4000-8000-000000000201',1,
    '{"name":"Starter packet catalog","description":"Replay the starter packet catalog from two stations","stationCount":2,"steps":[{"station":1,"delayMillis":750,"packet":{"id":"10000000-0000-4000-8000-000000000001","revision":1}},{"station":2,"delayMillis":750,"packet":{"id":"10000000-0000-4000-8000-000000000002","revision":1}},{"station":1,"delayMillis":750,"packet":{"id":"10000000-0000-4000-8000-000000000003","revision":1}},{"station":2,"delayMillis":750,"packet":{"id":"10000000-0000-4000-8000-000000000004","revision":1}},{"station":1,"delayMillis":750,"packet":{"id":"10000000-0000-4000-8000-000000000005","revision":1}},{"station":2,"delayMillis":750,"packet":{"id":"10000000-0000-4000-8000-000000000006","revision":1}},{"station":1,"delayMillis":750,"packet":{"id":"10000000-0000-4000-8000-000000000007","revision":1}},{"station":2,"delayMillis":750,"packet":{"id":"10000000-0000-4000-8000-000000000008","revision":1}},{"station":1,"delayMillis":750,"packet":{"id":"10000000-0000-4000-8000-000000000009","revision":1}}]}');
INSERT INTO resource_revision (kind,id,revision,document) VALUES ('suites','10000000-0000-4000-8000-000000000202',1,
    '{"name":"Message acknowledgement","description":"Check whether the client acknowledges message 42","stationCount":1,"steps":[{"station":1,"delayMillis":250,"packet":{"id":"10000000-0000-4000-8000-000000000003","revision":1},"expectation":{"id":"10000000-0000-4000-8000-000000000101","revision":1}}]}');
