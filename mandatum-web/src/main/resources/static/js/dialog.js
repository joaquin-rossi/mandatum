// Buttons with data-dialog open the dialog with that id. What is written stays for when it is opened again
document.addEventListener('click', e => {
    const id = e.target.dataset.dialog;
    if (id) document.getElementById(id).showModal();
    if (e.target.matches('[data-close]')) e.target.closest('dialog').close();
});
for (const dialog of document.querySelectorAll('dialog')) {
    dialog.addEventListener('mousedown', e => {
        if (e.target === dialog) dialog.close();
    });
    if (dialog.dataset.open === 'true') dialog.showModal();
}
