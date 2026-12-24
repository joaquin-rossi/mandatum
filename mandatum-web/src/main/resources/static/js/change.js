// The dialog to change an open order of a list. Only what is different is sent, as sending the same price would
// also be a change
(() => {
    const dialog = document.querySelector('#change-order');
    const form = dialog.querySelector('form');
    const { symbol, qty, price } = form.elements;
    const submit = form.querySelector('.primary');
    document.addEventListener('click', e => {
        const order = e.target.dataset;
        if (!order.change) return;
        form.action = order.change;
        symbol.value = order.symbol;
        dialog.querySelector('h2').textContent = `Change order #${order.id} · ${order.symbol}`;
        dialog.querySelector('#change-sign').textContent = `Price (${order.sign})`;
        price.min = price.step = order.step;
        for (const [input, value] of [[qty, order.qty], [price, order.price ?? '']]) {
            input.disabled = false;
            input.value = input.defaultValue = value;
        }
        update();
        dialog.showModal();
        qty.select();
    });
    form.addEventListener('input', update);
    form.addEventListener('submit', () => {
        for (const input of [qty, price]) input.disabled = !changed(input);
    });

    function changed(input) {
        return input.value !== '' && Number(input.value) !== Number(input.defaultValue || NaN);
    }

    function update() {
        submit.disabled = !changed(qty) && !changed(price);
    }
})();
