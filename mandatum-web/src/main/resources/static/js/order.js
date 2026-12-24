// The new order dialog: fills the price with a click on the quote, shows what the order would do, and
// says in the button why it cannot be sent. If it is only because of the book or the exchange, which may have changed
// since, there is another button to send it anyway
(() => {
    const dialog = document.querySelector('.order-dialog');
    const form = dialog.querySelector('form');
    const estimate = document.querySelector('#estimate');
    const empty = estimate.innerHTML;
    const { qty, price, canTake, canMake, minFill, expiresAt, trigger, triggerPrice } = form.elements;
    const submit = form.querySelector('.primary');
    const override = form.querySelector('#override');
    const label = submit.textContent;
    const expires = document.querySelector('#expires');
    let request;

    document.querySelector('#trade').addEventListener('click', update);
    // The levels move: what counts is the one that was under the pointer when it was pressed
    let pressed;
    document.addEventListener('pointerdown', e => { pressed = e.target.closest('.level')?.querySelector('[data-level]')?.dataset.level; });
    document.addEventListener('click', e => {
        const level = e.detail ? e.target.closest('.book') && pressed : e.target.dataset.level;
        if (!level) return;
        price.value = level;
        dialog.showModal();
        update();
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
    if (dialog.open) update();

    // Which fields apply. The time is written in the browser's zone
    function check() {
        price.required = canMake.checked;
        minFill.disabled = !canTake.checked;
        minFill.max = qty.value;
        triggerPrice.disabled = !trigger.value;
        expires.disabled = expiresAt.disabled = !canMake.checked && !trigger.value;
        expiresAt.value = expires.value ? new Date(expires.value).toISOString() : '';
    }

    // The first thing that is missing or wrong, null if there is none
    function problem() {
        if (qty.validity.valueMissing && !qty.validity.badInput) return 'Enter a quantity';
        if (!qty.validity.valid) return 'Invalid quantity';
        if (price.validity.valueMissing && !price.validity.badInput) return 'Enter a price';
        if (!price.validity.valid) return invalid('price', price);
        if (!canTake.checked && !canMake.checked) return 'It can neither trade nor stay on the book';
        if (minFill.validity.rangeOverflow) return 'Minimum above the quantity';
        if (!minFill.validity.valid) return 'Invalid minimum';
        if (!expires.validity.valid) return 'Invalid expiry';
        if (!expires.disabled && expires.value && new Date(expires.value) <= new Date()) return 'It has already expired';
        if (triggerPrice.validity.valueMissing && !triggerPrice.validity.badInput) return 'Enter a trigger price';
        if (!triggerPrice.validity.valid) return invalid('trigger price', triggerPrice);
        return null;
    }

    function invalid(name, input) {
        return input.validity.stepMismatch ? `The ${name} has to be a multiple of ${input.step}` : `Invalid ${name}`;
    }

    function block(reason, canOverride) {
        override.hidden = !reason || !canOverride;
        submit.disabled = Boolean(reason);
        submit.textContent = reason || label;
    }

    function show(html) {
        estimate.innerHTML = html;
        block(estimate.firstElementChild.dataset.blocked, true);
    }

    // Only the answer to the last one counts
    async function update() {
        check();
        request?.abort();
        request = new AbortController();
        const { signal } = request;
        const wrong = problem();
        if (wrong) {
            estimate.innerHTML = empty;
            return block(wrong);
        }
        const params = new URLSearchParams(new FormData(form));
        params.delete('_csrf');
        params.delete('back');
        try {
            const response = await fetch(`${estimate.dataset.url}?${params}`, { signal });
            if (!response.ok || response.redirected) throw new Error(response.status);
            const html = await response.text();
            if (!signal.aborted) show(html);
        } catch {
            if (signal.aborted) return;
            estimate.innerHTML = empty;
            block('No connection', true);
        }
    }
})();
