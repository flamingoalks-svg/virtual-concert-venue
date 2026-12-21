// ORBIT / SHIOSAI. Первый экран, музыка, зал 360°, афиша, личный кабинет и кабинет организатора.
const $ = q => document.querySelector(q), all = q => [...document.querySelectorAll(q)];
const demo = !!window.ORBIT_PREVIEW;
const art = name => window.orbitFiles?.[name] || 'art/' + name;
const reduced = matchMedia('(prefers-reduced-motion: reduce)').matches;
const clamp = x => Math.min(1, Math.max(0, x));
const ease = (a, b, p) => { const u = clamp((p - a) / (b - a)); return u * u * (3 - 2 * u); };
const cap = s => { s = String(s || ''); return s.charAt(0).toUpperCase() + s.slice(1); };

// ---------- музыка ----------
const sample = ['orbit', 'silk', 'tide'], songNames = ['LUMA — Orbit', 'FORMA — Silk', 'NAMI — Tide'];
const audio = $('#audio'), seek = $('#seek');
audio.ontimeupdate = () => {
  const val = audio.duration ? audio.currentTime / audio.duration : 0;
  seek.value = Math.round(val * 1000); seek.style.setProperty('--done', val * 100 + '%');
};
seek.oninput = () => { if (audio.duration) audio.currentTime = audio.duration * seek.value / 1000; };
let song = 0;
function chooseSong(i, run = false) {
  song = i; audio.src = art(sample[i] + '.mp3'); audio.loop = true; audio.volume = .55;
  $('#song').textContent = songNames[i];
  if (run) startMusic();
}
function musicUi() {
  const on = !audio.paused;
  $('#play').textContent = on ? 'Ⅱ' : '▶';
  $('#play').ariaLabel = $('#sound').ariaLabel = on ? 'Пауза' : 'Включить музыку';
  $('#sound').setAttribute('aria-pressed', String(on));
}
function startMusic() { audio.play().catch(() => { $('#song').textContent = 'Звук недоступен'; musicUi(); }); }
audio.onplay = audio.onpause = musicUi;
$('#play').onclick = $('#sound').onclick = () => audio.paused ? startMusic() : audio.pause();
$('#next').onclick = () => chooseSong((song + 1) % 3, true);
chooseSong(0);
$('#menu').onclick = () => $('#menu').setAttribute('aria-expanded', $('nav').classList.toggle('open'));
document.addEventListener('click', e => { if (!e.target.closest('#menu')) hideNav(); });
function hideNav() { $('nav').classList.remove('open'); $('#menu').setAttribute('aria-expanded', 'false'); }
document.addEventListener('keydown', e => { if (e.key === 'Escape') hideNav(); });

// ---------- первый экран: граммофон и переход в зал ----------
const gallery = $('#venue'), pin = $('#pin'), hero = $('#home'), glassCanvas = $('#glass');
const nameplate = $('.identity'), base = $('.base'), port = $('#port');
const tour = createTour($('#room'), reduced);
let gramophone = null;
try { if (!reduced) gramophone = glassGramophone(glassCanvas, art('bay.jpg')); } catch (e) { console.warn(e); }
if (gramophone) document.body.classList.add('glass-on');
else $('#bay').src = art(reduced ? 'bay.jpg' : 'gramophone.jpg');
$('#bay').onerror = () => { $('#bay').onerror = null; $('#bay').src = art('bay.jpg'); };

let px = 0, py = 0, mx = 0, my = 0, previous = -1, then = 0, progress = null;
if (!reduced) {
  pin.append(gallery); gallery.classList.add('portal');
  addEventListener('pointermove', ev => { px = ev.clientX / innerWidth - .5; py = ev.clientY / innerHeight - .5; });
}
function goRoom(instant = false) {
  scrollTo({top: hero.offsetTop + hero.offsetHeight - (reduced ? 0 : pin.offsetHeight), behavior: instant || reduced ? 'instant' : 'smooth'});
  if (instant) progress = 1;
}
// Кнопки первого экрана проигрывают переход целиком; колесо или палец сразу забирают управление
let flight = 0;
function interrupt() { cancelAnimationFrame(flight); flight = 0; }
for (const type of ['wheel', 'touchstart', 'pointerdown', 'keydown', 'resize']) addEventListener(type, interrupt, {passive: true, capture: true});
function fly() {
  interrupt();
  const start = performance.now(), from = scrollY, to = hero.offsetTop + hero.offsetHeight - pin.offsetHeight;
  function step(now) {
    const t = clamp((now - start) / 6200), f = t * t * (3 - 2 * t);
    scrollTo({top: from + (to - from) * f, behavior: 'instant'});
    flight = t < 1 ? requestAnimationFrame(step) : 0;
  }
  flight = requestAnimationFrame(step);
}
all('a[href="#venue"]').forEach(a => a.onclick = e => {
  e.preventDefault();
  if (!reduced && pin.contains(a) && scrollY < pin.offsetHeight * .3) fly(); else goRoom();
});
if (location.hash === '#venue') requestAnimationFrame(() => goRoom(true));
addEventListener('resize', () => { previous = -1; progress = null; });

// Этапы при прокрутке: 0–0.16 надпись уходит, 0.06–0.40 приближение к пластинке,
// 0.36–0.64 поворот на вид сверху, 0.60–0.93 нырок в центр, 0.80–0.97 из центра раскрывается зал.
function transition(p) {
  const w = pin.clientWidth, h = pin.clientHeight, d = Math.min(w, h), wide = w > h;
  nameplate.style.translate = wide ? -26 * ease(0, .2, p) + 'vw 0' : '0 ' + (-16 * ease(0, .2, p)) + 'vh';
  nameplate.style.opacity = 1 - ease(0, .17, p);
  nameplate.inert = p > .15;
  base.style.opacity = 1 - ease(.01, .12, p);
  base.inert = p > .11;
  port.style.opacity = 1 - ease(.93, .985, p);
  if (!gramophone) port.style.transform = 'scale(' + (1 + p * .39) + ')';
  const reveal = ease(.80, .965, p);
  gallery.style.visibility = p > .80 ? 'visible' : 'hidden';
  gallery.style.opacity = ease(.80, .86, p);
  const radius = (Math.hypot(w, h) * .56 + d * .1) * reveal;
  const mask = reveal === 1 ? 'none' : 'radial-gradient(circle at center,black ' + Math.max(0, radius - d * .12) + 'px, transparent ' + (radius + d * .08) + 'px)';
  gallery.style.maskImage = gallery.style.webkitMaskImage = mask;
  gallery.inert = p < .93;
  gallery.style.setProperty('--ui', ease(.88, .985, p));
  scatter(p);
}

// Качество подстраивается под видеокарту: если кадр дольше 22 мс, разрешение снижается
let scale = Math.min(1, devicePixelRatio > 1.5 ? .8 : 1), slow = 0, fast = 0, aa = 1;
function adapt(ms) {
  if (ms > 24) { slow++; fast = 0; } else if (ms < 13) { fast++; slow = 0; } else { slow = fast = 0; }
  if (slow > 8 && aa === 1) { scale = Math.max(.42, scale - .1); slow = 0; }
  if (slow > 8 && aa > 1) { aa = 1; slow = 0; }
  if (fast > 90) { if (scale >= 1) aa = 2; scale = Math.min(Math.min(devicePixelRatio, 1.25), scale + .05); fast = 0; }
}
function frame(t) {
  requestAnimationFrame(frame);
  if (document.hidden || $('#panel').open) return;
  const target = reduced ? 0 : clamp(scrollY / (hero.offsetHeight - pin.offsetHeight));
  const dt = Math.max(0, Math.min(96, t - then)); then = t;
  // сглаживание колеса и трекпада без перехвата прокрутки
  if (progress === null || scrollY >= hero.offsetHeight) progress = target;
  progress += (target - progress) * (1 - Math.exp(-dt / 90));
  if (Math.abs(target - progress) < .0005) progress = target;
  const p = progress;
  const a = gallery.getBoundingClientRect();
  tour(a.top < innerHeight * 1.1 && a.bottom > 0 && (reduced || target > .05 || p > .78), t);
  if (previous !== p && !reduced) { transition(p); previous = p; }
  if (gramophone && p < .985 && scrollY < hero.offsetHeight) {
    mx += (px - mx) * .06; my += (py - my) * .06;
    const t0 = performance.now();
    gramophone(t / 1000, p, mx, my, !audio.paused, scale, aa);
    adapt(performance.now() - t0 + dt * .5);
  }
}
requestAnimationFrame(frame);

// Световые точки летят из центра пластинки навстречу — ощущение нырка
const dust = $('#dust'), ink = dust.getContext('2d');
const sparks = Array.from({length: 520}, () => [Math.random() * Math.PI * 2, .03 + Math.random() ** 2 * .8, .2 + Math.random() * 1.8]);
function scatter(p) {
  const k = clamp((p - .64) / .32);
  dust.hidden = k === 0 || k === 1;
  if (dust.hidden) return;
  const w = pin.offsetWidth, h = pin.offsetHeight;
  if (dust.width !== w || dust.height !== h) { dust.width = w; dust.height = h; }
  ink.setTransform(1, 0, 0, 1, 0, 0); ink.clearRect(0, 0, w, h); ink.globalAlpha = Math.sin(Math.PI * k) * .6;
  ink.translate(w * .5, h * .5); ink.globalCompositeOperation = 'lighter';
  const R = Math.max(w, h);
  const fill = ink.createRadialGradient(0, 0, 0, 0, 0, R * .46 * k);
  fill.addColorStop(0, '#e1c4ff'); fill.addColorStop(.4, '#8144ca55'); fill.addColorStop(1, '#37118400');
  ink.fillStyle = fill; ink.fillRect(-w / 2, -h / 2, w, h);
  for (const [a, r, z] of sparks) {
    const t = a + .5 * k + .14 * Math.sin(a * 8 + z), dd = R * (r + .18) * (.1 + k * .45) / (z + 1 - k);
    const x = Math.cos(t) * dd, y = Math.sin(t) * dd;
    ink.globalAlpha = Math.sin(Math.PI * k) * (.3 + .63 * r); ink.strokeStyle = z > 1 ? '#af86fa' : '#f1e2ff';
    ink.lineWidth = .42 + 1.67 * r;
    ink.beginPath(); ink.moveTo(x, y); ink.lineTo(x * (1 + .06 * k), y * (1 + .06 * k)); ink.stroke();
  }
}

// ---------- афиша, билеты, учётные записи ----------
const panel = $('#panel'), main = $('#body'), msg = $('#msg');
const get = url => api('GET', '/api/' + url), post = (url, data) => api('POST', '/api/' + url, data);
const price = k => (k / 100).toLocaleString('ru-RU', {maximumFractionDigits: 2}) + ' ₽';
const date = e => new Date(e.startMs).toLocaleDateString('ru-RU', {day: 'numeric', month: 'long'});
const hour = e => new Date(e.startMs).toLocaleTimeString('ru-RU', {hour: '2-digit', minute: '2-digit'});
const available = e => !e.cancelled && e.startMs + e.durationSec * 1000 > Date.now();
let events = [], busy = false, user = null, pending = null;

function imageOf(e) { const n = songNames.indexOf(e.title); return art((n >= 0 ? n : Array.from(String(e.id)).reduce((a, c) => a + c.charCodeAt(0), 0) % 3) + '.jpg'); }
const styles = ['Electronic', 'House', 'Ambient'];
let genre = '';
const genreOf = e => demo && ['E-001', 'E-002', 'E-003'].includes(e.id) ? styles[Number(e.id.slice(-1)) - 1] : '';
function renderList() {
  const genres = [...new Set(events.filter(available).map(genreOf).filter(Boolean))];
  if (!genres.includes(genre)) genre = '';
  $('#filter').innerHTML = (genres.length ? ['', ...genres].map(g => `<button data-genre="${g}" aria-pressed="${genre === g}">${g || 'Все'}</button>`).join('') : '') + '<button data-artists>Все артисты</button>';
  const q = $('#search').value.toLowerCase().trim();
  const list = events.filter(e => available(e) && (!genre || genre === genreOf(e)) && e.title.toLowerCase().includes(q));
  $('#events').innerHTML = list.map(e => {
    const [artist, ...rest] = e.title.split(' — ');
    return `<button class="event" data-buy="${esc(e.id)}"><img alt="" src="${imageOf(e)}"><time>${date(e)} <sub>${hour(e)}</sub></time><span class="artist">${esc(artist)}<sub>${esc(rest.join(' — ') || e.venueTitle)}</sub></span><span class="price">${price(e.priceKop)}</span><span class="round"><svg viewBox="0 0 24 24"><use href="#ticket"/></svg></span></button>`;
  }).join('') || '<p class="unit">' + (q || genre ? 'По этому запросу ничего нет.' : 'Ближайших концертов нет.') + '</p>';
}
async function refresh() {
  events = (await get('events')).events.sort((a, b) => a.startMs - b.startMs);
  $('#notice').textContent = (demo ? 'Демо-режим: данные хранятся только в этом браузере. ' : '') + 'Время указано для вашего часового пояса. Оплата учебная.';
  renderList();
}
$('#search').oninput = renderList;

function setUser(u) {
  user = u || null;
  $('#who').ariaLabel = user ? 'Личный кабинет' : 'Войти или зарегистрироваться';
  all('.staff').forEach(b => b.hidden = !(user && user.canOrganize));
}
async function loadUser() { try { setUser((await get('auth/me')).user); } catch (e) { setUser(null); } }

function page(title, html, note = '') {
  main.innerHTML = '<h2 id="heading">' + esc(title) + '</h2>' + (note ? '<p class="note">' + note + '</p>' : '') + html;
  msg.textContent = ''; msg.className = '';
  if (!panel.open) panel.showModal();
  panel.scrollTop = 0;
}
function status(text, ok = true) { msg.textContent = cap(text); msg.className = ok ? 'ok' : 'err'; msg.scrollIntoView({block: 'nearest'}); }
const link = (text, data) => `<button class="accent" ${data}>${text}</button>`;
const field = (name, title, attrs = '') => `<label>${title}<input required name="${name}" ${attrs}></label>`;
// выбор файлов записи и звуковой дорожки: сохраняются на сервере и привязываются к концерту
const MEDIA_INPUTS = `<div class="grid"><label>Запись выступления (MP4, WebM)<input type="file" name="video" accept=".mp4,.webm,video/mp4,video/webm"></label>
  <label>Звуковая дорожка (MP3, OGG, WAV, M4A)<input type="file" name="audio" accept=".mp3,.ogg,.wav,.m4a,audio/*"></label></div>`;
const fileName = url => url ? decodeURIComponent(url.split('/').pop()) : '';
function upload(eventId, kind, file) {
  return new Promise((resolve, reject) => {
    const x = new XMLHttpRequest();
    x.open('POST', '/api/events/' + encodeURIComponent(eventId) + '/media?kind=' + kind + '&name=' + encodeURIComponent(file.name));
    x.setRequestHeader('Content-Type', file.type || 'application/octet-stream');
    x.upload.onprogress = e => { if (e.lengthComputable) status((kind === 'video' ? 'Запись' : 'Звук') + ': загружено ' + Math.round(100 * e.loaded / e.total) + ' %'); };
    x.onload = () => {
      let data = {}; try { data = JSON.parse(x.responseText); } catch (e) { /* пустой ответ */ }
      if (x.status === 200) resolve(data); else { const err = Error(data.error || 'HTTP ' + x.status); err.status = x.status; reject(err); }
    };
    x.onerror = () => reject(Error('Файл не отправлен: проверьте подключение к серверу.'));
    x.send(file);
  });
}
async function uploadMedia(eventId, data) {
  const files = ['video', 'audio'].filter(k => data[k] instanceof File && data[k].size > 0);
  if (files.length && window.ORBIT_PREVIEW) throw Error('В демо-версии файлы не сохраняются: запустите сервер.');
  for (const k of files) await upload(eventId, k, data[k]); // сначала запись: у новой записи своя дорожка
  return files.length;
}

// Вход и регистрация. После входа выполняется отложенное действие (например, покупка).
function loginPage(reason = '') {
  page('Вход', `<form id="login">${field('email', 'Почта', 'type="email" autocomplete="email"')}${field('password', 'Пароль', 'type="password" autocomplete="current-password" minlength="8"')}
  <button class="action">Войти</button></form><p class="switch">Нет аккаунта? ${link('Зарегистрироваться', 'data-panel="register"')}</p>`, reason);
}
function registerPage() {
  page('Регистрация', `<form id="register">${field('name', 'Имя', 'maxlength="100" autocomplete="name"')}${field('email', 'Почта', 'type="email" autocomplete="email"')}
  <div class="grid">${field('password', 'Пароль', 'type="password" autocomplete="new-password" minlength="8"')}${field('password2', 'Повтор пароля', 'type="password" autocomplete="new-password" minlength="8"')}</div>
  <p class="note">Не короче 8 символов. Пароль хранится на сервере только в виде хеша.</p>
  <button class="action">Создать аккаунт</button></form><p class="switch">Уже есть аккаунт? ${link('Войти', 'data-panel="login"')}</p>`,
  demo ? 'Демо: аккаунт сохранится только в этом браузере.' : '');
}
function needLogin(reason, then) { pending = then; loginPage(reason); }

function ticketRow(t) {
  return `<button class="row ticketitem" data-code="${esc(t.code)}"><div>${esc(t.eventTitle)}<span>${esc(t.code)} · ${price(t.priceKop)}</span></div><span class="state s-${esc(t.state)}">${esc(t.stateTitle)}</span></button>`;
}
async function account() {
  if (!user) return needLogin('Войдите, чтобы открыть личный кабинет.', account);
  const tickets = (await get('me/tickets')).tickets;
  const since = new Date(user.createdAt).toLocaleDateString('ru-RU', {day: 'numeric', month: 'long', year: 'numeric'});
  page(user.name, `<div class="profile"><span class="avatar">${esc(user.name.trim().charAt(0).toUpperCase())}</span><div>${esc(user.email)}<p>${esc(user.roleTitle)} · с ${since}</p></div><button class="outline" data-logout>Выйти</button></div>
  ${user.canOrganize ? `<div class="row staffrow"><div>Кабинет организатора<p>Концерты, продажи, возвраты${user.role === 'OWNER' ? ', пользователи' : ''}</p></div><button class="action" data-panel="studio">Открыть</button></div>` : ''}
  <div class="unit"><h3>Мои билеты</h3>${tickets.map(ticketRow).join('') || '<p>Билетов пока нет. Выберите концерт в афише.</p>'}
  <button class="outline" data-close-to="#lineup" style="margin-top:12px">К афише</button></div>
  <details class="unit"><summary>Имя в профиле</summary><form id="profile">${field('name', 'Имя', 'maxlength="100" value="' + esc(user.name) + '"')}<button class="action">Сохранить</button></form></details>
  <details class="unit"><summary>Сменить пароль</summary><form id="password">${field('oldPassword', 'Текущий пароль', 'type="password" autocomplete="current-password"')}
  ${field('newPassword', 'Новый пароль', 'type="password" autocomplete="new-password" minlength="8"')}<button class="action">Сменить пароль</button></form></details>`,
  'Личный кабинет');
}

function buy(id) {
  const e = events.find(e => e.id === id);
  if (!e || !available(e)) return status('Продажа на этот концерт закрыта.', false);
  if (!user) return needLogin('Войдите или зарегистрируйтесь, чтобы купить билет — он появится в личном кабинете.', () => buy(id));
  const index = songNames.indexOf(e.title);
  page(e.title, `<img class="poster" alt="" src="${imageOf(e)}"><div class="row"><div><h3>${dt(e.startsAt)}</h3>${esc(e.venueTitle)} · ${Math.round(e.durationSec / 60)} мин</div>${index >= 0 ? `<button class="outline" data-sample="${index}">▶ Слушать</button>` : ''}</div>
  <form id="reserve"><input type="hidden" name="eventId" value="${esc(id)}"><p class="note">Билет оформится на ${esc(user.email)}. Бронь действует 15 минут, без оплаты она снимется автоматически.</p>
  <button class="action">Забронировать за ${price(e.priceKop)}</button></form>`, 'Деньги не списываются: оплата учебная.');
}
function ticket(t) {
  const c = esc(t.code), e = events.find(e => e.id === t.eventId);
  let control = '';
  if (t.state === 'RESERVED') control = `<p>Бронь до ${dt(t.reservationExpiresAt)}</p><button class="action" data-pay="${c}">Оплатить ${price(t.priceKop)} · тест</button>`;
  if (['PAID', 'USED'].includes(t.state)) control = demo
    ? '<button class="action" data-room>Открыть обзор зала 360°</button><p class="note">Вход по билету работает в клиенте Unity на сервере.</p>'
    : `<a class="action" href="/client/index.html?event=${encodeURIComponent(t.eventId)}&ticket=${c}&email=${encodeURIComponent(t.buyerEmail)}">Войти в зал</a><p class="note">Если клиент Unity не собран, войдите в редакторе: код ${esc(t.eventId)}, билет ${c}, почта ${esc(t.buyerEmail)}.</p>`;
  if (t.state === 'PAID') control += `<form class="unit" id="refund"><h3>Вернуть билет</h3>
  <p class="note">За 10 суток и раньше вернётся 100 %, за 5–9 суток — 50 %, за 3–4 суток — 30 %. Позднее возврат недоступен.</p>
  <input type="hidden" name="code" value="${c}"><button class="outline">Подать заявку на возврат</button></form>`;
  page(t.eventTitle, `${link('← Личный кабинет', 'data-panel="account"')}<div class="row"><div><code>${c}</code> · ${price(t.priceKop)}<p>${e ? dt(e.startsAt) : esc(t.eventId)}</p></div><h3 class="accent">${esc(t.stateTitle)}</h3></div>${control}
  <div class="unit"><h3>История билета</h3>${t.history.map(h => `<p>${dt(h.at)} · ${STATE_TITLES[h.to]}<br>${esc(h.reason)}</p>`).join('') || '<p>Ожидает оплаты</p>'}</div>`);
}

async function studio() {
  if (!user) return needLogin('Кабинет организатора доступен после входа.', studio);
  if (!user.canOrganize) return page('Нет доступа', '<p>Кабинет организатора открыт только организаторам. Роль выдаёт владелец сайта.</p>' + link('← Личный кабинет', 'data-panel="account"'));
  const venues = (await get('venues')).venues;
  const opts = venues.map(v => `<option value="${v.id}">${esc(v.title)}</option>`).join('');
  const start = new Date(Date.now() + 900000);
  const local = new Date(+start - start.getTimezoneOffset() * 60000).toISOString().slice(0, 16);
  page('Организатор', `${link('← Личный кабинет', 'data-panel="account"')}${user.role === 'OWNER' ? ' &nbsp; ' + link('Пользователи и роли', 'data-panel="users"') : ''}
  <details><summary>＋ Создать концерт</summary>
  <form id="create"><label>Площадка<select name="venueId" required>${opts}</select></label>
  <div class="grid">${field('artist', 'Артист', 'maxlength="75"')}${field('title', 'Название концерта', 'maxlength="120"')}
  ${field('time', 'Начало', 'type="datetime-local" value="' + local + '"')}${field('price', 'Цена билета, ₽', 'type="number" step="0.01" min="0" value="1500"')}
  ${field('durationSec', 'Длительность записи, с', 'type="number" min="1" max="86400" value="180"')}${field('capacity', 'Зрителей в одном зале', 'type="number" min="1" value="50"')}</div>
  ${MEDIA_INPUTS}<p class="note">Без файлов концерт получит учебную запись и её звуковую дорожку. Заменить файлы можно до начала концерта в разделе «Управление».</p>
  <button class="action">Открыть продажи</button></form></details>
  <details><summary>＋ Создать зал по шаблону</summary><form id="clone"><div class="grid"><label>Шаблон<select name="templateVenueId" required>${opts}</select></label>${field('title', 'Новый зал')}</div><button class="action">Создать зал</button></form></details>
  <h3 class="unit">Продажи и отмена</h3>
  ${events.map(e => `<div class="row"><div>${esc(e.title)} · ${price(e.priceKop)}<p>${esc(e.id)} · ${dt(e.startsAt)}<br>${e.cancelled ? 'Отменён' : available(e) ? 'Продажа открыта' : 'Завершён'}</p></div><button class="outline" data-report="${esc(e.id)}">Управление</button></div>`).join('') || '<p>Создайте первый концерт, чтобы он появился в афише.</p>'}`,
  'Кабинет организатора');
}
async function users() {
  const list = (await get('admin/users')).users;
  page('Пользователи', `${link('← Кабинет организатора', 'data-panel="studio"')}<p class="note">Организатор управляет концертами и видит продажи. Владелец у сайта один.</p>
  ${list.map(u => `<div class="row"><div>${esc(u.name)}<p>${esc(u.email)} · с ${new Date(u.createdAt).toLocaleDateString('ru-RU')}</p></div>${u.role === 'OWNER' ? '<span class="state">Владелец</span>'
    : `<select data-role="${u.id}" aria-label="Роль ${esc(u.name)}"><option value="VIEWER"${u.role === 'VIEWER' ? ' selected' : ''}>Зритель</option><option value="ORGANIZER"${u.role === 'ORGANIZER' ? ' selected' : ''}>Организатор</option></select>`}</div>`).join('')}`);
}
async function report(id) {
  const r = await get('events/' + encodeURIComponent(id)), e = r.event, k = esc(id);
  const states = r.ticketsByState;
  page(e.title, `${link('← Все концерты', 'data-panel="studio"')}<p>${dt(e.startsAt)} · ${esc(e.venueTitle)} · ${price(e.priceKop)}</p>
  <div class="grid unit">${Object.entries(STATE_TITLES).map(([s, name]) => `<span>${name} <b class="accent">${states[s] || 0}</b></span>`).join('')}</div>
  <p>Возвращено ${price(r.refundedKop)} · В зале ${r.totalViewers}</p>
  ${r.instances.map(i => `<p>Зал №${i.number} · ${i.viewers} из ${i.capacity}</p>`).join('')}
  <div class="unit"><h3>Запись и звук</h3><p>Запись: ${esc(fileName(e.recordingUrl))}<br>Звук: ${e.audioUrl ? esc(fileName(e.audioUrl)) : 'дорожка самой записи'}</p>
  ${!e.cancelled && Date.parse(e.startsAt) > Date.now() ? `<form id="media"><input type="hidden" name="event" value="${k}">${MEDIA_INPUTS}<button class="action">Сохранить файлы</button></form>` : '<p class="note">Показ начался или концерт отменён — файлы не меняются.</p>'}</div>
  <div class="unit"><h3>Журнал возвратов</h3>${r.refunds.slice().reverse().map(f => `<p>${esc(f.ticketCode)} · ${esc(f.requester)} · ${dt(f.requestedAt)}<br>${f.basis === 'EVENT_CANCELLATION' ? 'Отмена концерта' : 'Заявка зрителя'} · ${f.approved ? f.percent + ' % · ' + price(f.amountKop) : 'Отказ · ' + esc(f.rejectReason)}</p>`).join('') || '<p>Заявок пока нет</p>'}</div>
  <details><summary>Стоп-лист</summary><form id="block"><input type="hidden" name="event" value="${k}">${field('email', 'Почта зрителя', 'type="email"')}<button class="action">Запретить вход</button></form></details>
  ${e.cancelled ? '<p class="warn">Концерт отменён</p>' : `<div class="unit"><button class="warn outline" data-cancel="${k}">Отменить концерт</button></div>`}`);
}

async function run(fn) {
  if (busy) return; busy = true;
  try { await fn(); } catch (err) {
    if (err.status === 401) { setUser(null); return needLogin('Сеанс завершён — войдите снова.', null); }
    if (!panel.open) page('ORBIT', '<p>Проверьте подключение к серверу.</p>');
    status(err.message, false);
  } finally { busy = false; }
}
const panels = {account, studio, users, login: () => loginPage(), register: registerPage, tickets: account};
$('#close').onclick = () => panel.close();
panel.onclose = () => {
  pending = null;
  if (['#account', '#studio', '#login'].includes(location.hash)) history.replaceState(null, '', location.pathname + location.search);
  refresh().catch(() => {});
};
document.addEventListener('change', ev => {
  const s = ev.target.closest('select[data-role]'); if (!s) return;
  run(async () => { const r = await post('admin/users/' + s.dataset.role + '/role', {role: s.value}); status(r.user.name + ': ' + r.user.roleTitle.toLowerCase()); });
});
document.addEventListener('click', ev => {
  const b = ev.target.closest('button'); if (!b) return;
  const d = b.dataset;
  run(async () => {
    if (d.genre !== undefined) { genre = d.genre; renderList(); }
    if (d.artists !== undefined) {
      const names = [...new Set(events.filter(available).map(e => e.title.split(' — ')[0]))].sort();
      page('Артисты', names.map(n => `<h3>${esc(n)}</h3>` + events.filter(e => available(e) && e.title.split(' — ')[0] === n).map(e => `<button class="row ticketitem" data-buy="${esc(e.id)}">${esc(e.title.split(' — ').slice(1).join(' — ') || e.venueTitle)} · ${date(e)} · ${hour(e)}</button>`).join('')).join('') || '<p>Сейчас нет выступлений.</p>');
    }
    if (d.panel) { await refresh(); await panels[d.panel](); }
    if (d.buy) await buy(d.buy);
    if (d.code) ticket(await get('tickets/' + encodeURIComponent(d.code)));
    if (d.pay) ticket(await post('payments/confirm', {code: d.pay}));
    if (d.room !== undefined) { panel.close(); goRoom(); }
    if (d.closeTo) { panel.close(); $(d.closeTo).scrollIntoView({behavior: 'smooth'}); }
    if (d.logout !== undefined) { await post('auth/logout'); setUser(null); panel.close(); }
    if (d.sample !== undefined) {
      if (song == d.sample && !audio.paused) { audio.pause(); b.textContent = '▶ Слушать'; }
      else { chooseSong(+d.sample, true); b.textContent = 'Ⅱ Пауза'; }
    }
    if (d.report) await report(d.report);
    if (d.cancel) page('Отменить концерт?', `<p>${esc(events.find(e => e.id === d.cancel).title)}</p><p>Продажи закроются. Неоплаченные брони снимутся, оплаченные и использованные билеты аннулируются с возвратом 100 %. Отменить это действие нельзя.</p><div class="row"><button class="outline" data-report="${esc(d.cancel)}">Назад</button><button class="action" data-confirm="${esc(d.cancel)}">Подтвердить отмену</button></div>`);
    if (d.confirm) {
      const r = await post('events/' + encodeURIComponent(d.confirm) + '/cancel');
      await refresh(); await report(d.confirm); status('Аннулировано ' + r.annulled + ' · к возврату ' + price(r.refundKop) + ' · закрыто сеансов ' + r.closedSessions);
    }
  });
});
panel.onsubmit = ev => {
  ev.preventDefault(); const f = ev.target, data = Object.fromEntries(new FormData(f));
  run(async () => {
    for (const k in data) {
      if (data[k] instanceof File) continue; // файлы необязательны и проверяются при загрузке
      if (!/password/i.test(k)) data[k] = data[k].trim();
      if (!data[k] && f.id !== 'refund') throw Error('Заполните все поля.');
    }
    if (f.id === 'login' || f.id === 'register') {
      if (f.id === 'register' && data.password !== data.password2) throw Error('Пароли не совпадают.');
      const r = await post('auth/' + f.id, f.id === 'login' ? {email: data.email, password: data.password} : {name: data.name, email: data.email, password: data.password});
      setUser(r.user);
      const next = pending; pending = null;
      await refresh();
      if (next) await next(); else await account();
      status(f.id === 'register' ? 'Аккаунт создан' + (r.user.role === 'OWNER' ? ': вы владелец сайта.' : '.') : 'Вы вошли.');
    }
    if (f.id === 'profile') { setUser((await post('auth/profile', {name: data.name})).user); await account(); status('Имя сохранено.'); }
    if (f.id === 'password') { await post('auth/password', data); f.reset(); status('Пароль изменён. Другие устройства вышли из аккаунта.'); }
    if (f.id === 'reserve') ticket(await post('tickets', {eventId: data.eventId}));
    if (f.id === 'refund') {
      const key = 'tickets/' + encodeURIComponent(data.code);
      const r = await post(key + '/refund');
      if (r.approved) ticket(await get(key));
      status(r.approved ? 'Возвращено ' + r.percent + ' % · ' + price(r.amountKop) : 'Отказ · ' + r.decision, r.approved);
    }
    if (f.id === 'create') {
      const {venueId, title, artist, time, capacity, price: amount, durationSec} = data;
      if (artist.includes(' — ')) throw Error('Уберите длинное тире из имени артиста.');
      if (new Date(time) <= new Date()) throw Error('Выберите будущую дату.');
      const e = await post('events', {venueId, title: artist + ' — ' + title, startsAt: new Date(time).toISOString(), capacity, durationSec,
        priceKop: Math.round(+amount * 100), recordingUrl: '/media/performance.mp4', audioUrl: '/media/performance_audio.mp3'});
      const n = await uploadMedia(e.id, data);
      await refresh(); await report(e.id); status('Концерт добавлен в афишу. Код ' + e.id + (n ? ' · файлы сохранены' : ''));
    }
    if (f.id === 'clone') {
      const tpl = (await get('venues')).venues.find(v => v.id == data.templateVenueId);
      const v = await post('venues', {...data, organizerId: tpl.organizerId}); await studio(); status('Создан зал «' + v.title + '».');
    }
    if (f.id === 'media') {
      if (!await uploadMedia(data.event, data)) throw Error('Выберите файл записи или звуковой дорожки.');
      await refresh(); await report(data.event); status('Файлы сохранены и привязаны к концерту.');
    }
    if (f.id === 'block') { await post('events/' + encodeURIComponent(data.event) + '/block', {email: data.email}); status('Зритель добавлен в стоп-лист.'); }
  });
};
Promise.all([loadUser(), refresh()]).then(() => {
  const h = location.hash.slice(1), id = new URLSearchParams(location.search).get('event');
  if (id) run(() => buy(id));
  else if (panels[h] && h !== 'tickets') run(panels[h]);
}).catch(e => { $('#notice').textContent = 'Афиша недоступна. ' + e.message; });
