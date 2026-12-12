function createSuiteEditor(host, saved, library) {
    const name = packetInput(saved?.name ?? '');
    name.required = true;
    const description = packetInput(saved?.description ?? '');
    const count = suiteNumber(saved?.stationCount ?? 1, 1, 100);
    const roster = structuredClone(saved?.stations ?? []);
    const steps = structuredClone(saved?.steps ?? []);
    for (const step of steps) step.stepId ??= suiteStepId();
    const histories = new Map();
    const ordered = (entries, label) => [...entries].sort((a, b) => label(a).localeCompare(label(b)));
    const packetLabel = record => [resourceDisplayName(record), record.document.type, record.document.variant].filter(Boolean).join(' · ');
    const stationLabel = record => record.document.callsign + ' · ' + resourceDisplayName(record);
    const stations = ordered(library.stations, stationLabel);
    const packets = ordered(library.packets, packetLabel);
    const expectations = ordered(library.expectations, resourceDisplayName);
    const stationList = document.createElement('div');
    stationList.className = 'suite-station-list packet-form-wide';
    const stepsPanel = document.createElement('div');
    stepsPanel.className = 'suite-steps';
    const list = document.createElement('ol');
    const controls = document.createElement('div');
    controls.className = 'actions';
    const stepEditor = document.createElement('div');
    stepEditor.className = 'suite-step-editor packet-form';
    let current = -1;

    const add = suiteButton('Add Step', () => openStepPicker());
    const up = suiteButton('Move up', () => moveStep(-1));
    const down = suiteButton('Move down', () => moveStep(1));
    const remove = suiteButton('Remove step', () => {
        steps.splice(current, 1);
        current = Math.min(current, steps.length - 1);
        showSteps();
    });
    controls.append(add, up, down, remove);
    stepsPanel.append(list, controls, stepEditor);

    function showStations() {
        stationList.replaceChildren();
        const slots = Number(count.value);
        const available = document.createElement('select');
        available.replaceChildren(new Option('Choose a saved station', ''),
            ...stations.filter(record => !roster.some(ref => ref.id === record.id))
                .map(record => new Option(stationLabel(record), record.id)));
        const assign = suiteButton('Assign station', () => {
            const station = stations.find(record => record.id === available.value);
            if (!station || roster.length >= slots) return;
            roster.push({id: station.id, revision: station.revision});
            showStations();
            showSteps();
        });
        assign.disabled = true;
        available.onchange = () => { assign.disabled = !available.value || roster.length >= slots; };
        available.disabled = stations.length === 0 || roster.length >= slots;
        for (const [index, ref] of roster.entries()) {
            const record = stations.find(item => item.id === ref.id);
            const row = document.createElement('div');
            row.className = 'actions';
            const label = (index + 1) + '. ' + (record ? stationLabel(record) : ref.id) + ' · r' + ref.revision;
            row.append(label, suiteButton('Remove', () => {
                roster.splice(index, 1);
                showStations();
                showSteps();
            }));
            stationList.append(row);
        }
        const actions = document.createElement('div');
        actions.className = 'actions';
        actions.append(packetControl('Saved station', available), assign);
        stationList.append(actions);
    }

    function revisionOptions(select, packet, chosen) {
        select.replaceChildren(new Option('Latest', '0'));
        select.value = '0';
        if (!packet) return Promise.resolve();
        if (chosen) select.append(new Option('Revision ' + chosen, chosen));
        select.value = String(chosen);
        return loadHistory(packet).then(records => {
            const currentRevision = select.value;
            select.replaceChildren(new Option('Latest', '0'), ...records.map(item =>
                new Option('Revision ' + item.revision, item.revision)));
            select.value = currentRevision;
        });
    }

    function loadHistory(id) {
        if (!histories.has(id)) {
            histories.set(id, request('/packets/' + id + '/revisions').catch(error => {
                histories.delete(id);
                throw error;
            }));
        }
        return histories.get(id);
    }

    function showSteps() {
        list.replaceChildren();
        for (const [index, step] of steps.entries()) {
            const item = document.createElement('li');
            item.className = 'suite-step';
            const select = suiteButton(stepLabel(step, index), () => {
                current = index;
                showSteps();
                list.children[index].firstChild.focus();
            });
            if (index === current) select.setAttribute('aria-current', 'true');
            item.append(select);
            list.append(item);
        }
        up.disabled = current < 1;
        down.disabled = current < 0 || current >= steps.length - 1;
        remove.disabled = current < 0;
        add.disabled = steps.length >= 500;
        stepEditor.replaceChildren();
        if (current >= 0) editStep(steps[current], current);
    }

    function stepLabel(step, index) {
        if (step.type === 'WAIT') return 'Wait · ' + step.waitSeconds + ' s';
        if (step.type === 'GOTO') {
            const target = targetIndex(step);
            return target >= 0 && target < index
                ? 'Go to step ' + (target + 1) + ' · ' + (step.jumps ?? 1) + ' jump(s)'
                : 'Go to step · choose an earlier target';
        }
        const packet = packets.find(record => record.id === step.packet.id);
        const revision = step.packet.revision === 0 ? 'Latest' : 'r' + step.packet.revision;
        return (packet ? packetLabel(packet) : step.packet.id) + ' · ' + revision;
    }

    function targetIndex(step) {
        return steps.findIndex(candidate => candidate.stepId === step.targetStepId);
    }

    function setTargets(select, index, selectedTarget) {
        select.replaceChildren(new Option('Choose an earlier step', ''), ...steps.slice(0, index).map((step, number) =>
            new Option('Step ' + (number + 1) + ' · ' + stepLabel(step, number), step.stepId)));
        select.value = [...select.options].some(option => option.value === selectedTarget) ? selectedTarget : '';
        select.required = true;
    }

    function editStep(step, index) {
        if (step.type === 'WAIT') {
            const wait = suiteNumber(step.waitSeconds, 1, 900);
            wait.oninput = () => {
                step.waitSeconds = wait.valueAsNumber;
                list.children[index].firstChild.textContent = stepLabel(step, index);
            };
            stepEditor.append(packetControl('Wait (seconds)', wait));
            return;
        }
        if (step.type === 'GOTO') {
            const target = document.createElement('select');
            setTargets(target, index, step.targetStepId);
            const jumps = suiteNumber(step.jumps ?? 1, 1, 1000);
            target.onchange = () => {
                step.targetStepId = target.value || undefined;
                list.children[index].firstChild.textContent = stepLabel(step, index);
            };
            jumps.oninput = () => {
                step.jumps = jumps.valueAsNumber;
                list.children[index].firstChild.textContent = stepLabel(step, index);
            };
            stepEditor.append(packetControl('Target step', target), packetControl('Jumps back', jumps));
            return;
        }
        const station = document.createElement('select');
        const options = [];
        for (let index = 0; index < Number(count.value); index++) {
            const callsign = stations.find(item => item.id === roster[index]?.id)?.document.callsign;
            options.push(new Option(callsign ? (index + 1) + ' · ' + callsign : 'Station ' + (index + 1), index + 1));
        }
        if (step.station > options.length) {
            options.push(new Option('Station ' + step.station + ' · outside roster', step.station));
        }
        station.replaceChildren(...options);
        station.value = String(step.station);
        station.onchange = () => { step.station = Number(station.value); };
        const delay = suiteNumber(step.delayMillis ?? 0, 0, 300000);
        delay.oninput = () => { step.delayMillis = delay.valueAsNumber; };
        const revision = document.createElement('select');
        revision.onchange = () => {
            step.packet.revision = Number(revision.value);
            showSteps();
        };
        revisionOptions(revision, step.packet.id, step.packet.revision).catch(error => notice(error.message, true));

        const expectation = referenceSelect(expectations, step.expectation, 'None', resourceDisplayName);
        expectation.onchange = () => {
            step.expectation = expectation.value ? JSON.parse(expectation.value) : undefined;
            if (!step.expectation) {
                delete step.reply;
                delete step.replyOverrides;
            }
            showSteps();
        };

        stepEditor.append(packetControl('Packet revision', revision), packetControl('Transmitting station', station),
            packetControl('Delay (milliseconds)', delay), packetControl('Response expectation', expectation),
            overrideGroup('Packet field overrides', step, 'overrides'));

        if (!step.expectation) return;
        const response = document.createElement('select');
        response.replaceChildren(new Option('None', ''), ...packets.map(packet =>
            new Option(packetLabel(packet), packet.id)));
        response.value = step.reply?.id ?? '';
        response.onchange = () => {
            step.reply = response.value ? {id: response.value, revision: 0} : undefined;
            delete step.replyOverrides;
            showSteps();
        };
        stepEditor.append(packetControl('Scripted reply', response));
        if (step.reply) {
            const replyRevision = document.createElement('select');
            replyRevision.onchange = () => { step.reply.revision = Number(replyRevision.value); };
            revisionOptions(replyRevision, step.reply.id, step.reply.revision).catch(error => notice(error.message, true));
            stepEditor.append(packetControl('Reply revision', replyRevision),
                overrideGroup('Reply field overrides', step, 'replyOverrides'));
        }
    }

    function moveStep(offset) {
        const next = current + offset;
        [steps[current], steps[next]] = [steps[next], steps[current]];
        current = next;
        showSteps();
    }

    function openStepPicker() {
        const dialog = find('add-step-dialog');
        const type = find('add-step-type');
        const packet = find('add-step-packet');
        const revision = find('add-step-revision');
        const target = find('add-step-target');
        const wait = find('add-step-wait');
        const jumps = find('add-step-jumps');
        type.options[0].disabled = !packets.length;
        type.options[2].disabled = !steps.length;
        type.value = packets.length ? 'SEND' : 'WAIT';
        wait.value = jumps.value = '1';
        setTargets(target, steps.length, steps.at(-1)?.stepId);
        type.onchange = () => {
            for (const [key, id] of [['SEND', 'add-send-fields'], ['WAIT', 'add-wait-fields'], ['GOTO', 'add-goto-fields']]) {
                const fields = find(id);
                fields.hidden = fields.disabled = type.value !== key;
            }
        };
        type.onchange();
        packet.replaceChildren(new Option('Choose a packet', ''),
            ...packets.map(record => new Option(packetLabel(record), record.id)));
        revision.replaceChildren(new Option('Latest', '0'));
        packet.onchange = handle(async () => {
            const id = packet.value;
            revision.replaceChildren(new Option('Latest', '0'));
            if (!id) return;
            const records = await loadHistory(id);
            if (packet.value === id && dialog.open) {
                revision.append(...records.map(item => new Option('Revision ' + item.revision, item.revision)));
            }
        });
        find('cancel-add-step').onclick = () => dialog.close();
        find('add-step-form').onsubmit = event => {
            event.preventDefault();
            const stepId = suiteStepId();
            switch (type.value) {
            case 'WAIT':
                steps.push({type: 'WAIT', stepId, waitSeconds: wait.valueAsNumber});
                break;
            case 'GOTO':
                steps.push({type: 'GOTO', stepId, targetStepId: target.value, jumps: jumps.valueAsNumber});
                break;
            default:
                steps.push({type: 'SEND', stepId, station: 1, delayMillis: 0,
                    packet: {id: packet.value, revision: Number(revision.value)}});
                break;
            }
            current = steps.length - 1;
            dialog.close();
            showSteps();
        };
        dialog.showModal();
    }

    count.onchange = () => {
        showStations();
        showSteps();
    };
    host.replaceChildren(packetGroup('General Information', packetControl('Name', name),
        packetControl('Description', description)),
        packetGroup('Stations', packetControl('Station count', count), stationList), packetGroup('Steps', stepsPanel));
    showStations();
    showSteps();
    return () => {
        if (!name.value.trim()) throw new Error('Enter a suite name.');
        if (roster.length > count.valueAsNumber) throw new Error('Station count is smaller than the assigned roster.');
        for (const [index, step] of steps.entries()) {
            if (step.type === 'WAIT') {
                if (!Number.isInteger(step.waitSeconds) || step.waitSeconds < 1 || step.waitSeconds > 900) {
                    throw new Error('Wait step ' + (index + 1) + ' needs a duration from 1 to 900 seconds.');
                }
                continue;
            }
            if (step.type === 'GOTO') {
                const target = targetIndex(step);
                if (target < 0 || target >= index) {
                    throw new Error('Go to step ' + (index + 1) + ' must target an earlier step.');
                }
                const jumps = step.jumps ?? 1;
                if (!Number.isInteger(jumps) || jumps < 1 || jumps > 1000) {
                    throw new Error('Go to step ' + (index + 1) + ' needs a jump count from 1 to 1000.');
                }
                continue;
            }
            if (step.station > count.valueAsNumber) {
                throw new Error('Step ' + (index + 1) + ' needs a station in the roster.');
            }
            if (!Number.isInteger(step.delayMillis ?? 0) || step.delayMillis < 0 || step.delayMillis > 300000) {
                throw new Error('Step ' + (index + 1) + ' needs a delay from 0 to 300000 milliseconds.');
            }
        }
        return {name: name.value.trim(), description: description.value.trim(), stationCount: count.valueAsNumber,
            stations: roster, steps};
    };
}

function suiteStepId() {
    if (crypto.randomUUID) return crypto.randomUUID();
    const bytes = crypto.getRandomValues(new Uint8Array(16));
    bytes[6] = (bytes[6] & 15) | 64;
    bytes[8] = (bytes[8] & 63) | 128;
    const hex = [...bytes].map(value => value.toString(16).padStart(2, '0')).join('');
    return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
}

function referenceSelect(records, selected, placeholder, label) {
    const select = document.createElement('select');
    select.replaceChildren(new Option(placeholder, ''), ...records.map(record =>
        new Option(label(record), JSON.stringify({id: record.id, revision: record.revision}))));
    if (selected) {
        const value = JSON.stringify({id: selected.id, revision: selected.revision});
        if (![...select.options].some(option => option.value === value)) {
            const record = records.find(item => item.id === selected.id);
            select.append(new Option((record ? label(record) : selected.id) + ' · r' + selected.revision, value));
        }
        select.value = value;
    }
    return select;
}

function overrideGroup(title, step, key) {
    const details = document.createElement('details');
    details.className = 'packet-form-wide';
    const summary = document.createElement('summary');
    summary.textContent = title;
    const rows = document.createElement('div');
    const add = suiteButton('Add override', () => addRow('', ''));
    const entries = [];
    function sync() {
        const values = Object.fromEntries(entries.filter(row => row.field.value.trim())
            .map(row => [row.field.value.trim(), row.value.value]));
        if (Object.keys(values).length) step[key] = values;
        else delete step[key];
    }
    function addRow(fieldName, currentValue) {
        const field = packetInput(fieldName);
        const value = packetInput(currentValue);
        const row = {field, value};
        const container = document.createElement('div');
        container.className = 'actions';
        const remove = suiteButton('Remove override', () => {
            entries.splice(entries.indexOf(row), 1);
            container.remove();
            sync();
        });
        field.oninput = value.oninput = sync;
        container.append(packetControl('Field key', field), packetControl('Value', value), remove);
        entries.push(row);
        rows.append(container);
    }
    for (const [field, value] of Object.entries(step[key] ?? {})) addRow(field, value);
    details.append(summary, rows, add);
    return details;
}

function suiteButton(label, action) {
    const button = document.createElement('button');
    button.type = 'button';
    button.textContent = label;
    button.onclick = action;
    return button;
}

function suiteNumber(value, min, max) {
    const input = packetInput(value);
    input.type = 'number';
    input.min = min;
    input.max = max;
    input.step = 1;
    input.required = true;
    return input;
}
