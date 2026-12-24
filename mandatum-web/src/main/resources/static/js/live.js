// Keeps the page up to date: when the web says that what a [data-live] region shows changed (its
// data-topics), asks the server for the same page and applies what changed inside those regions.
// Nodes are updated in place, so focus, scroll and typed values are kept.
(() => {
    const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
    localizeTimes(document);
    const live = document.querySelector('[data-live]');
    // Of the trader, if there is one
    const notices = document.querySelector('[data-notices]');
    if (!live && !notices) return;

    const url = new URL('../live', document.currentScript.src);
    url.searchParams.set('topics', [...new Set([...document.querySelectorAll('[data-topics]')].map(e => e.dataset.topics)), ...(notices ? ['notices'] : [])].join(','));
    // The last event of the trader that this tab knows about, for the next page to tell what happens in between
    const lastEvent = `last-event:${notices?.dataset.notices}`;
    const held = new Map();
    let source;
    let connected = false;
    let leaving = false;
    let running = false;
    let pending = false;
    let reloadedAt = Date.now();

    // Once a form is sent, stop: another request could take the message meant for the next page
    addEventListener('submit', e => {
        if (e.target.dataset.swap) return e.preventDefault();
        const { confirm: question, download } = e.target.dataset;
        if (question && !confirm(question)) return e.preventDefault();
        if (download) return;
        leaving = true;
        sessionStorage.scroll = `${scrollY} ${location.pathname}`;
    });
    // Back on the same page after sending a form (e.g. canceling an order), stay where it was
    const [scroll, path] = (sessionStorage.scroll ?? '').split(' ');
    sessionStorage.removeItem('scroll');
    if (path === location.pathname) scrollTo(0, scroll);

    addEventListener('popstate', () => {
        const params = new URLSearchParams(location.search);
        for (const form of document.querySelectorAll('form[data-swap]')) {
            for (const field of form.elements) if (field.name) field.value = params.get(field.name) ?? field.querySelector?.('option')?.value ?? '';
        }
        update();
    });
    // A form that filters or sorts the page. data-swap: the parameters that start again, as the lists are others
    addEventListener('input', e => {
        const form = e.target.closest('form[data-swap]');
        if (!form) return;
        const params = new URLSearchParams(location.search);
        for (const name of form.dataset.swap.split(' ')) params.delete(name);
        if (e.target.value) params.set(e.target.name, e.target.value);
        else params.delete(e.target.name);
        history.replaceState(null, '', `${location.pathname}?${params}`);
        update();
    });
    // Links to the same page with other parameters, without leaving it
    addEventListener('click', e => {
        if (!e.target.matches('a[data-swap]') || e.button || e.metaKey || e.ctrlKey || e.shiftKey) return;
        e.preventDefault();
        // A page of a list is somewhere to go back from, unlike a way to see a chart
        history[e.target.dataset.swap === 'page' ? 'pushState' : 'replaceState'](null, '', e.target.href);
        update();
    });
    addEventListener('pagehide', () => source.close());
    addEventListener('pageshow', e => {
        leaving = false;
        if (e.persisted) connect();
    });
    document.addEventListener('visibilitychange', () => {
        if (pending) update();
        tell();
    });

    async function refresh() {
        const response = await fetch(location.href, { signal: AbortSignal.timeout(5000) });
        if (leaving) return;
        // The session ended
        if (response.redirected) return location.assign(new URL('login?expired', new URL('..', url)));
        if (!response.ok) throw new Error(response.status);

        const page = new DOMParser().parseFromString(await response.text(), 'text/html');
        if (leaving) return;
        localizeTimes(page);
        for (const region of document.querySelectorAll('[data-live]')) {
            // Do not move the buttons under the pointer: update once it leaves
            if (region.querySelector('.actions:hover')) {
                region.addEventListener('mouseout', () => setTimeout(update), { once: true });
                continue;
            }
            const updated = page.querySelector(`[data-live="${region.dataset.live}"]`);
            if (updated) morph(region, updated);
        }
        dispatchEvent(new Event('live-update'));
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
        if (notices && sessionStorage[lastEvent]) url.searchParams.set('after', sessionStorage[lastEvent]);
        source = new EventSource(url);
        source.addEventListener('orders', e => {
            if (leaving) return;
            sessionStorage[lastEvent] = e.lastEventId;
            for (const notice of JSON.parse(e.data)) held.set(notice.orderId, notice);
            tell();
        });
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
        if (leaving || !live) return;
        if (running || document.hidden) {
            pending = true;
            return;
        }
        running = true;
        pending = false;
        reloadedAt = Date.now();
        try {
            await refresh();
            stale(!connected);
        } catch {
            stale(true);
        }
        running = false;
        if (pending) update();
    }

    // Those of a hidden page wait until it is shown. The new notice of an order replaces the one before
    function tell() {
        if (document.hidden) return;
        const several = held.has(null) || held.size > 3;
        // Those that faded out keep their place while there are others below, which would move
        if ([...notices.children].every(old => getComputedStyle(old).visibility === 'hidden')) notices.replaceChildren();
        for (const { orderId, text, css } of several ? [{ orderId: null, text: 'changed', css: 'toast-info' }] : held.values()) {
            const toast = document.createElement('div');
            toast.className = `toast order-notice ${css}`;
            toast.dataset.order = orderId;
            const link = document.createElement('a');
            link.href = new URL(orderId === null ? 'trading' : `trading/orders/${orderId}`, url);
            link.textContent = orderId === null ? 'Several of your orders' : `Order #${orderId}`;
            toast.append(link, ` ${text}`);
            notices.querySelector(`[data-order="${orderId}"]`)?.remove();
            notices.append(toast);
        }
        held.clear();
        for (const old of [...notices.querySelectorAll('.order-notice')].slice(0, -3)) old.remove();
    }

    // While connected, the data is current: show the time as of now
    function stale(value) {
        document.body.classList.toggle('stale', value);
        tick();
    }

    function tick() {
        const time = document.querySelector('.as-of-time time');
        if (time && connected && !document.body.classList.contains('stale')) {
            time.textContent = clock(new Date());
        }
    }

    // Written by the server in its time zone, which may not be the user's. Today's without the date.
    function localizeTimes(root) {
        for (const time of root.querySelectorAll('time[datetime]')) {
            const at = new Date(time.dateTime);
            const date = `${at.getFullYear()}-${pad(at.getMonth() + 1)}-${pad(at.getDate())}`;
            const full = `${date} ${clock(at)}`;
            const today = at.toDateString() === new Date().toDateString();
            const minute = clock(at).slice(0, 5);
            const day = `${MONTHS[at.getMonth()]} ${at.getDate()}`;
            time.textContent = { full, date, second: clock(at), minute, day, 'day minute': `${day}, ${minute}` }[time.dataset.show] ?? (today ? clock(at) : full);
            if (time.title) time.title = full;
        }
    }

    function clock(at) {
        return [at.getHours(), at.getMinutes(), at.getSeconds()].map(pad).join(':');
    }

    function pad(number) {
        return String(number).padStart(2, '0');
    }

    setInterval(tick, 1000);
    // What is about the last minutes or hours changes by itself: data-timed has every how many seconds
    setInterval(() => {
        const timed = [...document.querySelectorAll('[data-timed]')].map(e => e.dataset.timed * 1000);
        if (Date.now() - reloadedAt >= Math.min(...timed)) update();
    }, 1000);
    connect();
})();
