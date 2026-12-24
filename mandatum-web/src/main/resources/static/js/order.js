// The new order dialog: opens and closes it, fills the price with a click on the quote, and shows what the order would do
(() => {
    const dialog = document.querySelector('.order-dialog');
    const form = dialog.querySelector('form');
    const estimate = document.querySelector('#estimate');
    const empty = estimate.innerHTML;
    const { qty, price, canTake, canMake, minFill, expiresAt, trigger, triggerPrice } = form.elements;
    const expires = document.querySelector('#expires');
    let request;

    document.querySelector('#trade').addEventListener('click', open);
    document.querySelector('#close-order').addEventListener('click', () => dialog.close());
    // What is written stays for when it is opened again
    dialog.addEventListener('mousedown', e => {
        if (e.target === dialog) dialog.close();
    });
    dialog.addEventListener('click', e => {
        if (!e.target.dataset.price) return;
        price.value = e.target.dataset.price;
        qty.focus();
        update();
    });
    form.addEventListener('input', update);
    addEventListener('live-update', () => { if (dialog.open) update(); });
    if (expiresAt.value) {
        const at = new Date(expiresAt.value);
        at.setMinutes(at.getMinutes() - at.getTimezoneOffset());
        expires.value = at.toISOString().slice(0, 16);
    }
    if (dialog.dataset.open === 'true') open();

    function open() {
        dialog.showModal();
        update();
    }

    // Which fields apply. The time is written in the browser's zone
    function check() {
        price.required = canMake.checked;
        minFill.disabled = !canTake.checked;
        minFill.max = qty.value;
        triggerPrice.disabled = !trigger.value;
        expires.disabled = expiresAt.disabled = !canMake.checked && !trigger.value;
        expiresAt.value = expires.value ? new Date(expires.value).toISOString() : '';
        canMake.setCustomValidity(canTake.checked || canMake.checked ? '' : 'It has to be able to trade now or to stay on the book');
    }

    // Only the answer to the last one counts
    async function update() {
        check();
        request?.abort();
        request = new AbortController();
        const { signal } = request;
        if (!form.checkValidity()) {
            estimate.innerHTML = empty;
            return;
        }
        const params = new URLSearchParams(new FormData(form));
        params.delete('_csrf');
        params.delete('back');
        try {
            const response = await fetch(`${estimate.dataset.url}?${params}`, { signal });
            const html = response.ok && !response.redirected ? await response.text() : empty;
            if (!signal.aborted) estimate.innerHTML = html;
        } catch {
            if (!signal.aborted) estimate.innerHTML = empty;
        }
    }
})();
