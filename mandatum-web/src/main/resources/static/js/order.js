// The new order dialog: opens and closes it, and fills the price with a click on the quote
(() => {
    const dialog = document.querySelector('.order-dialog');
    document.querySelector('#trade').addEventListener('click', () => dialog.showModal());
    document.querySelector('#close-order').addEventListener('click', () => dialog.close());
    // What is written stays for when it is opened again
    dialog.addEventListener('mousedown', e => {
        if (e.target === dialog) dialog.close();
    });
    dialog.addEventListener('click', e => {
        const price = e.target.dataset.price;
        if (!price) return;
        const { elements } = dialog.querySelector('form');
        elements.price.value = price;
        elements.qty.focus();
    });
    if (dialog.dataset.open === 'true') dialog.showModal();
})();
