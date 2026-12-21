// Family Hub on a computer (Windows, Mac, Linux): a page installed as an app from Edge or Chrome.
// Paired like the TV: it shows a 6-digit code, a parent types it in the phone app (Settings → family screen),
// and the computer becomes a read-only member of the family that may still write in the chat (send, take a task,
// mark it done). It shows one person's day, tasks and chat, and pops up Windows notifications.
// Nothing personal is stored in the code: the family and the person are chosen on the computer itself.
import { initializeApp } from 'https://www.gstatic.com/firebasejs/11.0.2/firebase-app.js';
import { getAuth, signInAnonymously, onAuthStateChanged } from 'https://www.gstatic.com/firebasejs/11.0.2/firebase-auth.js';
import {
  getFirestore, doc, collection, setDoc, getDoc, deleteDoc, updateDoc, onSnapshot, query, orderBy, limit, getDocs
} from 'https://www.gstatic.com/firebasejs/11.0.2/firebase-firestore.js';

// The same public project settings as the phone app (google-services.json). Access is decided by the security rules.
const app = initializeApp({
  apiKey: 'AIzaSyCoTyCfm6aUB4ja4DZJS1B3HFoxQUX5wbc',
  authDomain: 'family-hub-9c084.firebaseapp.com',
  projectId: 'family-hub-9c084',
});
const auth = getAuth(app);
const db = getFirestore(app);

const EVERYONE = 'כל המשפחה';
const ALONE = 'alone';
const NONE = 'none';
const STOP_PREFIX = '⏹ סיום מצב חירום ל';
const ZONE = 'Asia/Jerusalem';
const REMIND_MIN = 15;

const $app = document.getElementById('app');
const store = {
  get family() { return localStorage.getItem('fh_family') || ''; },
  set family(v) { v ? localStorage.setItem('fh_family', v) : localStorage.removeItem('fh_family'); },
  get me() { return localStorage.getItem('fh_me') || ''; },
  set me(v) { v ? localStorage.setItem('fh_me', v) : localStorage.removeItem('fh_me'); },
};

// ---------- small helpers ----------
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const same = (a, b) => String(a || '').trim().toLowerCase() === String(b || '').trim().toLowerCase();
const whoList = (w) => String(w || '').split(/\s*,\s*/).filter(Boolean);
const includes = (w, me) => same(w, EVERYONE) || whoList(w).some((n) => same(n, me));
const hm = (min) => String(Math.floor(min / 60)).padStart(2, '0') + ':' + String(min % 60).padStart(2, '0');
const range = (a, b) => b > a ? `${hm(a)}-${hm(b)}` : hm(a);
function israel(d = new Date()) {
  const p = Object.fromEntries(new Intl.DateTimeFormat('en-GB', {
    timeZone: ZONE, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
  }).formatToParts(d).map((x) => [x.type, x.value]));
  return { date: `${p.year}-${p.month}-${p.day}`, min: Number(p.hour) * 60 + Number(p.minute) };
}
const clock = (ms) => new Intl.DateTimeFormat('he-IL', { timeZone: ZONE, hour: '2-digit', minute: '2-digit' }).format(new Date(ms));
const dayName = (ms) => new Intl.DateTimeFormat('he-IL', { timeZone: ZONE, weekday: 'long', day: 'numeric', month: 'long' }).format(new Date(ms));
function toast(text) {
  const t = document.getElementById('toast');
  t.textContent = text; t.hidden = false;
  clearTimeout(toast.h); toast.h = setTimeout(() => { t.hidden = true; }, 3500);
}
const fam = () => doc(db, 'families', store.family);

// Small line icons (the page's own; emoji stay in what people write, never as the page's icons).
const svg = (d, label = '') => `<svg class="ic" viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" ${label ? `role="img" aria-label="${label}"` : 'aria-hidden="true"'}>${d}</svg>`;
const ICON = {
  pin: svg('<path d="M12 21s-7-6.2-7-11.5A7 7 0 0 1 19 9.5C19 14.8 12 21 12 21z"/><circle cx="12" cy="9.5" r="2.5"/>'),
  car: svg('<path d="M5 16V11l2-5h10l2 5v5"/><path d="M3 16h18v3H3z"/><circle cx="7.5" cy="13" r=".8"/><circle cx="16.5" cy="13" r=".8"/>'),
  cal: svg('<rect x="4" y="5" width="16" height="15" rx="2"/><path d="M4 10h16M9 3v4M15 3v4"/>'),
  gear: svg('<path d="M4 7h10M18 7h2M4 17h2M10 17h10"/><circle cx="16" cy="7" r="2"/><circle cx="8" cy="17" r="2"/>', 'תפריט'),
  bell: svg('<path d="M6 16V11a6 6 0 0 1 12 0v5l2 2H4z"/><path d="M10 20a2 2 0 0 0 4 0"/>'),
  phone: svg('<path d="M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2z"/>'),
  play: svg('<path d="M8 5v14l11-7z"/>'),
};

// ---------- start ----------
if ('serviceWorker' in navigator) {
  navigator.serviceWorker.register('sw.js').catch(() => {});
  navigator.serviceWorker.addEventListener('message', (e) => { if (e.data?.open === 'chat') focusChat(); });
}

let started = false;
onAuthStateChanged(auth, (u) => {
  if (!u) { signInAnonymously(auth).catch((e) => fatal('אין התחברות לשרת: ' + e.message)); return; }
  if (started) return;
  started = true;
  route();
});

function route() {
  stopLive();
  if (!store.family) pairScreen();
  else if (!store.me) pickPerson();
  else mainScreen();
}

function fatal(text) {
  $app.innerHTML = `<div class="center"><h1>משהו לא הסתדר</h1><p class="muted">${esc(text)}</p>
    <button type="button" class="btn btn--primary" id="retry">לנסות שוב</button></div>`;
  document.getElementById('retry').onclick = () => location.reload();
}

// ---------- pairing (like the TV) ----------
let pairUnsub = null;
async function pairScreen() {
  const code = String(crypto.getRandomValues(new Uint32Array(1))[0] % 900000 + 100000);
  const ref = doc(db, 'families', '_pairing', 'codes', code);
  $app.innerHTML = `<div class="center">
    <h1>חיבור המחשב למשפחה</h1>
    <div class="code" aria-label="קוד החיבור">${code.slice(0, 3)} ${code.slice(3)}</div>
    <ol class="steps">
      <li>בטלפון של מנהל המשפחה פותחים את האפליקציה.</li>
      <li>הגדרות ← ניהול המשפחה ← מסך משפחתי (טלוויזיה).</li>
      <li>מקלידים את הקוד שלמעלה.</li>
    </ol>
    <p class="muted" id="pairState" aria-live="polite">מחכה לחיבור…</p>
    <button type="button" class="btn" id="newCode">קוד חדש</button></div>`;
  document.getElementById('newCode').onclick = () => { cleanupPair(ref); pairScreen(); };
  try {
    await setDoc(ref, { uid: auth.currentUser.uid, createdAt: Date.now() });
  } catch (e) {
    document.getElementById('pairState').textContent = 'לא הצלחתי ליצור קוד: ' + e.message;
    return;
  }
  pairUnsub?.();
  pairUnsub = onSnapshot(ref, (s) => {
    const f = s.data()?.family;
    if (!f) return;
    pairUnsub?.(); pairUnsub = null;
    store.family = String(f).trim().toUpperCase();
    deleteDoc(ref).catch(() => {});
    toast('המחשב מחובר למשפחה');
    route();
  }, () => {});
}
function cleanupPair(ref) { pairUnsub?.(); pairUnsub = null; deleteDoc(ref).catch(() => {}); }

// ---------- whose computer ----------
async function pickPerson() {
  $app.innerHTML = `<div class="center"><h1>של מי המחשב?</h1><p class="muted">ההתראות והלו״ז יהיו שלו/ה</p>
    <div class="people" id="people"><span class="skeleton" aria-label="טוען"></span><span class="skeleton"></span><span class="skeleton"></span></div></div>`;
  try {
    const snap = await getDocs(collection(fam(), 'members'));
    const names = snap.docs.map((d) => d.data()).filter((m) => !m.deleted && m.name)
      .sort((a, b) => (a.role === b.role ? 0 : a.role === 'parent' ? -1 : 1)).map((m) => m.name);
    const box = document.getElementById('people');
    if (!names.length) { box.innerHTML = '<p class="muted">אין עדיין בני משפחה באפליקציה. מוסיפים אותם בטלפון: הגדרות ← ניהול המשפחה.</p>'; return; }
    box.innerHTML = names.map((n) => `<button type="button" class="key" data-n="${esc(n)}">${esc(n)}</button>`).join('');
    box.querySelectorAll('button').forEach((b) => { b.onclick = () => { store.me = b.dataset.n; route(); }; });
  } catch (e) {
    notMember(e);
  }
}

function notMember(e) {
  if (e?.code === 'permission-denied') {
    $app.innerHTML = `<div class="center"><h1>המחשב לא מחובר יותר למשפחה</h1>
      <p class="muted">אפשר לחבר אותו מחדש עם קוד.</p><button type="button" class="btn btn--primary" id="again">חיבור מחדש</button></div>`;
    document.getElementById('again').onclick = () => { store.family = ''; store.me = ''; route(); };
  } else fatal(e?.message || String(e));
}

// ---------- main screen ----------
const live = [];
let state = null;
function stopLive() { while (live.length) live.pop()(); clearInterval(stopLive.t); }

function mainScreen() {
  state = { week: null, chat: [], seen: new Set(), first: true, startAt: Date.now(), pushUrl: '', unread: 0, ringing: null };
  $app.innerHTML = `
    <div id="banner"></div>
    <header class="bar">
      <time class="clock" id="clock"></time><div class="date" id="date"></div>
      <div class="grow"></div>
      <div class="who"><span class="muted">המחשב של</span> ${esc(store.me)}</div>
      <button type="button" class="icon-btn" id="menuBtn" aria-haspopup="true">${ICON.gear}</button>
    </header>
    <main>
      <section class="pane" aria-labelledby="hDay"><h2 id="hDay">היום שלי</h2>
        <div class="scroll" id="day"><div class="skeleton row-sk"></div><div class="skeleton row-sk"></div><div class="skeleton row-sk"></div></div></section>
      <section class="pane" aria-labelledby="hTasks"><h2 id="hTasks">משימות</h2>
        <div class="scroll" id="tasks"><div class="skeleton label-sk"></div><div class="skeleton label-sk"></div></div></section>
      <section class="pane pane--chat" aria-labelledby="hChat"><h2 id="hChat">צ'אט המשפחה</h2>
        <div class="scroll" id="chatBox"><div class="msgs" id="msgs" aria-live="polite"></div></div>
        <div class="quick" id="quick"></div>
        <form class="send" id="sendForm"><label class="visually-hidden" for="text">הודעה למשפחה</label><input id="text" maxlength="1000" placeholder="הודעה למשפחה…" autocomplete="off"><button type="submit" class="btn btn--primary">שליחה</button></form>
      </section>
    </main>
    <div id="panelHost"></div><div id="ringHost"></div>`;

  for (const q of ['אני בדרך', 'הגעתי', 'בסדר 👍', 'מי אוסף?']) {
    const b = document.createElement('button'); b.type = 'button'; b.className = 'chip'; b.textContent = q;
    b.onclick = () => send(q); document.getElementById('quick').append(b);
  }
  document.getElementById('sendForm').onsubmit = (e) => {
    e.preventDefault();
    const i = document.getElementById('text'); const t = i.value.trim();
    if (t) { send(t); i.value = ''; }
  };
  document.getElementById('menuBtn').onclick = toggleMenu;
  window.onfocus = () => { state.unread = 0; badge(); };

  tick(); stopLive.t = setInterval(tick, 20_000);
  notifyBanner();

  live.push(onSnapshot(doc(fam(), 'config', 'week'), (s) => { state.week = s.data() || null; renderDay(); }, notMember));
  live.push(onSnapshot(query(collection(fam(), 'chat'), orderBy('at', 'desc'), limit(200)), onChat, notMember));
  getDoc(doc(fam(), 'config', 'push')).then((s) => { state.pushUrl = s.data()?.url || ''; }).catch(() => {});
}

function tick() {
  const now = new Date();
  const c = document.getElementById('clock'); if (!c) return;
  c.textContent = clock(now.getTime());
  document.getElementById('date').textContent = dayName(now.getTime());
  renderDay();
  remind();
}

// ----- the day: from config/week, which the parents' phones publish -----
function today(offset = 0) {
  const days = state.week?.days || [];
  const d = new Date(Date.now() + offset * 86_400_000);
  return days.find((x) => x.date === israel(d).date) || null;
}
function mySlots(day) {
  return (day?.people || []).filter((p) => same(p.name, store.me)).flatMap((p) => p.slots || []);
}
function myRides(day) {
  return (day?.rides || []).filter((r) => includes(r.who, store.me) || same(r.driver, store.me));
}
function rideText(r) {
  const mine = same(r.driver, store.me);
  const verb = r.pickup ? 'איסוף מ' : 'הסעה ל';
  const by = r.driver === ALONE ? 'לבד' : r.driver === NONE ? '' : r.driver ? (mine ? 'אני נוהג/ת' : 'עם ' + r.driver) : 'אין עדיין מי שלוקח';
  return { line: verb + r.title, place: r.place || '', by, warn: !r.driver };
}

function renderDay() {
  const box = document.getElementById('day'); if (!box || !state) return;
  if (!state.week) { box.innerHTML = '<p class="empty">הלו״ז עוד לא הגיע. הוא מתעדכן מהטלפון של ההורים, כשהם פותחים את האפליקציה.</p>'; return; }
  const now = israel().min;
  const t = today();
  let html = '';
  const hol = t?.holidays || [];
  if (hol.length) html += `<div class="note">${esc(hol.join(', '))}</div>`;
  // Day items without hours (a test, a party) that concern me or everyone.
  for (const e of (t?.events || []).filter((x) => includes(x.who, store.me) || !x.who)) {
    const named = whoList(e.who).some((n) => e.title.includes(n)) || same(e.who, EVERYONE) || !e.who;
    html += `<div class="note">${ICON.cal}<b>${esc(named ? e.title : e.who + ': ' + e.title)}</b></div>`;
  }
  const items = [
    ...mySlots(t).map((s) => ({ at: s.start, end: s.end, kind: 'slot', s })),
    ...myRides(t).map((r) => ({ at: r.time, end: r.time, kind: 'ride', r })),
  ].sort((a, b) => a.at - b.at);
  if (!items.length) html += '<p class="empty">אין היום כלום בלו״ז שלי.</p>';
  else html += '<ol class="timetable">';
  for (const it of items) {
    const past = it.end < now && !(it.kind === 'slot' && it.at <= now && now < it.end);
    const going = it.kind === 'slot' && it.at <= now && now < it.end;
    if (it.kind === 'slot') {
      const s = it.s;
      html += `<li class="slot ${going ? 'now' : past ? 'past' : ''}"><span class="t">${range(s.start, s.end)}</span>
        <div class="what"><div class="title">${esc(s.title)}${going ? ' <span class="tag">עכשיו</span>' : ''}</div>
        ${s.place ? `<div class="sub">${ICON.pin}${esc(s.place)}</div>` : ''}</div></li>`;
    } else {
      const x = rideText(it.r);
      html += `<li class="slot ride ${it.at < now ? 'past' : ''}"><span class="t">${hm(it.r.time)}</span>
        <div class="what"><div class="title">${ICON.car}${esc(x.line)}</div>
        ${x.place ? `<div class="sub">${ICON.pin}${esc(x.place)}</div>` : ''}
        ${x.by ? `<div class="sub">${x.warn ? '<span class="tag tag--open">' + esc(x.by) + '</span>' : esc(x.by)}</div>` : ''}</div></li>`;
    }
  }
  if (items.length) html += '</ol>';
  const tm = today(1);
  const next = [...mySlots(tm)].sort((a, b) => a.start - b.start);
  if (next.length) {
    html += `<h3 class="sep">מחר</h3><ol class="timetable timetable--quiet">`;
    html += next.slice(0, 4).map((s) => `<li class="slot"><span class="t">${range(s.start, s.end)}</span><div class="what"><div class="title">${esc(s.title)}</div></div></li>`).join('') + '</ol>';
  }
  const others = (t?.people || []).filter((p) => !same(p.name, store.me));
  if (others.length) {
    html += `<h3 class="sep">המשפחה עכשיו</h3><dl class="family">`;
    for (const p of others) {
      const s = (p.slots || []).find((x) => x.start <= now && now < x.end);
      const n = (p.slots || []).filter((x) => x.start > now).sort((a, b) => a.start - b.start)[0];
      const what = s ? `${esc(s.title)}, עד <span class="t">${hm(s.end)}</span>` : n ? `<span class="muted">אחר כך: <span class="t">${hm(n.start)}</span> ${esc(n.title)}</span>` : '<span class="muted">פנוי</span>';
      html += `<div><dt>${esc(p.name)}</dt><dd>${what}</dd></div>`;
    }
    html += '</dl>';
  }
  box.innerHTML = html;
}

// A reminder a quarter of an hour before my own activities (not school lessons) and before I am driven somewhere.
function remind() {
  const t = today(); if (!t) return;
  const now = israel().min;
  const list = [
    ...mySlots(t).filter((s) => !s.school).map((s) => ({ at: s.start, text: `${hm(s.start)} ${s.title}${s.place ? ' · ' + s.place : ''}` })),
    ...myRides(t).filter((r) => same(r.driver, store.me) || !r.pickup).map((r) => ({
      at: r.time, text: `${hm(r.time)} ${r.pickup ? 'איסוף' : 'יוצאים'} · ${r.title}` })),
  ];
  for (const x of list) {
    const key = `fh_rem_${t.date}_${x.at}_${x.text}`;
    if (now >= x.at - REMIND_MIN && now < x.at && !localStorage.getItem(key)) {
      localStorage.setItem(key, '1');
      notify('⏰ עוד מעט', x.text, { tag: key });
    }
  }
}

// ----- chat and tasks -----
const hidden = (m) => m.sos?.kind === 'loc' || String(m.text || '').startsWith(STOP_PREFIX);
// Mine = written as this person, from this computer or from their phone (no pop-up for what I wrote myself).
const isMine = (m) => same(m.from, store.me);
const forMe = (m) => !(m.to || []).length || (m.to || []).some((n) => same(n, store.me));

function onChat(snap) {
  state.chat = snap.docs.map((d) => ({ id: d.id, ...d.data() })).filter((m) => !hidden(m));
  if (state.first) {
    state.first = false;
    state.chat.forEach((m) => state.seen.add(m.id));
  } else {
    for (const ch of snap.docChanges()) {
      if (ch.type !== 'added' || state.seen.has(ch.doc.id)) continue;
      state.seen.add(ch.doc.id);
      const m = { id: ch.doc.id, ...ch.doc.data() };
      if (hidden(m) || isMine(m) || (m.at || 0) < state.startAt - 60_000) continue;
      arrived(m);
    }
  }
  renderTasks(); renderChat();
}

function arrived(m) {
  const kind = m.kind || 'msg';
  if (kind === 'call') { if (forMe(m)) ring(m); return; }
  if (kind === 'task' && !forMe(m)) return;
  if (kind === 'system') return;
  const title = kind === 'task' ? `📌 משימה מ${m.from}` : m.sos ? `🆘 ${m.from}` : m.from || 'הודעה';
  notify(title, m.text || '', { tag: m.id, urgent: kind === 'task' || !!m.sos, open: 'chat' });
  if (!document.hasFocus()) { state.unread++; badge(); }
}

function renderTasks() {
  const box = document.getElementById('tasks'); if (!box) return;
  const since = Date.now() - 14 * 86_400_000;
  const open = state.chat.filter((m) => m.kind === 'task' && !m.doneBy && (m.at || 0) > since && forMe(m))
    .sort((a, b) => (a.dueAt || 9e15) - (b.dueAt || 9e15));
  const done = state.chat.filter((m) => m.kind === 'task' && m.doneBy && (m.at || 0) > Date.now() - 86_400_000 && forMe(m));
  let html = open.length ? '' : '<p class="empty">אין משימות פתוחות. משימה חדשה מגיעה מהטלפון או מהצ׳אט.</p>';
  for (const m of open) {
    const late = m.dueAt && m.dueAt < Date.now();
    const due = m.dueAt ? `${clock(m.dueAt)}${new Date(m.dueAt).toDateString() !== new Date().toDateString() ? ' ' + dayName(m.dueAt) : ''}` : '';
    html += `<article class="label ${late ? 'late' : ''}">
      <div class="label-text">${esc(m.text)}</div>
      <dl class="label-meta"><div><dt>מאת</dt><dd>${esc(m.from)}</dd></div><div><dt>אל</dt><dd>${(m.to || []).length ? esc(m.to.join(', ')) : 'כולם'}</dd></div>
      ${due ? `<div><dt>${late ? 'היה עד' : 'עד'}</dt><dd class="t">${due}</dd></div>` : ''}
      ${m.claimedBy ? `<div><dt>לוקח/ת</dt><dd>${esc(m.claimedBy)}</dd></div>` : ''}</dl>
      <div class="label-stub">
        ${m.claimedBy ? '' : `<button type="button" class="btn btn--sm" data-claim="${m.id}">אני לוקח/ת</button>`}
        <button type="button" class="btn btn--sm btn--primary" data-done="${m.id}">בוצע</button></div></article>`;
  }
  if (done.length) html += `<h3 class="sep">בוצעו היום</h3>` + done.map((m) => `<article class="label done"><div class="label-text">${esc(m.text)}</div>
      <div class="stamp">בוצע<br>${esc(m.doneBy)}</div></article>`).join('');
  box.innerHTML = html;
  box.querySelectorAll('[data-claim]').forEach((b) => { b.onclick = () => setField(b.dataset.claim, 'claimedBy'); });
  box.querySelectorAll('[data-done]').forEach((b) => { b.onclick = () => setField(b.dataset.done, 'doneBy'); });
}

async function setField(id, field) {
  try { await updateDoc(doc(fam(), 'chat', id), { [field]: store.me }); toast(field === 'doneBy' ? 'סומן כבוצע' : 'לקחת את המשימה'); }
  catch (e) { toast('לא נשמר: ' + e.message); }
}

function renderChat() {
  const box = document.getElementById('msgs'); if (!box) return;
  const wrap = document.getElementById('chatBox');
  const atBottom = wrap.scrollHeight - wrap.scrollTop - wrap.clientHeight < 60;
  const list = state.chat.slice(0, 80).reverse();
  box.innerHTML = list.map((m) => {
    const kind = m.kind || 'msg';
    if (kind === 'system') return `<div class="msg sys">${esc(m.text)}</div>`;
    const mine = isMine(m);
    const extra = kind === 'task' ? '<span class="kind">משימה</span>' : kind === 'call' ? '<span class="kind">קריאה</span>' : '';
    const voice = m.voiceId ? `<div><button type="button" class="btn btn--sm" data-voice="${esc(m.voiceId)}">${ICON.play}להשמיע</button></div>` : '';
    return `<div class="msg ${mine ? 'mine' : ''} ${kind}">${mine ? '' : `<div class="from">${esc(m.from)}</div>`}
      <div>${extra}${esc(m.text)}${m.editedAt ? ' <span class="muted">(נערך)</span>' : ''}</div>${voice}
      <div class="at">${clock(m.at || 0)}</div></div>`;
  }).join('');
  box.querySelectorAll('[data-voice]').forEach((b) => { b.onclick = () => play(b.dataset.voice); });
  if (atBottom || !renderChat.once) { wrap.scrollTop = wrap.scrollHeight; renderChat.once = true; }
}
function focusChat() { const i = document.getElementById('text'); i?.focus(); const w = document.getElementById('chatBox'); if (w) w.scrollTop = w.scrollHeight; }

async function send(text, extra = {}) {
  const ref = doc(collection(fam(), 'chat'));
  try {
    await setDoc(ref, {
      text: text.slice(0, 1000), from: store.me, at: Date.now(), kind: 'msg', to: [], acks: {}, claimedBy: '', doneBy: '',
      dueAt: 0, fromUid: auth.currentUser.uid, ...extra,
    });
  } catch (e) { toast('לא נשלח: ' + e.message); return; }
  deliver(ref.id);
}

// The family's push script delivers the message to the phones at once (as the phone app does after writing).
async function deliver(id) {
  if (!state.pushUrl) return;
  try {
    const idToken = await auth.currentUser.getIdToken();
    await fetch(state.pushUrl, { method: 'POST', mode: 'no-cors', headers: { 'Content-Type': 'text/plain' },
      body: JSON.stringify({ idToken, fam: store.family, id }) });
  } catch { /* the phones still get it within minutes */ }
}

// ----- voice clips (calls and voice messages) -----
let player = null;
async function play(voiceId) {
  try {
    player?.pause();
    const s = await getDoc(doc(fam(), 'voice', voiceId));
    const d = s.data(); if (!d?.data) { toast('ההקלטה לא נמצאה'); return; }
    const bytes = Uint8Array.from(atob(d.data), (c) => c.charCodeAt(0));
    player = new Audio(URL.createObjectURL(new Blob([bytes], { type: d.mime || 'audio/mp4' })));
    await player.play();
  } catch (e) { toast('לא הצלחתי להשמיע: ' + e.message); }
}

// ----- a family call ("come here"): rings until answered -----
function ring(m) {
  stopRing();
  const host = document.getElementById('ringHost');
  host.innerHTML = `<div id="ring" role="alertdialog" aria-labelledby="ringTitle"><div class="box"><div class="ring-icon">${ICON.phone}</div>
    <h1 id="ringTitle">${esc(m.from)} קורא/ת לך</h1><p>${esc(m.text || '')}</p>
    <div class="actions">${m.voiceId ? `<button type="button" class="btn" id="rPlay">${ICON.play}להשמיע</button>` : ''}
    <button type="button" class="btn btn--primary" id="rCome">אני בא/ה</button><button type="button" class="btn" id="r5">עוד 5 דקות</button><button type="button" class="btn btn--quiet" id="rClose">סגירה</button></div></div></div>`;
  document.getElementById('rCome').focus();
  const reply = (t) => { stopRing(); send(t); };
  document.getElementById('rCome').onclick = () => reply('אני בא/ה');
  document.getElementById('r5').onclick = () => reply('עוד 5 דקות');
  document.getElementById('rClose').onclick = stopRing;
  if (m.voiceId) document.getElementById('rPlay').onclick = () => play(m.voiceId);
  notify(`📞 ${m.from} קורא/ת לך`, m.text || '', { tag: m.id, urgent: true });
  const ctx = new (window.AudioContext || window.webkitAudioContext)();
  const beep = () => {
    const o = ctx.createOscillator(); const g = ctx.createGain();
    o.frequency.value = 880; g.gain.setValueAtTime(0.25, ctx.currentTime); g.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + 0.6);
    o.connect(g).connect(ctx.destination); o.start(); o.stop(ctx.currentTime + 0.6);
  };
  beep();
  const timer = setInterval(beep, 1500);
  const stop = setTimeout(stopRing, 90_000);
  state.ringing = () => { clearInterval(timer); clearTimeout(stop); ctx.close().catch(() => {}); };
  if (m.voiceId && m.fromRole === 'parent') setTimeout(() => play(m.voiceId), 1200);
}
function stopRing() { state?.ringing?.(); if (state) state.ringing = null; const h = document.getElementById('ringHost'); if (h) h.innerHTML = ''; }

// ----- notifications -----
async function notify(title, body, { tag, urgent = false, open = null } = {}) {
  if (!('Notification' in window) || Notification.permission !== 'granted') { toast(`${title}: ${body}`); return; }
  const opts = { body, tag, icon: 'icon-192.png', badge: 'icon-192.png', requireInteraction: urgent, data: open, lang: 'he', dir: 'rtl' };
  try {
    const reg = await navigator.serviceWorker?.getRegistration();
    if (reg) { await reg.showNotification(title, opts); return; }
  } catch { /* fall back below */ }
  const n = new Notification(title, opts);
  n.onclick = () => { window.focus(); if (open === 'chat') focusChat(); n.close(); };
}
function badge() {
  try { state.unread ? navigator.setAppBadge?.(state.unread) : navigator.clearAppBadge?.(); } catch { }
  document.title = state.unread ? `(${state.unread}) משפחה` : 'משפחה';
}
function notifyBanner() {
  const b = document.getElementById('banner'); if (!b) return;
  if (!('Notification' in window) || Notification.permission === 'granted') { b.innerHTML = ''; return; }
  b.innerHTML = `<div class="banner">${ICON.bell}<span>כדי שההודעות יקפצו גם כשהחלון סגור או מוקטן:</span>
    <button type="button" class="btn btn--sm btn--primary" id="allow">לאפשר התראות</button></div>`;
  document.getElementById('allow').onclick = async () => {
    const p = await Notification.requestPermission();
    if (p === 'denied') toast('ההתראות חסומות. לוחצים על המנעול ליד הכתובת ← התראות ← לאפשר');
    notifyBanner();
  };
}

// ----- menu -----
function toggleMenu() {
  const host = document.getElementById('panelHost');
  const btn = document.getElementById('menuBtn');
  if (host.innerHTML) { host.innerHTML = ''; btn.setAttribute('aria-expanded', 'false'); return; }
  btn.setAttribute('aria-expanded', 'true');
  const installed = matchMedia('(display-mode: standalone)').matches;
  host.innerHTML = `<div class="panel" role="dialog" aria-labelledby="panelTitle">
    <h2 id="panelTitle">המחשב של ${esc(store.me)}</h2>
    <button type="button" class="btn" id="mTest">בדיקת התראה</button>
    <button type="button" class="btn" id="mWho">להחליף אדם</button>
    <button type="button" class="btn btn--quiet" id="mUnpair">לנתק את המחשב מהמשפחה</button>
    <h3 class="sep">כדי שיעבוד כל היום</h3>
    <ol class="steps steps--small">
    ${installed ? '<li>מותקן כאפליקציה.</li>' : '<li>ב-Edge: ⋯ ← אפליקציות ← התקנת האתר כאפליקציה.</li>'}
    <li>ב-Edge פותחים edge://apps, קליק ימני על "משפחה" ← "Start app when you sign in" (הפעלה עם הכניסה ל-Windows).</li>
    <li>אפשר להקטין את החלון. לא לסגור אותו.</li>
    <li>ב-Windows: הגדרות ← מערכת ← התראות: ש-Edge מורשה להציג התראות.</li>
    </ol></div>`;
  document.getElementById('mTest').onclick = () => notify('🔔 בדיקה', 'ככה ייראו ההודעות מהמשפחה', { tag: 'test' });
  document.getElementById('mWho').onclick = () => { store.me = ''; route(); };
  document.getElementById('mUnpair').onclick = () => {
    if (!confirm('לנתק את המחשב? כדי לחבר שוב צריך קוד חדש מהטלפון של מנהל המשפחה.')) return;
    store.family = ''; store.me = ''; route();
  };
}
