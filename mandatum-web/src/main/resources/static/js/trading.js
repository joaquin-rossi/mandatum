// The new order form: shows the quote of the chosen symbol and fills the price with a click on it
(() => {
    const form = document.querySelector('.order-form');
    // A rule instead of a class, which updating the quotes would remove
    const style = document.head.appendChild(document.createElement('style'));
    const show = () => {
        style.textContent = `.quote[data-key="${CSS.escape(form.elements.symbol.value)}"] { display: flex; }`;
    };
    form.elements.symbol.addEventListener('change', show);
    // Also when the browser restores the form
    addEventListener('pageshow', show);
    show();

    document.querySelector('.quotes').addEventListener('click', e => {
        const price = e.target.dataset.price;
        if (!price) return;
        form.elements.price.value = price;
        form.elements.qty.focus();
    });
})();
