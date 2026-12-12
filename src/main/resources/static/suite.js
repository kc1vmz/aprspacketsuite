const find = id => document.getElementById(id);
const api = '/api/v1';
let kind = 'suites';
let selected;
let activeRun;
let deletion;
let cursor = 0;
let assertionTotals;
let refreshVersion = 0;
let runListVersion = 0;
let injectionOptions = {};
let packetFormats = [];
let packetEditor;
let inlineEditor;
let stationEditor;
let suiteEditor;
let expectationEditor;
let responseFields;
let suiteLibrary;
let stationReferences = new Map();
const transmitTokens = new Map();
let previewRequest = 0;

const examples = {
    packets: {name: 'Position', type: 'POSITION', variant: 'Uncompressed', conformance: 'SPEC_COMPLIANT',
        description: 'Position with a comment', destination: 'APRS', path: '', payload: '!4230.00N/07115.00W>Test'},
    expectations: {name: 'Message acknowledgement', policy: 'REQUIRED', match: 'ACK',
        timeoutMillis: 5000, from: 'N0CALL', to: 'N0TEST', messageId: '42'},
    suites: {name: 'New suite', stationCount: 2, profile: 'TNC2',
        steps: [{station: 1, delayMillis: 1000, packet: {id: '', revision: 1}}]}
};

async function request(path, method = 'GET', body) {
    const options = {method};
    if (body !== undefined) {
        options.headers = {'Content-Type': 'application/json'};
        options.body = JSON.stringify(body);
    }
    const response = await fetch(api + path, options);
    if (!response.ok) {
        const error = await response.json().catch(() => ({}));
        throw new Error(error.message || error.detail || response.statusText);
    }
    return response.status === 204 ? undefined : response.json();
}

function notice(message = '', error = false) {
    find('notice').textContent = message;
    find('notice').dataset.error = error;
}

function handle(action) {
    return async event => {
        try {
            await action(event);
        } catch (error) {
            notice(error.message, true);
        }
    };
}

async function browse(next, selectId, selectedGroupId) {
    const version = ++refreshVersion;
    notice();
    const help = next === 'help';
    const [records, formats, library, responseCatalog, folders] = await Promise.all([
        next === 'transfer' || help ? [] : request('/' + next),
        (next === 'packets' || next === 'runs') && !packetFormats.length ? request('/packet-formats') : packetFormats,
        next === 'suites' ? Promise.all(['packets', 'stations', 'expectations'].map(groupedResourceList)) : null,
        next === 'expectations' && !responseFields ? request('/response-fields') : responseFields,
        groupedKinds.has(next) ? request('/' + next + '/groups') : null]);
    if (version !== refreshVersion) return;
    notice();
    packetFormats = formats;
    if (library) suiteLibrary = {packets: library[0], stations: library[1], expectations: library[2]};
    responseFields = responseCatalog;
    kind = next;
    selected = undefined;
    activeRun = undefined;
    groupCatalog = folders;
    groupedRecords = folders ? records : [];
    groupContext = null;
    find('group-panel').hidden = true;
    find('new-group').hidden = !folders;
    find('open-suite-builder').hidden = kind !== 'suites';
    find('editor').hidden = true;
    find('launch').hidden = true;
    find('run-panel').hidden = true;
    find('transfer-panel').hidden = kind !== 'transfer';
    find('help-panel').hidden = !help;
    find('resource-sidebar').hidden = help;
    find('workspace').classList.toggle('help-view', help);
    find('new').hidden = kind === 'transfer';
    find('new').textContent = kind === 'runs' ? 'Open session' : 'New';
    find('section-title').textContent = kind === 'transfer' ? 'Import / Export' : next[0].toUpperCase() + next.slice(1);
    document.querySelectorAll('[data-kind]').forEach(button => {
        button.setAttribute('aria-current', String(button.dataset.kind === kind));
    });
    const list = find('resources');
    const listVersion = ++runListVersion;
    const runButtons = new Map();
    list.replaceChildren();
    function addResource(record, host) {
        const item = document.createElement('li');
        const button = document.createElement('button');
        button.textContent = kind === 'runs' ? runLabel(record) : record.document.name;
        if (kind === 'runs') runButtons.set(record.id, button);
        button.onclick = handle(async () => {
            notice();
            const current = ++refreshVersion;
            if (kind === 'runs') {
                await showRun(record.id);
            } else {
                groupContext = groupCatalog?.memberships[record.id] ?? null;
                await showResource(record.id, current);
            }
            if (current === refreshVersion) {
                markResourceSelection(list, button);
            }
        });
        item.append(button);
        host.append(item);
        if (record.id === selectId) button.click();
        return button;
    }
    if (folders) renderGroupTree(list, records, selectId, selectedGroupId, addResource);
    else for (const record of records) addResource(record, list);
    if (kind === 'runs' && records.some(runIsOpen)) {
        setTimeout(handle(() => refreshRunList(listVersion, runButtons)), 750);
    }
    if (help) await showApplicationInfo(version);
}

async function showApplicationInfo(version) {
    try {
        const info = await request('/application-info');
        if (version !== refreshVersion) return;
        find('help-version').textContent = info.version;
        find('help-author').textContent = info.author;
        find('help-copyright').textContent = info.copyrightYear;
        showHelpLink('help-website', info.website, info.website);
        showHelpLink('help-license', info.licenseType, info.licenseUrl);
    } catch (error) {
        if (version === refreshVersion) notice(error.message, true);
    }
}

function showHelpLink(id, label, url) {
    const link = find(id);
    link.textContent = label;
    if (/^https?:\/\//i.test(url)) link.href = url;
    else link.removeAttribute('href');
}

function runLabel(run) {
    return run.profile + ' · ' + (run.interactive ? 'Session' : 'Replay') + ' · ' + run.state;
}

function runIsOpen(run) {
    return run.state === 'RUNNING' || run.state === 'WAITING';
}

async function refreshRunList(version, buttons) {
    if (version !== runListVersion) return;
    let retry = true;
    try {
        const runs = await request('/runs');
        if (version !== runListVersion) return;
        retry = false;
        for (const run of runs) {
            const button = buttons.get(run.id);
            if (button) {
                const label = runLabel(run);
                if (button.textContent !== label) button.textContent = label;
                retry ||= runIsOpen(run);
            }
        }
    } finally {
        if (retry && version === runListVersion) {
            setTimeout(handle(() => refreshRunList(version, buttons)), 750);
        }
    }
}

async function showResource(id, version) {
    const revisions = await request('/' + kind + '/' + id + '/revisions');
    if (version !== refreshVersion) return;
    const select = find('revisions');
    select.replaceChildren(...revisions.map(record => new Option('Revision ' + record.revision, record.revision)));
    select.onchange = () => edit(revisions.find(record => record.revision === Number(select.value)));
    edit(revisions[0]);
}

function edit(record) {
    selected = record;
    find('group-panel').hidden = true;
    find('move-resource').hidden = !record || !groupCatalog;
    find('editor').hidden = false;
    find('launch').hidden = true;
    find('start-now').hidden = kind !== 'suites' || !record?.document.steps?.length;
    find('duplicate-suite').hidden = kind !== 'suites' || !record;
    find('open-preview').hidden = kind !== 'packets';
    find('delete-resource').hidden = !record || !['packets', 'suites'].includes(kind);
    find('revisions').hidden = !record;
    find('profile').value = '';
    find('run-port').value = '';
    find('profile').options[0].hidden = false;
    find('keep-open-label').hidden = false;
    find('keep-open').checked = false;
    find('start').textContent = 'Start selected revision';
    updateProfileNote();
    const forms = ['packets', 'stations', 'suites', 'expectations'].includes(kind);
    find('document-label').hidden = forms;
    find('document').hidden = forms;
    find('document').disabled = forms;
    find('packet-fields').hidden = kind !== 'packets' && kind !== 'stations';
    find('suite-fields').hidden = kind !== 'suites';
    find('suite-fields').disabled = kind !== 'suites';
    find('expectation-fields').hidden = kind !== 'expectations';
    find('expectation-fields').disabled = kind !== 'expectations';
    if (kind === 'packets') {
        packetEditor = createPacketEditor(find('packet-fields'), record?.document);
    } else if (kind === 'stations') {
        stationEditor = createStationEditor(find('packet-fields'), record?.document);
    } else if (kind === 'suites') {
        const saved = record?.document;
        suiteEditor = createSuiteEditor(find('suite-fields'), saved, suiteLibrary);
    } else if (kind === 'expectations') {
        expectationEditor = createExpectationEditor(find('expectation-fields'), record?.document);
    } else {
        find('document').value = JSON.stringify(record?.document ?? examples[kind], null, 2);
    }
}

let responseFieldListId = 0;

function createExpectationEditor(host, saved, packetOnly = false) {
    const name = packetInput(saved?.name ?? '');
    name.required = true;
    const policy = expectationChoice([['REQUIRED', 'Required'], ['OPTIONAL', 'Optional'], ['FORBIDDEN', 'Forbidden']],
        saved?.policy ?? 'REQUIRED');
    const timeout = suiteNumber(saved?.timeoutMillis ?? 5000, 1, 300000);
    const match = expectationChoice([['PACKET', 'Packet type and fields'], ['MULTIPLE_PACKETS', 'Multiple packets'],
        ['ACK', 'Message ACK'],
        ['REJ', 'Message REJ'], ['MESSAGE', 'Message'], ['EXACT', 'Exact monitor line']], saved?.match ?? 'PACKET');
    const packetType = expectationChoice([['POSITION', 'Position'], ['STATUS', 'Status'], ['TRACE', 'Route trace'],
        ['CAPABILITIES', 'Station capabilities'], ['WEATHER', 'Weather'], ['OBJECT', 'Object'],
        ['ITEM', 'Item'], ['MESSAGE', 'Message'], ['ACK', 'Message ACK'], ['BULLETIN', 'Bulletin']], saved?.packetType ?? 'POSITION');
    const source = packetInput(saved?.from ?? '');
    const addressee = packetInput(saved?.to ?? '');
    const messageId = packetInput(saved?.messageId ?? '');
    const usePacketId = document.createElement('input');
    usePacketId.type = 'checkbox';
    usePacketId.checked = saved?.usePacketMessageId ?? false;
    const exact = packetInput(saved?.exact ?? '');
    const criteria = document.createElement('div');
    criteria.className = 'packet-form-wide packet-form';
    const rows = document.createElement('div');
    rows.className = 'packet-form-wide packet-form';
    const validKeys = document.createElement('datalist');
    validKeys.id = 'response-field-options-' + ++responseFieldListId;
    const fields = [];

    const addField = suiteButton('Add field', () => addRow('', ''));
    const rowGroup = packetGroup('Expected fields', rows, addField, validKeys);
    function addRow(key, expected) {
        const field = packetInput(key);
        field.setAttribute('list', validKeys.id);
        const value = packetInput(expected);
        const row = document.createElement('div');
        row.className = 'actions packet-form-wide';
        const pair = {field, value};
        row.append(packetControl('Field', field), packetControl('Expected value', value),
            suiteButton('Remove field', () => {
                fields.splice(fields.indexOf(pair), 1);
                row.remove();
            }));
        fields.push(pair);
        rows.append(row);
    }
    for (const [key, expected] of Object.entries(saved?.fields ?? {})) addRow(key, expected);

    const packetEditors = [];
    const packetRows = document.createElement('div');
    packetRows.className = 'packet-form-wide packet-form';
    const addPacket = suiteButton('Add expected packet', () => addPacketRow({}));
    function addPacketRow(savedPacket) {
        const content = document.createElement('div');
        content.className = 'packet-form-wide';
        const read = createExpectationEditor(content, savedPacket, true);
        const group = packetGroup('Expected packet', content, suiteButton('Remove packet', () => {
            packetEditors.splice(packetEditors.indexOf(read), 1);
            group.remove();
            addPacket.disabled = false;
        }));
        packetEditors.push(read);
        packetRows.append(group);
        addPacket.disabled = packetEditors.length >= 32;
    }
    if (!packetOnly) {
        for (const packet of saved?.packets ?? []) addPacketRow(packet);
    }

    function showCriteria() {
        const mode = match.value;
        const controls = [];
        if (mode === 'PACKET') {
            controls.push(packetControl('Response packet type', packetType), packetControl('Source callsign', source));
            if (['TRACE', 'MESSAGE', 'ACK', 'BULLETIN'].includes(packetType.value)) controls.push(packetControl('Addressee', addressee));
            controls.push(rowGroup);
            validKeys.replaceChildren(...(responseFields[packetType.value] ?? []).map(key => new Option(key, key)));
        } else if (mode === 'MULTIPLE_PACKETS') {
            if (!packetEditors.length) {
                addPacketRow({packetType: 'POSITION'});
                addPacketRow({packetType: 'STATUS'});
            }
            controls.push(packetRows, addPacket);
        } else if (mode === 'EXACT') {
            controls.push(packetControl('Exact monitor line', exact, 'packet-form-wide'));
        } else {
            controls.push(packetControl('Source callsign', source), packetControl('Addressee', addressee),
                packetControl('Message ID', messageId));
            if (mode === 'ACK' || mode === 'REJ') {
                controls.push(packetControl('Use the sent packet’s message ID', usePacketId, 'inherit-field'));
            }
        }
        criteria.replaceChildren(...controls);
    }
    match.onchange = showCriteria;
    packetType.onchange = showCriteria;
    if (packetOnly) {
        host.replaceChildren(criteria);
    } else {
        host.replaceChildren(packetGroup('General Information', packetControl('Name', name),
            packetControl('Policy', policy), packetControl('Response timeout (milliseconds)', timeout)),
            packetGroup('Response match', packetControl('Match', match), criteria));
    }
    showCriteria();
    return () => {
        const value = packetOnly ? {} :
            {name: name.value.trim(), policy: policy.value, match: match.value, timeoutMillis: timeout.valueAsNumber};
        if (match.value === 'MULTIPLE_PACKETS') return {...value, packets: packetEditors.map(read => read())};
        if (match.value === 'EXACT') return {...value, exact: exact.value};
        if (source.value.trim()) value.from = source.value.trim();
        if (match.value === 'PACKET') {
            value.packetType = packetType.value;
            if (['TRACE', 'MESSAGE', 'ACK', 'BULLETIN'].includes(packetType.value) && addressee.value.trim()) value.to = addressee.value.trim();
            value.fields = Object.fromEntries(fields.filter(row => row.field.value.trim())
                .map(row => [row.field.value.trim(), row.value.value]));
        } else {
            if (addressee.value.trim()) value.to = addressee.value.trim();
            if (messageId.value.trim()) value.messageId = messageId.value.trim();
            if ((match.value === 'ACK' || match.value === 'REJ') && usePacketId.checked) value.usePacketMessageId = true;
        }
        return value;
    };
}

function expectationChoice(options, selected) {
    const input = document.createElement('select');
    input.replaceChildren(...options.map(([value, label]) => new Option(label, value)));
    input.value = selected;
    return input;
}

function createStationEditor(host, existing) {
    const container = document.createElement('div');
    container.className = 'packet-form';
    const name = packetInput(existing?.name ?? '');
    const callsign = packetInput(existing?.callsign ?? '');
    container.append(packetGroup('General Settings', packetControl('Station name', name),
        packetControl('Callsign', callsign)));
    const groups = [
        ['Location', [['latitude', 'Default latitude (decimal degrees)'],
            ['longitude', 'Default longitude (decimal degrees)']]],
        ['Symbol', [['symbolTable', 'Default symbol table'], ['symbol', 'Default symbol']]],
        ['Digipeater path', [['destination', 'Default Destination / Device ID'], ['path', 'Default path']]]
    ];
    const inputs = new Map();
    for (const [title, fields] of groups) {
        const controls = fields.map(([key, label]) => {
            const input = stationFieldInput(key, existing?.defaults?.[key] ?? '');
            inputs.set(key, input);
            return packetControl(label, input);
        });
        if (title === 'Location') controls.push(locationButton(inputs.get('latitude'), inputs.get('longitude')));
        container.append(packetGroup(title, ...controls));
    }
    connectSymbolFields(inputs.get('symbolTable'), inputs.get('symbol'));
    host.replaceChildren(container);
    return () => ({
        name: name.value.trim(), callsign: callsign.value.trim(),
        defaults: Object.fromEntries([...inputs].map(([key, input]) => [key, input.value.trim()])
            .filter(([key, value]) => value || key === 'path'))
    });
}

function createPacketEditor(host, existing, oneOff = false) {
    const controls = document.createElement('div');
    controls.className = 'packet-form';
    const type = document.createElement('select');
    const subtype = document.createElement('select');
    const raw = document.createElement('textarea');
    raw.spellcheck = false;
    raw.value = JSON.stringify(existing && !existing.format ? existing : examples.packets, null, 2);
    const rawField = packetControl('Raw fixture JSON', raw, 'packet-form-wide');
    const details = document.createElement('div');
    details.className = 'packet-form packet-form-wide';
    const fields = document.createElement('div');
    fields.className = 'packet-form packet-form-wide';
    const types = [...new Set(packetFormats.map(format => format.type))];
    type.replaceChildren(...types.map(value => new Option(value === 'USER_DEFINED' ? 'User-Defined'
        : value === 'THIRD_PARTY' ? 'Third-party traffic'
        : value[0] + value.slice(1).toLowerCase(), value)),
        new Option('Advanced raw fixture', 'raw'));
    type.value = existing ? (existing.format ? existing.type : 'raw') : 'POSITION';

    const name = packetInput(existing?.name ?? '');
    const description = packetInput(existing?.description ?? '');
    const destination = packetValue({key: 'destination', label: 'Destination / Device ID', station: true},
        existing?.destination ?? 'APRS', existing?.stationFields);
    const path = packetValue({key: 'path', label: 'Digipeater path', station: true},
        existing?.path ?? '', existing?.stationFields);

    const formatControl = packetControl('Subtype', subtype);
    const formatRow = document.createElement('div');
    formatRow.className = 'packet-format-row packet-form-wide';
    formatRow.append(packetControl('APRS packet type', type), formatControl);
    details.append(packetGroup('General Information', packetControl('Packet name', name),
        packetControl('Description', description)), fields);
    controls.append(formatRow, details, rawField);
    host.replaceChildren(controls);

    let packetFields = [];
    let wrappedControls;
    function showFields(values = {}, inherited = []) {
        const format = packetFormats.find(item => item.id === subtype.value);
        const thirdParty = format?.id === 'third-party';
        wrappedControls = thirdParty ? thirdPartyReferences(existing, oneOff ? undefined : selected?.id) : undefined;
        packetFields = (format?.fields ?? []).map(field => packetValue(field,
            values[field.key] ?? field.initial, inherited));
        const inputs = new Map(packetFields.map(field => [field.key, field.input]));
        connectSymbolFields(inputs.get('symbolTable'), inputs.get('symbol'));
        const extension = inputs.get('dataExtension');
        const antennaFields = ['antennaHeightFeet', 'antennaGainDbi', 'antennaDirection'];
        const extensionFields = {
            'course-speed': ['course', 'speed'],
            phg: ['powerWatts', ...antennaFields],
            range: ['radioRangeMiles'],
            dfs: ['signalStrength', ...antennaFields]
        };
        const extensionKeys = [...new Set(Object.values(extensionFields).flat())];
        if (extension) {
            const controls = packetFields.filter(field => extensionKeys.includes(field.key));
            const showExtensionFields = () => {
                const active = extensionFields[extension.value] ?? [];
                for (const field of controls) {
                    field.input.disabled = !active.includes(field.key);
                    field.element.hidden = field.input.disabled;
                }
            };
            extension.addEventListener('change', showExtensionFields);
            showExtensionFields();
        }
        const analog = Array.from({length: 5}, (_, index) => 'analog' + (index + 1));
        const digital = Array.from({length: 8}, (_, index) => 'digital' + (index + 1));
        const coefficients = Array.from({length: 5}, (_, index) =>
            ['A' + (index + 1) + ' coefficients', ['a', 'b', 'c'].map(name => name + (index + 1))]);
        const commentTelemetry = format?.type === 'POSITION' && inputs.has('telemetrySequence');
        const telemetryGroups = commentTelemetry
            ? [['Base-91 comment telemetry', ['telemetrySequence', ...analog, ...digital]]]
            : [['Telemetry report', ['telemetrySequence', 'micSeparator']],
                ['Analog channels', analog], ['Digital channels', digital], ...coefficients,
                ['Project', ['projectTitle']]];
        const groups = [
            [format?.type === 'OBJECT' ? 'Object report' : format?.type === 'ITEM' ? 'Item report' : 'Packet values',
                ['objectName', 'objectState', 'itemName', 'itemState', 'reportState', 'signpostLabel',
                    'weatherTime', 'messaging', 'micEFix', 'micEStatus', 'nmeaTime', 'nmeaDate',
                    'addressee', 'messageId', 'ackId', 'bulletinId', 'bulletinGroup', 'announcementId', 'text']],
            [format?.type === 'STATUS' ? 'Status' : 'Time', ['timestamp', 'statusText']],
            ['Beam heading and power', ['beamHeading', 'beamErp']],
            ['User-Defined data', ['userId', 'userPacketType', 'dataEncoding', 'userData']],
            ['Location', ['latitude', 'longitude', 'locator', 'ambiguity']],
            ['Area', ['areaShape', 'areaColor', 'areaLatitudeOffset', 'areaLongitudeOffset', 'areaCorridorMiles']],
            [thirdParty ? 'Outer gateway header' : 'Digipeater path', ['destination', 'gpsSymbolAddress', 'path']],
            ['Inner packet', ['innerSource', 'innerPathMode', 'innerPath']],
            ['Symbol', ['symbolTable', 'symbol']],
            ['Data extension', extension ? ['dataExtension', ...extensionKeys] : []],
            ['Motion and altitude', ['course', 'speed', 'altitudeFeet', 'altitudeMeters']],
            ['Radio range and antenna', ['radioRangeMiles', 'powerWatts', 'antennaHeightFeet', 'antennaGainDbi', 'antennaDirection']],
            ['Direction finding', ['signalStrength', 'bearing', 'dfHits', 'dfRangeCode', 'dfQuality']],
            ['Voice frequency', ['frequencyMHz', 'toneHz', 'offsetKHz']],
            ['NWS warning', ['nwsCategory', 'nwsExpiry', 'nwsAdvisory', 'nwsAreas', 'nwsReference']],
            ['GPS fix', ['satellites', 'hdop', 'geoidMeters']],
            ['Comment', ['comment']],
            ['Weather statistics', ['windDirection', 'windSpeed', 'gust', 'temperature',
                'rainHour', 'rain24Hours', 'rainMidnight', 'humidity', 'pressure', 'solarIrradiance',
                'snowfall', 'rainCounter']],
            ['Storm data', ['stormType', 'stormPosition', 'stormDirection', 'stormSpeed', 'stormWind',
                'stormGust', 'stormPressure', 'hurricaneRadius', 'tropicalRadius', 'galeRadius']],
            ['Weather station', ['softwareCode', 'weatherUnit', 'rawWeatherSample']],
            ['Raw weather readings', ['rawWindDirection', 'rawWindSpeed', 'rawAverageWind', 'rawTemperature',
                'rawIndoorTemperature', 'rawHumidity', 'rawIndoorHumidity', 'rawPressure', 'rawPressureDelta',
                'rawPressureCorrectionLow', 'rawPressureCorrectionHigh', 'rawRain', 'rawRainToday',
                'rawRainUpper', 'rawRainLower', 'rawDayOfYear', 'rawMinuteOfDay']],
            ['Query and capabilities', ['queryType', 'heardCallsign', 'igate', 'msgCount', 'locCount', 'otherCapabilities']],
            ...telemetryGroups
        ];
        const addressFields = format?.generatedDestination ? [path] : [destination, path];
        const remaining = new Map([...addressFields, ...packetFields].map(field => [field.key, field.element]));
        fields.replaceChildren();
        if (thirdParty) {
            const mode = inputs.get('innerPathMode');
            const customPath = inputs.get('innerPath');
            const updatePath = () => { customPath.disabled = mode.value !== 'custom'; };
            mode.addEventListener('change', updatePath);
            updatePath();
        }
        for (const [title, keys] of groups) {
            const members = keys.filter(key => remaining.has(key)).map(key => {
                const element = remaining.get(key);
                remaining.delete(key);
                return element;
            });
            if (title === 'Location' && inputs.has('latitude') && inputs.has('longitude')) {
                members.push(locationButton(inputs.get('latitude'), inputs.get('longitude')));
            }
            if (members.length) {
                if (title === 'Inner packet') members.unshift(...wrappedControls.elements);
                if (title === 'Digipeater path' && format?.id === 'nmea-rmc-source-symbol') {
                    const hint = document.createElement('small');
                    hint.className = 'packet-form-wide';
                    hint.textContent = 'Use a transmitting station or run source with an SSID from 1 to 15.';
                    members.push(hint);
                }
                if (title === 'Base-91 comment telemetry') {
                    const extra = document.createElement('details');
                    extra.className = 'packet-form-wide';
                    const summary = document.createElement('summary');
                    summary.textContent = title;
                    extra.open = keys.some(key => inputs.get(key)?.value);
                    extra.append(summary, packetGroup('Sequence and channels', ...members));
                    fields.append(extra);
                    continue;
                }
                if (title === 'Status') members.push(statusBudget(format, inputs));
                if (title === 'Weather statistics') {
                    const hint = document.createElement('small');
                    hint.className = 'packet-form-wide';
                    hint.textContent = 'Enter 0 for a zero reading or “unknown” for an unavailable reading.';
                    members.push(hint);
                }
                if (title === 'Raw weather readings' && inputs.has('rawDayOfYear')) {
                    const hint = document.createElement('small');
                    hint.className = 'packet-form-wide';
                    hint.textContent = 'Use “unknown” for a missing reading. Leave trailing rain and average wind blank to omit those fields.';
                    members.push(hint);
                }
                if (title === 'A1 coefficients') {
                    const formula = document.createElement('small');
                    formula.className = 'packet-form-wide';
                    formula.textContent = 'Scaled value = a × raw² + b × raw + c';
                    members.unshift(formula);
                }
                fields.append(packetGroup(title, ...members));
            }
        }
        if (remaining.size) fields.append(packetGroup('Other fields', ...remaining.values()));
    }

    function showType(formatId, values, inherited) {
        const advanced = type.value === 'raw';
        rawField.hidden = !advanced;
        details.hidden = advanced;
        formatControl.hidden = advanced;
        const formats = packetFormats.filter(format => format.type === type.value);
        subtype.replaceChildren(...formats.map(format => new Option(format.label, format.id)));
        if (formats.some(format => format.id === formatId)) subtype.value = formatId;
        showFields(values, inherited);
    }

    function value() {
        if (type.value === 'raw') return JSON.parse(raw.value);
        const format = packetFormats.find(item => item.id === subtype.value);
        if (!format) throw new Error('Choose a packet subtype.');
        const values = {};
        const stationFields = [];
        const addressFields = format.generatedDestination ? [path] : [destination, path];
        for (const field of [...addressFields, ...packetFields]) {
            if (field.inherit?.checked) stationFields.push(field.key);
            else if (!field.element.hidden) values[field.key] = field.input.value;
        }
        const {destination: to, path: via, ...fields} = values;
        const fixtureName = name.value.trim() || (oneOff ? format.label : '');
        return {name: fixtureName, description: description.value.trim() || fixtureName,
            type: format.type, variant: format.label, conformance: 'SPEC_COMPLIANT', format: format.id,
            formatVersion: format.version, fields, stationFields, ...(to !== undefined ? {destination: to} : {}),
            ...(via !== undefined ? {path: via} : {}), ...(existing?.profiles ? {profiles: existing.profiles} : {}),
            ...(wrappedControls ? wrappedControls.value() : {})};
    }

    type.onchange = () => showType();
    subtype.onchange = () => showFields();
    showType(existing?.format, existing?.fields, existing?.stationFields);
    return value;
}

function thirdPartyReferences(existing, excludedId) {
    const packet = document.createElement('select');
    const revision = document.createElement('select');
    const station = document.createElement('select');
    const savedPacket = existing?.innerPacket;
    const savedStation = existing?.innerStation;
    const canWrap = record => record.document.format !== 'third-party'
        && Object.keys(record.document.wireBase64 ?? {}).length === 0;
    packet.replaceChildren(new Option('Choose a packet', ''));
    if (savedPacket) packet.append(new Option(savedPacket.id, savedPacket.id));
    packet.value = savedPacket?.id ?? '';
    station.replaceChildren(new Option('Manual source', ''));
    if (savedStation) {
        const value = JSON.stringify(savedStation);
        station.append(new Option(savedStation.id + ' · r' + savedStation.revision, value));
        station.value = value;
    }

    async function loadRevisions(number = 0) {
        const id = packet.value;
        revision.replaceChildren(new Option('Latest', '0'));
        if (number) revision.append(new Option('Revision ' + number, number));
        revision.value = String(number);
        if (!id) return;
        const records = await request('/packets/' + id + '/revisions');
        if (packet.value !== id) return;
        const chosen = revision.value;
        revision.replaceChildren(new Option('Latest', '0'), ...records
            .filter(canWrap)
            .map(record => new Option('Revision ' + record.revision, record.revision)));
        revision.value = chosen;
    }
    packet.onchange = handle(() => loadRevisions());
    handle(async () => {
        const [packets, stations] = await Promise.all(['packets', 'stations'].map(groupedResourceList));
        const chosen = packet.value;
        const candidates = packets.filter(record => record.id !== excludedId && canWrap(record));
        packet.replaceChildren(new Option('Choose a packet', ''), ...candidates.map(record =>
            new Option(resourceDisplayName(record), record.id)));
        if (chosen && !candidates.some(record => record.id === chosen)) {
            const record = packets.find(item => item.id === chosen);
            packet.append(new Option(record ? resourceDisplayName(record) : chosen, chosen));
        }
        packet.value = chosen;
        const chosenStation = station.value;
        station.replaceChildren(new Option('Manual source', ''), ...stations.map(record =>
            new Option(record.document.callsign + ' · ' + resourceDisplayName(record),
                JSON.stringify({id: record.id, revision: record.revision}))));
        if (chosenStation && !Array.from(station.options).some(option => option.value === chosenStation)) {
            const reference = JSON.parse(chosenStation);
            station.append(new Option(reference.id + ' · r' + reference.revision, chosenStation));
        }
        station.value = chosenStation;
        await loadRevisions(savedPacket?.revision ?? 0);
    })();
    return {
        elements: [packetControl('Inner packet fixture', packet), packetControl('Inner packet revision', revision),
            packetControl('Saved inner station', station)],
        value() {
            if (!packet.value || revision.value === '') throw new Error('Choose an inner packet and revision.');
            return {innerPacket: {id: packet.value, revision: Number(revision.value)},
                ...(station.value ? {innerStation: JSON.parse(station.value)} : {})};
        }
    };
}

function statusBudget(format, inputs) {
    const hint = document.createElement('small');
    hint.className = 'packet-form-wide';
    hint.setAttribute('aria-live', 'polite');
    const update = () => {
        let limit = 62;
        if (format.id === 'status-maidenhead') {
            limit -= (inputs.get('locator').value.length === 4 ? 4 : 6) + 3;
        } else if (inputs.get('timestamp').value) {
            limit -= 7;
        }
        const heading = inputs.get('beamHeading').value;
        const power = inputs.get('beamErp').value;
        if (heading || power) limit -= 3;
        const remaining = limit - new TextEncoder().encode(inputs.get('statusText').value).length;
        const budget = remaining >= 0 ? remaining + ' UTF-8 bytes remaining'
            : -remaining + ' UTF-8 bytes over the limit';
        hint.textContent = Boolean(heading) !== Boolean(power)
            ? budget + '. Choose both beam heading and power.' : budget;
    };
    for (const input of inputs.values()) input.addEventListener('input', update);
    update();
    return hint;
}

function packetGroup(title, ...members) {
    const group = document.createElement('fieldset');
    group.className = 'packet-group packet-form-wide';
    const legend = document.createElement('legend');
    legend.textContent = title;
    const body = document.createElement('div');
    body.className = 'packet-form';
    body.append(...members);
    group.append(legend, body);
    return group;
}

function packetControl(label, input, className = '') {
    const element = document.createElement('label');
    element.className = className;
    element.append(label, input);
    return element;
}

function packetInput(initial) {
    const input = document.createElement('input');
    input.value = initial;
    input.autocomplete = 'off';
    return input;
}

function packetValue(field, value, inherited = []) {
    let input;
    if (field.choices?.length) {
        input = document.createElement('select');
        input.replaceChildren(...field.choices.map(choice => new Option(choice.label, choice.value)));
        input.value = value;
    } else {
        input = stationFieldInput(field.key, value);
    }
    const element = document.createElement('div');
    element.append(packetControl(field.label, input));
    let inherit;
    if (field.station) {
        inherit = document.createElement('input');
        inherit.type = 'checkbox';
        inherit.checked = inherited?.includes(field.key) ?? false;
        input.disabled = inherit.checked;
        inherit.onchange = () => {
            input.disabled = inherit.checked;
            input.dispatchEvent(new Event('station-inheritance'));
        };
        element.append(packetControl('Use station value', inherit, 'inherit-field'));
    }
    return {key: field.key, input, inherit, element};
}

async function renderPreview() {
    const version = ++previewRequest;
    const output = find('preview-output');
    output.textContent = 'Rendering preview…';
    const profile = find('preview-profile').value;
    const station = find('preview-station').value;
    try {
        const result = await request('/packets/preview', 'POST', {profile, inlinePacket: packetEditor(),
            ...(station ? {station: JSON.parse(station)} : {source: 'N0T001'})});
        if (version === previewRequest) output.textContent = result.monitor;
    } catch (error) {
        if (version === previewRequest) output.textContent = error.message;
    }
}

function updateProfileNote() {
    const json = find('profile').value === 'JSON';
    find('profile-note').hidden = !json;
    find('run-port-label').hidden = json;
    find('run-port').disabled = json;
}

async function showRun(id) {
    activeRun = id;
    cursor = 0;
    assertionTotals = {PASS: 0, FAIL: 0, SKIPPED: 0};
    find('download-run-report').href = api + '/runs/' + id + '/report';
    find('run-failures-only').checked = false;
    find('run-assertions').replaceChildren();
    updateRunSummary();
    find('stop').hidden = true;
    find('stop').disabled = true;
    find('delete-run').hidden = true;
    const transmitToken = transmitTokens.get(id);
    find('run-transmit-credentials').hidden = !transmitToken;
    find('run-transmit-token').value = transmitToken ?? '';
    find('events').replaceChildren();
    find('run-panel').hidden = false;
    find('launch').hidden = true;
    find('inject').hidden = true;
    await pollRun(id);
}

async function pollRun(id) {
    const run = await request('/runs/' + id);
    if (id !== activeRun) return;
    find('run-state').textContent = run.profile + ' · ' + run.state;
    find('endpoint').textContent = run.endpoint.startsWith('/')
        ? new URL(run.endpoint, location.origin).href : run.endpoint;
    const open = runIsOpen(run);
    find('stop').hidden = !open;
    find('stop').disabled = !open;
    find('delete-run').hidden = open;
    const events = await request('/runs/' + id + '/events?after=' + cursor);
    if (id !== activeRun) return;
    if (run.interactive && open && find('inject').hidden) {
        await loadInjectionOptions(run);
        if (id !== activeRun) return;
        find('inject').hidden = false;
    }
    find('inject-fields').disabled = !open;
    for (const event of events) {
        if (event.sequence <= cursor) continue;
        const row = find('events').insertRow();
        row.id = 'run-event-' + event.sequence;
        row.insertCell().textContent = formatTimestamp(event.occurredAt);
        const kind = row.insertCell();
        const validation = event.detail.validation;
        const issues = validation?.issues ?? [];
        kind.textContent = validation?.status === 'WARNING' ? event.kind + ' · Warning' : event.kind;
        if (issues.length) row.dataset.validation = validation.status;
        const cell = row.insertCell();
        const detail = document.createElement('details');
        const summary = document.createElement('summary');
        const firstIssue = issues.find(issue => issue.severity === 'ERROR') ?? issues[0];
        summary.textContent = firstIssue ? firstIssue.layer + ' · ' + firstIssue.message
            + (issues.length > 1 ? ' (+' + (issues.length - 1) + ' more)' : '')
            : event.detail.error || event.detail.packet || event.detail.event || event.detail.status
            || event.detail.monitor || event.kind;
        const raw = document.createElement('pre');
        raw.textContent = JSON.stringify(event.detail, null, 2)
            + (event.wireBase64 ? '\n\nWire bytes (Base64)\n' + event.wireBase64 : '');
        detail.append(summary);
        if (issues.length) {
            const list = document.createElement('ul');
            for (const issue of issues) {
                const item = document.createElement('li');
                item.textContent = issue.field + ' — ' + issue.message;
                list.append(item);
            }
            detail.append(list);
        }
        detail.append(raw);
        cell.append(detail);
        if (event.kind === 'ASSERTION') appendAssertion(event);
        cursor = event.sequence;
    }
    updateRunSummary();
    if (open || events.length === 500) {
        setTimeout(handle(() => id === activeRun && pollRun(id)), 750);
    }
}

find('run-failures-only').onchange = () => {
    const failuresOnly = find('run-failures-only').checked;
    for (const assertion of find('run-assertions').children) {
        assertion.hidden = failuresOnly && assertion.dataset.result !== 'FAIL';
    }
    updateRunSummary();
};

function updateRunSummary() {
    const {PASS, FAIL, SKIPPED} = assertionTotals;
    const failuresOnly = find('run-failures-only').checked;
    find('run-assertion-totals').textContent = PASS + ' passed · ' + FAIL + ' failed · ' + SKIPPED + ' skipped';
    const empty = find('run-no-assertions');
    empty.hidden = failuresOnly ? FAIL > 0 : PASS + FAIL + SKIPPED > 0;
    empty.textContent = failuresOnly ? 'No failed assertions.' : 'No assertions recorded.';
}

function appendAssertion(event) {
    const detail = event.detail;
    const result = detail.result;
    if (!Object.hasOwn(assertionTotals, result)) return;
    assertionTotals[result]++;
    const entry = document.createElement('details');
    entry.dataset.result = result;
    entry.hidden = find('run-failures-only').checked && result !== 'FAIL';
    const summary = document.createElement('summary');
    summary.textContent = result + ' · ' + detail.packet + ' · ' + (detail.expectation?.name ?? 'Response');
    entry.append(summary);

    const reasons = {
        MATCHED: 'Expected response matched.',
        FORBIDDEN_MATCH: 'A forbidden response matched.',
        NO_RESPONSE: 'No reply received.',
        UNMATCHED_RESPONSE: 'Replies received. None matched.',
        INVALID_RESPONSE: 'Only invalid replies were received.',
        PARTIAL_MATCH: 'Some expected packets are missing.',
        RECEIVE_ONLY: 'Response checking was skipped for this connection.'
    };
    if (detail.reason) {
        const reason = document.createElement('p');
        reason.textContent = reasons[detail.reason] ?? detail.reason;
        entry.append(reason);
    }

    const expectation = detail.expectation ?? {};
    if (expectation.policy && expectation.timeoutMillis) {
        const policy = document.createElement('p');
        policy.textContent = expectation.policy + ' · ' + expectation.timeoutMillis + ' ms';
        entry.append(policy);
    }
    if (expectation.match === 'MULTIPLE_PACKETS') {
        const rows = (expectation.packets ?? []).map((criteria, index) => [
            describePacketCriteria(criteria),
            detail.observedPackets?.[index] ?? 'Missing',
            detail.observedPacketSequences?.[index]
                ? transcriptLink(detail.observedPacketSequences[index], 'Reply') : ''
        ]);
        entry.append(assertionTable(['Expected packet', 'Observed packet', 'Transcript'], rows));
    } else {
        entry.append(assertionTable(['Expected', 'Observed'], [[
            describeExpectation(expectation),
            detail.observedResponse?.monitor ?? detail.observed ?? '—'
        ]]));
    }
    if (detail.differences?.length) {
        entry.append(assertionTable(['Field', 'Expected value', 'Observed value'],
            detail.differences.map(change => [change.field, change.expected ?? '—', change.observed ?? '—'])));
    }
    if (detail.observedResponse?.sequence && expectation.match !== 'MULTIPLE_PACKETS') {
        entry.append(transcriptLink(detail.observedResponse.sequence, 'View reply in transcript'), ' · ');
    } else if (detail.observedResponse?.sequence && ['UNMATCHED_RESPONSE', 'INVALID_RESPONSE'].includes(detail.reason)) {
        entry.append(transcriptLink(detail.observedResponse.sequence, 'View unmatched reply'), ' · ');
    }
    entry.append(transcriptLink(event.sequence, 'View assertion in transcript'));
    find('run-assertions').append(entry);
}

function describePacketCriteria(criteria) {
    const fields = Object.entries(criteria.fields ?? {}).map(([key, value]) => key + '=' + value);
    return [criteria.packetType, criteria.from && 'From ' + criteria.from,
        criteria.to && 'To ' + criteria.to, ...fields].filter(Boolean).join('\n');
}

function describeExpectation(expectation) {
    if (expectation.match === 'EXACT') return expectation.exact ?? 'Exact monitor line';
    if (expectation.match === 'PACKET') return describePacketCriteria(expectation);
    return [expectation.match, expectation.from && 'From ' + expectation.from, expectation.to && 'To ' + expectation.to,
        expectation.messageId && 'Message ID ' + expectation.messageId].filter(Boolean).join('\n');
}

function transcriptLink(sequence, label) {
    const link = document.createElement('a');
    link.href = '#run-event-' + sequence;
    link.textContent = label;
    return link;
}

function assertionTable(headers, rows) {
    const table = document.createElement('table');
    const header = table.createTHead().insertRow();
    for (const label of headers) {
        const cell = document.createElement('th');
        cell.scope = 'col';
        cell.textContent = label;
        header.append(cell);
    }
    const body = table.createTBody();
    for (const values of rows) {
        const row = body.insertRow();
        for (const value of values) {
            const cell = row.insertCell();
            if (typeof value === 'string') {
                const text = document.createElement('pre');
                text.textContent = value;
                cell.append(text);
            } else {
                cell.append(value);
            }
        }
    }
    return table;
}

function formatTimestamp(timestamp) {
    return timestamp.replace(/(\d{2}:\d{2}:\d{2})(?:\.\d+)?(?:\s*(?:Z|[+-]\d{2}(?::?\d{2})?))?$/, '$1');
}

function options(records) {
    return records.map(record => new Option(resourceDisplayName(record) + ' · r' + record.revision,
        JSON.stringify({id: record.id, revision: record.revision})));
}

async function loadInjectionOptions(run) {
    const [packets, suites, expectations, stations] = await Promise.all(
        ['packets', 'suites', 'expectations', 'stations'].map(groupedResourceList));
    if (run.id !== activeRun) return;
    injectionOptions = {packets, suites: suites.filter(record => record.document.steps?.length)};
    stationReferences = new Map();
    const sources = new Map((run.snapshot?.stations ?? []).map(callsign => [callsign, '']));
    for (const record of stations) {
        const {id, revision, document: station} = record;
        sources.set(station.callsign, resourceDisplayName(record));
        stationReferences.set(station.callsign, {id, revision});
    }
    const stationOptions = Array.from(sources, ([callsign, name]) =>
        new Option(name && name !== callsign ? callsign + ' · ' + name : callsign, callsign));
    const station = find('inject-stations');
    station.replaceChildren(new Option('Manual entry', ''), ...stationOptions);
    station.value = sources.keys().next().value ?? '';
    find('inject-source').value = station.value || 'N0T001';
    find('inject-expect').replaceChildren(new Option('None', ''), ...options(expectations));
    find('inject-priority').checked = false;
    inlineEditor = createPacketEditor(find('inline-packet'), undefined, true);
    showInjectionOptions();
}

function showInjectionOptions() {
    const mode = find('inject-kind').value;
    find('inject-resource-label').hidden = mode === 'inline';
    find('inject-source-fields').hidden = mode === 'suites';
    find('inject-expect-label').hidden = mode === 'suites';
    find('inline-label').hidden = mode !== 'inline';
    find('inject-resource').replaceChildren(...options(injectionOptions[mode] ?? []));
}

document.querySelectorAll('[data-kind]').forEach(button => {
    button.onclick = handle(() => browse(button.dataset.kind));
});
find('new').onclick = () => {
    refreshVersion++;
    notice();
    if (kind === 'runs') {
        activeRun = undefined;
        selected = undefined;
        find('run-panel').hidden = true;
        find('run-panel').before(find('launch'));
        find('launch').hidden = false;
        find('cancel-launch').hidden = true;
        find('launch-error').hidden = true;
        find('profile').options[0].hidden = true;
        find('profile').value = 'TNC2';
        find('run-port').value = '';
        find('keep-open-label').hidden = true;
        find('start').textContent = 'Open idle session';
        updateProfileNote();
    } else {
        edit();
    }
};
find('profile').onchange = updateProfileNote;
find('start-now').onclick = () => {
    const dialog = find('launch-dialog');
    const launch = find('launch');
    find('launch-suite').textContent = selected.document.name + ' · Revision ' + selected.revision;
    find('launch-error').hidden = true;
    find('cancel-launch').hidden = false;
    dialog.append(launch);
    launch.hidden = false;
    dialog.showModal();
};
find('cancel-launch').onclick = () => find('launch-dialog').close();
find('launch-dialog').oncancel = event => {
    if (find('start').disabled) event.preventDefault();
};
find('launch-dialog').onclose = () => {
    const dialog = find('launch-dialog');
    const launch = find('launch');
    if (dialog.open || launch.parentElement !== dialog) return;
    launch.hidden = true;
    find('run-panel').before(launch);
};
find('open-preview').onclick = handle(async () => {
    const profile = find('preview-profile');
    profile.replaceChildren(...Array.from(find('profile').options)
        .filter(option => option.value).map(option => new Option(option.text, option.value)));
    profile.value = 'TNC2';
    const station = find('preview-station');
    const initialStation = new Option('N0T001', '');
    station.replaceChildren(initialStation);
    const dialog = find('preview-dialog');
    dialog.showModal();
    const rendered = renderPreview();
    try {
        const stations = await request('/stations');
        if (dialog.open && station.options[0] === initialStation) {
            station.append(...stations.map(record => new Option(record.document.callsign,
                JSON.stringify({id: record.id, revision: record.revision}))));
        }
    } finally {
        await rendered;
    }
});
find('preview-profile').onchange = renderPreview;
find('preview-station').onchange = renderPreview;
find('preview-dialog').onclose = () => { previewRequest++; };
find('editor').onsubmit = handle(async event => {
    event.preventDefault();
    const document = kind === 'packets' ? packetEditor()
        : kind === 'stations' ? stationEditor()
        : kind === 'suites' ? suiteEditor() : expectationEditor();
    const resourceKind = kind;
    const version = refreshVersion;
    const path = '/' + resourceKind + (selected ? '/' + selected.id : groupContext ? '?groupId=' + groupContext : '');
    const result = await request(path, selected ? 'PUT' : 'POST', document);
    if (version !== refreshVersion) return;
    await browse(resourceKind, result.id);
    notice('Saved revision ' + result.revision + '.');
});
find('launch').onsubmit = handle(async event => {
    event.preventDefault();
    const profile = find('profile').value;
    const port = find('run-port');
    const dialog = find('launch-dialog');
    const error = find('launch-error');
    const start = find('start');
    const cancel = find('cancel-launch');
    error.hidden = true;
    start.disabled = cancel.disabled = true;
    let run;
    try {
        run = await request('/runs', 'POST', {
            ...(selected ? {suite: {id: selected.id, revision: selected.revision}} : {}),
            ...(profile ? {profile} : {}),
            ...(!port.disabled && port.value ? {port: port.valueAsNumber} : {}),
            interactive: !selected || find('keep-open').checked
        });
    } catch (failure) {
        if (!dialog.open) throw failure;
        error.textContent = failure.message;
        error.hidden = false;
        return;
    } finally {
        start.disabled = cancel.disabled = false;
    }
    if (run.transmitToken) transmitTokens.set(run.id, run.transmitToken);
    if (dialog.open) dialog.close();
    await browse('runs', run.id);
});
find('inject-kind').onchange = showInjectionOptions;
find('inject-stations').onchange = () => {
    const callsign = find('inject-stations').value;
    if (callsign) find('inject-source').value = callsign;
    find('inject-source').focus();
};
find('inject-source').oninput = () => {
    const station = find('inject-stations');
    const callsign = find('inject-source').value.trim();
    station.value = Array.from(station.options).some(option => option.value === callsign) ? callsign : '';
};
find('inject').onsubmit = handle(async event => {
    event.preventDefault();
    const run = activeRun;
    const version = refreshVersion;
    const mode = find('inject-kind').value;
    const resource = find('inject-resource').value;
    const expectation = find('inject-expect').value;
    if (mode !== 'inline' && !resource) throw new Error('Select a saved revision.');
    const station = stationReferences.get(find('inject-stations').value);
    const body = mode === 'suites' ? {suite: JSON.parse(resource)} : {
        source: find('inject-source').value.trim(),
        ...(station ? {station} : {}),
        ...(mode === 'inline' ? {inlinePacket: inlineEditor()} : {packet: JSON.parse(resource)}),
        ...(expectation ? {expectation: JSON.parse(expectation)} : {})
    };
    try {
        await request('/runs/' + run + '/executions', 'POST', {
            ...body, interrupt: find('inject-priority').checked
        });
    } catch (error) {
        if (version === refreshVersion && run === activeRun) throw error;
        return;
    }
    if (version !== refreshVersion || run !== activeRun) return;
    find('inject-priority').checked = false;
    notice('Traffic queued.');
});
find('stop').onclick = handle(async () => {
    await request('/runs/' + activeRun + '/stop', 'POST');
});
function confirmDeletion(resource, id, label, description, group) {
    deletion = {resource, id, group};
    find('delete-title').textContent = label + '?';
    find('delete-description').textContent = description;
    find('delete-confirm').textContent = label;
    find('delete-error').hidden = true;
    find('delete-dialog').showModal();
}

function initializeSuiteDuplication() {
    const dialog = find('duplicate-suite-dialog');
    const group = find('duplicate-suite-group');
    const name = find('duplicate-suite-name');
    const copyDependencies = find('copy-suite-dependencies');
    const submit = find('duplicate-suite-submit');
    const cancel = find('duplicate-suite-cancel');
    const error = find('duplicate-suite-error');
    let source;

    find('duplicate-suite').onclick = () => {
        source = selected;
        const sourceName = source.document.name;
        find('duplicate-suite-source').textContent = sourceName + ' · Revision ' + source.revision;
        name.value = sourceName.slice(0, 153) + ' (copy)';
        copyDependencies.checked = false;
        group.replaceChildren(new Option('Suites (root)', ''), ...groupCatalog.groups.map(entry =>
            new Option(groupPath(groupCatalog, entry.id).map(parent => parent.name).join(' / '), entry.id)));
        group.value = groupCatalog.memberships[source.id] ?? '';
        error.hidden = true;
        dialog.showModal();
    };
    cancel.onclick = () => dialog.close();
    dialog.oncancel = event => {
        if (submit.disabled) event.preventDefault();
    };
    find('duplicate-suite-form').onsubmit = async event => {
        event.preventDefault();
        if (submit.disabled) return;
        submit.disabled = cancel.disabled = true;
        error.hidden = true;
        try {
            const copy = await request('/suites/' + source.id + '/revisions/' + source.revision + '/duplicate', 'POST',
                {name: name.value, groupId: group.value || null, copyDependencies: copyDependencies.checked});
            dialog.close();
            await handle(() => browse('suites', copy.id))();
        } catch (failure) {
            error.textContent = failure.message;
            error.hidden = false;
        } finally {
            submit.disabled = cancel.disabled = false;
        }
    };
}
find('delete-run').onclick = () => confirmDeletion('runs', activeRun, 'Delete run',
    'This permanently deletes the selected run and its transcript.');
find('delete-resource').onclick = () => {
    const description = 'This permanently deletes all revisions of “' + selected.document.name + '”.';
    if (kind === 'suites') {
        confirmDeletion('suites', selected.id, 'Delete suite', description);
    } else {
        confirmDeletion('packets', selected.id, 'Delete packet', description
            + ' Suite steps that send it will be removed, and any use as a scripted reply will be cleared.');
    }
};
find('delete-dialog').oncancel = event => {
    if (find('delete-confirm').disabled) event.preventDefault();
};
find('delete-form').onsubmit = async event => {
    if (event.submitter !== find('delete-confirm')) return;
    event.preventDefault();
    const confirm = find('delete-confirm');
    const cancel = find('delete-cancel');
    const errorMessage = find('delete-error');
    confirm.disabled = cancel.disabled = true;
    errorMessage.hidden = true;
    try {
        await request('/' + deletion.resource + (deletion.group ? '/groups/' : '/') + deletion.id, 'DELETE');
    } catch (error) {
        errorMessage.textContent = error.message;
        errorMessage.hidden = false;
        return;
    } finally {
        confirm.disabled = cancel.disabled = false;
    }
    find('delete-dialog').close();
    activeRun = undefined;
    selected = undefined;
    find('run-panel').hidden = true;
    find('editor').hidden = true;
    const list = find('resources');
    list.querySelector('[aria-current="true"]')?.closest('li').remove();
    await handle(() => browse(deletion.resource, undefined, deletion.group?.parentId))();
};
initializeGroupControls();
initializeSuiteBuilder();
initializeSuiteDuplication();
handle(() => browse('suites'))();
