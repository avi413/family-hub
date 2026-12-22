// The MCP endpoint (Streamable HTTP, stateless: one JSON answer per POST, no sessions, no server-sent events).
// Tools read the family's week, tasks, vouchers and deliveries, and add tasks, events and chat messages, always as
// the signed-in member through the Firestore rules. Locations, emergency data, voucher codes and pickup codes are
// never exposed.

import { Env, Props, Store, UserError, firebaseIdToken, newId, Json, Doc } from "./firebase";

const PROTOCOLS = ["2026-07-28", "2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"];
const TZ = "Asia/Jerusalem";
const DAYS = ["ראשון", "שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת"];
const EVERYONE = "כל המשפחה";
const ALONE = "alone";
const NONE = "none";

const INSTRUCTIONS = `This connector is an Israeli family's household app ("משפחה"). Everything is in Hebrew; reply to the user in the language they use.
Times are Israel time (Asia/Jerusalem). People are named by first name in Hebrew: call get_family before using a name, and use the exact spelling.
get_schedule shows who is where and every ride (who drives, or that nobody does yet) for up to 7 days.
Ask the user before adding or changing anything (add_task, complete_task, send_message, add_event, add_weekly); say exactly what you will write.
Voucher codes, pickup codes, home address, locations and emergency data are not available here: they stay in the app.`;

// ---------- time ----------

const pad = (n: number) => String(Math.floor(n)).padStart(2, "0");
const hm = (min: number) => `${pad(min / 60)}:${pad(min % 60)}`;

function zoneParts(t: number) {
  const p = new Intl.DateTimeFormat("en-CA", {
    timeZone: TZ, year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", hourCycle: "h23",
  }).formatToParts(new Date(t));
  const g = (k: string) => Number(p.find((x) => x.type === k)?.value || 0);
  return { y: g("year"), m: g("month"), d: g("day"), h: g("hour"), mi: g("minute") };
}

function todayIso(): string {
  const p = zoneParts(Date.now());
  return `${p.y}-${pad(p.m)}-${pad(p.d)}`;
}

function parseDate(s: string): { y: number; m: number; d: number } {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(s).trim());
  if (!m) throw new UserError(`תאריך לא תקין: "${s}" (צריך YYYY-MM-DD)`);
  return { y: +m[1], m: +m[2], d: +m[3] };
}

function parseHm(s: string): number {
  const m = /^(\d{1,2}):(\d{2})$/.exec(String(s).trim());
  if (!m || +m[1] > 23 || +m[2] > 59) throw new UserError(`שעה לא תקינה: "${s}" (צריך HH:MM)`);
  return +m[1] * 60 + +m[2];
}

const epochDay = (d: { y: number; m: number; d: number }) => Math.floor(Date.UTC(d.y, d.m - 1, d.d) / 86400000);

/** Israel local date and time → epoch milliseconds (handles daylight saving). */
function localToEpoch(y: number, m: number, d: number, h: number, mi: number): number {
  const want = Date.UTC(y, m - 1, d, h, mi);
  let t = want;
  for (let i = 0; i < 3; i++) {
    const p = zoneParts(t);
    t += want - Date.UTC(p.y, p.m - 1, p.d, p.h, p.mi);
  }
  return t;
}

function showTime(ms: number): string {
  const p = zoneParts(ms);
  return `${pad(p.d)}.${pad(p.m)} ${pad(p.h)}:${pad(p.mi)}`;
}

// ---------- helpers ----------

const same = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase();
const str = (v: Json | undefined) => (typeof v === "string" ? v : v == null ? "" : String(v));
const num = (v: Json | undefined) => (typeof v === "number" ? v : Number(v) || 0);
const whoList = (who: string) => who.split(",").map((x) => x.trim()).filter(Boolean);
const canEdit = (role: string) => role === "admin" || role === "parent";

interface Ctx { env: Env; props: Props; store: Store; wait: (p: Promise<unknown>) => void }

async function members(c: Ctx): Promise<{ name: string; role: string }[]> {
  const docs = await c.store.list("members");
  return docs.filter((d) => !d.data.deleted && str(d.data.name)).map((d) => ({ name: str(d.data.name).trim(), role: str(d.data.role) || "parent" }));
}

/** True when everybody named is a parent (not the whole family): such an activity needs no ride. */
async function parentsOnly(c: Ctx, names: string[]): Promise<boolean> {
  if (!names.length || names.includes(EVERYONE)) return false;
  const ms = await members(c);
  return names.every((n) => ms.find((m) => same(m.name, n))?.role === "parent");
}

/** Exact family spelling for each name, or an error that lists the names. */
async function resolveNames(c: Ctx, names: string[]): Promise<string[]> {
  if (!names.length) return [];
  const ms = await members(c);
  const out: string[] = [];
  const unknown: string[] = [];
  for (const n of names) {
    if (same(n, EVERYONE)) { out.push(EVERYONE); continue; }
    const hit = ms.find((m) => same(m.name, n));
    if (hit) out.push(hit.name); else unknown.push(n);
  }
  if (unknown.length) throw new UserError(`לא מצאתי במשפחה: ${unknown.join(", ")}. השמות הם: ${ms.map((m) => m.name).join(", ")}`);
  return out;
}

/** Ask the family's push script to deliver a new chat message to the phones (as the app does after writing). */
async function push(c: Ctx, id: string) {
  const cfg = await c.store.get("config/push");
  const url = str(cfg?.data.url);
  if (!/^https:\/\//.test(url)) return;
  await fetch(url, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ fam: c.store.fam, id }) });
}

// ---------- tools ----------

interface Tool {
  name: string; title: string; description: string; inputSchema: any; readOnly: boolean;
  run: (c: Ctx, a: any) => Promise<string>;
}

const TOOLS: Tool[] = [
  {
    name: "get_family", title: "בני המשפחה", readOnly: true,
    description: "The family members (Hebrew first names, parent or child) and who the signed-in user is. Use the exact names in other tools.",
    inputSchema: { type: "object", properties: {}, additionalProperties: false },
    run: async (c) => {
      const ms = await members(c);
      const roleHe = (r: string) => (r === "child" ? "ילד/ה" : "הורה");
      return `בני המשפחה: ${ms.map((m) => `${m.name} (${roleHe(m.role)})`).join(", ") || "עוד לא הוגדרו"}\nהמשתמש המחובר: ${c.props.name} (${c.props.role})`;
    },
  },
  {
    name: "get_schedule", title: "הלוז", readOnly: true,
    description: "Who is where, rides (bringing / picking up, and who drives or that nobody does yet), holidays and clashes, for up to 7 days from today (Israel time). Optionally only one person.",
    inputSchema: {
      type: "object",
      properties: {
        days: { type: "integer", minimum: 1, maximum: 7, description: "How many days from the start date (default 2: today and tomorrow)" },
        from: { type: "string", description: "Start date YYYY-MM-DD (default today, Israel time)" },
        person: { type: "string", description: "Only this family member (exact first name)" },
      },
      additionalProperties: false,
    },
    run: async (c, a) => {
      const doc = await c.store.get("config/week");
      if (!doc) return "לוח השבוע עוד לא פורסם. פותחים את האפליקציה בטלפון של הורה, והוא יתפרסם תוך דקות.";
      const all = (doc.data.days as any[]) || [];
      const from = a.from ? epochDay(parseDate(a.from)) : epochDay(parseDate(todayIso()));
      const n = Math.min(7, Math.max(1, Number(a.days) || 2));
      // A child sees only their own day, as in the app.
      const person = c.props.role === "child" ? c.props.name : str(a.person).trim();
      const days = all.filter((d) => num(d.day) >= from).slice(0, n);
      const updated = num(doc.data.updatedAt);
      if (!days.length) return `אין מידע לתאריכים האלה. הלוח שפורסם מכסה עד ${all.length ? str(all[all.length - 1].date) : "-"} (עודכן ${showTime(updated)}).`;
      const lines: string[] = [];
      for (const d of days) {
        const date = str(d.date);
        lines.push(`\nיום ${DAYS[num(d.weekday)] || ""} ${date.slice(8, 10)}.${date.slice(5, 7)} (${date})` +
          ((d.holidays as Json[])?.length ? ` · חופשה: ${(d.holidays as Json[]).join(", ")}` : ""));
        const people = ((d.people as any[]) || []).filter((p) => !person || same(str(p.name), person));
        for (const p of people) {
          const slots = ((p.slots as any[]) || []).map((s) => `${hm(num(s.start))}-${hm(num(s.end))} ${str(s.title)}${str(s.place) ? ` (${str(s.place)})` : ""}`);
          lines.push(`• ${str(p.name)}: ${slots.length ? slots.join("; ") : "אין כלום"}`);
        }
        const rides = ((d.rides as any[]) || []).filter((r) => !person || whoList(str(r.who)).some((w) => same(w, person)) || same(str(r.driver), person));
        if (rides.length) {
          lines.push("הסעות:");
          for (const r of rides) {
            const drv = str(r.driver);
            const driver = !drv ? "⚠ אין עדיין נהג" : drv === ALONE ? "הולכים לבד" : drv === NONE ? "בלי הסעה" : `נהג: ${drv}`;
            lines.push(`  ${hm(num(r.time))} ${r.pickup ? "איסוף" : "הבאה"} של ${str(r.who)} · ${str(r.title)}${str(r.place) ? ` (${str(r.place)})` : ""} · ${driver}`);
          }
        }
        for (const x of (d.clashes as Json[]) || []) if (!person) lines.push(`⚠ ${str(x)}`);
      }
      lines.push(`\n(עודכן ${showTime(updated)})`);
      return lines.join("\n").trim();
    },
  },
  {
    name: "list_tasks", title: "משימות", readOnly: true,
    description: "Open tasks from the family chat (who it is for, who took it, due time), newest first. Each has an id for complete_task.",
    inputSchema: {
      type: "object",
      properties: { include_done: { type: "boolean", description: "Also tasks already done (default false)" } },
      additionalProperties: false,
    },
    run: async (c, a) => {
      const docs = await c.store.newest("chat", "at", 200);
      const tasks = docs.filter((d) => str(d.data.kind) === "task" && (a.include_done || !str(d.data.doneBy)));
      if (!tasks.length) return a.include_done ? "אין משימות." : "אין משימות פתוחות.";
      return tasks.map((d) => {
        const to = ((d.data.to as Json[]) || []).map(str);
        const parts = [
          `[${d.id}] ${str(d.data.text)}`,
          to.length ? `ל: ${to.join(", ")}` : "פתוחה, מי שלוקח ראשון",
          str(d.data.claimedBy) ? `אצל: ${str(d.data.claimedBy)}` : "",
          num(d.data.dueAt) > 0 ? `עד: ${showTime(num(d.data.dueAt))}` : "",
          str(d.data.doneBy) ? `✓ בוצע ע"י ${str(d.data.doneBy)}` : "",
          str(d.data.place) ? `מיקום: ${str(d.data.place)}` : "",
          str(d.data.notes) ? `הערות: ${str(d.data.notes)}` : "",
          `מאת: ${str(d.data.from)}`,
        ];
        return "- " + parts.filter(Boolean).join(" · ");
      }).join("\n");
    },
  },
  {
    name: "add_task", title: "הוספת משימה", readOnly: false,
    description: "Add a task to the family chat. Assignees get a notification; with no assignees it is open to whoever takes it first. Confirm the wording with the user first.",
    inputSchema: {
      type: "object",
      properties: {
        text: { type: "string", description: "What to do, in Hebrew, short" },
        assignees: { type: "array", items: { type: "string" }, description: "Exact first names (from get_family); empty = whoever takes it" },
        due: { type: "string", description: "Optional deadline, Israel time: YYYY-MM-DD HH:MM" },
        place: { type: "string", description: "Optional address or place name; the app shows a navigate button" },
        notes: { type: "string", description: "Optional longer details, links (Zoom, sites). Shown when the task is opened; keep the title in text short" },
      },
      required: ["text"],
      additionalProperties: false,
    },
    run: async (c, a) => {
      const text = str(a.text).trim().slice(0, 1000);
      if (!text) throw new UserError("חסר תוכן למשימה");
      const to = await resolveNames(c, Array.isArray(a.assignees) ? a.assignees.map(String) : []);
      let dueAt = 0;
      if (a.due) {
        const m = /^(\d{4}-\d{2}-\d{2})[ T](\d{1,2}:\d{2})$/.exec(str(a.due).trim());
        if (!m) throw new UserError(`זמן יעד לא תקין: "${a.due}" (צריך YYYY-MM-DD HH:MM)`);
        const d = parseDate(m[1]); const t = parseHm(m[2]);
        dueAt = localToEpoch(d.y, d.m, d.d, Math.floor(t / 60), t % 60);
      }
      const id = newId();
      await c.store.create("chat", id, {
        text, from: c.props.name, at: Date.now(), kind: "task", to, acks: {}, claimedBy: "", doneBy: "", dueAt,
        fromUid: c.props.uid, via: "agent",
        ...(str(a.place).trim() ? { place: str(a.place).trim().slice(0, 200) } : {}),
        ...(str(a.notes).trim() ? { notes: str(a.notes).trim().slice(0, 1500) } : {}),
      });
      c.wait(push(c, id));
      return `✓ נוספה משימה: "${text}"${to.length ? ` ל${to.join(", ")}` : " (פתוחה לכולם)"}${dueAt ? ` עד ${showTime(dueAt)}` : ""}. מזהה: ${id}`;
    },
  },
  {
    name: "complete_task", title: "סימון משימה כבוצעה", readOnly: false,
    description: "Mark a task as done (by the signed-in user). Use the id from list_tasks.",
    inputSchema: {
      type: "object",
      properties: { task_id: { type: "string", description: "The id from list_tasks" } },
      required: ["task_id"],
      additionalProperties: false,
    },
    run: async (c, a) => {
      const id = str(a.task_id).replace(/[^A-Za-z0-9]/g, "");
      const d = id ? await c.store.get(`chat/${id}`) : null;
      if (!d || str(d.data.kind) !== "task") throw new UserError("לא מצאתי משימה כזו. בודקים את המזהה ב-list_tasks.");
      if (str(d.data.doneBy)) return `המשימה כבר סומנה כבוצעה ע"י ${str(d.data.doneBy)}.`;
      await c.store.patch(`chat/${id}`, { doneBy: c.props.name });
      return `✓ "${str(d.data.text)}" סומנה כבוצעה.`;
    },
  },
  {
    name: "send_message", title: "הודעה לצ'אט המשפחתי", readOnly: false,
    description: "Send a message to the family chat in the signed-in user's name (marked as written by an AI agent). Every phone gets a notification. Confirm the wording with the user first.",
    inputSchema: {
      type: "object",
      properties: { text: { type: "string", description: "The message, in Hebrew" } },
      required: ["text"],
      additionalProperties: false,
    },
    run: async (c, a) => {
      const text = str(a.text).trim().slice(0, 1000);
      if (!text) throw new UserError("ההודעה ריקה");
      const id = newId();
      await c.store.create("chat", id, {
        text, from: c.props.name, at: Date.now(), kind: "msg", to: [], acks: {}, claimedBy: "", doneBy: "", dueAt: 0,
        fromUid: c.props.uid, via: "agent",
      });
      c.wait(push(c, id));
      return `✓ נשלח לצ'אט: "${text}"`;
    },
  },
  {
    name: "add_event", title: "הוספת אירוע ללוז", readOnly: false,
    description: "Add a one-time event to the family schedule (a party, a doctor, a school trip, a game). Parents only. If a child takes part, the ride is left open and a parent assigns a driver in the app; an event of parents only (work, a workout) needs no ride. Confirm the details with the user first.",
    inputSchema: {
      type: "object",
      properties: {
        title: { type: "string", description: "Event name, in Hebrew" },
        date: { type: "string", description: "YYYY-MM-DD" },
        start: { type: "string", description: "HH:MM, Israel time" },
        end: { type: "string", description: "HH:MM (default: an hour after start)" },
        who: { type: "array", items: { type: "string" }, description: `Exact first names, or ["${EVERYONE}"]` },
        place: { type: "string", description: "Place name (optional)" },
        note: { type: "string", description: "What to bring, details (optional)" },
      },
      required: ["title", "date", "start", "who"],
      additionalProperties: false,
    },
    run: async (c, a) => {
      if (!canEdit(c.props.role)) throw new UserError("רק הורה יכול להוסיף אירועים ללוז.");
      const title = str(a.title).trim().slice(0, 80);
      if (!title) throw new UserError("חסר שם לאירוע");
      const d = parseDate(a.date);
      const start = parseHm(a.start);
      const end = a.end ? parseHm(a.end) : Math.min(start + 60, 23 * 60 + 59);
      if (end <= start) throw new UserError("שעת הסיום צריכה להיות אחרי שעת ההתחלה");
      const names = await resolveNames(c, Array.isArray(a.who) ? a.who.map(String) : [String(a.who || "")].filter(Boolean));
      if (!names.length) throw new UserError("למי האירוע? צריך לפחות שם אחד");
      const who = names.includes(EVERYONE) ? EVERYONE : names.join(", ");
      const noRide = await parentsOnly(c, names);
      const leg = noRide ? "none" : "";
      const day = epochDay(d);
      const now = Date.now();
      // A one-time event is a "flexible" activity with one session, as the app makes it; the same name for the
      // same people reuses the activity, so it shows as one recurring kind of thing.
      const acts = await c.store.list("activities");
      const match = acts.find((x: Doc) => !x.data.deleted && num(x.data.kind) === 1 && same(str(x.data.name), title) && same(str(x.data.who), who));
      const actKey = match?.id || crypto.randomUUID();
      if (!match) {
        await c.store.create("activities", actKey, {
          name: title, who, kind: 1, weekday: new Date(day * 86400000).getUTCDay(), startMin: start, endMin: end,
          place: str(a.place).trim(), defDrop: leg, defPickup: leg, walk: false, note: "", owner: "", updatedAt: now, deleted: false,
        });
      }
      await c.store.create("sessions", crypto.randomUUID(), {
        activityKey: actKey, date: day, startMin: start, endMin: end, dropoff: leg, pickup: leg,
        note: str(a.note).trim().slice(0, 300), cancelled: false, updatedAt: now, deleted: false,
      });
      return `✓ נוסף ללוז: ${title} · ${who} · ${a.date} ${hm(start)}-${hm(end)}${str(a.place) ? ` · ${str(a.place)}` : ""}.${noRide ? " בלי הסעה." : " מי מסיע עוד לא נקבע: משבצים באפליקציה."}`;
    },
  },
  {
    name: "add_weekly", title: "הוספת פעילות קבועה שבועית", readOnly: false,
    description: "Add a weekly recurring activity to the family schedule (a class, a regular workday at the office, a weekly workout). Parents only. An activity of parents only needs no ride; if a child takes part, the ride is left open for a parent to assign in the app. Confirm the details with the user first.",
    inputSchema: {
      type: "object",
      properties: {
        title: { type: "string", description: "Activity name, in Hebrew" },
        weekday: { type: "integer", minimum: 0, maximum: 6, description: "Day of the week: Sunday = 0 … Saturday = 6" },
        start: { type: "string", description: "HH:MM, Israel time" },
        end: { type: "string", description: "HH:MM (default: an hour after start)" },
        who: { type: "array", items: { type: "string" }, description: `Exact first names, or ["${EVERYONE}"]` },
        place: { type: "string", description: "Place name (optional)" },
      },
      required: ["title", "weekday", "start", "who"],
      additionalProperties: false,
    },
    run: async (c, a) => {
      if (!canEdit(c.props.role)) throw new UserError("רק הורה יכול להוסיף פעילויות ללוז.");
      const title = str(a.title).trim().slice(0, 80);
      if (!title) throw new UserError("חסר שם לפעילות");
      const wd = num(a.weekday);
      if (!Number.isInteger(wd) || wd < 0 || wd > 6) throw new UserError("היום בשבוע צריך להיות 0 (ראשון) עד 6 (שבת)");
      const start = parseHm(a.start);
      const end = a.end ? parseHm(a.end) : Math.min(start + 60, 23 * 60 + 59);
      if (end <= start) throw new UserError("שעת הסיום צריכה להיות אחרי שעת ההתחלה");
      const names = await resolveNames(c, Array.isArray(a.who) ? a.who.map(String) : [String(a.who || "")].filter(Boolean));
      if (!names.length) throw new UserError("למי הפעילות? צריך לפחות שם אחד");
      const who = names.includes(EVERYONE) ? EVERYONE : names.join(", ");
      const acts = await c.store.list("activities");
      if (acts.some((x: Doc) => !x.data.deleted && num(x.data.kind) === 0 && num(x.data.weekday) === wd && same(str(x.data.name), title) && same(str(x.data.who), who))) {
        throw new UserError(`כבר יש ${title} ל${who} ביום ${DAYS[wd]}`);
      }
      const noRide = await parentsOnly(c, names);
      const leg = noRide ? "none" : "";
      await c.store.create("activities", crypto.randomUUID(), {
        name: title, who, kind: 0, weekday: wd, startMin: start, endMin: end, place: str(a.place).trim(),
        defDrop: leg, defPickup: leg, walk: false, note: "", owner: "", updatedAt: Date.now(), deleted: false,
      });
      return `✓ נוספה פעילות קבועה: ${title} · ${who} · כל יום ${DAYS[wd]} ${hm(start)}-${hm(end)}${str(a.place) ? ` · ${str(a.place)}` : ""}.${noRide ? " בלי הסעה." : " מי מסיע עוד לא נקבע: משבצים באפליקציה."}`;
    },
  },
  {
    name: "list_vouchers", title: "שוברים", readOnly: true,
    description: "Vouchers and gift cards the family has not used up: store, balance, expiry. The codes themselves stay in the app.",
    inputSchema: {
      type: "object",
      properties: { store: { type: "string", description: "Only this store (part of the name)" } },
      additionalProperties: false,
    },
    run: async (c, a) => {
      // A parent sees every voucher; anyone else only their own and the ones a parent shared with them
      // (the security rules refuse a child's query for the whole list).
      let docs;
      if (canEdit(c.props.role)) docs = await c.store.list("coupons");
      else {
        const lists = await Promise.all([
          c.store.where("coupons", "ownerUid", "EQUAL", c.props.uid),
          c.store.where("coupons", "viewers", "ARRAY_CONTAINS", c.props.uid),
          c.store.where("coupons", "viewers", "ARRAY_CONTAINS", "*"),
        ]);
        const seen = new Set<string>();
        docs = lists.flat().filter((d) => !seen.has(d.id) && !!seen.add(d.id));
      }
      const q = str(a.store).trim().toLowerCase();
      const now = Date.now();
      const open = docs.filter((d) => !d.data.deleted && !d.data.used)
        .filter((d) => d.data.remaining == null || num(d.data.remaining) > 0)
        .filter((d) => !q || str(d.data.store).toLowerCase().includes(q))
        .sort((x, y) => (num(x.data.expiry) || 9e15) - (num(y.data.expiry) || 9e15));
      if (!open.length) return q ? "אין שוברים פתוחים לחנות הזו." : "אין שוברים פתוחים.";
      return open.map((d) => {
        const exp = num(d.data.expiry);
        const rem = d.data.remaining == null ? "" : `יתרה ${num(d.data.remaining)} ₪${d.data.initialAmount != null ? ` מתוך ${num(d.data.initialAmount)}` : ""}`;
        const when = exp ? `${exp < now ? "⚠ פג תוקף" : "בתוקף עד"} ${showTime(exp).slice(0, 5)}.${zoneParts(exp).y}` : "";
        return "- " + [str(d.data.store) || "שובר", rem, when].filter(Boolean).join(" · ");
      }).join("\n") + "\n(הקודים נמצאים באפליקציה, בלשונית שוברים)";
    },
  },
  {
    name: "list_deliveries", title: "משלוחים", readOnly: true,
    description: "Deliveries waiting to be picked up: carrier, pickup point, deadline. The pickup codes stay in the app.",
    inputSchema: { type: "object", properties: {}, additionalProperties: false },
    run: async (c) => {
      const docs = await c.store.list("deliveries");
      const now = Date.now();
      const open = docs.filter((d) => !d.data.deleted && !d.data.collected)
        .sort((x, y) => (num(x.data.deadline) || 9e15) - (num(y.data.deadline) || 9e15));
      if (!open.length) return "אין משלוחים שמחכים לאיסוף.";
      return open.map((d) => {
        const dl = num(d.data.deadline);
        return "- " + [str(d.data.carrier) || "משלוח", str(d.data.pickupPoint) ? `איסוף: ${str(d.data.pickupPoint)}` : "",
          dl ? `${dl < now ? "⚠ עבר המועד" : "עד"} ${showTime(dl).slice(0, 5)}` : ""].filter(Boolean).join(" · ");
      }).join("\n") + "\n(קודי האיסוף נמצאים באפליקציה, בלשונית משלוחים)";
    },
  },
];

const toolList = () => TOOLS.map((t) => ({
  name: t.name, title: t.title, description: t.description, inputSchema: t.inputSchema,
  annotations: { title: t.title, readOnlyHint: t.readOnly, destructiveHint: false, idempotentHint: t.readOnly, openWorldHint: false },
}));

// ---------- JSON-RPC ----------

type Rpc = { jsonrpc: "2.0"; id?: string | number | null; method?: string; params?: any };

async function answer(m: Rpc, env: Env, props: Props, ctx: ExecutionContext): Promise<any | null> {
  const isRequest = m.id !== undefined && m.id !== null && typeof m.method === "string";
  if (!isRequest) return null; // a notification or a response: nothing to answer
  const ok = (result: any) => ({ jsonrpc: "2.0", id: m.id, result });
  const err = (code: number, message: string) => ({ jsonrpc: "2.0", id: m.id, error: { code, message } });
  switch (m.method) {
    case "initialize": {
      const asked = String(m.params?.protocolVersion || "");
      return ok({
        protocolVersion: PROTOCOLS.includes(asked) ? asked : PROTOCOLS[0],
        capabilities: { tools: { listChanged: false } },
        serverInfo: { name: "family-hub", title: "משפחה", version: "1.0.0" },
        instructions: INSTRUCTIONS,
      });
    }
    case "ping":
      return ok({});
    case "tools/list":
      return ok({ tools: toolList() });
    case "tools/call": {
      const tool = TOOLS.find((t) => t.name === m.params?.name);
      if (!tool) return err(-32602, `Unknown tool: ${m.params?.name}`);
      try {
        const idToken = await firebaseIdToken(env, props.rt);
        const c: Ctx = { env, props, store: new Store(env, idToken, props.fam), wait: (p) => ctx.waitUntil(p.catch(() => {})) };
        const text = await tool.run(c, m.params?.arguments || {});
        return ok({ content: [{ type: "text", text }] });
      } catch (e) {
        const text = e instanceof UserError ? e.message : `שגיאה: ${(e as Error)?.message || e}`;
        return ok({ content: [{ type: "text", text }], isError: true });
      }
    }
    case "resources/list":
      return ok({ resources: [] });
    case "prompts/list":
      return ok({ prompts: [] });
    default:
      return err(-32601, `Method not found: ${m.method}`);
  }
}

export async function handleMcp(request: Request, env: Env, ctx: ExecutionContext & { props: Props }): Promise<Response> {
  if (request.method !== "POST") {
    return new Response("Method Not Allowed", { status: 405, headers: { Allow: "POST" } });
  }
  let body: any;
  try { body = await request.json(); } catch {
    return Response.json({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "Parse error" } }, { status: 400 });
  }
  const props = ctx.props;
  if (Array.isArray(body)) {
    const out = (await Promise.all(body.map((m) => answer(m, env, props, ctx)))).filter(Boolean);
    return out.length ? Response.json(out) : new Response(null, { status: 202 });
  }
  const one = await answer(body, env, props, ctx);
  return one ? Response.json(one) : new Response(null, { status: 202 });
}
