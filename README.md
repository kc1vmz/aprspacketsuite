# APRSPacketSuite

APRS client testing with replayable packet fixtures, simulated stations, and run transcripts. Requires Java 21 and Maven.

```powershell
mvn verify
java -jar target/aprs-packet-suite-1.0.0.jar
```

Open [the management UI](http://127.0.0.1:8100/). Select **Starter packet catalog**, choose an interface, and start the selected revision. Copy the endpoint from **Runs** into your client. Use **Message acknowledgement** with a client configured as `N0CALL` to check an ACK of message 42. The seeded suites include positions, messages, ACKs, REJs, objects, weather, and bulletins.

For Debian-based Linux, build an apt-installable package with `mvn -Pdeb clean verify`. See the [Debian packaging instructions](installers/apt-debian/README.md) for installation and service configuration.

## Interact with a connected client

In **Runs**, choose **Open session**, select an interface, then choose **Open idle session**. To replay a suite on connection and keep the listener's client connected afterward, start the suite with **Keep connection open** selected.

Enter a **TCP port** in either launcher to use that port. Leave it blank for an available port assigned by the operating system. The JSON profile shares the application's HTTP port.

In the session's **Queue traffic** form, select a saved packet, enter a one-off packet definition, or select a saved suite. For individual packets, provide the transmitting callsign and optionally select a response expectation. You can queue work before a client connects. Replay starts when the interface is ready. Normal jobs run in submission order. **Interrupt current execution** cancels the current execution and gives the new job priority over queued jobs. The connection stays open for subsequent jobs until the client disconnects or you stop the session.

The transcript records connection and protocol readiness, execution IDs and outcomes, packet writes, client traffic, and the observed reason the connection ended. For HTTP NDJSON, a closed client can be detected on the next packet write or idle heartbeat. JSON receptions retain one sequence across injections.

Incoming packets are checked on every interface. Invalid packets are marked **Invalid** in the transcript and are excluded from response matching. Expand an entry to see each issue, the monitor line when available, and the original wire bytes. The report and events API include the same validation details. Unrecognized packet types and oversized APRS information fields are flagged as warnings and can still be used by expectations.

| Profile | Client setup |
| --- | --- |
| `KISS` | Single-port KISS over TCP. |
| `TNC2` | TNC2 packet stream over TCP. Use **TNC2 TCP** in APRS Welcome Center. |
| `TNC2_COMMAND` | TAPR-style TCP command session. Start with `MYCALL N0CALL`, `MONITOR ON` and optionally `UNPROTO APRS` and `CONVERSE`. Use CR to terminate commands and Ctrl+C to return to command mode. This is a generic subset of the TAPR command set. |
| `APRS_IS` | Configure the listener as the APRS-IS server. The local callsign/passcode check yields a verified or receive-only session. |
| `JSON` | Paste the run URL into the APRS JSON Client's custom stream URL or select the run from feed discovery. Enter the run's transmit token in the client's configuration to send packets back. One-shot runs close when replay completes. |

### HTTP NDJSON

Feed discovery at `GET /api/v1/aprs/feeds` and live streams require no token. The client opens the stream before transmitting. `POST /api/v1/aprs/tx` submits an APRSJsonServer-compatible TNC2 packet to the run and `GET /api/v1/aprs/tx/{requestId}` retrieves its result. Both use the run's `Authorization: Bearer <token>` credential. A reported `sent` means the test harness accepted the packet for validation. Repeating a request ID with identical content returns the original result.

The token is returned when the run starts and displayed in the browser tab that started it. Copy it before reloading the page. Plain HTTP works on loopback. Use HTTPS when creating runs or submitting and checking transmissions from another machine. If HTTPS terminates at a reverse proxy, configure Spring to recognize the forwarded scheme from that trusted proxy.

## Create a suite

1. Define packets under **Packets**. Choose a type and subtype, fill in its fields, and use **Preview packet** to inspect the rendered monitor line. The same editor is available for one-off packets in **Runs**. Choose **Advanced raw fixture** for literal payloads, custom bytes, and malformed variants. Raw revisions accept `payload` or `payloadBase64` and optional `wireBase64` overrides for TCP profiles.
2. Optionally define stations and defaults for position, symbol, destination, or path. Enable **Use station value** beside a fixture field to inherit its selected station's value. Supply station revision references in a suite, and the harness fills any remaining slots up to `stationCount` with generated callsigns. Fields marked for inheritance require a configured station default or an execution override.
3. Define response expectations when needed. `REQUIRED`, `OPTIONAL`, and `FORBIDDEN` expectations match `ACK`, `REJ`, `MESSAGE`, or an `EXACT` monitor line. Typed matches can constrain source, addressee, and message ID. Unverified APRS-IS runs skip these assertions.
4. Create the suite in the **Suites** editor. Enter its name and description, assign stations, and use **Add Step**, **Move up**, and **Move down** to arrange the sequence. Pick **Latest** or a numbered packet revision. A step can also configure its delay, optional expectation, and scripted reply. The delay runs after the preceding step finishes, and the response window opens after emission. Empty suites can be saved as drafts.
5. Use the run transcript to compare fixture descriptions and emitted bytes with the client display. Each run supports one client.

Structured packet revisions use `format`, `formatVersion`, `fields`, and optional `stationFields`. `GET /api/v1/packet-formats` lists the supported formats and their fields. Use `POST /api/v1/packets/preview` with either a `packet` revision or `inlinePacket`, optionally with `profile`, `source`, a `station` revision, and field `overrides`. The preview returns the monitor text and Base64 bytes. Set a structured timestamp to `now` for a UTC timestamp generated at emission.

Position fixtures support uncompressed and Base-91 reports, Mic-E, NMEA GGA/RMC/GLL, and legacy Maidenhead locator beacons. Uncompressed and Base-91 forms expose timestamp and messaging options for the four position identifiers. Uncompressed and Mic-E support position ambiguity. Course, speed, and altitude are available where supported by the format. Mic-E generates its AX.25 destination, and NMEA generates the sentence checksum.

Weather fixtures support uncompressed and Base-91 reports, Weather Objects, positionless reports, Storm Objects, and raw Ultimeter 2000 and Peet Bros U-II samples. Positioned reports offer optional timestamps and messaging capability. Positionless reports use an `MMDDHHMM` UTC time or `now`. Enter `0` for a zero measurement or `unknown` for an unavailable measurement. Compressed wind requires direction and speed together. For solar irradiance, omit at least one rainfall field.

Under **User-Defined**, enter the one-character User ID, one-character packet type, and up to 253 bytes of data as printable ASCII or Base64. The harness adds the APRS `{` identifier. Use `{` as the User ID for experimental packets. Data containing CR or LF can be replayed through KISS or JSON.

Under **Status**, choose text status or Maidenhead status. Text status accepts an optional UTC timestamp (`DDHHMMz` or `now`). Maidenhead status uses a four- or six-character grid locator and an APRS symbol. Both can include beam heading and effective radiated power. The editor shows the remaining UTF-8 byte budget.

Under **Telemetry**, create fixed-width `T#`, legacy MIC, or variable-width decimal reports and `PARM.`, `UNIT.`, `EQNS.`, or `BITS.` metadata. A blank metadata addressee uses the transmitting callsign and SSID. Coefficients default to `0,1,0` for `a × raw² + b × raw + c`. Uncompressed, compressed, and Mic-E position forms also offer optional Base-91 comment telemetry. Enter a sequence number and consecutive readings starting at A1. Including digital bits requires all five analog readings.

Under **Third-party traffic**, choose an existing inner packet revision and enter its source or select a saved inner station. The transmitting station supplies the outer gateway source. The default inner path is `TCPIP,<gateway>*`. You can also keep the fixture path or enter a custom inner path. The app adds `}` and the inner monitor header, preserving the inner information bytes. A wrapper can use **Latest** for the inner fixture, resolved and recorded when the execution is prepared. Remove wrappers that reference a packet before deleting that packet.

Under **Query**, create directed `APRSP`, `APRSS`, and `PING?` queries or general `IGATE` and `WX` queries. General queries are RF-only and are rejected on APRS-IS runs. Under **Capabilities**, create a station capabilities report. In **Expectations**, choose **Packet type and fields** to match a position, status, route trace, station capabilities, or weather response. Add only the fields you want to check. The API uses `match: "PACKET"`, `packetType`, and an optional `fields` map. `GET /api/v1/response-fields` lists common field keys. Positions can match decimal coordinates within 0.00017 degrees, and capability tokens can be matched by name.

Suite steps accept `overrides` and `replyOverrides` field maps. Manual packet requests accept `station` and `overrides`. Overrides take precedence over fixture values and selected station defaults. An ACK or REJ expectation with `usePacketMessageId: true` takes the expected ID from the resolved numbered message, including any override.

**Add Step** also offers **Wait** (1–900 seconds) and **Go to step** (1–1000 backward jumps). A jump defaults to one repeat and counts its jumps over the entire suite execution. Reordering preserves the original target. Removing the target or moving it after the jump requires choosing another target before saving. Waits and jumps appear in the transcript.

In the API, a wait step uses `"type":"WAIT"` and `waitSeconds`. A jump step uses `"type":"GOTO"`, `targetStepId` (the earlier step's UUID `stepId`), and optional `jumps`. Packet steps use `"type":"SEND"` or omit the type.

## REST and persistence

Open [Swagger UI](http://127.0.0.1:8100/swagger-ui.html) to browse and try the REST endpoints. The generated OpenAPI definition is available as [JSON](http://127.0.0.1:8100/v3/api-docs) or [YAML](http://127.0.0.1:8100/v3/api-docs.yaml). Use your configured HTTP port if it differs from the default.

In **Import / Export**, download one JSON file containing all packet, station, expectation, and suite revisions. To import, open the file, select objects, review the dependency and conflict plan, and confirm. Selecting a suite includes the objects referenced by all its revisions. Identical objects are reused. Conflicting histories are copied under new IDs and references in the imported suites are updated. Run history stays in the source database.

The transfer endpoints are `GET /api/v1/export`, `POST /api/v1/imports/review`, and `POST /api/v1/imports`. Review accepts `bundle` and `selected` entries with `kind` and `id`. Send the same selection and the returned `review` token to commit. The commit is atomic and requires a fresh review if the plan changes.

Deleting a packet removes all its revisions and removes references from every saved suite revision. Steps that transmit it are removed, and scripted replies that use it are cleared. A suite with no remaining steps needs a new step before it can run. Existing run snapshots and transcripts are retained.

`/api/v1/{packets,stations,expectations,suites}` lists and creates resources. `PUT /api/v1/{kind}/{id}` saves a new immutable revision. Use `GET /api/v1/{kind}/{id}/revisions` or append `/{revision}` to retrieve history. A reference is an object with `id` and `revision`.

Use `POST /api/v1/runs` with a `suite` reference, a required `profile`, and an optional TCP `port`. Omit the port for automatic allocation. A suite step's packet or reply reference can use `revision: 0` for **Latest**. The server resolves it when the execution is prepared and stores the actual revision in the snapshot. `GET /api/v1/runs/{id}` returns the resolved snapshot and state. `GET /api/v1/runs/{id}/events?after=0` returns up to 500 events after the given sequence. `POST /api/v1/runs/{id}/stop` stops an active run.

Set `"interactive": true` to keep the connection open. To open it idle, omit `suite` and provide an explicit `profile`. Use `POST /api/v1/runs/{id}/executions` to submit one of these bodies:

- `{"suite":{"id":"…","revision":1}}`
- `{"source":"N0T001","packet":{"id":"…","revision":1}}`
- `{"source":"N0T001","inlinePacket":{…}}`

Packet requests can also include an `expectation` revision reference. Any execution request can include `"interrupt": true` to cancel the current job and take priority. Accepted requests return an `executionId` for locating their transcript events.

Liquibase initializes a new H2 database from `src/main/resources/db/changelog.sql`, which contains the schema and starter resources. This baseline requires a fresh database. To keep an older database available separately, point the new app at a different file with `--spring.datasource.url=jdbc:h2:file:./data/aprspacketsuite-new`. The web service and TCP run endpoints bind to loopback by default. Set `--server.address` and `--suite.bind-address` to a specific local interface for clients on another machine. The management API runs without authentication.

Licensed under GPL-3.0-or-later. See [LICENSE](LICENSE).

## Application logs

Application logs go to the console and to `logs/aprspacketsuite.log`. Set `APRSPS_LOG_DIR` to use a different directory. Logs rotate daily or at 10 MB into compressed files under `archive/` in the log directory. Archives are kept for up to 10 days with a 100 MB total size cap. Run transcripts are available through the Runs tab and its events endpoint.
