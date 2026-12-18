// Family Hub – instant notifications (free). Runs as a Google Apps Script web app on the family's Google account.
// The app calls it right after writing a chat message; the script reads that message from the database
// and pushes it to the family's phones. Only fresh messages (last 10 minutes) are delivered.
const PROJECT = 'family-hub-9c084';
const FS = 'https://firestore.googleapis.com/v1/projects/' + PROJECT + '/databases/(default)/documents/';

function doGet() {
  return ContentService.createTextOutput('ok');
}

function doPost(e) {
  try {
    const body = JSON.parse(e.postData.contents);
    const h = { Authorization: 'Bearer ' + ScriptApp.getOAuthToken(), 'x-goog-user-project': PROJECT };
    const fam = String(body.fam || '').replace(/[^A-Za-z0-9]/g, '');
    const id = String(body.id || '').replace(/[^A-Za-z0-9]/g, '');
    if (!fam || !id) return out_('bad request');

    const r = UrlFetchApp.fetch(FS + 'families/' + fam + '/chat/' + id, { headers: h, muteHttpExceptions: true });
    if (r.getResponseCode() !== 200) return out_('read message failed ' + r.getResponseCode() + ' ' + r.getContentText().slice(0, 200));
    const m = fields_(JSON.parse(r.getContentText()));
    if (m.kind === 'system') return out_('skip system');
    if (!m.at || Date.now() - m.at > 10 * 60 * 1000) return out_('too old');

    const to = m.to || [];
    const targeted = (m.kind === 'task' || m.kind === 'remind') && to.length > 0;
    const dr = UrlFetchApp.fetch(FS + 'families/' + fam + '/devices?pageSize=100', { headers: h, muteHttpExceptions: true });
    if (dr.getResponseCode() !== 200) return out_('read devices failed ' + dr.getResponseCode() + ' ' + dr.getContentText().slice(0, 200));
    const devs = JSON.parse(dr.getContentText()).documents || [];

    const reqs = [];
    devs.forEach(function (d) {
      const v = fields_(d);
      const did = d.name.split('/').pop();
      if (!v.token || did === m.fromUid || same_(v.name, m.from)) return;
      if (targeted && !to.some(function (n) { return same_(n, v.name); })) return;
      reqs.push({
        url: 'https://fcm.googleapis.com/v1/projects/' + PROJECT + '/messages:send', method: 'post',
        contentType: 'application/json', headers: h, muteHttpExceptions: true,
        payload: JSON.stringify({ message: { token: v.token, android: { priority: 'HIGH' }, data: {
          type: 'chat', id: id, kind: String(m.kind || 'msg'), sender: String(m.from || ''), text: String(m.text || '').slice(0, 900),
          at: String(m.at || 0), dueAt: String(m.dueAt || 0), to: to.join('\n') } } })
      });
    });
    let ok = 0, err = '';
    if (reqs.length) UrlFetchApp.fetchAll(reqs).forEach(function (res) {
      if (res.getResponseCode() === 200) ok++; else if (!err) err = ' | first error ' + res.getResponseCode() + ' ' + res.getContentText().slice(0, 200);
    });
    const result = 'devices ' + devs.length + ', to send ' + reqs.length + ', sent ' + ok + err;
    console.log(result);
    return out_(result);
  } catch (ex) {
    console.log('error ' + ex);
    return out_('error ' + ex);
  }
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
