package il.family.hub

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import java.util.Date

/** What a person in the family may do. The same rules are enforced in the cloud (firestore.rules), not only here. */
enum class Role(val key: String, val label: String, val blurb: String) {
    ADMIN("admin", "מנהל/ת", "מנהל/ת את המשפחה: מזמין/ה ומסיר/ה אנשים, רואה ועורך/ת הכול"),
    PARENT("parent", "הורה", "רואה ועורך/ת שוברים, משלוחים, לוז ומשימות"),
    CHILD("child", "ילד/ה", "רואה לוז, משימות, שוברים ומשלוחים, ומסמן/ת משימה, איסוף או שימוש בשובר"),
    VIEWER("viewer", "צופה", "רואה את הלוז והמשימות בלבד");

    companion object {
        fun of(key: String?) = values().firstOrNull { it.key == key }
    }
}

fun Role?.canEdit() = this == Role.ADMIN || this == Role.PARENT
/** Vouchers and deliveries: children see them and can mark a pickup or a use, but only parents add, edit or delete. */
fun Role?.canSeeMoney() = this == Role.ADMIN || this == Role.PARENT || this == Role.CHILD
fun Role?.isAdmin() = this == Role.ADMIN

object Account {
    /** The signed-in Google user (anonymous users do not count). */
    fun user() = FirebaseAuth.getInstance().currentUser?.takeIf { !it.isAnonymous }
    fun signedIn() = user() != null
    fun name(): String = user()?.displayName?.takeIf { it.isNotBlank() } ?: user()?.email?.substringBefore('@').orEmpty()
    fun email(): String? = user()?.email

    private fun activityOf(ctx: Context): Activity? {
        var c = ctx
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    /** Null when signed in, otherwise a message for the person. */
    suspend fun signIn(ctx: Context): String? {
        val act = activityOf(ctx) ?: return "לא ניתן לפתוח את חלון ההתחברות"
        val id = ctx.resources.getIdentifier("default_web_client_id", "string", ctx.packageName)
        if (id == 0) return "ההתחברות עם גוגל עדיין לא הוגדרה בפרויקט (צריך google-services.json מעודכן)"
        return try {
            val option = GetGoogleIdOption.Builder()
                .setServerClientId(ctx.getString(id))
                .setFilterByAuthorizedAccounts(false)
                .build()
            val res = CredentialManager.create(act).getCredential(act, GetCredentialRequest.Builder().addCredentialOption(option).build())
            val cred = res.credential
            if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val g = GoogleIdTokenCredential.createFrom(cred.data)
                FirebaseAuth.getInstance().signInWithCredential(GoogleAuthProvider.getCredential(g.idToken, null)).await()
                null
            } else "סוג ההתחברות לא נתמך"
        } catch (e: GetCredentialCancellationException) {
            "ההתחברות בוטלה"
        } catch (e: NoCredentialException) {
            "לא נמצא חשבון גוגל במכשיר. אפשר להוסיף חשבון בהגדרות הטלפון"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ההתחברות נכשלה: ${e.message}"
        }
    }

    suspend fun signOut(ctx: Context) {
        FirebaseAuth.getInstance().signOut()
        try { CredentialManager.create(ctx).clearCredentialState(ClearCredentialStateRequest()) } catch (_: Exception) { }
    }
}

data class Person(val uid: String, val name: String, val role: Role, val email: String?)

/**
 * Family membership. A family is families/{code}. Who may enter it is decided by a document per person,
 * families/{code}/access/{uid}, which only an admin (or a valid one-time invitation) can create.
 * Until a person signs in and creates or joins a family this way, the app keeps working in the old shared-code mode.
 */
object Access {
    private const val PREFS = "hub"
    private val fs get() = FirebaseFirestore.getInstance()
    val role = MutableStateFlow<Role?>(Role.ADMIN)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun fam(code: String) = fs.collection("families").document(code)

    /** True once this phone works with a signed-in account and roles. */
    fun secure(ctx: Context) = prefs(ctx).getBoolean("secure", false)

    /** A shared screen (TV) paired by a parent: reads the family's schedule without a personal account. */
    fun display(ctx: Context) = prefs(ctx).getBoolean("display", false)

    /** The pairing codes a TV shows live under families/_pairing/codes/{code}. */
    fun pairingRef(code: String) = fs.collection("families").document("_pairing").collection("codes").document(code)

    /** A parent enters the code shown on the TV: the TV becomes a read-only screen of this family. Null = ok. */
    suspend fun pairDisplay(ctx: Context, code: String): String? {
        val clean = code.filter { it.isDigit() }
        if (clean.length != 6) return "הקוד צריך להיות 6 ספרות"
        val family = Sync.familyCode(ctx) ?: return "קודם מחברים את המשפחה"
        Sync.familyRef(ctx) ?: return "אין חיבור"
        return try {
            // Read from the server itself (never a cached answer). TVs on an older version showed the two halves of
            // the code swapped ("123 456" as "456 123"), so the swapped code is tried too.
            val swapped = clean.substring(3) + clean.substring(0, 3)
            var ref = pairingRef(clean)
            var snap = ref.get(com.google.firebase.firestore.Source.SERVER).await()
            if (!snap.exists()) {
                val alt = pairingRef(swapped).get(com.google.firebase.firestore.Source.SERVER).await()
                if (alt.exists()) { ref = alt.reference; snap = alt }
            }
            var tries = 0
            while (!snap.exists() && tries < 2) {
                kotlinx.coroutines.delay(2000)
                snap = ref.get(com.google.firebase.firestore.Source.SERVER).await()
                tries++
            }
            // Codes are for a few minutes of pairing, not forever.
            val age = System.currentTimeMillis() - (snap.getLong("createdAt") ?: 0L)
            if (snap.exists() && age > 2 * 60 * 60_000L) return "הקוד ישן. בטלוויזיה לוחצים OK לקוד חדש"
            if (!snap.exists()) {
                val project = com.google.firebase.FirebaseApp.getInstance().options.projectId
                val u = FirebaseAuth.getInstance().currentUser
                val who = (u?.providerData?.lastOrNull()?.providerId ?: "none") + " " + (u?.uid?.take(5) ?: "-")
                return "הקוד לא נמצא. בדקו שהקוד זהה למסך. אם כן: בטלוויזיה לוחצים OK לקוד חדש ומנסים שוב.\n" +
                    "פרטים: $project · $who"
            }
            val uid = snap.getString("uid") ?: return "הקוד לא תקין"
            if (secure(ctx)) {
                fam(family).collection("access").document(uid).set(
                    mapOf("role" to Role.VIEWER.key, "name" to "📺 מסך משפחתי", "joinedAt" to Timestamp.now(), "device" to true)
                ).await()
            }
            ref.update(mapOf("family" to family, "secure" to secure(ctx), "by" to (FirebaseAuth.getInstance().currentUser?.uid ?: ""))).await()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "החיבור נכשל: ${e.message}"
        }
    }

    /** Call at startup: in the old mode everybody is treated as an admin. */
    fun load(ctx: Context) {
        role.value = if (!secure(ctx)) Role.ADMIN else Role.of(prefs(ctx).getString("role", null))
    }

    private fun save(ctx: Context, family: String, r: Role?) {
        prefs(ctx).edit().putString("family", family).putBoolean("secure", true).putString("role", r?.key).apply()
        role.value = r
    }

    /** Creates a family (or takes over an existing shared-code family) with this account as its admin. Null = ok. */
    suspend fun createFamily(ctx: Context, existingCode: String? = null, myName: String? = null): String? {
        val u = Account.user() ?: return "צריך להתחבר עם גוגל קודם"
        val code = existingCode?.trim()?.uppercase() ?: Sync.newCode()
        return try {
            val now = Timestamp.now()
            val b = fs.batch()
            b.set(fam(code), mapOf("ownerUid" to u.uid, "createdAt" to now))
            b.set(
                fam(code).collection("access").document(u.uid),
                mapOf("role" to Role.ADMIN.key, "name" to (myName ?: Account.name()), "email" to u.email, "joinedAt" to now)
            )
            b.commit().await()
            Sync.setFamily(ctx, code)
            save(ctx, code, Role.ADMIN)
            Sync.setDeviceName(ctx, myName ?: prefs(ctx).getString("me_name", null) ?: Account.name())
            remember(ctx)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (existingCode != null) "לא ניתן לקחת את המשפחה הקיימת. ייתכן שכבר יש לה מנהל, או שחוקי האבטחה עוד לא פורסמו (${e.message})"
            else "יצירת המשפחה נכשלה: ${e.message}"
        }
    }

    /** Joins with a code of the form FAMILY-INVITE. Null = ok. */
    suspend fun join(ctx: Context, raw: String): String? {
        val u = Account.user() ?: return "צריך להתחבר עם גוגל קודם"
        val (code, inv) = il.family.hub.sched.inviteCode(raw)?.split('-') ?: return "לא מצאתי קוד הזמנה בטקסט"
        return try {
            val inviteRef = fam(code).collection("invites").document(inv)
            val snap = inviteRef.get().await()
            if (!snap.exists()) return "ההזמנה לא נמצאה"
            if (snap.getBoolean("used") == true) return "ההזמנה כבר נוצלה"
            val exp = snap.getTimestamp("expiresAt")
            if (exp != null && exp.toDate().before(Date())) return "ההזמנה פגה. בקשו הזמנה חדשה"
            val r = Role.of(snap.getString("role")) ?: return "ההזמנה לא תקינה"
            val label = snap.getString("name").orEmpty().ifBlank { Account.name() }
            val b = fs.batch()
            b.set(
                fam(code).collection("access").document(u.uid),
                mapOf("role" to r.key, "name" to label, "email" to u.email, "inviteCode" to inv, "joinedAt" to Timestamp.now())
            )
            b.update(inviteRef, mapOf("used" to true, "usedBy" to u.uid))
            b.commit().await()
            Sync.setFamily(ctx, code)
            save(ctx, code, r)
            Sync.setDeviceName(ctx, label)
            remember(ctx)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ההצטרפות נכשלה: ${e.message}"
        }
    }

    /** Re-reads this person's role (an admin may have changed or removed it). Keeps the old one when offline. */
    suspend fun refresh(ctx: Context) {
        val u = Account.user() ?: return
        val code = Sync.familyCode(ctx) ?: return
        if (!secure(ctx)) return
        try {
            val snap = fam(code).collection("access").document(u.uid).get().await()
            val r = if (snap.exists()) Role.of(snap.getString("role")) else null
            prefs(ctx).edit().putString("role", r?.key).apply()
            role.value = r
            if (r != null) remember(ctx)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { }
    }

    /** Notes which family this account belongs to (people/{uid}), so a new or reset phone finds it after signing in. */
    private suspend fun remember(ctx: Context) {
        val u = Account.user() ?: return
        val code = Sync.familyCode(ctx) ?: return
        val mark = "${u.uid}:$code"
        if (prefs(ctx).getString("people_saved", null) == mark) return
        try {
            kotlinx.coroutines.withTimeoutOrNull(5_000) {
                fs.collection("people").document(u.uid).set(mapOf("family" to code)).await()
                prefs(ctx).edit().putString("people_saved", mark).apply()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { } // the rules on the server may be older than the app
    }

    /** After signing in on a phone without a family: returns to the family this account is already in. True = found. */
    suspend fun restore(ctx: Context): Boolean {
        val u = Account.user() ?: return false
        if (Sync.familyCode(ctx) != null) return false
        return try {
            kotlinx.coroutines.withTimeoutOrNull(10_000) {
                val code = fs.collection("people").document(u.uid).get().await().getString("family") ?: return@withTimeoutOrNull false
                val a = fam(code).collection("access").document(u.uid).get().await()
                val r = Role.of(a.getString("role")) ?: return@withTimeoutOrNull false
                save(ctx, code, r)
                Sync.setDeviceName(ctx, a.getString("name").orEmpty().ifBlank { Account.name() })
                true
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { false }
    }

    suspend fun people(ctx: Context): List<Person> {
        val code = Sync.familyCode(ctx) ?: return emptyList()
        val me = Account.user()?.uid
        return try {
            fam(code).collection("access").get().await().documents.mapNotNull { d ->
                val r = Role.of(d.getString("role")) ?: return@mapNotNull null
                Person(d.id, d.getString("name").orEmpty().ifBlank { d.getString("email").orEmpty() }, r, d.getString("email"))
            }.sortedWith(compareBy({ it.uid != me }, { it.role.ordinal }, { it.name }))
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun setRole(ctx: Context, uid: String, r: Role): Boolean = try {
        val code = Sync.familyCode(ctx) ?: return false
        fam(code).collection("access").document(uid).update("role", r.key).await()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) { false }

    suspend fun remove(ctx: Context, uid: String): Boolean = try {
        val code = Sync.familyCode(ctx) ?: return false
        fam(code).collection("access").document(uid).delete().await()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) { false }

    /** One-time invitation valid for a week. Returns the code to send (FAMILY-INVITE), or null on failure. */
    suspend fun invite(ctx: Context, r: Role, label: String): String? {
        val u = Account.user() ?: return null
        val code = Sync.familyCode(ctx) ?: return null
        val inv = Sync.newCode().take(8)
        return try {
            val exp = Timestamp(Date(System.currentTimeMillis() + 7L * 24 * 3600 * 1000))
            fam(code).collection("invites").document(inv).set(
                mapOf(
                    "role" to r.key, "name" to label.trim(), "createdBy" to u.uid,
                    "createdAt" to Timestamp.now(), "expiresAt" to exp, "used" to false
                )
            ).await()
            "$code-$inv"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
    }

    /**
     * Leaves the family: removes this person's access and everything of the family from the phone, so nothing of it
     * can slip into another family later. Call [restartApp] right after (the screens still hold the old data).
     */
    suspend fun leave(ctx: Context) {
        val u = Account.user()
        val code = Sync.familyCode(ctx)
        Sync.stop()
        FamilyChat.stop()
        FamilyConfig.stop()
        try { Sos.stop(ctx) } catch (_: Exception) { }
        if (u != null && code != null && secure(ctx)) {
            // The push registration first: without access it can no longer be deleted.
            for (ref in listOf(
                fam(code).collection("devices").document(u.uid),
                fam(code).collection("access").document(u.uid),
                fs.collection("people").document(u.uid)
            )) try { kotlinx.coroutines.withTimeoutOrNull(5_000) { ref.delete().await() } } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
        il.family.hub.data.AppDb.get(ctx).clearAllTables()
        for (f in listOf(PREFS, "places", "route", "weather", "sos", "nearby", "famconf"))
            ctx.getSharedPreferences(f, Context.MODE_PRIVATE).edit().clear().commit()
        role.value = null
    }

    /** Opens the app again from the start. */
    fun restartApp(ctx: Context) {
        val c = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.component ?: return
        ctx.startActivity(android.content.Intent.makeRestartActivityTask(c))
        Runtime.getRuntime().exit(0)
    }
}
