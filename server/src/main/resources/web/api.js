// Общие функции страниц: запрос к API и форматирование.
async function api(method, path, params) {
  const body = params ? new URLSearchParams(params) : undefined;
  const url = method === 'GET' && body ? path + '?' + body : path;
  const res = await fetch(url, {
    method,
    headers: method === 'POST' ? { 'Content-Type': 'application/x-www-form-urlencoded' } : {},
    body: method === 'POST' ? body : undefined,
  });
  const data = await res.json();
  if (!res.ok) throw new Error(data.error || ('HTTP ' + res.status));
  return data;
}

function rub(kop) {
  return (kop / 100).toLocaleString('ru-RU', { minimumFractionDigits: 2 }) + ' ₽';
}

function dt(iso) {
  return new Date(iso).toLocaleString('ru-RU');
}

function esc(s) {
  return String(s ?? '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
}

function show(el, text, ok) {
  el.textContent = text;
  el.className = 'msg ' + (ok ? 'ok' : 'err');
}

const STATE_TITLES = {
  RESERVED: 'Забронирован', PAID: 'Оплачен', USED: 'Использован',
  REFUNDED: 'Возвращён', ANNULLED: 'Аннулирован', CANCELLED: 'Отменён',
};
