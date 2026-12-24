// The new order dialog: opens and closes it, fills the price with a click on the quote, and shows what the order would do
(() => {
    const dialog = document.querySelector('.order-dialog');
    const form = dialog.querySelector('form');
    const estimate = document.querySelector('#estimate');
    const empty = estimate.innerHTML;
    let request;

    document.querySelector('#trade').addEventListener('click', open);
    document.querySelector('#close-order').addEventListener('click', () => dialog.close());
    // What is written stays for when it is opened again
    dialog.addEventListener('mousedown', e => {
        if (e.target === dialog) dialog.close();
    });
    dialog.addEventListener('click', e => {
        const price = e.target.dataset.price;
        if (!price) return;
        form.elements.price.value = price;
        form.elements.qty.focus();
        update();
    });
    form.addEventListener('input', update);
    addEventListener('live-update', () => { if (dialog.open) update(); });
    if (dialog.dataset.open === 'true') open();

    function open() {
        dialog.showModal();
        update();
    }

    // Only the answer to the last one counts
    async function update() {
        request?.abort();
        request = new AbortController();
        const { signal } = request;
        if (!form.elements.qty.validity.valid || !form.elements.price.validity.valid) {
            estimate.innerHTML = empty;
            return;
        }
        const { symbol, side, price, qty } = Object.fromEntries(new FormData(form));
        try {
            const response = await fetch(`${estimate.dataset.url}?${new URLSearchParams({ symbol, side, price, qty })}`, { signal });
            const html = response.ok && !response.redirected ? await response.text() : empty;
            if (!signal.aborted) estimate.innerHTML = html;
        } catch {
            if (!signal.aborted) estimate.innerHTML = empty;
        }
    }
})();
