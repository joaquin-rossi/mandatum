// Shortcuts: / to search a symbol; in the page of one, B and S to write an order to buy or to sell
(() => {
    const search = document.querySelector('#search');
    const market = document.querySelector('.topbar nav a');
    const trade = document.querySelector('#trade');
    if (!market) return;
    if (search && location.hash === '#search') {
        search.focus();
        history.replaceState(null, '', location.pathname + location.search);
    }
    addEventListener('keydown', e => {
        if (e.metaKey || e.ctrlKey || e.altKey || e.repeat || e.target.matches('input, select, textarea') || document.querySelector('dialog[open]')) return;
        const side = { b: 'BUY', s: 'SELL' }[e.key.toLowerCase()];
        if (e.key === '/') {
            if (search) search.select();
            else location.assign(new URL('#search', market.href));
        } else if (side && trade) {
            document.querySelector(`#new-order [name="side"][value="${side}"]`).checked = true;
            trade.click();
        } else {
            return;
        }
        // It would be typed in the input
        e.preventDefault();
    });
})();
