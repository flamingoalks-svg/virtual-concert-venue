// Обращение к API сервера и общие функции страниц.
// Сайт, открытый с диска (file://) или собранный в один файл, работает в демо-режиме:
// данные и учётные записи хранятся только в этом браузере (localStorage).
window.ORBIT_PREVIEW = window.ORBIT_PREVIEW || location.protocol === 'file:';

async function api(method, path, params) {
  const body = params ? new URLSearchParams(params) : undefined;
  const url = method === 'GET' && body ? path + '?' + body : path;
  const res = await fetch(url, {
    method,
    credentials: 'same-origin',
    headers: method === 'POST' ? {'Content-Type': 'application/x-www-form-urlencoded'} : {},
    body: method === 'POST' ? body : undefined,
  });
  let data = {};
  try { data = await res.json(); } catch (e) { /* пустой ответ */ }
  if (!res.ok) {
    const err = new Error(data.error || ('HTTP ' + res.status));
    err.status = res.status;
    throw err;
  }
  return data;
}

function esc(s) {
  return String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));
}

function dt(iso) {
  return new Date(iso).toLocaleString('ru-RU', {day: 'numeric', month: 'long', hour: '2-digit', minute: '2-digit'});
}

const STATE_TITLES = {
  RESERVED: 'Забронирован', PAID: 'Оплачен', USED: 'Использован',
  REFUNDED: 'Возвращён', ANNULLED: 'Аннулирован', CANCELLED: 'Отменён',
};
const ROLE_TITLES = {VIEWER: 'Зритель', ORGANIZER: 'Организатор', OWNER: 'Владелец'};

// ---------- демо-режим: тот же API, но в памяти браузера ----------
if (window.ORBIT_PREVIEW) {
  const key = 'orbit.demo.v2', day = 86400000;
  const iso = ms => new Date(ms).toISOString();
  function seed() {
    const venues = [{id: 1, organizerId: 1, title: 'Shiosai', viewpoints: ['У сцены', 'Партер', 'Балкон']}];
    const events = ['LUMA — Orbit', 'FORMA — Silk', 'NAMI — Tide'].map((title, i) => {
      const date = new Date(); date.setDate(date.getDate() + [2, 7, 14][i]); date.setHours(20 + i, 0, 0, 0);
      return {title, id: 'E-00' + (i + 1), venueId: 1, venueTitle: venues[0].title, startsAt: date.toISOString(),
        startMs: +date, durationSec: 180, priceKop: [150000, 110000, 90000][i], capacity: 50, cancelled: false,
        recordingUrl: '/media/performance.mp4'};
    });
    return {events, venues, tickets: [], refunds: [], blocks: [], users: [], sessions: {}};
  }
  let memory = null;
  const read = () => { try { return JSON.parse(localStorage.getItem(key)) || memory || seed(); } catch (e) { return memory || seed(); } };
  const save = s => { memory = s; try { localStorage.setItem(key, JSON.stringify(s)); } catch (e) { /* приватный режим */ } };
  const fail = (text, status = 400) => { const e = new Error(text); e.status = status; throw e; };
  const assert = (ok, text, status) => { if (!ok) fail(text, status); };
  async function hash(text) {
    if (crypto.subtle) {
      const d = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text));
      return Array.from(new Uint8Array(d), b => b.toString(16).padStart(2, '0')).join('');
    }
    let h = 2166136261; for (const c of text) { h ^= c.charCodeAt(0); h = Math.imul(h, 16777619); } return String(h >>> 0);
  }
  const sessionKey = 'orbit.demo.session';
  const publicUser = u => u && ({id: u.id, email: u.email, name: u.name, role: u.role, roleTitle: ROLE_TITLES[u.role],
    canOrganize: u.role !== 'VIEWER', createdAt: u.createdAt});
  window.api = async (method, path, data = {}) => {
    const db = read(), now = Date.now(), at = iso(now);
    db.users = db.users || []; db.sessions = db.sessions || {};
    const token = (() => { try { return localStorage.getItem(sessionKey); } catch (e) { return null; } })();
    const user = db.users.find(u => u.id === db.sessions[token]);
    const [kind, id, op, extra] = path.slice(5).split('/').map(decodeURIComponent);
    const transition = (t, to, reason) => { t.history.push({from: t.state, to, reason, at}); t.state = to; t.stateTitle = STATE_TITLES[to]; };
    for (const t of db.tickets) if (t.state === 'RESERVED' && Date.parse(t.reservationExpiresAt) <= now) transition(t, 'CANCELLED', 'Срок брони истёк');
    const done = result => { save(db); return result; };
    const signed = () => { assert(user, 'войдите в аккаунт', 401); return user; };
    const organizer = () => { assert(signed().role !== 'VIEWER', 'недостаточно прав', 403); return user; };
    const login = u => { const tk = Math.random().toString(36).slice(2) + now; db.sessions[tk] = u.id; try { localStorage.setItem(sessionKey, tk); } catch (e) { /* */ } return done({user: publicUser(u)}); };
    if (kind === 'auth') {
      const mail = (data.email || '').trim().toLowerCase();
      if (id === 'me') return {user: publicUser(user)};
      if (id === 'register') {
        assert(/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(mail), 'некорректный email');
        assert((data.name || '').trim(), 'имя: от 1 до 100 символов');
        assert((data.password || '').length >= 8, 'пароль: не короче 8 символов');
        assert(!db.users.some(u => u.email === mail), 'аккаунт с такой почтой уже есть — войдите');
        const salt = Math.random().toString(36).slice(2);
        const u = {id: db.users.length + 1, email: mail, name: data.name.trim(), salt, hash: await hash(salt + data.password),
          role: db.users.some(u => u.role === 'OWNER') ? 'VIEWER' : 'OWNER', createdAt: at};
        db.users.push(u); return login(u);
      }
      if (id === 'login') {
        const u = db.users.find(u => u.email === mail);
        assert(u && u.hash === await hash(u.salt + (data.password || '')), 'неверная почта или пароль');
        return login(u);
      }
      if (id === 'logout') { delete db.sessions[token]; try { localStorage.removeItem(sessionKey); } catch (e) { /* */ } return done({user: null}); }
      if (id === 'password') {
        const u = signed();
        assert(u.hash === await hash(u.salt + (data.oldPassword || '')), 'текущий пароль указан неверно');
        assert((data.newPassword || '').length >= 8, 'пароль: не короче 8 символов');
        u.hash = await hash(u.salt + data.newPassword); return done({changed: true});
      }
      if (id === 'profile') { const u = signed(); assert((data.name || '').trim(), 'имя: от 1 до 100 символов'); u.name = data.name.trim(); return done({user: publicUser(u)}); }
    }
    if (kind === 'me') {
      signed();
      return {tickets: db.tickets.filter(t => t.buyerEmail === user.email).slice().reverse()};
    }
    if (kind === 'admin') {
      assert(signed().role === 'OWNER', 'недостаточно прав', 403);
      if (method === 'GET') return {users: db.users.map(publicUser)};
      const u = db.users.find(u => u.id === +op); assert(u, 'пользователь не найден', 404);
      assert(data.role !== 'OWNER', 'владелец у сайта один'); assert(u.id !== user.id, 'свою роль владелец не меняет');
      u.role = data.role; return done({user: publicUser(u)});
    }
    if (kind === 'venues') {
      if (method === 'GET') return {venues: db.venues};
      organizer();
      const v = {...db.venues.find(v => v.id == data.templateVenueId), id: db.venues.length + 1, title: data.title};
      db.venues.push(v); return done(v);
    }
    if (kind === 'events' && !id) {
      if (method === 'GET') return {events: db.events};
      organizer();
      const v = db.venues.find(v => v.id == data.venueId);
      assert(v && Date.parse(data.startsAt) > now, 'выберите площадку и будущую дату');
      const e = {...data, id: 'E-' + String(db.events.length + 1).padStart(3, '0'), venueTitle: v.title, capacity: +data.capacity,
        durationSec: +data.durationSec, priceKop: +data.priceKop, startMs: Date.parse(data.startsAt), cancelled: false};
      db.events.push(e); return done(e);
    }
    const refund = (t, percent, reason = '', auto = false) => {
      const item = {id: db.refunds.length + 1, eventId: t.eventId, ticketCode: t.code, requester: auto ? 'организатор' : t.buyerEmail,
        requestedAt: at, basis: auto ? 'EVENT_CANCELLATION' : 'VIEWER_REFUSAL', approved: !!percent, percent,
        amountKop: Math.floor(t.priceKop * percent / 100), rejectReason: reason, decision: reason};
      db.refunds.push(item);
      if (percent) transition(t, auto ? 'ANNULLED' : 'REFUNDED', auto ? 'Концерт отменён. Возврат 100 %' : 'Возврат ' + percent + ' %');
      return item;
    };
    if (kind === 'events') {
      organizer();
      const event = db.events.find(e => e.id === id); assert(event, 'концерт не найден', 404);
      const tickets = db.tickets.filter(t => t.eventId === id);
      if (op === 'block') { const mail = (data.email || '').trim().toLowerCase(); if (!db.blocks.includes(mail)) db.blocks.push(mail); return done({blocked: mail}); }
      if (op === 'cancel') {
        assert(!event.cancelled, 'концерт уже отменён');
        event.cancelled = true;
        let annulled = 0, refundKop = 0;
        for (const t of tickets) {
          if (t.state === 'RESERVED') transition(t, 'CANCELLED', 'Мероприятие отменено до оплаты');
          else if (['PAID', 'USED'].includes(t.state)) { refundKop += refund(t, 100, '', true).amountKop; annulled++; }
        }
        return done({annulled, refundKop, closedSessions: 0});
      }
      const refunds = db.refunds.filter(r => r.eventId === id);
      const ticketsByState = Object.fromEntries(Object.keys(STATE_TITLES).map(k => [k, tickets.filter(t => t.state === k).length]));
      return {event, ticketsByState, totalViewers: 0, instances: [], refunds, refundedKop: refunds.reduce((a, b) => a + b.amountKop, 0)};
    }
    if (kind === 'tickets' && !id) {
      signed();
      const event = db.events.find(e => e.id === data.eventId);
      assert(event && !event.cancelled && event.startMs + event.durationSec * 1000 > now, 'продажа закрыта');
      let code;
      do { code = 'T-' + Array.from(crypto.getRandomValues(new Uint8Array(8)), i => 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'[i % 32]).join(''); }
      while (db.tickets.some(t => t.code === code));
      const t = {code, eventId: event.id, eventTitle: event.title, priceKop: event.priceKop, buyerEmail: user.email, state: 'RESERVED',
        stateTitle: STATE_TITLES.RESERVED, history: [], reservationExpiresAt: iso(now + 900000)};
      db.tickets.push(t); return done(t);
    }
    signed();
    const t = db.tickets.find(t => t.code === String(data.code || id || '').toUpperCase()); assert(t, 'билет не найден', 404);
    assert(user.role !== 'VIEWER' || t.buyerEmail === user.email, 'недостаточно прав', 403);
    if (kind === 'payments') {
      assert(t.state === 'RESERVED', 'оплата недоступна: билет ' + t.stateTitle.toLowerCase());
      transition(t, 'PAID', 'Учебная оплата'); return done(t);
    }
    if (op === 'refund') {
      const e = db.events.find(e => e.id === t.eventId), days = (e.startMs - now) / day;
      const reason = t.state !== 'PAID' ? 'Билет не в состоянии «Оплачен».' : days <= 0 ? 'Концерт уже начался.' : days < 3 ? 'До концерта меньше трёх суток.' : '';
      return done(refund(t, reason ? 0 : days >= 10 ? 100 : days >= 5 ? 50 : 30, reason));
    }
    return t;
  };
}
