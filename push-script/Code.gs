// Family Hub – instant notifications (free). Runs as a Google Apps Script web app on the family's Google account.
// The app calls it after sending a chat message; it checks the sender and pushes the message to the family's phones.
const PROJECT = 'family-hub-9c084';
const FS = 'https://firestore.googleapis.com/v1/projects/' + PROJECT + '/databases/(default)/documents/';
const API_KEY = 'AIzaSyCoTyCfm6aUB4ja4DZJS1B3HFoxQUX5wbc'; // the app's public Firebase key (also in the app itself)

function doGet() {
  return ContentService.createTextOutput('ok');
}

function doPost(e) {
  try {
    const body = JSON.parse(e.postData.contents);
    const h = { Authorization: 'Bearer ' + ScriptApp.getOAuthToken(), 'x-goog-user-project': PROJECT };
    const uid = verify_(body.idToken, h);
    const fam = String(body.fam || '').replace(/[^A-Za-z0-9]/g, '');
    const id = String(body.id || '').replace(/[^A-Za-z0-9]/g, '');
    if (!uid || !fam || !id) return out_('bad request');
    // The sender must belong to this family, and must be the one who wrote the message.
    if (!get_(FS + 'families/' + fam + '/access/' + uid, h) && !get_(FS + 'families/' + fam + '/devices/' + uid, h)) return out_('not a member');
    const doc = get_(FS + 'families/' + fam + '/chat/' + id, h);
    if (!doc) return out_('no message');
    const m = fields_(doc);
    if (m.fromUid !== uid || m.kind === 'system') return out_('skip');
    const to = m.to || [];
    const targeted = (m.kind === 'task' || m.kind === 'remind') && to.length > 0;
    const devs = (JSON.parse(UrlFetchApp.fetch(FS + 'families/' + fam + '/devices?pageSize=100', { headers: h, muteHttpExceptions: true }).getContentText()).documents) || [];
    const reqs = [];
    devs.forEach(function (d) {
      const v = fields_(d);
      const did = d.name.split('/').pop();
      if (!v.token || did === uid || same_(v.name, m.from)) return;
      if (targeted && !to.some(function (n) { return same_(n, v.name); })) return;
      reqs.push({
        url: 'https://fcm.googleapis.com/v1/projects/' + PROJECT + '/messages:send', method: 'post',
        contentType: 'application/json', headers: h, muteHttpExceptions: true,
        payload: JSON.stringify({ message: { token: v.token, android: { priority: 'HIGH' }, data: {
          type: 'chat', id: id, kind: String(m.kind || 'msg'), from: String(m.from || ''), text: String(m.text || '').slice(0, 900),
          at: String(m.at || 0), dueAt: String(m.dueAt || 0), to: to.join('\n') } } })
      });
    });
    if (reqs.length) UrlFetchApp.fetchAll(reqs);
    return out_('sent ' + reqs.length);
  } catch (err) {
    return out_('error ' + err);
  }
}

function verify_(idToken, h) {
  if (!idToken) return null;
  const r = UrlFetchApp.fetch('https://identitytoolkit.googleapis.com/v1/projects/' + PROJECT + '/accounts:lookup', {
    method: 'post', contentType: 'application/json', headers: h, muteHttpExceptions: true, payload: JSON.stringify({ idToken: idToken })
  });
  let u = r.getResponseCode() === 200 ? JSON.parse(r.getContentText()).users : null;
  if (!u) {
    const r2 = UrlFetchApp.fetch('https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=' + API_KEY, {
      method: 'post', contentType: 'application/json', muteHttpExceptions: true, payload: JSON.stringify({ idToken: idToken })
    });
    u = r2.getResponseCode() === 200 ? JSON.parse(r2.getContentText()).users : null;
  }
  return u && u[0] ? u[0].localId : null;
}

function get_(url, h) {
  const r = UrlFetchApp.fetch(url, { headers: h, muteHttpExceptions: true });
  return r.getResponseCode() === 200 ? JSON.parse(r.getContentText()) : null;
}

function val_(v) {
  if (!v) return null;
  if ('stringValue' in v) return v.stringValue;
  if ('integerValue' in v) return Number(v.integerValue);
  if ('doubleValue' in v) return v.doubleValue;
  if ('booleanValue' in v) return v.booleanValue;
  if ('arrayValue' in v) return (v.arrayValue.values || []).map(val_);
  return null;
}

function fields_(doc) {
  const o = {};
  Object.keys(doc.fields || {}).forEach(function (k) { o[k] = val_(doc.fields[k]); });
  return o;
}

function same_(a, b) {
  return String(a || '').trim().toLowerCase() === String(b || '').trim().toLowerCase();
}

function out_(s) {
  return ContentService.createTextOutput(s);
}
