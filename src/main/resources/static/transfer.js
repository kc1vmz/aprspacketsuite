{
    const labels = {suites: 'Suites', packets: 'Packets', stations: 'Stations', expectations: 'Expectations'};
    const keyOf = ({kind, id}) => kind + '/' + id;
    const nameOf = resource => resource.revisions.reduce((latest, revision) =>
        revision.revision > latest.revision ? revision : latest).document.name;
    let bundle;
    let resources = new Map();
    let requested = new Set();
    let reviewed;
    let generation = 0;
    const includeGroups = find('import-groups');

    function invalidateReview() {
        generation++;
        reviewed = undefined;
        find('import-plan').hidden = true;
        find('import-review').disabled = !requested.size && !includeGroups.checked;
    }

    function resourceDependencies(resource) {
        const dependencies = new Set();
        function add(kind, reference) {
            if (reference?.id) dependencies.add(keyOf({kind, id: reference.id}));
        }
        for (const {document} of resource.revisions) {
            add('packets', document.innerPacket);
            add('stations', document.innerStation);
            for (const station of document.stations ?? []) add('stations', station);
            for (const step of document.steps ?? []) {
                add('packets', step?.packet);
                add('packets', step?.reply);
                add('expectations', step?.expectation);
            }
        }
        return dependencies;
    }

    function showSelection() {
        const required = new Map();
        const pending = new Set(requested);
        for (const key of pending) {
            const resource = resources.get(key);
            if (!resource) continue;
            for (const dependency of resourceDependencies(resource)) {
                const parents = required.get(dependency) ?? [];
                parents.push(nameOf(resource));
                required.set(dependency, parents);
                pending.add(dependency);
            }
        }
        const list = find('import-resources');
        list.replaceChildren();
        for (const [kind, heading] of Object.entries(labels)) {
            const rows = [...resources.values()].filter(resource => resource.kind === kind);
            if (!rows.length) continue;
            const fieldset = document.createElement('fieldset');
            fieldset.className = 'packet-group';
            const legend = document.createElement('legend');
            legend.textContent = heading;
            fieldset.append(legend);
            for (const resource of rows) {
                const key = keyOf(resource);
                const checkbox = document.createElement('input');
                checkbox.type = 'checkbox';
                checkbox.checked = requested.has(key) || required.has(key);
                checkbox.disabled = required.has(key);
                checkbox.onchange = () => {
                    if (checkbox.checked) requested.add(key);
                    else requested.delete(key);
                    invalidateReview();
                    showSelection();
                    [...list.querySelectorAll('input')].find(input => input.value === key)?.focus();
                };
                checkbox.value = key;
                const label = document.createElement('label');
                const revisions = resource.revisions.length;
                const path = resource.groupPath?.length ? resource.groupPath.join(' / ') + ' / ' : '';
                label.append(checkbox, ' ' + path + nameOf(resource) + ' · ' + revisions
                    + (revisions === 1 ? ' revision' : ' revisions')
                    + (required.has(key) ? ' · Required by ' + required.get(key).join(', ') : ''));
                fieldset.append(label);
            }
            list.append(fieldset);
        }
    }

    function setSelection(keys) {
        requested = new Set(keys);
        invalidateReview();
        showSelection();
    }

    function selectionRequest() {
        return {bundle, includeGroups: includeGroups.checked, selected: [...requested].map(key => {
            const {kind, id} = resources.get(key);
            return {kind, id};
        })};
    }

    find('import-file').onchange = handle(async event => {
        const file = event.target.files[0];
        invalidateReview();
        const version = generation;
        find('import-selection').hidden = true;
        notice();
        if (!file) return;
        const parsed = JSON.parse(await file.text());
        if (version !== generation) return;
        if (parsed?.format !== 'APRSPacketSuite' || parsed.version !== 1 || !Array.isArray(parsed.resources)
                || parsed.resources.some(resource => !resource || !Object.hasOwn(labels, resource.kind)
                    || !resource.id || !Array.isArray(resource.revisions) || !resource.revisions.length
                    || resource.revisions.some(revision => !revision?.document?.name))) {
            throw new Error('Choose a valid APRSPacketSuite version 1 export file.');
        }
        bundle = parsed;
        resources = new Map(bundle.resources.map(resource => [keyOf(resource), resource]));
        includeGroups.checked = false;
        find('import-groups-label').hidden = !bundle.groups?.length;
        setSelection([]);
        find('import-selection').hidden = !resources.size && !bundle.groups?.length;
        if (find('import-selection').hidden) notice('This export contains no resources or groups.');
    });

    includeGroups.onchange = invalidateReview;
    find('import-select-all').onclick = () => {
        includeGroups.checked = Boolean(bundle.groups?.length);
        setSelection(resources.keys());
    };
    find('import-clear').onclick = () => {
        includeGroups.checked = false;
        setSelection([]);
    };
    find('import-review').onclick = handle(async () => {
        invalidateReview();
        const version = generation;
        find('import-review').disabled = true;
        notice();
        try {
            const plan = await request('/imports/review', 'POST', selectionRequest());
            if (version !== generation) return;
            reviewed = plan.review;
            const descriptions = {CREATE: 'Create', COPY: 'Copy under a new ID', REUSE: 'Reuse existing'};
            const summary = find('import-summary');
            summary.replaceChildren(...plan.entries.map(entry => {
                const row = document.createElement('li');
                const parents = entry.requiredBy.map(key => nameOf(resources.get(keyOf(key))));
                row.textContent = descriptions[entry.action] + ' · ' + labels[entry.resource.kind] + ' · ' + entry.name + ' · '
                    + entry.revisionCount + (entry.revisionCount === 1 ? ' revision' : ' revisions')
                    + (parents.length ? ' · Required by ' + parents.join(', ') : '');
                row.title = 'Destination ID ' + entry.destinationId;
                return row;
            }));
            for (const group of plan.groups ?? []) {
                const row = document.createElement('li');
                row.textContent = labels[group.kind] + ' group · ' + group.path.join(' / ');
                summary.append(row);
            }
            find('import-plan').hidden = false;
        } finally {
            if (version === generation) find('import-review').disabled = false;
        }
    });

    find('import-confirm').onclick = handle(async () => {
        const button = find('import-confirm');
        button.disabled = true;
        find('import-file').disabled = true;
        find('import-selection').inert = true;
        const version = generation;
        try {
            const result = await request('/imports', 'POST', {...selectionRequest(), review: reviewed});
            if (version !== generation) return;
            const imported = result.entries.filter(entry => entry.action !== 'REUSE').length;
            const reused = result.entries.length - imported;
            includeGroups.checked = false;
            setSelection([]);
            find('import-file').value = '';
            find('import-selection').hidden = true;
            notice('Import complete. Added ' + imported + ', reused ' + reused + '.');
        } catch (error) {
            if (version === generation) invalidateReview();
            throw error;
        } finally {
            button.disabled = false;
            find('import-file').disabled = false;
            find('import-selection').inert = false;
        }
    });
}
