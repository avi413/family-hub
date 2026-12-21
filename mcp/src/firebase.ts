// Google sign-in, Firebase identity and Firestore over REST, as the signed-in family member. Every read and write
// goes through the family's Firestore security rules with that member's own ID token: the connector holds no admin
// credential and can do nothing the member can't do in the app.

import type { OAuthHelpers } from "@cloudflare/workers-oauth-provider";

export interface Env {
  OAUTH_KV: KVNamespace;
  OAUTH_PROVIDER: OAuthHelpers;
  GOOGLE_CLIENT_ID: string;
  GOOGLE_CLIENT_SECRET: string;
  FIREBASE_API_KEY: string;
  FIREBASE_PROJECT_ID: string;
}

/** What a grant carries (encrypted by the OAuth library; the API handler gets it as ctx.props). */
export interface Props {
  uid: string;
  fam: string;
  role: string;
  name: string;
  email: string;
  /** Firebase refresh token: turned into a fresh ID token on every call. */
  rt: string;
}

export class UserError extends Error {}

async function json(r: Response): Promise<any> {
  const t = await r.text();
  try { return JSON.parse(t); } catch { return { raw: t.slice(0, 300) }; }
}

/** Google's code → access token (PKCE). */
export async function googleExchange(env: Env, code: string, verifier: string, redirectUri: string): Promise<string> {
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      code, code_verifier: verifier, redirect_uri: redirectUri, grant_type: "authorization_code",
      client_id: env.GOOGLE_CLIENT_ID, client_secret: env.GOOGLE_CLIENT_SECRET,
    }),
  });
  const j = await json(r);
  if (!r.ok || !j.access_token) throw new UserError("ההתחברות לגוגל נכשלה: " + (j.error_description || j.error || r.status));
  return j.access_token as string;
}

export interface FirebaseUser { idToken: string; refreshToken: string; uid: string; email: string; name: string }

/** The same Firebase user the app signs in as (Google provider), from Google's access token. */
export async function firebaseSignIn(env: Env, googleAccessToken: string, requestUri: string): Promise<FirebaseUser> {
  const r = await fetch(`https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=${env.FIREBASE_API_KEY}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      postBody: `access_token=${encodeURIComponent(googleAccessToken)}&providerId=google.com`,
      requestUri, returnSecureToken: true, returnIdpCredential: false,
    }),
  });
  const j = await json(r);
  if (!r.ok || !j.idToken) {
    const m = String(j?.error?.message || j.raw || r.status);
    if (/API_KEY|blocked|referer|android/i.test(m)) {
      throw new UserError("מפתח ה-Firebase לא מאפשר התחברות מהשרת. צריך מפתח של אפליקציית Web (ראו ההוראות). פרטים: " + m);
    }
    throw new UserError("ההתחברות ל-Firebase נכשלה: " + m);
  }
  return { idToken: j.idToken, refreshToken: j.refreshToken, uid: j.localId, email: j.email || "", name: j.displayName || j.fullName || "" };
}

/** A fresh Firebase ID token (valid for an hour) from the grant's refresh token. */
export async function firebaseIdToken(env: Env, refreshToken: string): Promise<string> {
  const r = await fetch(`https://securetoken.googleapis.com/v1/token?key=${env.FIREBASE_API_KEY}`, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "refresh_token", refresh_token: refreshToken }),
  });
  const j = await json(r);
  if (!r.ok || !j.id_token) throw new UserError("החיבור למשפחה פג. מתחברים מחדש למחבר בהגדרות של קלוד.");
  return j.id_token as string;
}

// ---- Firestore values ----

export type Json = null | boolean | number | string | Json[] | { [k: string]: Json };

export function decode(v: any): Json {
  if (!v || typeof v !== "object") return null;
  if ("stringValue" in v) return v.stringValue;
  if ("integerValue" in v) return Number(v.integerValue);
  if ("doubleValue" in v) return Number(v.doubleValue);
  if ("booleanValue" in v) return !!v.booleanValue;
  if ("timestampValue" in v) return Date.parse(v.timestampValue);
  if ("arrayValue" in v) return (v.arrayValue.values || []).map(decode);
  if ("mapValue" in v) return decodeFields(v.mapValue.fields || {});
  return null;
}

export function decodeFields(fields: Record<string, any>): Record<string, Json> {
  const o: Record<string, Json> = {};
  for (const k of Object.keys(fields || {})) o[k] = decode(fields[k]);
  return o;
}

export function encode(v: Json): any {
  if (v === null || v === undefined) return { nullValue: null };
  if (typeof v === "boolean") return { booleanValue: v };
  if (typeof v === "number") return Number.isInteger(v) ? { integerValue: String(v) } : { doubleValue: v };
  if (typeof v === "string") return { stringValue: v };
  if (Array.isArray(v)) return { arrayValue: { values: v.map(encode) } };
  return { mapValue: { fields: encodeFields(v) } };
}

export function encodeFields(o: { [k: string]: Json }): Record<string, any> {
  const f: Record<string, any> = {};
  for (const k of Object.keys(o)) f[k] = encode(o[k]);
  return f;
}

export interface Doc { id: string; data: Record<string, Json> }

const toDoc = (d: any): Doc => ({ id: String(d.name).split("/").pop()!, data: decodeFields(d.fields || {}) });

/** Firestore of one family, as one member (their ID token; the security rules decide). */
export class Store {
  private base: string;
  constructor(env: Env, private idToken: string, readonly fam: string) {
    this.base = `https://firestore.googleapis.com/v1/projects/${env.FIREBASE_PROJECT_ID}/databases/(default)/documents/families/${fam}`;
  }

  private async call(url: string, init: RequestInit = {}): Promise<any> {
    const r = await fetch(url, { ...init, headers: { Authorization: `Bearer ${this.idToken}`, "Content-Type": "application/json", ...(init.headers || {}) } });
    const j = await json(r);
    if (r.status === 404) return null;
    if (r.status === 403) throw new UserError("אין הרשאה לפעולה הזו בתפקיד שלך במשפחה.");
    if (!r.ok) throw new UserError(`שגיאה מהשרת (${r.status}): ${j?.error?.message || j.raw || ""}`);
    return j;
  }

  async get(path: string): Promise<Doc | null> {
    const j = await this.call(`${this.base}/${path}`);
    return j ? toDoc(j) : null;
  }

  async list(col: string, max = 600): Promise<Doc[]> {
    const out: Doc[] = [];
    let token = "";
    do {
      const j = await this.call(`${this.base}/${col}?pageSize=300${token ? `&pageToken=${encodeURIComponent(token)}` : ""}`);
      for (const d of j?.documents || []) out.push(toDoc(d));
      token = j?.nextPageToken || "";
    } while (token && out.length < max);
    return out;
  }

  /** Documents of a collection where one field equals a value, or an array field contains it. */
  async where(col: string, field: string, op: "EQUAL" | "ARRAY_CONTAINS", value: string): Promise<Doc[]> {
    const j = await this.call(`${this.base}:runQuery`, {
      method: "POST",
      body: JSON.stringify({ structuredQuery: { from: [{ collectionId: col }], where: { fieldFilter: { field: { fieldPath: field }, op, value: { stringValue: value } } } } }),
    });
    return (Array.isArray(j) ? j : []).filter((x: any) => x.document).map((x: any) => toDoc(x.document));
  }

  /** The newest [limit] documents of a collection by a numeric field (single-field index, no composite needed). */
  async newest(col: string, field: string, limit: number): Promise<Doc[]> {
    const j = await this.call(`${this.base}:runQuery`, {
      method: "POST",
      body: JSON.stringify({ structuredQuery: { from: [{ collectionId: col }], orderBy: [{ field: { fieldPath: field }, direction: "DESCENDING" }], limit } }),
    });
    return (Array.isArray(j) ? j : []).filter((x: any) => x.document).map((x: any) => toDoc(x.document));
  }

  async create(col: string, id: string, data: { [k: string]: Json }): Promise<void> {
    await this.call(`${this.base}/${col}?documentId=${encodeURIComponent(id)}`, { method: "POST", body: JSON.stringify({ fields: encodeFields(data) }) });
  }

  async patch(path: string, data: { [k: string]: Json }): Promise<void> {
    const mask = Object.keys(data).map((k) => `updateMask.fieldPaths=${encodeURIComponent(k)}`).join("&");
    await this.call(`${this.base}/${path}?${mask}&currentDocument.exists=true`, { method: "PATCH", body: JSON.stringify({ fields: encodeFields(data) }) });
  }
}

/** A Firestore-style random id (20 characters). */
export function newId(n = 20): string {
  const a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
  const b = crypto.getRandomValues(new Uint8Array(n));
  return Array.from(b, (x) => a[x % a.length]).join("");
}
