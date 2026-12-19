// The family's MCP connector on Cloudflare Workers. Claude (and Claude Duet, or another agent that speaks MCP) adds it
// by URL; signing in is OAuth: our consent page asks for the family code, then the person signs in with Google, and
// the connector acts as that Firebase user. Their role and the Firestore rules decide what they can do.

import { OAuthProvider, AuthorizationError, CimdFetchError, authorizationErrorRedirect } from "@cloudflare/workers-oauth-provider";
import type { ConsentDescription } from "@cloudflare/workers-oauth-provider";
import { Env, Props, Store, UserError, googleExchange, firebaseSignIn } from "./firebase";
import { handleMcp } from "./mcp";

const esc = (v: string) => String(v).replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);

const STYLE = `body{font-family:system-ui,-apple-system,"Segoe UI",Arial,sans-serif;max-width:520px;margin:32px auto;padding:0 18px;color:#1d1d1f;line-height:1.55}
h1{font-size:22px}.card{border:1px solid #ddd;border-radius:14px;padding:16px;margin:14px 0}.muted{color:#666;font-size:14px}
input[type=text]{width:100%;box-sizing:border-box;font-size:18px;padding:10px;border:1px solid #bbb;border-radius:10px;letter-spacing:2px;text-transform:uppercase}
button{font-size:16px;padding:10px 18px;border-radius:10px;border:0;cursor:pointer}.go{background:#1a73e8;color:#fff}.no{background:#eee}
.warn{color:#b3261e}ul{padding-inline-start:20px}`;

function page(title: string, body: string, status = 200, headers?: Headers): Response {
  const h = headers || new Headers();
  h.set("Content-Type", "text/html; charset=utf-8");
  return new Response(`<!doctype html><html lang="he" dir="rtl"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${esc(title)}</title><style>${STYLE}</style><h1>${esc(title)}</h1>${body}</html>`, { status, headers: h });
}

function consentHtml(d: ConsentDescription, handle: string): string {
  const who = d.clientDomain ? `<strong>${esc(d.clientName)}</strong> (${esc(d.clientDomain)})` : `<strong>${esc(d.clientName)}</strong>`;
  return `<p>${who} מבקש להתחבר לאפליקציה המשפחתית בשמך.</p>
<div class="card"><strong>מה הוא יוכל לעשות</strong><ul>
<li>לקרוא את הלוז, ההסעות, המשימות, השוברים והמשלוחים</li>
<li>להוסיף משימות, אירועים והודעות לצ'אט (מסומנות ״דרך סוכן AI״)</li>
<li>רק מה שהתפקיד שלך במשפחה מאפשר</li></ul>
<span class="muted">מיקומים, מצב חירום, קודים של שוברים ומשלוחים וכתובת הבית לא נחשפים.</span></div>
<p class="muted">הגישה תישלח אל <strong>${esc(d.redirectHost)}</strong>.</p>
${d.redirectIsLoopback ? `<p class="warn">הגישה נשלחת לאפליקציה במחשב הזה. ממשיכים רק אם התחלת את החיבור עכשיו.</p>` : ""}
<form method="post">
<input type="hidden" name="handle" value="${esc(handle)}">
<label>קוד המשפחה <span class="muted">(באפליקציה: הגדרות ← חיבור לקלוד)</span><br>
<input type="text" name="family" required minlength="4" maxlength="24" pattern="[A-Za-z0-9]{4,24}" autocomplete="off" autocapitalize="characters"></label>
<p><button class="go" name="decision" value="approve">המשך עם חשבון גוגל</button> <button class="no" name="decision" value="deny" formnovalidate>ביטול</button></p>
</form><p class="muted">הקוד לבד לא נותן גישה: צריך גם להיכנס עם חשבון הגוגל שלך, שמחובר למשפחה באפליקציה.</p>`;
}

function b64url(bytes: Uint8Array): string {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function s256(v: string): Promise<string> {
  return b64url(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(v))));
}

/** GET /authorize: our consent page (with the family code). */
async function showConsent(request: Request, env: Env): Promise<Response> {
  const oauth = env.OAUTH_PROVIDER;
  const req = await oauth.parseAuthRequest(request);
  const details = await oauth.describeConsent(req);
  const consent = await oauth.beginConsent(req);
  return page("חיבור לאפליקציה המשפחתית", consentHtml(details, consent.handle), 200, consent.headers);
}

/** POST /authorize: approved → Google sign-in (the family code travels in the server-side state, never to Google). */
async function approve(request: Request, env: Env): Promise<Response> {
  const oauth = env.OAUTH_PROVIDER;
  const form = await request.formData();
  const handle = String(form.get("handle") || "");
  if (form.get("decision") !== "approve") {
    const denied = await oauth.denyConsent(request, handle);
    denied.headers.set("Location", denied.redirectTo);
    return new Response(null, { status: 302, headers: denied.headers });
  }
  const fam = String(form.get("family") || "").replace(/[^A-Za-z0-9]/g, "").toUpperCase();
  if (fam.length < 4 || fam.length > 24) {
    return page("קוד משפחה לא תקין", `<p>חוזרים אחורה ומדביקים את הקוד מהאפליקציה: הגדרות ← חיבור לקלוד.</p>`, 400);
  }
  if (!env.GOOGLE_CLIENT_ID || !env.GOOGLE_CLIENT_SECRET) {
    return page("המחבר עוד לא הוגדר", `<p>חסרים פרטי ההתחברות לגוגל (GOOGLE_CLIENT_ID ו-GOOGLE_CLIENT_SECRET). מנהל המשפחה מוסיף אותם לפי ההוראות.</p>`, 500);
  }
  const approved = await oauth.approveConsent(request, handle);
  const verifier = b64url(crypto.getRandomValues(new Uint8Array(32)));
  const { state, headers } = await oauth.beginUpstream(approved.request, { data: { verifier, fam }, headers: approved.headers });
  const origin = new URL(request.url).origin;
  const g = new URL("https://accounts.google.com/o/oauth2/v2/auth");
  g.search = new URLSearchParams({
    client_id: env.GOOGLE_CLIENT_ID, redirect_uri: `${origin}/callback`, response_type: "code", scope: "openid email profile",
    state, code_challenge: await s256(verifier), code_challenge_method: "S256", prompt: "select_account",
  }).toString();
  headers.set("Location", g.toString());
  return new Response(null, { status: 302, headers });
}

/** GET /callback: Google → Firebase user → member of the family? → finish the authorization for the agent. */
async function callback(request: Request, env: Env): Promise<Response> {
  const oauth = env.OAUTH_PROVIDER;
  const { request: original, data, headers } = await oauth.finishUpstream<{ verifier: string; fam: string }>(request);
  const q = new URL(request.url).searchParams;
  const code = q.get("code");
  if (q.get("error") || !code) {
    headers.set("Location", authorizationErrorRedirect(original, "access_denied"));
    return new Response(null, { status: 302, headers });
  }
  const origin = new URL(request.url).origin;
  const googleToken = await googleExchange(env, code, data.verifier, `${origin}/callback`);
  const user = await firebaseSignIn(env, googleToken, origin);
  const store = new Store(env, user.idToken, data.fam);
  let role = "";
  let name = "";
  try {
    const access = await store.get(`access/${user.uid}`);
    if (access) {
      role = String(access.data.role || "");
      name = String(access.data.name || "");
    } else {
      // The old shared-code mode (no personal access documents): anyone with the code is family, as in the app.
      const members = await store.list("members", 5);
      if (!members.length) throw new UserError("not found");
      role = "parent";
    }
  } catch {
    throw new UserError(`החשבון ${user.email || ""} לא מחובר למשפחה עם הקוד ${data.fam}. בודקים את הקוד, ושנכנסת עם אותו חשבון גוגל שמחובר לאפליקציה.`);
  }
  if (!role) throw new UserError("לחשבון הזה אין תפקיד במשפחה. המנהל מזמין אותו מהאפליקציה.");
  const props: Props = { uid: user.uid, fam: data.fam, role, name: name || user.name || user.email, email: user.email, rt: user.refreshToken };
  const { redirectTo } = await oauth.completeAuthorization({
    request: original, userId: user.uid, metadata: { label: user.email, fam: data.fam }, scope: original.scope, props,
  });
  headers.set("Location", redirectTo);
  return new Response(null, { status: 302, headers });
}

const landing = (origin: string) => page("המחבר של האפליקציה המשפחתית", `<p>זה מחבר MCP: דרכו קלוד, Claude Duet וסוכנים אחרים יכולים לקרוא את הלוז ולהוסיף משימות, אירועים והודעות, בשם בן משפחה מחובר.</p>
<div class="card"><strong>כתובת להוספה בקלוד:</strong><br><code dir="ltr">${esc(origin)}/mcp</code></div>
<p class="muted">בקלוד: הגדרות ← מחברים ← הוספת מחבר מותאם. אחר כך ״התחברות״, קוד המשפחה מהאפליקציה, וחשבון הגוגל שלך.</p>`);

const defaultHandler = {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    try {
      if (url.pathname === "/authorize" && request.method === "GET") return await showConsent(request, env);
      if (url.pathname === "/authorize" && request.method === "POST") return await approve(request, env);
      if (url.pathname === "/callback") return await callback(request, env);
      if (url.pathname === "/") return landing(url.origin);
      return new Response("Not found", { status: 404 });
    } catch (error) {
      if (error instanceof AuthorizationError && error.redirectTo) return Response.redirect(error.redirectTo, 302);
      if (error instanceof AuthorizationError) return page("החיבור לא הושלם", `<p>${esc(error.description)}</p><p class="muted">מתחילים שוב מהגדרות המחבר בקלוד.</p>`, 400);
      if (error instanceof CimdFetchError) return page("החיבור לא הושלם", `<p>לא הצלחנו לאמת את האפליקציה שמבקשת להתחבר.</p>`, 400);
      if (error instanceof UserError) return page("החיבור לא הושלם", `<p>${esc(error.message)}</p>`, 400);
      throw error;
    }
  },
};

const apiHandler = {
  fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    return handleMcp(request, env, ctx as ExecutionContext & { props: Props });
  },
};

// One provider per origin: the metadata names this Worker's own address (workers.dev or a custom domain).
const providers = new Map<string, OAuthProvider<Env>>();

export default {
  fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    const origin = new URL(request.url).origin;
    let p = providers.get(origin);
    if (!p) {
      p = new OAuthProvider<Env>({
        apiRoute: "/mcp",
        apiHandler,
        defaultHandler,
        authorizeEndpoint: "/authorize",
        tokenEndpoint: "/token",
        clientRegistrationEndpoint: "/register",
        scopesSupported: ["family", "offline_access"],
        requiredScopes: ["family"],
        resourceMetadata: { resource: `${origin}/mcp`, authorization_servers: [origin], bearer_methods_supported: ["header"], resource_name: "משפחה" },
        clientIdMetadataDocumentEnabled: true,
        accessTokenTTL: 3600,
        refreshTokenTTL: 180 * 86400,
      });
      providers.set(origin, p);
    }
    return p.fetch(request, env, ctx);
  },
};
