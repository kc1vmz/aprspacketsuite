let symbolCatalog;
let activeLocationMap;

function stationFieldInput(key, value) {
    if (key !== 'symbolTable' && key !== 'symbol') {
        return packetInput(value);
    }
    const select = document.createElement('select');
    if (key === 'symbolTable') {
        select.replaceChildren(new Option('Choose a table', ''), new Option('Primary (/)', '/'),
            new Option('Alternate (\\)', '\\'));
        if (value && !['/', '\\'].includes(value)) {
            select.append(new Option('Existing overlay (' + value + ')', value));
        }
    } else {
        select.replaceChildren(new Option('Choose a symbol', ''));
        if (value) select.append(new Option(value, value));
    }
    select.value = value;
    return select;
}

function connectSymbolFields(table, code) {
    if (!table || !code) return;
    if (!symbolCatalog) {
        symbolCatalog = fetch('/aprs-symbols.json').then(response => {
            if (!response.ok) throw new Error('Unable to load APRS symbols.');
            return response.json();
        }).then(data => data.symbols).catch(error => {
            symbolCatalog = undefined;
            throw error;
        });
    }
    const catalog = symbolCatalog;
    function populate(symbols, value) {
        const effectiveTable = table.disabled ? '' : table.value;
        const baseTable = effectiveTable && effectiveTable !== '/' ? '\\' : effectiveTable;
        const available = new Map();
        for (const item of symbols) {
            if (baseTable && item.table !== baseTable) continue;
            const labels = available.get(item.code) ?? [];
            if (!labels.includes(item.name)) labels.push(item.name);
            available.set(item.code, labels);
        }
        const options = [...available.entries()].map(([key, labels]) =>
            new Option(labels.join(' / ') + ' (' + key + ')', key));
        options.sort((left, right) => left.text.localeCompare(right.text));
        code.replaceChildren(new Option('Choose a symbol', ''), ...options);
        if (value && !available.has(value)) {
            code.append(new Option('Existing symbol (' + value + ')', value));
        }
        code.value = value;
    }
    catalog.then(symbols => {
        populate(symbols, code.value);
        table.addEventListener('change', () => populate(symbols, code.disabled ? code.value : ''));
        table.addEventListener('station-inheritance', () => populate(symbols, code.value));
    }).catch(error => {
        if (code.isConnected) notice(error.message, true);
    });
}

function locationButton(latitude, longitude) {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'location-button';
    button.textContent = 'Choose from map';
    button.onclick = () => openLocationMap(latitude, longitude);
    const update = () => {
        button.disabled = latitude.disabled || longitude.disabled;
        button.title = button.disabled ? 'Clear Use station value for both coordinates to choose a point' : '';
    };
    latitude.addEventListener('station-inheritance', update);
    longitude.addEventListener('station-inheritance', update);
    update();
    return button;
}

function openLocationMap(latitude, longitude) {
    if (!globalThis.L) {
        notice('Unable to load the location map.', true);
        return;
    }
    const dialog = find('location-dialog');
    const status = find('location-coordinates');
    const apply = find('location-apply');
    const mapHost = find('location-map');
    dialog.returnValue = '';
    status.textContent = '';
    apply.disabled = true;
    dialog.showModal();

    const map = L.map(mapHost);
    activeLocationMap = map;
    let selected;
    let marker;
    let tileError = false;
    function updateStatus() {
        const coordinates = selected ? selected.lat.toFixed(6) + ', ' + selected.lng.toFixed(6)
            : 'No point selected.';
        status.textContent = coordinates + (tileError ? ' Map tiles unavailable.' : '');
    }
    function choose(point) {
        const wrapped = point.wrap();
        selected = L.latLng(Math.max(-90, Math.min(90, wrapped.lat)), wrapped.lng);
        if (!marker) {
            marker = L.marker(selected, {draggable: true}).addTo(map);
            marker.on('dragend', () => choose(marker.getLatLng()));
        } else {
            marker.setLatLng(selected);
        }
        apply.disabled = false;
        updateStatus();
    }

    const lat = Number(latitude.value);
    const lon = Number(longitude.value);
    const hasCoordinates = latitude.value.trim() && longitude.value.trim()
        && Number.isFinite(lat) && Number.isFinite(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180;
    map.setView(hasCoordinates ? [lat, lon] : [0, 0], hasCoordinates ? 12 : 2);
    map.on('click', event => choose(event.latlng));
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
        maxZoom: 19,
        attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
    }).on('tileerror', () => {
        tileError = true;
        updateStatus();
    }).addTo(map);
    if (hasCoordinates) choose(L.latLng(lat, lon));
    else updateStatus();

    requestAnimationFrame(() => {
        if (activeLocationMap === map) map.invalidateSize();
    });
    dialog.onclose = () => {
        activeLocationMap = undefined;
        map.remove();
        if (dialog.returnValue === 'apply' && selected) {
            latitude.value = selected.lat.toFixed(6);
            longitude.value = selected.lng.toFixed(6);
        }
    };
}
