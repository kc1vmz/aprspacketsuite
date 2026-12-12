function initializeSuiteBuilder() {
    const dialog = find('suite-builder-dialog');
    const form = find('suite-builder-form');
    const settings = find('suite-builder-settings');
    const previewPanel = find('suite-builder-preview');
    const template = find('builder-template');
    const exchanges = find('builder-exchanges');
    const count = find('builder-count');
    const back = find('builder-back');
    const submit = find('builder-submit');
    const cancel = find('builder-cancel');
    const error = find('builder-error');
    const station = find('builder-station');
    const latitude = find('builder-latitude');
    const longitude = find('builder-longitude');
    find('builder-location').append(locationButton(latitude, longitude));
    let stations = [];
    let stationLoad = 0;
    let groupId;
    let reviewed;

    async function loadStations() {
        const load = ++stationLoad;
        stations = [];
        station.replaceChildren(new Option('Manual entry', ''));
        try {
            const records = await groupedResourceList('stations');
            if (load !== stationLoad || !dialog.open) return;
            stations = records;
            station.append(...stations.map(record => new Option(
                record.document.callsign + ' · ' + resourceDisplayName(record), record.id)));
        } catch {
            if (load !== stationLoad || !dialog.open) return;
            const unavailable = new Option('Saved stations unavailable', '');
            unavailable.disabled = true;
            station.append(unavailable);
        }
    }

    station.onchange = () => {
        const record = stations.find(candidate => candidate.id === station.value);
        if (!record) return;
        const {callsign, defaults} = record.document;
        find('builder-callsign').value = callsign;
        latitude.value = defaults?.latitude ?? '';
        longitude.value = defaults?.longitude ?? '';
    };

    function updateExchangeRows() {
        const size = count.valueAsNumber;
        if (!Number.isInteger(size) || size < 1 || size > 500) return;
        while (exchanges.children.length > size) exchanges.lastElementChild.remove();
        for (let number = exchanges.children.length + 1; number <= size; number++) {
            const row = document.createElement('div');
            row.className = 'packet-form';
            for (const [label, initial] of [['Send', 'a' + number], ['Expected reply', 'b' + number]]) {
                const input = packetInput(initial);
                input.maxLength = 67;
                input.required = true;
                row.append(packetControl(label + ' ' + number, input));
            }
            exchanges.append(row);
        }
    }

    function showTemplate() {
        const sections = {
            'builder-location': template.value !== 'MESSAGE_EXCHANGE',
            'builder-timing': template.value !== 'MESSAGE_EXCHANGE',
            'builder-weather': template.value === 'WEATHER',
            'builder-moving': template.value === 'MOVING',
            'builder-repeater': template.value === 'REPEATER',
            'builder-messages': template.value === 'MESSAGE_EXCHANGE'
        };
        for (const [id, visible] of Object.entries(sections)) {
            find(id).hidden = find(id).disabled = !visible;
        }
        updateExchangeRows();
    }

    function showPreview(visible) {
        settings.hidden = settings.disabled = visible;
        previewPanel.hidden = back.hidden = !visible;
        submit.textContent = visible ? 'Create suite' : 'Preview suite';
        error.hidden = true;
    }

    function requestBody() {
        const value = id => find('builder-' + id).value;
        const number = id => find('builder-' + id).valueAsNumber;
        const body = {template: template.value, name: value('name'), callsign: value('callsign'), groupId};
        if (template.value === 'MESSAGE_EXCHANGE') {
            updateExchangeRows();
            body.messages = {
                client: value('client'), replyTimeoutSeconds: number('timeout'), requireAck: find('builder-ack').checked,
                exchanges: Array.from(exchanges.children, row => {
                    const [send, reply] = row.querySelectorAll('input');
                    return {send: send.value, reply: reply.value};
                })
            };
            return body;
        }
        body.location = {latitude: value('latitude'), longitude: value('longitude')};
        body.dutySeconds = number('duty');
        body.runSeconds = number('duration');
        if (template.value === 'WEATHER') {
            body.weather = {temperature: value('temperature'), nextTemperature: value('next-temperature'),
                windDirection: value('wind-direction'), windSpeed: value('wind-speed')};
        } else if (template.value === 'MOVING') {
            body.motion = {course: number('course'), speed: number('speed')};
        } else {
            body.repeater = {objectName: value('object-name'), frequencyMHz: value('frequency'),
                toneHz: value('tone'), offsetKHz: value('offset')};
        }
        return body;
    }

    function displayPlan(plan) {
        const duration = plan.plannedSeconds == null ? '' : ' · Planned duration ' + plan.plannedSeconds + ' seconds';
        const transmissions = plan.transmissions === 1 ? '1 transmission' : plan.transmissions + ' transmissions';
        find('builder-plan-summary').textContent = plan.name + ' · ' + transmissions + duration;
        function list(id, labels) {
            find(id).replaceChildren(...labels.map(label => {
                const row = document.createElement('li');
                row.textContent = label;
                return row;
            }));
        }
        list('builder-resources', plan.resources.map(resource => groupResourceNames[resource.kind] + ' · ' + resource.name));
        list('builder-steps', plan.steps);
    }

    template.onchange = showTemplate;
    count.oninput = updateExchangeRows;
    find('open-suite-builder').onclick = () => {
        groupId = groupContext;
        reviewed = undefined;
        form.reset();
        exchanges.replaceChildren();
        showTemplate();
        showPreview(false);
        dialog.showModal();
        loadStations();
    };
    back.onclick = () => {
        reviewed = undefined;
        showPreview(false);
    };
    cancel.onclick = () => dialog.close();
    dialog.oncancel = event => {
        if (submit.disabled) event.preventDefault();
    };
    form.onsubmit = async event => {
        event.preventDefault();
        if (submit.disabled) return;
        error.hidden = true;
        submit.disabled = cancel.disabled = back.disabled = true;
        try {
            if (reviewed) {
                const result = await request('/suite-builder', 'POST', reviewed);
                dialog.close();
                await handle(() => browse('suites', result.id))();
            } else {
                const body = requestBody();
                const plan = await request('/suite-builder/preview', 'POST', body);
                reviewed = body;
                displayPlan(plan);
                showPreview(true);
            }
        } catch (failure) {
            error.textContent = failure.message;
            error.hidden = false;
        } finally {
            submit.disabled = cancel.disabled = back.disabled = false;
        }
    };
}
