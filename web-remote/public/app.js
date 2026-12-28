import { $, showView, setTitle, toast, formatCode } from './js/ui.js';
import { api } from './js/signal.js';
import { HostSession, canShareScreen } from './js/host.js';
import { ViewerSession } from './js/viewer.js';

const NAME_KEY = 'dexolink-remote:name';
const DEVICE_KEY = 'dexolink-remote:device';

let shareMode = 'code';
let askTouched = false;
let devicesTimer = null;
let lastDevices = '';

function goHome(message) {
  showView('home');
  setTitle();
  if (message) toast(message);
  pollDevices();
}

function leaveHome() {
  clearInterval(devicesTimer);
  devicesTimer = null;
}

// ---------- share card ----------

function setShareMode(mode) {
  shareMode = mode;
  for (const button of document.querySelectorAll('.segmented button')) {
    button.setAttribute('aria-checked', String(button.dataset.mode === mode));
  }
  $('#device-fields').hidden = mode !== 'device';
  if (!askTouched) $('#ask-first').checked = mode === 'code';
}

function describeCaptureError(err) {
  if (err.name === 'NotAllowedError') return 'Screen sharing was cancelled or blocked.';
  if (err.name === 'NotFoundError') return 'No screen or window was available to share.';
  if (err.name === 'NotReadableError') return 'The screen could not be captured. Check your OS screen-recording permission.';
  return err.message || 'Could not start sharing.';
}

async function startSharing(event) {
  event.preventDefault();
  const hint = $('#share-hint');
  hint.textContent = '';
  hint.classList.remove('error');

  const options = { mode: shareMode, askFirst: $('#ask-first').checked };
  if (shareMode === 'device') {
    options.name = $('#device-name').value.trim();
    options.pin = $('#device-pin').value;
    if (!options.name) return showShareError('Give this device a name.');
    if (!/^\d{6}$/.test(options.pin)) return showShareError('The PIN must be exactly 6 digits.');
    localStorage.setItem(DEVICE_KEY, options.name);
  }

  const button = $('#share-btn');
  button.disabled = true;
  button.textContent = 'Choose what to share…';
  try {
    const session = new HostSession(options, goHome);
    await session.start();
    leaveHome();
    $('#device-pin').value = '';
  } catch (err) {
    showShareError(describeCaptureError(err));
  } finally {
    button.disabled = false;
    button.textContent = 'Share this screen';
  }
}

function showShareError(message) {
  const hint = $('#share-hint');
  hint.textContent = message;
  hint.classList.add('error');
}

// ---------- viewing ----------

function viewerName() {
  const name = $('#viewer-name').value.trim();
  if (name) localStorage.setItem(NAME_KEY, name);
  return name || 'Remote viewer';
}

async function connect(credentials, errorEl, button) {
  errorEl.textContent = '';
  button.disabled = true;
  try {
    const session = new ViewerSession(goHome);
    await session.join(credentials, viewerName());
    leaveHome();
    return true;
  } catch (err) {
    errorEl.textContent = err.status === 429 && err.retryAfter
      ? `${err.message} (${err.retryAfter < 60 ? `${err.retryAfter} s` : `about ${Math.ceil(err.retryAfter / 60)} min`})`
      : err.message;
    return false;
  } finally {
    button.disabled = false;
  }
}

function connectWithCode(event) {
  event.preventDefault();
  const digits = $('#code-input').value.replace(/\D/g, '');
  if (digits.length !== 12) {
    $('#code-error').textContent = 'Enter all 12 digits of the code.';
    return;
  }
  connect({ code: digits }, $('#code-error'), $('#code-connect')).then((ok) => {
    if (ok) $('#code-input').value = '';
  });
}

// ---------- devices ----------

function renderDevices(devices) {
  const list = $('#device-list');
  const key = JSON.stringify(devices);
  if (key === lastDevices) return;
  lastDevices = key;

  const open = list.querySelector('.device.open')?.dataset.id;
  list.replaceChildren(...devices.map((device) => deviceItem(device, device.id === open)));
  $('#device-empty').hidden = devices.length > 0;
}

function deviceItem(device, open) {
  const item = document.createElement('li');
  item.className = `device${open ? ' open' : ''}`;
  item.dataset.id = device.id;

  const row = document.createElement('button');
  row.type = 'button';
  row.className = 'device-row';
  row.setAttribute('aria-expanded', String(open));
  const dot = document.createElement('span');
  dot.className = `dot ${device.online ? 'ok' : 'off'}`;
  const name = document.createElement('span');
  name.className = 'device-name';
  name.textContent = device.name;
  const state = document.createElement('span');
  state.className = 'device-state';
  state.textContent = device.online ? 'Online' : 'Reconnecting';
  row.append(dot, name, state);

  const form = document.createElement('form');
  form.className = 'pin-form';
  form.hidden = !open;
  form.noValidate = true;
  const pin = document.createElement('input');
  pin.type = 'password';
  pin.inputMode = 'numeric';
  pin.maxLength = 6;
  pin.autocomplete = 'off';
  pin.placeholder = 'PIN';
  pin.setAttribute('aria-label', `PIN for ${device.name}`);
  const go = document.createElement('button');
  go.className = 'primary';
  go.textContent = 'Connect';
  const error = document.createElement('p');
  error.className = 'error';
  error.setAttribute('role', 'alert');
  form.append(pin, go, error);
  item.append(row, form);

  row.addEventListener('click', () => {
    const opening = form.hidden;
    for (const other of document.querySelectorAll('.device.open')) {
      other.classList.remove('open');
      other.querySelector('.pin-form').hidden = true;
      other.querySelector('.device-row').setAttribute('aria-expanded', 'false');
    }
    form.hidden = !opening;
    item.classList.toggle('open', opening);
    row.setAttribute('aria-expanded', String(opening));
    if (opening) pin.focus();
  });
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (!/^\d{6}$/.test(pin.value)) {
      error.textContent = 'Enter the 6-digit PIN.';
      return;
    }
    await connect({ deviceId: device.id, pin: pin.value }, error, go);
    pin.value = '';
  });
  return item;
}

async function refreshDevices() {
  try {
    const { devices } = await api('/api/devices');
    renderDevices(devices);
  } catch {
    renderDevices([]);
  }
}

function pollDevices() {
  refreshDevices();
  clearInterval(devicesTimer);
  devicesTimer = setInterval(refreshDevices, 4000);
}

// ---------- boot ----------

function init() {
  for (const button of document.querySelectorAll('.segmented button')) {
    button.addEventListener('click', () => setShareMode(button.dataset.mode));
  }
  $('#ask-first').addEventListener('change', () => (askTouched = true));
  $('#share-form').addEventListener('submit', startSharing);
  $('#code-form').addEventListener('submit', connectWithCode);
  $('#code-input').addEventListener('input', (event) => {
    event.target.value = formatCode(event.target.value);
    $('#code-error').textContent = '';
  });
  $('#device-pin').addEventListener('input', (event) => (event.target.value = event.target.value.replace(/\D/g, '')));
  $('#viewer-name').value = localStorage.getItem(NAME_KEY) ?? '';
  $('#device-name').value = localStorage.getItem(DEVICE_KEY) ?? '';

  if (!canShareScreen()) {
    $('#share-btn').disabled = true;
    showShareError(window.isSecureContext
      ? 'This browser can’t share its screen (phones and tablets can view only).'
      : 'Screen sharing needs a secure connection. Open this page over HTTPS or on localhost.');
  }
  goHome();
}

init();
