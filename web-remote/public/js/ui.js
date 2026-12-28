export const $ = (selector, root = document) => root.querySelector(selector);

const APP_TITLE = 'DexoLink Remote';

export function showView(id) {
  for (const view of document.querySelectorAll('.view')) view.hidden = view.id !== id;
}

export function setTitle(prefix) {
  document.title = prefix ? `${prefix} — ${APP_TITLE}` : APP_TITLE;
}

export function toast(message, kind = 'info', ms = 4500) {
  const item = document.createElement('div');
  item.className = `toast ${kind}`;
  item.textContent = message;
  $('#toasts').append(item);
  setTimeout(() => item.classList.add('leaving'), ms);
  setTimeout(() => item.remove(), ms + 400);
}

export function formatCode(value) {
  const digits = String(value).replace(/\D/g, '').slice(0, 12);
  return digits.match(/.{1,4}/g)?.join('-') ?? '';
}

export function formatDuration(ms) {
  const total = Math.max(0, Math.ceil(ms / 1000));
  return `${Math.floor(total / 60)}:${String(total % 60).padStart(2, '0')}`;
}

export async function readClipboard() {
  try {
    return await navigator.clipboard.readText();
  } catch {
    return null;
  }
}

// Clipboard writes need focus + a user gesture; fall back to selecting the text.
export async function copyText(text, fallbackField) {
  try {
    await navigator.clipboard.writeText(text);
    toast('Copied to clipboard.', 'success', 2000);
    return true;
  } catch {
    if (fallbackField) {
      fallbackField.focus();
      fallbackField.select();
    }
    toast('Copy blocked by the browser — the text is selected, press Ctrl/⌘+C.', 'warn');
    return false;
  }
}

export function setPressed(button, on) {
  button.setAttribute('aria-pressed', String(on));
}
