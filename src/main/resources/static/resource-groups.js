const groupResourceNames = {suites: 'suite', stations: 'station', packets: 'packet', expectations: 'expectation'};
const groupedKinds = new Set(Object.keys(groupResourceNames));
let groupCatalog;
let groupedRecords = [];
let groupContext = null;
let groupAction;
const expandedGroups = new Set();

function groupRootName() {
    return kind[0].toUpperCase() + kind.slice(1);
}

function groupPath(catalog, id) {
    const path = [];
    const index = new Map(catalog.groups.map(group => [group.id, group]));
    while (id) {
        const group = index.get(id);
        if (!group) break;
        path.unshift(group);
        id = group.parentId;
    }
    return path;
}

function appendGroupPaths(records, catalog) {
    return records.map(record => ({...record, groupPath: groupPath(catalog, catalog.memberships[record.id])
        .map(group => group.name).join(' / ')}));
}

function resourceDisplayName(record) {
    return record.groupPath ? record.groupPath + ' / ' + record.document.name : record.document.name;
}

async function groupedResourceList(resource) {
    const [records, catalog] = await Promise.all([request('/' + resource), request('/' + resource + '/groups')]);
    return appendGroupPaths(records, catalog);
}

function renderGroupTree(list, records, selectId, selectedGroupId, addResource) {
    const catalog = groupCatalog;
    const resourceKind = kind;
    const parents = new Map();
    const members = new Map();
    const links = new Map();
    let dragged;
    let highlighted;
    let moving = false;

    function clearDropTarget() {
        highlighted?.classList.remove('group-drop-target');
        highlighted = undefined;
    }

    function makeDraggable(button, entry, from) {
        button.draggable = true;
        button.ondragstart = event => {
            if (moving) {
                event.preventDefault();
                return;
            }
            dragged = {...entry, from};
            event.dataTransfer.effectAllowed = 'move';
            event.dataTransfer.setData('text/plain', button.textContent);
        };
        button.ondragend = () => {
            dragged = undefined;
            clearDropTarget();
        };
    }

    function makeDropTarget(button, target) {
        function canDrop() {
            return dragged && !moving && catalog === groupCatalog && dragged.from !== target
                && (!dragged.group || !groupPath(catalog, target).some(group => group.id === dragged.id));
        }
        button.ondragover = event => {
            if (!canDrop()) return;
            event.preventDefault();
            event.dataTransfer.dropEffect = 'move';
            if (highlighted !== button) {
                clearDropTarget();
                button.classList.add('group-drop-target');
                highlighted = button;
            }
        };
        button.ondragleave = () => {
            if (highlighted === button) clearDropTarget();
        };
        button.ondrop = async event => {
            if (!canDrop()) return;
            event.preventDefault();
            const entry = dragged;
            const version = refreshVersion;
            dragged = undefined;
            clearDropTarget();
            moving = true;
            notice();
            try {
                const base = '/' + resourceKind;
                if (entry.group) {
                    await request(base + '/groups/' + entry.id, 'PATCH', {parentId: target});
                } else {
                    await request(base + '/' + entry.id + '/group', 'PUT', {groupId: target});
                }
                if (version === refreshVersion) {
                    await browse(resourceKind, entry.group ? undefined : entry.id, entry.group ? entry.id : undefined);
                }
            } catch (error) {
                if (catalog === groupCatalog) notice(error.message, true);
            } finally {
                moving = false;
            }
        };
    }
    for (const group of groupCatalog.groups) {
        if (!parents.has(group.parentId)) parents.set(group.parentId, []);
        parents.get(group.parentId).push(group);
    }
    for (const record of [...records].sort((a, b) => a.document.name.localeCompare(b.document.name))) {
        const id = groupCatalog.memberships[record.id] ?? null;
        if (!members.has(id)) members.set(id, []);
        members.get(id).push(record);
    }
    const selectedParent = selectId ? groupCatalog.memberships[selectId] : selectedGroupId;
    for (const group of groupPath(groupCatalog, selectedParent)) expandedGroups.add(group.id);

    function contents(parent, host) {
        for (const group of parents.get(parent) ?? []) {
            const row = document.createElement('li');
            const controls = document.createElement('div');
            controls.className = 'group-tree-row';
            const children = document.createElement('ul');
            const toggle = suiteButton('', () => expand(children.hidden));
            toggle.classList.add('group-toggle');
            toggle.setAttribute('aria-label', 'Toggle ' + group.name);
            const button = suiteButton(group.name, () => {
                expand(true);
                showGroup(group.id);
                markResourceSelection(list, button);
            });
            makeDraggable(button, {id: group.id, group: true}, parent);
            makeDropTarget(button, group.id);
            links.set(group.id, button);
            function expand(open) {
                children.hidden = !open;
                toggle.textContent = open ? '▾' : '▸';
                toggle.setAttribute('aria-expanded', String(open));
                if (open) expandedGroups.add(group.id);
                else expandedGroups.delete(group.id);
            }
            expand(expandedGroups.has(group.id));
            controls.append(toggle, button);
            contents(group.id, children);
            row.append(controls, children);
            host.append(row);
        }
        for (const record of members.get(parent) ?? []) {
            makeDraggable(addResource(record, host), {id: record.id, group: false}, parent);
        }
    }

    const root = document.createElement('li');
    const rootButton = suiteButton(groupRootName(), () => {
        showGroup(null);
        markResourceSelection(list, rootButton);
    });
    makeDropTarget(rootButton, null);
    const children = document.createElement('ul');
    contents(null, children);
    root.append(rootButton, children);
    list.append(root);
    if (!selectId && (selectedGroupId == null)) rootButton.click();
    else links.get(selectedGroupId)?.click();
}

function markResourceSelection(list, button) {
    list.querySelectorAll('button[aria-current]').forEach(entry => entry.removeAttribute('aria-current'));
    button.setAttribute('aria-current', 'true');
}

function showGroup(id) {
    refreshVersion++;
    notice();
    groupContext = id;
    selected = undefined;
    find('editor').hidden = true;
    find('launch').hidden = true;
    find('group-panel').hidden = false;
    const path = groupPath(groupCatalog, id);
    find('group-path').textContent = [groupRootName(), ...path.map(group => group.name)].join(' / ');
    find('group-resources-heading').textContent = groupRootName();
    find('group-add-resource').textContent = 'New ' + groupResourceNames[kind];
    find('group-edit').hidden = find('group-delete').hidden = id === null;
    const children = groupCatalog.groups.filter(group => group.parentId === id);
    const records = groupedRecords.filter(record => (groupCatalog.memberships[record.id] ?? null) === id);
    renderGroupLinks(find('group-children'), children.map(group => ({id: group.id, label: group.name})), true);
    renderGroupLinks(find('group-resources'), records.map(record => ({id: record.id, label: record.document.name})), false);
}

function renderGroupLinks(list, entries, folders) {
    list.replaceChildren();
    for (const entry of entries) {
        const row = document.createElement('li');
        const link = document.createElement('a');
        link.href = folders ? '#group-panel' : '#editor';
        link.textContent = entry.label;
        link.onclick = handle(event => {
            event.preventDefault();
            return folders ? browse(kind, undefined, entry.id) : browse(kind, entry.id);
        });
        row.append(link);
        list.append(row);
    }
    if (!entries.length) {
        const row = document.createElement('li');
        row.textContent = folders ? 'No groups.' : 'No ' + kind + '.';
        list.append(row);
    }
}

function openGroupDialog(mode) {
    const group = mode === 'edit' ? groupCatalog.groups.find(entry => entry.id === groupContext) : undefined;
    groupAction = {mode, kind, id: group?.id ?? selected?.id};
    find('group-dialog-title').textContent = {create: 'New group', edit: 'Edit group', move: 'Move to group'}[mode];
    const input = find('group-name');
    input.value = group?.name ?? '';
    input.disabled = mode === 'move';
    find('group-name-label').hidden = input.disabled;
    const parent = find('group-parent');
    parent.replaceChildren(new Option(groupRootName() + ' (root)', ''), ...groupCatalog.groups
        .map(entry => groupPath(groupCatalog, entry.id))
        .filter(path => !group || !path.some(entry => entry.id === group.id))
        .map(path => new Option(path.map(entry => entry.name).join(' / '), path.at(-1).id)));
    parent.value = mode === 'edit' ? group.parentId ?? '' : groupContext ?? '';
    find('group-error').hidden = true;
    find('group-dialog').showModal();
}

function initializeGroupControls() {
    find('new-group').onclick = find('group-add-child').onclick = () => openGroupDialog('create');
    find('group-add-resource').onclick = () => find('new').click();
    find('group-edit').onclick = () => openGroupDialog('edit');
    find('move-resource').onclick = () => openGroupDialog('move');
    find('group-delete').onclick = () => {
        const group = groupCatalog.groups.find(entry => entry.id === groupContext);
        confirmDeletion(kind, group.id, 'Delete group', 'Delete the empty group “' + group.name + '”?', group);
    };
    find('group-cancel').onclick = () => find('group-dialog').close();
    find('group-dialog').oncancel = event => {
        if (find('group-apply').disabled) event.preventDefault();
    };
    find('group-form').onsubmit = async event => {
        event.preventDefault();
        const {mode, kind: resourceKind, id} = groupAction;
        const parentId = find('group-parent').value || null;
        const apply = find('group-apply');
        const cancel = find('group-cancel');
        const error = find('group-error');
        apply.disabled = cancel.disabled = true;
        error.hidden = true;
        let group;
        try {
            if (mode === 'move') {
                await request('/' + resourceKind + '/' + id + '/group', 'PUT', {groupId: parentId});
            } else {
                const input = {name: find('group-name').value, parentId};
                group = await request('/' + resourceKind + '/groups' + (mode === 'edit' ? '/' + id : ''),
                    mode === 'edit' ? 'PATCH' : 'POST', input);
            }
        } catch (failure) {
            error.textContent = failure.message;
            error.hidden = false;
            return;
        } finally {
            apply.disabled = cancel.disabled = false;
        }
        find('group-dialog').close();
        await handle(() => browse(resourceKind, mode === 'move' ? id : undefined, group?.id))();
    };
}
