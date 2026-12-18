// Instant notifications for the family chat.
// When a message or task is added to families/{fam}/chat, push it to the family's phones
// (tokens are stored by the app under families/{fam}/devices/{uid}).
const { onDocumentCreated } = require("firebase-functions/v2/firestore");
const { setGlobalOptions } = require("firebase-functions/v2");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { getMessaging } = require("firebase-admin/messaging");

let region = "us-central1";
try { region = require("./region.json").region || region; } catch (e) { /* default */ }
setGlobalOptions({ region, maxInstances: 2 });
initializeApp();

const same = (a, b) => String(a || "").trim().toLowerCase() === String(b || "").trim().toLowerCase();

exports.chatPush = onDocumentCreated("families/{fam}/chat/{id}", async (event) => {
  const m = event.data && event.data.data();
  if (!m || m.kind === "system") return;
  const to = Array.isArray(m.to) ? m.to : [];
  const targeted = (m.kind === "task" || m.kind === "remind") && to.length > 0;
  const devices = await getFirestore().collection(`families/${event.params.fam}/devices`).get();
  const tokens = [];
  const refs = [];
  devices.forEach((d) => {
    const v = d.data();
    if (!v.token || d.id === m.fromUid || same(v.name, m.from)) return;
    if (targeted && !to.some((n) => same(n, v.name))) return;
    tokens.push(v.token);
    refs.push(d.ref);
  });
  if (tokens.length === 0) return;
  const res = await getMessaging().sendEachForMulticast({
    tokens,
    android: { priority: "high" },
    data: {
      type: "chat", id: event.params.id, kind: String(m.kind || "msg"), sender: String(m.from || ""),
      text: String(m.text || "").slice(0, 900), at: String(m.at || 0), dueAt: String(m.dueAt || 0), to: to.join("\n"),
    },
  });
  // Forget phones whose app was removed.
  await Promise.all(res.responses.map((r, i) =>
    !r.success && r.error && /registration-token-not-registered|invalid-registration-token/.test(r.error.code) ? refs[i].delete() : null));
});
