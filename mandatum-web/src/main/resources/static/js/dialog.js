// Buttons with data-dialog open the dialog with that id. What is written stays for when it is opened again
document.addEventListener('click', e => {
    const id = e.target.dataset.dialog;
    if (id) document.getElementById(id).showModal();
    if (e.target.matches('[data-close]')) e.target.closest('dialog').close();
});
document.addEventListener('click', async e => {
    const { copy } = e.target.dataset;
    if (!copy) return;
    const input = document.getElementById(copy);
    input.select();
    try {
        await navigator.clipboard.writeText(input.value);
    } catch {
        // Only allowed in localhost or with https
        document.execCommand('copy');
    }
    e.target.textContent = 'Copied';
});
for (const dialog of document.querySelectorAll('dialog')) {
    dialog.addEventListener('mousedown', e => {
        if (e.target === dialog) dialog.close();
    });
    if (dialog.dataset.open === 'true') dialog.showModal();
}
