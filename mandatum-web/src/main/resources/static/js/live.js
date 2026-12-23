// Keeps the page up to date: when the web says that what a [data-live] region shows changed (its
// data-topics), asks the server for the same page and applies what changed inside those regions.
// Nodes are updated in place, so focus, scroll and typed values are kept.
(() => {
    if (!document.querySelector('[data-live]')) return;

    const url = new URL('../live', document.currentScript.src);
    url.searchParams.set('topics', [...new Set([...document.querySelectorAll('[data-topics]')].map(e => e.dataset.topics))].join(','));
    let source;
    let connected = false;
    let leaving = false;
    let running = false;
    let pending = false;

    // Once a form is sent, stop: another request could take the message meant for the next page
    addEventListener('submit', () => { leaving = true; });
    addEventListener('pagehide', () => source.close());
    addEventListener('pageshow', e => {
        leaving = false;
        if (e.persisted) connect();
    });
    document.addEventListener('visibilitychange', () => { if (pending) update(); });

    async function refresh() {
        const response = await fetch(location.href, { signal: AbortSignal.timeout(5000) });
        if (leaving) return;
        // The session ended: go where the server sends us (the login)
        if (response.redirected) return location.assign(response.url);
        if (!response.ok) throw new Error(response.status);

        const page = new DOMParser().parseFromString(await response.text(), 'text/html');
        if (leaving) return;
        for (const region of document.querySelectorAll('[data-live]')) {
            // Do not move the buttons under the pointer
            if (region.querySelector('.actions:hover')) continue;
            const updated = page.querySelector(`[data-live="${region.dataset.live}"]`);
            if (updated) morph(region, updated);
        }
    }

    function morph(node, updated) {
        if (node.isEqualNode(updated)) return;
        if (node.nodeType !== updated.nodeType || node.nodeName !== updated.nodeName) return node.replaceWith(updated);
        if (node.nodeType !== Node.ELEMENT_NODE) {
            node.nodeValue = updated.nodeValue;
            return;
        }
        for (const { name } of [...node.attributes]) if (!updated.hasAttribute(name)) node.removeAttribute(name);
        for (const { name, value } of [...updated.attributes]) if (node.getAttribute(name) !== value) node.setAttribute(name, value);
        morphChildren(node, updated);
    }

    // Children with data-key (e.g. one row per order) are matched by it; the others by position
    function morphChildren(node, updated) {
        const wanted = [...updated.childNodes];
        const keys = new Set(wanted.map(key).filter(Boolean));
        for (const child of [...node.childNodes]) if (key(child) && !keys.has(key(child))) child.remove();

        const byKey = new Map([...node.childNodes].filter(key).map(c => [key(c), c]));
        let current = node.firstChild;
        for (const child of wanted) {
            if (key(child)) {
                const existing = byKey.get(key(child));
                if (!existing) {
                    node.insertBefore(child, current);
                } else {
                    // Moving a node takes the focus away: remove what is before it instead
                    while (current && current !== existing && !key(current)) {
                        const next = current.nextSibling;
                        current.remove();
                        current = next;
                    }
                    if (existing === current) current = current.nextSibling;
                    else node.insertBefore(existing, current);
                    morph(existing, child);
                }
            } else if (current && !key(current)) {
                const next = current.nextSibling;
                morph(current, child);
                current = next;
            } else {
                node.insertBefore(child, current);
            }
        }
        while (current) {
            const next = current.nextSibling;
            current.remove();
            current = next;
        }
    }

    function key(node) {
        return node.dataset?.key;
    }

    function connect() {
        source = new EventSource(url);
        // What changed while not connected is not told: reload once
        source.onopen = () => {
            connected = true;
            update();
        };
        source.onmessage = update;
        source.onerror = () => {
            connected = false;
            // The browser connects again by itself, also each time the web ends the stream; stale only if that takes a while
            setTimeout(() => { if (!connected) stale(true); }, 3000);
            if (source.readyState === EventSource.CLOSED) {
                // Not a stream (e.g. the session ended): the reload follows a redirect to the login
                update();
                setTimeout(connect, 2000);
            }
        };
    }

    // One reload at a time; changes told meanwhile need one more after it. A hidden page waits until shown.
    async function update() {
        if (leaving) return;
        if (running || document.hidden) {
            pending = true;
            return;
        }
        running = true;
        pending = false;
        try {
            await refresh();
            stale(!connected);
        } catch {
            stale(true);
        }
        running = false;
        if (pending) update();
    }

    // While connected, the data is current: show the time as of now
    function stale(value) {
        document.body.classList.toggle('stale', value);
        tick();
    }

    function tick() {
        const time = document.querySelector('.as-of-time');
        if (time && connected && !document.body.classList.contains('stale')) {
            time.textContent = new Date().toLocaleTimeString('en-GB', { hour12: false });
        }
    }

    setInterval(tick, 1000);
    connect();
})();
