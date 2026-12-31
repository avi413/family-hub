# Family Hub (משפחה): context for Claude

A family Android app (Kotlin + Jetpack Compose, RTL Hebrew UI) that runs a household: vouchers and deliveries
read from SMS/shared messages, the family schedule (school, classes, kindergarten, rides, holidays), a family chat
with tasks, calling a family member, a home-screen widget, a full-screen board and a Google TV screen.
The owner is the family's admin. He is not a developer: he installs builds on the phones and reports what he sees.

## Working with the owner
- Reply in **Hebrew, short and plain**. Steps as short numbered lists. No English walls of text.
- Think like a product designer (UX first) and like production: generic, secure, store-ready.
- He tests on real devices and sends screenshots/photos. Ask for the exact message on screen when something fails.
- Never ask for or accept passwords, keys or codes in chat.
- Never publish Firestore rules or change Firebase/Google Cloud settings yourself; give him the file and the steps.
- The repo is **public**: never commit family names, the push-script URL, tokens or other personal data.

## Build, release, update
- Push to `main` → GitHub Actions (`.github/workflows/build.yml`) builds and publishes the release tag `latest`:
  - `family-hub.apk`: "full" flavor, reads SMS automatically.
  - `family-hub-lite.apk`: "lite" flavor, no SMS permissions (what the phones use; messages come by sharing/MacroDroid).
  - `family-hub-tv.apk`: build type `tv` of lite: R8-shrunk, not debuggable (27 MB instead of 50 MB). Needed for
    weak TV boxes (the family TV is a Xiaomi Mi Box 3, Android 9; the 50 MB debug APK failed to install there).
  - `version.txt` = GitHub run number = `versionCode`.
  - The same files are also published to the public repo `family-hub-releases` (APKs only, secret `RELEASES_TOKEN`:
    fine-grained token, Contents read/write on that repo only), so this code repo can be private.
  - Build minutes: while this repo is public every push to main builds. Once private (2,000 free minutes a month,
    ~7 per build), only a commit message containing `[build]` or "Run workflow" builds: add `[build]` to the last
    commit of a round of fixes, not to every commit. No workflow artifacts (they count against private storage).
- In-app updater (`Updater.kt`) downloads from `latest` of `family-hub-releases`, falling back to this repo's own
  `latest`; the TV build downloads `family-hub-tv.apk`.
  The TV checks every 6 hours and shows an update dialog (`TvUpdate` in `TvActivity.kt`).
- Check CI: `gh api "repos/avi413/family-hub/actions/runs?per_page=1"` (plain curl fails once the repo is private).
  Compiler errors appear as annotations: `.../check-runs/{job_id}/annotations` (the workflow greps `e: ` lines).
- Unit tests run in CI (`testFullDebugUnitTest`): `TaskInfoTest`, `TaskBoardTest`, `SmsParserTest`, `PickupTest`, `AiParseTest`, `BoardTest`, `ScheduleTest`, `TipsTest`, `LeaveTest`, `BriefTest`, `PlacesTest`, `SosTest`, `CalSyncTest`, `ShoutTest`, `ChoresTest`, `StatsTest`, `CouponAccessTest`, `InviteTest`, `DayPlanTest`.
- **Every release goes through a pull request (owner's rule, Dec 2026). Never push to `main` directly.**
  1. Work and commit on the `claude/...` branch.
  2. Open a PR to `main` (`gh api repos/avi413/family-hub/pulls`), title and body in short plain Hebrew: what
     changes for the family, what to check on the phone. `pr-check.yml` compiles and runs the unit tests on it.
  3. Owner's standing call (Dec 2026): once the check passes, merge the PR yourself
     (`gh api -X PUT repos/avi413/family-hub/pulls/{n}/merge`), unless he asked to wait. The merge to main builds and
     publishes the version. Once the repo is private, put `[build]` in the merge commit title.
  4. Tell the owner the version number after the build on main passes.
- Commit as `git -c user.name="Claude" -c user.email="noreply@anthropic.com" commit ...`. Owner's rule: **no Claude
  attribution** in commit messages or PR bodies (no Co-Authored-By, session links or "Generated with" lines).
- Signing: fixed `app/debug.keystore` (public; see Security below). `applicationId` is `Il.family.hub` (capital I,
  must match Firebase). Kotlin package is `il.family.hub`. minSdk 26, target/compile 35.

## Firebase (free Spark plan, no billing)
- Project `family-hub-9c084`. Firestore, Auth (anonymous + Google via Credential Manager), Firebase AI Logic
  (Gemini free tier), Messaging (FCM), App Check debug provider.
- Do **not** move to Blaze: linking billing ends the free Gemini tier. `functions/` (Cloud Function `chatPush`) is
  an unused Blaze alternative.
- **Instant push without Blaze**: a Google Apps Script web app (`push-script/Code.gs`, deployed by the owner from
  his Google account). The app POSTs `{fam, id}` after writing a chat doc; the script reads
  `chat/{id}` via the Firestore REST API, delivers only fresh messages (≤10 min) to all tokens in
  `families/{fam}/devices`, via FCM v1, and answers `devices N, to send N, sent N | first error …`.
  The script URL is stored in Firestore `families/{code}/config/push {url}` (Settings → push card), not in code.
  FCM data key `from` is reserved: the sender is sent as `sender`.

## Weather and suggestions
- Open-Meteo (no key, free for non-commercial use, CC BY 4.0: always show `WeatherRepo.CREDIT` where weather appears;
  a commercial/store release needs their paid plan). A parent picks the town once (`PlaceDialog`, geocoding in Hebrew);
  shared in `config/weather {name, lat, lon}` (existing `config/{id}` rule, no rules change). Each device caches the
  forecast in prefs `weather` and refreshes at most hourly (`WeatherRepo.refresh`: Home, TV every 30 min, worker).
- `sched/Weather.kt`: `Wx`, `tips(board, wx, nowMin)` = explainable rules (rain at a pickup/drop hour ≥50%, rain on the
  school run, feels-like ≥32°, cold morning ≤8°, UV ≥8, wind ≥50, storms). Each tip has `why` and a per-day `key`
  (closing hides it for that day). Activities at home/online are skipped. Degrees go through `deg()` (LRE/PDF), else
  RTL shows "°21".
- Shown: Home (`WeatherBlock`, ≤3 tips; rain badge + 🧭 navigation on each ride via `navigateTo` = geo: intent, Waze
  web fallback), TV header + 2 tips + rain on departure rows, board widget. One morning message 06:30-09:00 only when
  a tip exists (`Alerts.wxOn`, shared to the TV as an overlay).
- Design basis: proactive help must be timely, explain why, and be easy to dismiss (Microsoft HAX G3/G8/G11); too many
  proactive suggestions annoy.

## AI morning summary (`Brief.kt`)
- Off until the admin turns it on (Settings → "סיכום בוקר שכותב AI", `BriefCard`, explains what is sent). Written once
  a day 05:30-11:00 by the worker on the admin's phone (or "לכתוב עכשיו"), Gemini via Firebase AI Logic
  (`gemini-3.5-flash-lite`, then `gemini-3.8-flash`), from `briefFacts()` only: first names, times, activity names,
  rides, leave times, weather suggestions, counts. No addresses or codes. `briefOk()` rejects a text with a clock time
  not in the facts. Shared in `config/brief {day, text, at}`; Home (`BriefBlock`, labelled AI, hide for the day) and TV
  (replaces the tips line).

## Reminders by place (`Nearby.kt`)
- Opt-in per phone (Settings → "תזכורות כשעוברים ליד", `NearbyCard`): a disclosure dialog first, then fine location,
  then "Allow all the time" (Android 11+ opens the settings page; label from `backgroundPermissionOptionLabel`).
- Geofences (play-services-location) around pickup points of waiting deliveries: 200 m, ENTER, no initial trigger,
  expire a day after the deadline (else 14 days), max 30. Re-set by the worker when the list changes or every 4 h
  (a reboot clears them). `NearbyReceiver` → one notification a day per delivery with its code (opens tab 4).
- Places come from `Routes.locate` (geocoder near home, else near the weather town; shared cache). The location is
  never stored or sent. A Play Store release would need Google's background-location declaration.

## When to leave (drive times)
- TomTom Routing v1 GET `api.tomtom.com/routing/1/calculateRoute/{lat,lon}:{lat,lon}/json?key=…&traffic=true&arriveAt=…`
  (freemium: 2,500 non-tile requests a day, no credit card; over quota = HTTP 429, not billed). Chosen over
  OpenRouteService (no traffic) and HERE (now needs a credit card). Credit `Routes.CREDIT` where times show.
  Google Routes was rejected with the owner: traffic routes are a Pro SKU (5,000 free a month, then billed), it needs
  a billing account (on the Firebase project that would end the free Gemini tier; would need a separate Cloud
  project), and the public repo/keystore make a billed key risky. Revisit only if TomTom is off by >5-10 min vs Waze.
- `config/route {home, lat, lon, key}`: a parent sets the home address (Android Geocoder) and pastes the TomTom key in
  Settings → "מתי לצאת" (`RouteCard`, key checked with a short route). Never in chat or in the repo.
- `Routes.kt`: places geocoded near home (Android Geocoder, TomTom geocode fallback), cached in prefs `route`
  (`geo:<text>`); leave times cached by `Routes.id(day, ride)` (day|ride key|time|place). Rides within 3 h refresh
  every 30 min (live traffic), others once a day. Computed on parents' phones and the TV only (≤10 calls per refresh).
- `sched/Leave.kt`: arrive `DROP_EARLY` (5) minutes before a drop, on time for a pickup; skips ALONE/NONE/remote.
- Shown: Home ride rows ("🚗 לצאת ב-…", red once late), TV departures ("🚗 יציאה …"), TV pop-up at leave time,
  driver's notification 20 min before leave time (`Alerts.leaveOn`, with ☔ when rain is expected). Drive is from home.

## Places and addresses (end to end)
- Saved places (`Places.kt`, `sched/Places.kt`): `config/places {list: {id: {name, address, lat, lon}}, school:
  {child: {place, drop, pickup}}}` (existing config rule). An activity is linked to a place by its `place` text =
  the place's `name` (case-insensitive), so frames (all days) and old activities link without a schema change.
  Renaming a place renames it in activities and school ways.
- Addresses are never guessed: `PlaceEditDialog` searches (Android Geocoder, 5 results near home/town) and the parent
  picks one, or uses "📍 אני שם עכשיו" (fused location, reverse geocoded), and can check it on the map.
- "How do they get there?" (`TravelSection`, in the activity and frame editors): drive (needs a place, drivers),
  walk with an escort (`Activity.walk`, Room v8: an escort is still needed, so "no driver" warns, but no address and no
  drive time: `drivenRide`/`drives` skip it; shown "👣"), alone (ALONE/ALONE), at home ("בבית") or online ("אונליין")
  → NONE/NONE. **A parent-only activity (work, a workout) needs no ride by default** (the editor starts at "אין צורך
  בהסעה" = NONE/NONE; "צריך הסעה" is an opt-in): `buildDay` makes a ride for parents only when a person is named
  (`wantsRide`). The MCP `add_event` / `add_weekly` write NONE for parent-only activities. `Activity.drives(parents)` decides
  whether an address is needed; `needsAddress()` lists what is missing (Settings → "מקומות וכתובות", `FixDialog`:
  add address, pick a saved place, or mark alone/no ride). Home ride rows show "📍 אין כתובת · להוספה".
- School rides: `buildDay(..., school)` makes rides to the first lesson and from the last one from each child's
  `SchoolWay` (default NONE = none), on a made-up activity `schoolKey(child)` ("school-<child>"); a one-day change is
  a normal session with that key. Every `buildDay` caller passes `Places.book.value.school`.
- `Routes` drives only to saved places (`Places.book.find(r.place)`); `Routes.id` includes the place's coordinates.
  `Routes.locate` (geocoder guess) is only for delivery pickup points (`Nearby`).

## Emergency mode (`Sos.kt`, `SosService.kt`, `EmergencyScreen.kt`, `sched/Sos.kt`)
- Goal (owner): find and talk to the kids when there is no internet or cell service. Phones only for now (no LoRa:
  Meshtastic has no Israel region and its legality there is unclear; revisit with the Ministry of Communications).
- `SosMsg` kinds ok/help/ask/msg/loc/start with GPS position (no network needed). Sent on every channel at once:
  chat doc with id = message id and a `sos` map (Firestore keeps it offline and uploads later; relays write the same
  id, so a second write is refused by the rules = dedupe), nearby phones, and SMS by a tap (`sosSms`, `#fh` marker;
  `Ingest.handle` reads such SMS back → `Result.SOS`, only from a number in `config/emergency.phones` or a text shared
  by hand (`sosSenderOk`): anyone can send the format).
- Nearby: Google Nearby Connections, `Strategy.P2P_CLUSTER`, service id `il.family.hub.sos`. Endpoint name
  `FH<tag>|<name>`. Reach first (owner's call): every phone with the app connects to every other (any family, or
  none = relay only). `SosEnvelope` = open {tag, id, ttl} + AES-256-GCM body with the key in
  `config/emergency {key, phones}` (made by a parent's phone, cached in prefs `sos`); other families' envelopes are
  forwarded unread (kept 6 h for store-and-forward), so encryption never limits reach. Relay with TTL 7,
  dedupe by id (`SosRouter`), store-and-forward of the last 6 h to a phone that joins, "ask" auto-answered with my
  position (≤1/min). Receipts: a family phone that gets a message sends a hidden "seen" (text = message id) back
  over the mesh; the cloud write's success counts as "אינטרנט" (`Sos.acks`). If my last status has no receipt after
  90 s, the screen offers the ways out in plain text: SMS, or the share sheet to any other app (bitchat, WhatsApp…).
  `SosService` = foreground service (connectedDevice|location), GPS every 60 s, position every 5 min.
- Since late 2026 Nearby Connections no longer turns radios on by itself: Bluetooth AND Wi-Fi (on, not connected) and
  location must be on, else code 8007 (seen on the owner's first test in airplane mode). The screen checks them live
  (`Radios`) with one-tap fixes at the top, and restarts the search by itself once they are back.
- Nobody has to remember to turn it on (owner's concern): (1) a parent's "🆘 הפעלת מצב חירום אצל כל המשפחה" sends
  kind "start"; its chat text `Sos.START_TEXT` comes as an urgent (HIGH) push, and `PushService` starts the listener
  in full mode (Android allows a foreground service from a high-priority FCM message); a "start" heard in the chat or
  over the mesh does the same. (2) Family standby (`config/emergency.standby`, a parent's switch; on by default).
  **With internet no service runs** (`Sos.needsService`; owner's battery report, Dec 2026: Android flagged the app and Play
  services because standby kept Nearby and two Bluetooth scans on all day): the quiet ear (`Shout.watch`) and urgent
  pushes wake the phone. Phones without extended advertising have no quiet ear, so with internet they do not hear a
  neighbour that is offline. Without internet, or during an outing, a phone runs
  `SosService` in "standby" (Nearby low power = BLE only, no GPS), started from the UI, the 15-min worker (allowed in
  the background only with battery optimization off → `Sos.askUnrestricted`; else a daily "tap to turn on"
  notification), boot/app update (`SosBootReceiver`). A family message or 5 minutes without internet → "full" + a
  loud `sos_alert_v1` notification. `Sos.end` goes back to standby. Per-phone opt-out `standby_local_off`.
  From the background the service gets the location type only with background location (else no GPS fixes).
- Crowds (owner): cell networks collapse at busy events, and the little kids' phones have no SIM. Family outing
  (`Sos.startOuting(hours)`, `config/emergency.outingUntil`, a parent, from the 🆘 screen; start it at home while
  every phone has Wi-Fi): chat text `OUTING_TEXT` → urgent push → every phone starts the listener in standby; it
  stops by itself at the end (no 5-min-offline escalation during an outing). Meeting point: kind "meet" (my GPS
  position + a name) sent on every channel; `latestMeet` shown with distance and a compass arrow (works offline),
  and on Home during an outing. `Sos.noSim` shows a tip on SIM-less phones. Hardware was discussed, not built:
  Google gives no API for Find Hub tags; PMR446 walkie-talkies are sold in Israel as licence-free; LoRa unclear.
- Tags for children without a phone (`TagFinder.kt`, `Tags`): cheap "iTag" BLE anti-lost tags (static address, button,
  buzzer; Immediate Alert 0x1802/0x2A06 = beep, 0xFFE0 = button). Family tags in `config/emergency.tags {mac: child}`
  (read in `Sos.prepare`). Settings → "תגים לילדים בלי טלפון" (`TagsCard`: press the tag's button, pick the nearest, pick
  the child, test beep). Emergency screen `TagsSection`: hot/cold from RSSI + "🔔 צפצוף" (short GATT connection).
  In full mode or an outing, phones scan in the background (`Tags.background`) and report a sighting as a hidden "loc"
  message about the child (every 4 min per tag, `Sos.relayOwn`), so the child shows in the family list.
  AirTag/Find Hub/SmartTag rotate their address and cannot be used. `BLUETOOTH_SCAN` has no neverForLocation (it
  would filter beacons). "loc" and "ask" chat docs (and the text `Sos.ASK_TEXT`) are hidden in the chat, the unread count, the TV, the
  computer app and notifications. "Where is everyone?" is answered by every family phone that sees it (chat listener,
  or the push via `Sos.answer`), not only with the listener on; no position = no answer.
- Walkie-talkie (`WalkieTalkieButton` in `Voice.kt`, on the 🆘 screen): hold and talk, up to 15 s AAC at 16 kb/s
  (≈30 KB; Nearby BYTES payloads allow ~1 MB). Kind "voice" with `SosMsg.audio` (base64) hops like any message
  (relay, receipts, store-and-forward via `Sos.withAudio`); `record` keeps the audio as `voice_<id>.m4a`, not in the
  list. Plays by itself on family phones with the 🆘 screen open (`Sos.screenOpen`), else a loud notification.
  Online, `upload` writes `voice/{msg id}` + a chat voice message (`voiceId`, `voiceSec` from the text "(m:ss)").
  Live two-way calls over Nearby were not built: they need a steady direct link and do not survive relaying.
- Renamed for the family to "📡 קשר בלי קליטה" (owner, Dec 2026: not "emergency"; SMS buttons removed). Range test
  (`RangeTest.kt`, from the screen and its settings card) measured on the family's phones: Bluetooth ~50 m outdoors,
  ~30 m indoors per hop; LE Coded gave no real gain; Wi-Fi Aware is missing on most of their phones; Wi-Fi Direct
  service discovery (no connection) works but was flaky indoors, outdoor test pending.
- Shouting (`Shout.kt`, codec `sched/Shout.kt` `ShoutCodec`): each message as one extended BLE advertisement
  (company 0xFFFF, "FS", ttl, family tag, 7-byte id, AES-GCM body with nonce = id+tag+version, ≤200 bytes), heard
  with no connection. Runs inside `SosService` next to `Mesh` (`Mesh.broadcast` also shouts); heard family messages
  go to `Sos.fromMesh` (dedupe, relay on both transports, upload when online = bridge). Other families' shouts are
  relayed unread. Own messages shouted 30 min, relays 10 min, receipts 3 min, one per second round-robin; silent when
  the queue is empty. New items (≤90 s old, not backlog) get every other turn, so a new message is on the air at
  once however long the queue (owner: 3 minutes between phones side by side). A family member newly heard → the last
  5 messages of 30 minutes re-shouted for 2 minutes (store and forward; it used to be 15 of the last hour). Two scans: filtered
  (survives screen off) and open (some phones' filters drop these). Phones without extended advertising use Mesh only.
- Chat to the offline phone (owner, Dec 2026: replies must reach it too): `Sos.bridgeOut` on a phone with internet,
  listener on, and a family phone heard/connected in the last 3 min, passes new chat msgs/tasks (≤10 min, not mesh/
  relay, from `fromChat` and from `PushService`) as kind "chat" (last in `ShoutCodec.KINDS`: older apps drop it), id
  `chatMeshId(doc id)`, text `chatOut(doc id, text)`. The offline phone (`chatFromMesh`) writes a local copy at
  chat/{doc id} (`via: "relay"`, fromUid ""; the cloud refuses it later, which restores the real doc), notifies,
  relays; never uploads it. Reactions travel the same way both ways (`reactionOut`: text after the doc id =
  `REACT_MARK` + emoji, "" = removed): `FamilyChat.react` offline → `Sos.sendReaction`; a bridge passes new reactions
  of the last 30 minutes (`bridgeReactions`); a receiver updates reactions.{who} (cloud or own copy).
- Quiet ear (owner: one phone without internet must reach the family through any nearby phone): every phone keeps a
  Bluetooth PendingIntent scan (`Shout.watch`, filter = "FS" + family tag, SCAN_MODE_LOW_POWER, set from App, `autoCheck`,
  worker) that runs without the app. `ShoutWakeReceiver` → `Shout.wake`: uploads the message (bridge) and starts
  `SosService` in standby to relay and send receipts (may be refused from the background without battery
  exemption; the upload still happens). Only phones without internet shout "here" (presence, sealed once per
  process so the ear wakes once); "here" never starts or keeps the service (owner's battery report: a phone offline
  at home kept others awake all night); the service keeps running while a family message came in the last 3 minutes.
- Automatic and calm (owner, Dec 2026: "why all the drama"): per phone `Sos.autoOn` (prefs `auto_off`, on by default,
  switch in `EmergencyCard`). `Sos.autoCheck` (App's default-network callback, `MainActivity.onStart`, the 15-min
  worker, boot) starts `SosService` in standby with `Sos.autoRun` when there is no validated internet; the service
  stops it 10 minutes after the internet is back (bridging meanwhile). No escalation for auto mode; only help/start
  wake full mode and alarm (`sos_alert_v1`), other kinds use the calm channel `offline_msg_v1`. `FamilyChat.send` of a
  plain message offline goes through `Sos.send("msg")` (shout + mesh + local chat doc). Offline messages are written
  to the chat with `from` = the writer, plain text (🆘 only for help, ✅ for ok) and `via: "mesh"` ("📡 נשלח בלי
  קליטה" under the bubble; `isMine` by name for them); `FamilyChat.markNotified` stops a second notification.
- Entry: Home 🆘, launcher shortcut (`res/xml/shortcuts.xml`, action `il.family.hub.SOS`), notifications (tab 99),
  Settings → "מצב חירום" (`EmergencyCard`: readiness, parent's own SMS number, open/practice).

## Google Calendar, two-way (`GCal.kt`, `GCalUi.kt`, `sched/CalSync.kt`)
- Owner's call (Dec 2026, replaces "no Google Calendar"): each person may connect their own calendar (Settings →
  "יומן גוגל", `CalendarCard`). Google Identity AuthorizationClient (play-services-auth), scopes `calendar.events` +
  `calendar.calendarlist.readonly`, for the Google account already signed in; tokens stay in Play services.
  Cloud setup (owner): Google Calendar API enabled on the Firebase project; OAuth consent screen "In production"
  (in Testing, grants expire after 7 days; unverified = a warning screen, fine for a family).
- In (parents only: activities are parent-written by the rules): chosen calendars, timed events of the next
  `CAL_DAYS` (30) days → FLEX activity + one session, key `calKey(cal, event)` = `g_<calTag>_<hash>` (two parents on
  one shared calendar = same docs). Who = family names in the title (`whoFromTitle`, Hebrew prefix letters too),
  else the calendar's person (the phone's "מי אני"). Parent-only → rides NONE. Calendar edits update name/place/time
  (who and rides stay as set in the app); an app edit newer than the event is PATCHed back; deleted in the calendar →
  deleted in the app; deleted in the app (Firestore deleted=true, not just missing locally) → deleted in the
  calendar. All-day events are skipped.
- Out: one calendar per phone. `calRelevant`: a parent gets their own + every child's + EVERYONE + what they drive;
  a child only their own. Never: school lessons, frames, holidays, cancelled, or events from this phone's own import
  calendars. Event id = `exportId(occ key)` (base32hex), private props {fh=1, h=hash, by}; same hash = no write; only
  the writer (`by`) deletes. Import skips events marked fh (no loops).
- Google Tasks (scope `tasks`, Tasks API enabled by the owner; on by default, `tasksOn`): Google gives other apps the
  date only, never the time, so `taskTime(title)` reads a time from the title ("ב-17", "17:30"; hours 1-7 = afternoon;
  a date "20.12" is not a time). Owner's call: **a dated task is an event, not a chore** (tests, parties, report cards).
  Parent + date + time → schedule event via `applyIns` (source `tasks:<list>`). Parent + date, no time → a day item
  (kind `DAY` = 4, startMin = endMin = epoch day, rides NONE; `applyDays`, source `taskday:<list>`), never an
  occurrence (no rides, reminders, clashes, export); shown via `DayBoard.events` / `DayNote.label()` on Home ("📅"),
  the week view (tap → delete), the TV special line, the brief, `config/week.events` and the computer app. Deleted in
  the app → completed in Google; completed in Google → removed (past days kept). Past-dated open tasks are ignored.
  Only undated tasks (or a child's phone) → chat task doc `taskDocId(list, task)` ("gt_…", field `gtask`), to the
  names in the title else this person, due 23:59 of its date; pushed like an app task except on the first run.
  Chat copies an older version made of dated tasks are deleted once (prefs `gt_cleaned`).
  Done syncs both ways. The app's open tasks for this person (to/claimedBy, last 7 days) go to their default list with
  notes `fh:<chat id>` (map in prefs `tasks_out`); import skips notes starting "fh:".
- No double alerts (owner, Dec 2026): exported events are written with `reminders {useDefault:false}` (private prop
  r=0 forces a one-time rewrite of older ones), so only the app reminds; and the worker skips its own reminder for
  activities imported from this phone's own calendars (`GCal.ownTags`), since Google reminds of those.
- Runs from `ActivityReminderWorker` (15 min) and `MainActivity.onStart`, at most every 10 minutes (`GCal.sync`).

## Computer app (`desktop/`)
- Owner's call (Dec 2026): a child who sits at the PC all day should get the family's messages there. A web page
  installed as an app from Edge/Chrome (PWA: `index.html`, `app.js`, `style.css`, `sw.js`, manifest), not a Windows
  installer (no SmartScreen warnings, updates itself). Firebase JS SDK 11 from gstatic, the same public project
  settings as `google-services.json`, anonymous sign-in.
- Paired like the TV: it shows a 6-digit code in `_pairing/codes`, the admin types it in Settings → "מסך משפחתי
  (טלוויזיה)" → viewer access. Then "של מי המחשב?" (members list) → localStorage `fh_me`; family in `fh_family`.
  The rules let any member write in the chat, so the computer sends messages, takes tasks and marks them done
  (`from` = the chosen person), and calls the push script like the phones.
- Shows: my day from `config/week` (slots, rides, tomorrow, family now), my open tasks (to me or everyone), the chat
  (voice clips play), a full-screen ring for a call to me ("אני בא/ה", "עוד 5 דקות"). Notifications via the service
  worker while the window is open or minimized (no web push yet: closing the window stops them); a reminder 15 min
  before my own activities and rides; unread count on the app badge.
- Colours: the menu (⚙️ → צבעים) offers dark (default, the original look), dark green, light, and "by Windows"
  (`prefers-color-scheme`); localStorage `fh_theme` → `<html data-theme>` set in `index.html` before the CSS. Every
  colour in `style.css` is a variable on `:root`, overridden per theme. The owner rejected a Hallmark redesign
  (PR 25): keep the current layout.
- Published by `.github/workflows/desktop.yml` to the gh-pages branch of `family-hub-releases` (RELEASES_TOKEN) →
  `https://<owner>.github.io/family-hub-releases/`. The owner enables Pages there once (branch gh-pages, root).

## AI agents (MCP connector, `mcp/`)
- Owner's goal: Claude, Claude Duet (and other agents that speak MCP, e.g. Meta Muse, ChatGPT dots) can read the family
  and add things. One remote MCP server on Cloudflare Workers (free), `mcp/src/index.ts` + `firebase.ts` + `mcp.ts`.
- Auth: `@cloudflare/workers-oauth-provider` (DCR, CIMD, PKCE; KV `OAUTH_KV`). Our consent page asks for the family
  code, then Google sign-in (OAuth client GOOGLE_CLIENT_ID/SECRET, redirect `<worker>/callback`), Google access token →
  Firebase `signInWithIdp` (FIREBASE_API_KEY, from google-services.json unless the GitHub secret FIREBASE_WEB_API_KEY
  overrides it) = the same Firebase user as in the app. Member check: `access/{uid}` (role, name); legacy code mode =
  members exist → parent. Grant props {uid, fam, role, name, email, rt}; every tool call refreshes a Firebase ID token
  and calls Firestore REST as that user, so the security rules apply (no admin credential anywhere).
- MCP: Streamable HTTP, stateless JSON (no sessions/SSE), protocol versions up to 2026-07-28. Tools: get_family,
  get_schedule (reads `config/week`), list_tasks, add_task, complete_task, send_message, add_event (parents: a FLEX
  activity + one session, ride left open unless only parents take part), add_weekly (parents: a FIXED weekly activity), list_vouchers, list_deliveries. Never exposed: voucher/pickup codes,
  locations, emergency, home address. Agent-written chat docs carry `via: "agent"` (chat shows "🤖 דרך סוכן AI") and
  are pushed through the family's push script like the app does. A child gets only their own schedule.
- `config/week` (`AgentWeek.kt`): parents' phones publish the next 7 days of `buildDay` (people/slots, rides with
  drivers, holidays, clashes) when it changed (hash in prefs `week_hash`): from Home (4 s after data changes) and the
  15-min worker. `config/agents {url}`: the connector address, set by the admin (`AgentsAdminCard` in family
  management); everyone sees how to connect (`AgentsCard`: URL + family code + steps).
- Deploy: `.github/workflows/mcp.yml` (typecheck + `test/smoke.ts` against a fake Firestore on every change; deploys
  only when GitHub secrets CLOUDFLARE_API_TOKEN + CLOUDFLARE_ACCOUNT_ID exist; creates KV `family-hub-mcp-oauth`;
  puts GOOGLE_CLIENT_ID/SECRET as Worker secrets; prints the URL in the job summary). No rules change was needed.

## Home = my day (owner, Dec 2026: "I only see cubes, too much noise; show me what I have, where, when to go, what to take")
- `HomeScreen` opens on "היום שלי": one list in time order from `dayPlan` (`sched/DayPlan.kt`, UI in `HomePlan.kt`): my own
  activities, the children I bring or collect, my tasks with an hour. Each line: time, title, place, "לצאת ב-…" and from
  where, what to take, rain. The next one is larger with a navigation button. Then "צריך להחליט" (rides without a driver, my
  clashes), up to 3 tasks, and one-line links for the rest. "כל המשפחה" is the older full view (prefs `home_family`).
  A child has only their own day. Keep this screen quiet: new things go behind a link, not as another card.
  The AI morning summary (`BriefBlock`) shows in both views: hiding it in "היום שלי" was a mistake the owner noticed.
- A parent's own activity with a place is a drive although it has no "ride" (NONE/NONE): `PlanStep.goes`. A drive starts at
  the place before when there is under `STRAIGHT_GAP` (60) minutes between them, else from home. Times: `Routes.refresh(steps)`,
  `Routes.id(day, step)`; the worker's "time to leave" notification uses the same plan.
- What to take: `Activity.note` (weekly class), `Session.note` (that day), a task's notes, school equipment on a school ride.

## Tasks (owner, Dec 2026: "tasks are real activities, not reminders")
- One idea, "משימות", in the schedule tab (`WeekScreen` mode 2, chip "📌 משימות", `ChoresScreen`; `Nav.tab = 12` opens it):
  mine, open (✋ anyone takes), with others (not for a child), repeating ("משימות קבועות" = the old chores; the word "מטלות" is gone). "משימה חדשה" asks:
  once (chat task via `TaskDialog`) or repeating (`ChoreDialog`). A parent may mark any task done.
- The deliveries tab stays in the bottom bar (owner went back on removing it); parcels are NOT listed among the tasks
  (owner, Dec 2026: it showed twice).
- Clean look (owner, Dec 2026, inspired by Clearli): neutral grays in `Theme.kt`; `TaskUi.kt` has the shared pieces
  (`FlatCard` = no shadow, `IconTile`/`CatTile` = one coloured icon per row, `Segments`, `GroupLabel`, `RoundCheck`). Use
  them for new screens; no emoji in rows. The schedule tab has one row: לוח / משימות / מערכת + "עוד ▾".
- Tasks screen: ring (`ProgressCard`, `myProgress`/`dayProgress`; tasks finished today are counted per phone in `MyDay`, since
  the data keeps who finished but not when), then לעשות / קבועות / הרגלים. לעשות is grouped by `taskGroup` (late, today,
  later, no date) and filtered by `TaskCat` (chat field `cat`, else guessed from the words by `taskCat`).
- New task = `TaskForm` (full screen; schedule tab and chat): who, date and hour, place, notes, photo, recording, file. Extra chat
  fields, set at creation only (no rules change): `place`, `near` ("in"/"out"), `notes`, `cat`, `photoId`, `voiceId`/`voiceSec`,
  `fileId`/`fileName`/`fileMime`. Attachments live in `voice/{id}` (≤700 KB; `TaskFiles` allows documents only).
  `TaskDetailDialog` shows all of it, with a button per link (`taskLinks`). MCP `add_task` takes `place`/`notes`.
- Reminder by place for a task: `Nearby.sync` adds geofences from prefs `near_tasks` (`cacheTasks`) for tasks that are mine or
  open; only saved places or "בית" (`Nearby.spot`), never a guessed address. Needs the per-phone opt-in (`NearbyCard`).
- Habits: `config/habits {list}` (parents), `FamilyConfig.habits`. A day's count is a `choreItems` doc with choreKey
  "habit:<id>" and the number in `doneBy` (the rules let a child write exactly that); chores code skips it.
- `CelebrationLayer`: confetti on finishing; per-phone switch (`CelebrateCard`), respects the phone's animation setting.
- Hidden parts: `config/features {off: [ids]}` (`Feature`, `FeaturesCard` in family management). Only hides from screens.
- No in-app map for now (owner). If wanted: MapLibre + OpenFreeMap (no key), not Google Maps (needs billing).
- Rota: a repeating task's `assignee` may hold several names ("a,b,c"); `turnOf` (sched/Chores.kt) picks whose turn it
  is per occurrence from a fixed start, so every phone agrees. No schema change.
- Home widget lists up to 3 of my/open tasks and 2 of my repeating ones.
- Reminders (worker, phones, switch `Alerts.choresOn`): due → whoever has it; late → once in the evening (19-21);
  open for 2 h → everyone else, once. Each once per task (prefs `td_`/`tl_<day>`/`to_`).

## Widgets and large text
- `WidgetText.k` (HomeWidget.kt): widget text grows with the system font at most 10% (`wsp(n)` instead of `n.sp` in
  HomeWidget and BoardWidget); the clock (`widget_clock.xml`) is one line with autosize (it wrapped "21:0 / 1").

## Admin dashboard (owner, Dec 2026)
- Firebase console does crashes (Crashlytics) and usage (Analytics; tabs logged as `screen_view` from `Ui.kt`, no
  advertising id: AD_ID removed in the manifest). The owner enables Crashlytics and links Google Analytics in the
  console. The `tv` build does not upload its R8 map (`mappingFileUploadEnabled = false`).
- `Health.kt`: `Health.error(ctx, where, e)` = Crashlytics non-fatal + the phone's last 5 errors (no IOException /
  UNAVAILABLE). `Health.publish` writes `health/{uid}` {name, me, role, tv, version, model, android, notif, battery,
  cal, calStatus, offline, push, errors, at} when changed or hourly (MainActivity.onStart, 15-min worker).
  Rule: write own, read admin (the owner must publish the rules).
- `DashboardCard` (`Dashboard.kt`) at the top of "🛠 ניהול המשפחה": devices with warnings (not opened 2+ days, old
  version vs `Updater.latestBuild`, notifications off, battery limits, errors), and the next 7 days from
  `sched/Stats.kt` `weekStats` (classes per child, rides per driver, rides without a driver, clashes) + places
  without an address.

## Opening a family (owner, Dec 2026: friends open their own; generic and simple)
- `WelcomeScreen.kt` (`Welcome.open/step`): shown by `HubApp` when the phone has no family (or from "החשבון שלי").
  Google sign-in → new family (my name + who is at home → `createFamily`, members, "me") → invitations + town; or
  "קיבלתי הזמנה" (paste the whole message, `inviteCode` in `sched/Invite.kt`) → linked to the member by the invited
  name, else "מי משתמש בטלפון הזה?". "אחר כך" = use without a family (`welcome_skipped`).
- `InviteDialog` adds the invited person to `members` and opens the share sheet at once.
- `people/{uid} {family}` (own only): a new phone returns to its family after sign-in (`Access.restore`).
- `Access.leave` wipes the family's data from the phone (Room, prefs), then `restartApp`: one family's data must never
  be pushed into another. `Live.begin` starts all listeners after creating/joining.
- Push for everyone: `app/push {url, ownerUid}` (first writer owns it; the app's owner taps "להפעיל גם למשפחות חדשות" in
  the push card). A family with no `config/push` copies it there with `shared: true` (`Push.loadUrl`, a parent's phone).
  No ID token is sent to the script any more (it never used it).
- The shared-code (legacy) mode can no longer be started; `FamilyCard` shows only for a family still in it.
- Technical cards (push script, agents, AI brief, App Check) are behind "הגדרות מתקדמות" in family management.
- Limits for other families: free Firebase quotas are shared; Gemini needs each phone's App Check token added in the
  console by the owner; TomTom key per family. The owner can see all data in the console (the welcome screen says so).

## Data model (Firestore `families/{code}/…`, mirrored to Room v9)
- `access/{uid}` {role, name, joinedAt, device?}: roles `admin | parent | child | viewer` (`Role` in `Access.kt`).
  canEdit = admin|parent; canSeeMoney = admin|parent|child. `invites/{code}`: one-time, 7 days.
- `coupons`, `deliveries`: from `SmsParser`/AI; coupon `log` = tab-separated `time\twho\twhat` lines (history).
  Children see deliveries and mark pickup/use only.
  A delivery card is made for someone standing at the pickup point (owner, Dec 2026: "everything in front of me"):
  open/closed now, code, locker, shelf, hours, navigation, the message's link. Read from `rawText` on display
  (`SmsParser.pickupDetails`, `parse/OpenHours.kt`), no extra fields; hours without days are never guessed.
  Israel Post's untitled "ג 6021" is `POST_NO` (shown large, like a shelf); its second link is `receivedLink`.
  `IntakeLog` (Settings → message intake): when the last automatic message arrived and what became of it, never its text.
  Links in a message's own words are tappable: `linked(text)` / `withLinks` (Components.kt; delivery message, chat, tasks).
  Deleting by a swipe always asks first (`SwipeCard`). Deleted vouchers stay in Firestore (`deleted: true`) and a parent
  restores them from "🗑 שוברים שנמחקו" at the bottom of the vouchers tab (`Sync.deletedCoupons` / `restoreCoupon`).
- Who sees a voucher (owner, Dec 2026): parents see all; anyone else only what they added (`ownerUid`, set where a
  voucher is created: `Actions.addVoucher`, `newFromMessage`, `Ingest`) and what a parent shared (`viewers` = account
  ids or `ALL_VIEWERS` "*"; `Coupon.visibleTo`). A parent picks it on the voucher card ("👁 רואים … · מי רואה?",
  `ViewersRow`, people from `Access.people`, log line). A child's phone listens with three queries (`couponQueries`:
  ownerUid ==, viewers contains uid, contains "*"; a removed result is re-read, else deleted locally); every list is
  also filtered on the phone (`Sync.visibleCoupons`: Ui, widgets, expiry reminders) for families without the rules.
  `pushCoupon` writes `viewers`/`ownerUid` only when set. Rules: read/create/delete/update by these fields (a child
  may create its own voucher with no viewers). MCP `list_vouchers` does the same three queries for a non-parent.
  Room v9.
- `activities` (kinds FIXED=0, FLEX=1, SCHOOL=2, VACATION=3), `sessions` (one-day overrides: driver, no rides),
  `members`, `chores`, `choreItems`, `birthdays`. Activity keys starting `g_` come from Google Calendar.
  - VACATION: `startMin/endMin` hold epoch days; `who` "" = everyone or comma-separated names; `note` flags
    "frames" (kindergarten closed too) / "activities" (classes off too).
  - Kindergarten/after-school "frames" are FIXED activities with key `frame-<group>-<weekday>`.
  - `Activity.remote()` (zoom/online/מהבית/place "בבית") → no rides. Ride constants: ALONE, NONE, EVERYONE.
  - An activity's `who` is one name, several names separated by commas, or EVERYONE ("כל המשפחה"): use
    `whoList()` / `Activity.includes(person)` / `isEveryone()` (sched/Board.kt). Children going together share one
    ride whose `who` is the joined names; parents in the list need no ride.
- `chat` docs: kinds `msg`, `task` (to, claimedBy, doneBy, dueAt), `call` (to, voiceId), `remind` (legacy), `system`.
  Long-press a message: edit/delete (own only; `FamilyChat.isMine` by `fromUid`), make a task, copy. An edit sets
  `text` + `editedAt` ("נערך"); the rules allow only the writer to change exactly those two fields.
- Reactions: `reactions {person: emoji}` on a chat doc (one per person; the same emoji again removes it), row of
  `REACTIONS` at the top of the long-press menu, `ReactionsLine` under the bubble (tap = who). Rules: `reactions` added
  to the fields any member may update. No push for a reaction. Shown as a small pill on the bubble's lower edge
  (`ReactionsBadge`, like WhatsApp), not as a line inside it.
- Replies: long-press → "↩️ תגובה" → a quote bar over the input; the doc gets `replyTo`, `replyFrom`, `replyText`
  (≤80 chars), shown as a quote in the bubble (tap = scroll to it). Tagging: typing "@" suggests member names;
  `mentionNames(text)` (one-word names) → the tagged person's notification says "🔔 X תייג/ה אותך"; @names are bold.
  No schema/rules change (create allows any fields).
- Chat layout: MainActivity is `adjustResize` and the tab Box has `consumeWindowInsets(pad).imePadding()`; the list
  scrolls to the newest message when its id changes and when the keyboard opens.
- Voice messages (`Voice.kt`): with an empty text box the send button is 🎤; tap to record (`VoiceRecordBar`, up to
  2 min at 24 kb/s ≈ 480 KB base64, under the 1 MB document limit; no Cloud Storage on Spark), ➤ sends, ✖ discards.
  `FamilyChat.sendVoice` writes `voice/{id}` then a `msg` with `voiceId`, `voiceSec` and text "🎤 הודעה קולית (m:ss)"
  (older apps, push, TV show the text). `VoiceRow` plays one clip at a time (cached as `voice_<id>.m4a`); call bubbles
  with a `voiceId` get the same player. Voice messages cannot be edited; deleting also tries to delete the clip.
  Phone calls cannot be recorded by an app (Android 10+ blocks call audio; Play bans the Accessibility workaround).
- Photos (`Photos.kt`): 📷 in the chat input → take a photo (TakePicture, FileProvider `scan/`) or the photo picker.
  `Photos.shrink` (upright by EXIF, ≤1600 px, JPEG quality stepped down to ≤600 KB) → `FamilyChat.sendPhoto` writes
  `voice/{id}` with mime image/jpeg (same collection and rule as voice: no rules change) + a `msg` with `photoId`
  (text = caption or "📷 תמונה"). `PhotoView` in the bubble (cached `photo_<id>.jpg`), tap = full screen. Online only;
  no video (no file storage on the free plan; a 1 MB document can't hold one).
- `voice/{id}`: base64 AAC clip of a call (≤15 s) or a voice message (≤2 min). `devices/{uid}`: FCM token. `config/push`: script URL.
- `families/_pairing/codes/{6 digits}`: TV pairing (TV writes {uid, createdAt}; an admin's phone adds
  {family, secure, by} and creates `access/{tvUid}` as a viewer named "📺 מסך משפחתי").

## Security state (important)
- `firestore.rules` in the repo is the intended secure version (members only, by role). The owner publishes it
  manually in the Firebase console, and only after every family member joined the "secure family" (Settings →
  people). Publishing earlier locks out phones still on the legacy family code.
- Whenever the rules change, remind him to publish the new file again.
- Open: the repo is public with `app/google-services.json` and `app/debug.keystore`. Proposed (not done): move to a
  private repo + new signing key. Per-voucher visibility: built (Dec 2026, see the data model).

## Code map (`app/src/main/java/il/family/hub/`)
- Entry: `MainActivity` (phone UI; on a TV it redirects to `TvActivity`), `App.kt`, `Ui.kt` (tabs: 0 היום,
  1 לוז, 2 צ'אט, 3 שוברים, 4 משלוחים, 5 הגדרות via ⚙️; FAB modes; `Nav.tab` from notifications).
- Messages in: `SmsReceiver`, `IngestReceiver` (MacroDroid), `NotifyListener`, share intents → `Ingest.kt`
  (dedupe by hash/code, re-paste updates details, `Notifier`). Parsing: `parse/SmsParser.kt` (Hebrew/WhatsApp
  formats, bidi cleanup), `parse/AiParse.kt` + `MessageAi.kt` (Gemini backup; codes/amounts must appear in the
  source), `parse/ChatImport.kt`.
- Vouchers/deliveries UI: `CouponsScreen.kt` (search, group by store, history, edit + "fill from message"),
  `DeliveriesScreen.kt`, `Actions.kt`, `ScanDialog.kt`/`Barcodes.kt`/`Vision.kt`.
- Schedule: `sched/Schedule.kt` (occurrences, holidays), `sched/Board.kt` (`buildDay`: who is where, rides,
  clashes, status), `sched/Chores.kt`, `sched/ScanParse.kt` (timetable from photo); screens `HomeScreen.kt`
  ("היום": who-where, rides with "אני לוקח", tasks, 📣), `WeekScreen.kt`, `FramesScreen.kt`, `VacationsScreen.kt`,
  `ChoresScreen.kt`, `WakeAlarms.kt` (phone alarms from first school start per weekday).
- Chat/tasks/calls: `FamilyChat.kt` (send/listen/notify/dedupe via `notified_ids`, task cache for the widget),
  `ChatScreen.kt`, `Push.kt` (token registration, delivery to the script, `PushService`), `Intercom.kt`
  (alarm-like full-screen ring, voice upload/playback, `VoiceRecorder`), `IntercomDialog.kt` (hold to talk),
  `CallActivity.kt` (over lock screen: play, "אני בא", "עוד 5 דקות").
- Board (phone/tablet): `BoardActivity.kt` (`Live` ref-counted listeners; `Board()` timeline + side panel).
- TV: `TvActivity.kt` (pairing screen with a verified 6-digit code, chat pop-ups, update dialog, screensaver after
  4 min or ▼), `TvDashboard.kt` (10-foot UI: dark, cool colors, 48×27 dp safe margin, nothing cut: lists turn pages;
  layouts chosen in the TV menu and kept in pref `tv_layout`: `departures` = "לוח המראות" (default, model in
  `sched/Departures.kt`), `spotlight`, `timeline`, `cards`; `TvAmbient` = the same dashboard over slow dark colors),
  `TvMenu.kt` (▲/Menu: layout, music, overlay permission + test, all tasks, screensaver), `TvMusic.kt` (Media3 radio
  from the Radio Browser directory, https only, favorites, shortcuts to Spotify/YouTube Music), `TvOverlay.kt`
  (notifications over other apps via SYSTEM_ALERT_WINDOW, queued: chat/tasks/calls from `FamilyChat.notify`,
  rides soon, and every reminder of `ActivityReminderWorker` for the whole family; the admin's alert settings are
  shared through `config/alerts` by `Alerts.share/pullShared`), `FamilyDream.kt` (the dashboard as the TV's own
  screen saver: Settings → Device Preferences → Screen saver).
- Hebrew/RTL pitfalls: time ranges use an ASCII hyphen (`08:00-12:45`); an en dash made them show reversed.
  Digit groups split by a space (a TV code "123 456") need `TextDirection.Ltr`.
- Accounts: `Access.kt`, `AccessUi.kt` (`AccessCard` = "החשבון שלי": sign-in, secure family, join, my name, leave;
  `PeopleCard` = people, roles, invites), `MembersSettings.kt`, `SettingsScreen.kt`.
- Simplification plan (owner approved, Dec 2026; a Claude doc "תוכנית פישוט"): phase 1 = hide by role, nothing
  deleted; phase 2 = chat voice as hold-to-talk + shorter input row, a parent's voice message auto-plays on a child's
  phone with the chat open; phase 3 = simple emergency screen, standby + outing merged into one switch with a
  duration. Google Calendar: two-way sync since Dec 2026 (see its section). Defaults: official
  school holidays built in once a year; quick replies "אני בדרך", "הגעתי", "מי אוסף?".
- Settings (phase 1): `SettingsScreen` = this phone and its user only: update, my account, notifications (a child
  doesn't see pickup / last lesson / leave time / weather switches), reminders by place, wake alarms, emergency (this
  phone; SMS number for parents), message intake (parents). "🛠 ניהול המשפחה" (`ManageScreen`, admin only; in the
  legacy family-code mode everyone is admin) holds: people (`PeopleCard`), legacy family code, members, weather town,
  TomTom, places, family standby (`EmergencyFamilyCard`), tags, TV, push script, AI brief, App Check.
- Child view (role CHILD, phone linked to a member via `Alerts.meKey`): Home shows only "היום שלי" (their slots, their
  rides, their + open tasks, no clashes); the schedule hides "גן וצהרון" and "חופשות"; the 🆘 screen hides tags.
- Background: `SyncWorker`, `ReminderWorker` (also update notice), `ActivityReminderWorker` (school alerts, widget
  refresh every 15 min; on the TV shows them as overlays). Widgets: `FamilyWidget.kt` (cards) and `BoardWidget.kt`
  ("לוח המראות" list); refresh both with `updateWidgets(ctx)`.
- Calls: `CallRingService` rings (sound only when not silent/vibrate/DND). A parent's call (`fromRole` "parent" in
  the chat doc) plays its recording at once at ringer volume; any other call waits for "▶ להשמיע".
  `CallReplyReceiver` sends "אני בא/ה" / "עוד 5 דקות" from the notification.
- `data/Db.kt`: Room entities/DAOs (version 9, destructive migration: Firestore is the source of truth).

## Known issues / next steps
- TV pairing works (the code was shown with its halves swapped in RTL; fixed, and the phone also accepts a swapped code).
- Verified on devices: push, TV install (shrunk build) and pairing, TV music. Not yet verified: TV layouts after the
  redesign, overlay notifications, TV screen saver (Dream), calls after the silent-mode change, both widgets, wake alarms.
- Music: Spotify's developer mode now needs Premium and allows 5 users, so the TV uses internet radio; a direct
  Spotify integration would need the owner to register an app.
- Ideas raised but not built: private vouchers, special school days, private repo split.
