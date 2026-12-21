// Runs the MCP tools against a fake Firestore (no network): node --experimental-strip-types or tsx.
import { handleMcp } from "../src/mcp";
import { encodeFields } from "../src/firebase";

const FAM = "ABCD2345";
const base = `/v1/projects/p/databases/(default)/documents/families/${FAM}`;
const docs: Record<string, any> = {};
const put = (path: string, data: any) => { docs[path] = { name: `projects/p/databases/(default)/documents/families/${FAM}/${path}`, fields: encodeFields(data) }; };
const writes: { method: string; path: string; body: any }[] = [];

put("members/m1", { name: "אבא", role: "parent", deleted: false });
put("members/m2", { name: "דנה", role: "child", deleted: false });
put("config/push", { url: "https://script.example/exec" });
const today = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Jerusalem" }).format(new Date());
const day0 = Math.floor(Date.parse(today + "T00:00:00Z") / 86400000);
put("config/week", {
  updatedAt: Date.now(), days: [0, 1].map((i) => ({
    date: new Date((day0 + i) * 86400000).toISOString().slice(0, 10), day: day0 + i, weekday: (new Date((day0 + i) * 86400000).getUTCDay()), holidays: [],
    people: [{ name: "דנה", slots: [{ title: "בית ספר", place: "", start: 480, end: 810, school: true }, { title: "כדורסל", place: "מתנ\"ס", start: 1020, end: 1080, school: false }] },
             { name: "אבא", slots: [] }],
    rides: [{ time: 1000, pickup: false, who: "דנה", title: "כדורסל", place: "מתנ\"ס", driver: "" }, { time: 1080, pickup: true, who: "דנה", title: "כדורסל", place: "מתנ\"ס", driver: "אבא" }],
    clashes: [],
  })),
});
put("chat/t1", { text: "לקנות חלב", kind: "task", to: ["אבא"], claimedBy: "", doneBy: "", dueAt: 0, from: "דנה", at: 1 });
put("coupons/c1", { store: "שופרסל", code: "SECRET-123", remaining: 50, initialAmount: 100, expiry: Date.now() + 86400000 * 30, used: false, deleted: false, viewers: ["*"] });
put("coupons/c2", { store: "רק להורים", code: "P-1", remaining: 20, used: false, deleted: false, ownerUid: "PARENT" });
put("deliveries/d1", { carrier: "דואר ישראל", pickupPoint: "סופר ליד הבית", pickupCode: "999", deadline: Date.now() + 86400000 * 3, collected: false, deleted: false });

(globalThis as any).fetch = async (input: string | URL, init: any = {}) => {
  const u = new URL(String(input));
  const method = (init.method || "GET").toUpperCase();
  if (u.hostname === "securetoken.googleapis.com") return Response.json({ id_token: "ID", refresh_token: "RT" });
  if (u.hostname === "script.example") { writes.push({ method, path: "PUSH", body: JSON.parse(init.body) }); return new Response("ok"); }
  const path = decodeURIComponent(u.pathname).replace(base, "").replace(/^\//, "");
  if (path.endsWith(":runQuery") || u.pathname.endsWith(":runQuery")) {
    const sq = JSON.parse(init.body || "{}").structuredQuery || {};
    const col = sq.from?.[0]?.collectionId || "chat";
    const f = sq.where?.fieldFilter;
    const match = (d: any) => {
      if (!f) return true;
      const v = d.fields?.[f.field.fieldPath];
      if (f.op === "EQUAL") return v?.stringValue === f.value.stringValue;
      return (v?.arrayValue?.values || []).some((x: any) => x.stringValue === f.value.stringValue);
    };
    return Response.json(Object.entries(docs).filter(([k, d]) => k.startsWith(col + "/") && match(d)).map(([, d]) => ({ document: d })));
  }
  if (method === "GET") {
    if (docs[path]) return Response.json(docs[path]);
    const list = Object.entries(docs).filter(([k]) => k.startsWith(path + "/") && k.split("/").length === path.split("/").length + 1).map(([, d]) => d);
    if (list.length || ["activities", "sessions", "members", "coupons", "deliveries"].includes(path)) return Response.json({ documents: list });
    return new Response("{}", { status: 404 });
  }
  const body = JSON.parse(init.body || "{}");
  writes.push({ method, path: path + (u.searchParams.get("documentId") ? "/" + u.searchParams.get("documentId") : ""), body });
  return Response.json({ name: "x", fields: body.fields });
};

const env: any = { FIREBASE_PROJECT_ID: "p", FIREBASE_API_KEY: "k" };
const waits: Promise<unknown>[] = [];
const ctx = (role: string, name: string): any => ({ props: { uid: "U1", fam: FAM, role, name, email: "a@b", rt: "RT" }, waitUntil: (p: Promise<unknown>) => waits.push(p) });
let n = 0;
async function call(role: string, name: string, method: string, params: any = {}) {
  const r = await handleMcp(new Request("https://x/mcp", { method: "POST", body: JSON.stringify({ jsonrpc: "2.0", id: ++n, method, params }) }), env, ctx(role, name));
  return (await r.json()) as any;
}
const tool = async (role: string, name: string, tname: string, args: any = {}) => (await call(role, name, "tools/call", { name: tname, arguments: args })).result;
const fail = (m: string) => { console.error("FAIL: " + m); process.exit(1); };
const ok = (c: boolean, m: string) => { if (!c) fail(m); console.log("ok - " + m); };

const init = await call("parent", "אבא", "initialize", { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: "t", version: "1" } });
ok(init.result.protocolVersion === "2025-06-18" && !!init.result.instructions, "initialize");
const list = await call("parent", "אבא", "tools/list");
ok(list.result.tools.length === 10 && list.result.tools.every((t: any) => t.inputSchema?.type === "object"), "tools/list");
const notif = await handleMcp(new Request("https://x/mcp", { method: "POST", body: JSON.stringify({ jsonrpc: "2.0", method: "notifications/initialized" }) }), env, ctx("parent", "אבא"));
ok(notif.status === 202, "notification → 202");

const fam = await tool("parent", "אבא", "get_family");
ok(fam.content[0].text.includes("דנה (ילד/ה)"), "get_family");
const sch = await tool("parent", "אבא", "get_schedule", { days: 2 });
ok(sch.content[0].text.includes("17:00-18:00 כדורסל") && sch.content[0].text.includes("⚠ אין עדיין נהג") && sch.content[0].text.includes("נהג: אבא"), "get_schedule");
const kid = await tool("child", "דנה", "get_schedule", {});
ok(!kid.content[0].text.includes("• אבא"), "child sees only their own day");

const add = await tool("parent", "אבא", "add_task", { text: "להוציא את הכלב", assignees: ["דנה"], due: `${today} 18:30` });
const w = writes.find((x) => x.path.startsWith("chat/") && x.method === "POST");
ok(!add.isError && !!w && w.body.fields.to.arrayValue.values[0].stringValue === "דנה" && w.body.fields.via.stringValue === "agent" && w.body.fields.fromUid.stringValue === "U1", "add_task writes the chat doc");
await Promise.all(waits);
ok(writes.some((x) => x.path === "PUSH" && x.body.fam === FAM), "add_task asks the push script");
const bad = await tool("parent", "אבא", "add_task", { text: "x", assignees: ["דני"] });
ok(bad.isError && bad.content[0].text.includes("דנה"), "unknown name → error with the family's names");

const tasks = await tool("parent", "אבא", "list_tasks");
ok(tasks.content[0].text.includes("[t1] לקנות חלב"), "list_tasks");
const done = await tool("parent", "אבא", "complete_task", { task_id: "t1" });
ok(!done.isError && writes.some((x) => x.method === "PATCH" && x.path === "chat/t1" && x.body.fields.doneBy.stringValue === "אבא"), "complete_task");

const v = await tool("child", "דנה", "list_vouchers");
ok(v.content[0].text.includes("שופרסל") && !v.content[0].text.includes("SECRET-123"), "list_vouchers hides codes");
ok(!v.content[0].text.includes("רק להורים"), "a child sees only vouchers shared with them");
const pv = await tool("parent", "אבא", "list_vouchers");
ok(pv.content[0].text.includes("רק להורים"), "a parent sees every voucher");
const d = await tool("parent", "אבא", "list_deliveries");
ok(d.content[0].text.includes("סופר ליד הבית") && !d.content[0].text.includes("999"), "list_deliveries hides pickup codes");

const kidEvent = await tool("child", "דנה", "add_event", { title: "מסיבה", date: today, start: "17:00", who: ["דנה"] });
ok(kidEvent.isError, "a child cannot add events");
const ev = await tool("parent", "אבא", "add_event", { title: "יום הולדת לנועה", date: today, start: "17:00", end: "19:00", who: ["דנה"], place: "גן שעשועים" });
const act = writes.find((x) => x.path.startsWith("activities/"));
const ses = writes.find((x) => x.path.startsWith("sessions/"));
ok(!ev.isError && act?.body.fields.kind.integerValue === "1" && ses?.body.fields.date.integerValue === String(day0) && ses?.body.fields.startMin.integerValue === "1020", "add_event: activity + session");
ok(act?.body.fields.defDrop.stringValue === "" && ses?.body.fields.dropoff.stringValue === "", "a child's event leaves the ride open");

writes.length = 0;
const work = await tool("parent", "אבא", "add_event", { title: "עבודה", date: today, start: "09:00", end: "18:00", who: ["אבא"] });
const wAct = writes.find((x) => x.path.startsWith("activities/"));
const wSes = writes.find((x) => x.path.startsWith("sessions/"));
ok(!work.isError && wAct?.body.fields.defDrop.stringValue === "none" && wAct?.body.fields.defPickup.stringValue === "none" && wSes?.body.fields.dropoff.stringValue === "none" && wSes?.body.fields.pickup.stringValue === "none" && work.content[0].text.includes("בלי הסעה"), "a parent-only event needs no ride");

writes.length = 0;
const weekly = await tool("parent", "אבא", "add_weekly", { title: "עבודה במשרד", weekday: 1, start: "09:00", end: "18:00", who: ["אבא"], place: "משרד" });
const wk = writes.find((x) => x.path.startsWith("activities/"));
ok(!weekly.isError && wk?.body.fields.kind.integerValue === "0" && wk?.body.fields.weekday.integerValue === "1" && wk?.body.fields.defDrop.stringValue === "none" && wk?.body.fields.walk.booleanValue === false && weekly.content[0].text.includes("כל יום שני"), "add_weekly: a fixed parent-only activity, no ride");
const kidWeekly = await tool("child", "דנה", "add_weekly", { title: "חוג", weekday: 2, start: "16:00", who: ["דנה"] });
ok(kidWeekly.isError, "a child cannot add weekly activities");
const badDay = await tool("parent", "אבא", "add_weekly", { title: "חוג", weekday: 9, start: "16:00", who: ["דנה"] });
ok(badDay.isError, "a bad weekday is refused");
console.log("all good");
