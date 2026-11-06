import '@testing-library/jest-dom/vitest';

// jsdom does not implement native modal dialogs. Browser tests cover real modal behavior.
HTMLDialogElement.prototype.showModal ??= function showModal(this: HTMLDialogElement) { this.setAttribute('open', ''); };
HTMLDialogElement.prototype.close ??= function close(this: HTMLDialogElement) { this.removeAttribute('open'); };
