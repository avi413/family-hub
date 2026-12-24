package il.family.hub.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "coupons", indices = [Index(value = ["hash"], unique = true)])
data class Coupon(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val store: String,
    val code: String?,
    val initialAmount: Double?,
    val remaining: Double?,
    val expiry: Long?,
    val rawText: String,
    val hash: String,
    val createdAt: Long,
    val used: Boolean = false,
    val lastNotified: Long = 0,
    val updatedAt: Long = 0,
    val owner: String = "",
    /** Data of the voucher's barcode or QR code (so the cashier can scan it from the phone) and its ZXing format name. */
    val barcode: String? = null,
    val barcodeFormat: String? = null,
    /** Extra details printed with the code, for example the card's expiry and CVV. */
    val note: String = "",
    /** History of the voucher, one line per event: time, who, what (tab separated). Shared with the family. */
    val log: String = "",
    /**
     * Who else sees it besides the parents and whoever added it (owner, Dec 2026): account ids separated by commas,
     * or [ALL_VIEWERS] for the whole family. Empty = parents and the adder only. Only a parent changes it.
     */
    val viewers: String = "",
    /** The account that added it (it always sees it). "" for vouchers from before. */
    val ownerUid: String = ""
)

const val ALL_VIEWERS = "*"

fun Coupon.viewerList(): List<String> = viewers.split(',').map { it.trim() }.filter { it.isNotBlank() }

/** Parents see every voucher; anyone else only what they added or what a parent shared with them (by account id). */
fun Coupon.visibleTo(parent: Boolean, myUid: String): Boolean =
    parent || (myUid.isNotBlank() && (ownerUid == myUid || viewerList().any { it == ALL_VIEWERS || it == myUid }))

fun Coupon.logged(who: String, text: String, at: Long = System.currentTimeMillis()): Coupon =
    copy(log = (if (log.isBlank()) "" else log + "\n") + "$at\t${who.replace('\t', ' ')}\t${text.replace('\n', ' ').replace('\t', ' ')}")

fun Coupon.logEntries(): List<Triple<Long, String, String>> = log.lines().mapNotNull { l ->
    val p = l.split('\t')
    if (p.size >= 3) p[0].toLongOrNull()?.let { Triple(it, p[1], p[2]) } else null
}.reversed()

@Entity(tableName = "coupon_uses")
data class CouponUse(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val couponId: Long,
    val amount: Double,
    val usedAt: Long,
    val who: String = ""
)

@Entity(tableName = "deliveries", indices = [Index(value = ["hash"], unique = true)])
data class Delivery(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val carrier: String,
    val pickupPoint: String?,
    val pickupCode: String?,
    val deadline: Long?,
    val rawText: String,
    val hash: String,
    val createdAt: Long,
    val collected: Boolean = false,
    val collectedAt: Long = 0,
    val lastNotified: Long = 0,
    val updatedAt: Long = 0,
    val owner: String = "",
    val collectedBy: String = ""
)

@Entity(tableName = "activities", indices = [Index(value = ["key"], unique = true)])
data class Activity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String,
    val name: String,
    val who: String,
    /** 0 = fixed weekly, 1 = flexible (every occurrence is a separate session), 2 = school lesson */
    val kind: Int,
    /** Sunday = 0 .. Saturday = 6 (fixed only) */
    val weekday: Int = 0,
    val startMin: Int = 0,
    val endMin: Int = 0,
    val place: String = "",
    /** "" = not decided, "alone", or a person's name */
    val defDrop: String = "",
    val defPickup: String = "",
    /** The way there is on foot with an escort (no car, no drive time); the escort is the one in defDrop / defPickup */
    val walk: Boolean = false,
    /** What to take: school equipment of a lesson, or things for a weekly class */
    val note: String = "",
    val updatedAt: Long = 0,
    val owner: String = ""
)

@Entity(tableName = "sessions", indices = [Index(value = ["key"], unique = true), Index(value = ["activityKey"])])
data class Session(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String,
    val activityKey: String,
    /** epoch day */
    val date: Long,
    val startMin: Int,
    val endMin: Int,
    val dropoff: String = "",
    val pickup: String = "",
    val note: String = "",
    val cancelled: Boolean = false,
    val updatedAt: Long = 0
)

@Entity(tableName = "members", indices = [Index(value = ["key"], unique = true)])
data class Member(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String,
    val name: String,
    /** "parent" or "child" */
    val role: String,
    val updatedAt: Long = 0
)

@Entity(tableName = "chores", indices = [Index(value = ["key"], unique = true)])
data class Chore(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String,
    val name: String,
    /** default person ("" = nobody yet) */
    val assignee: String = "",
    /** bit i = weekday i (Sunday = 0); 0 = variable chore, added one occurrence at a time */
    val days: Int = 0,
    /** reminder time, minutes after midnight */
    val timeMin: Int = 18 * 60,
    val updatedAt: Long = 0
)

/** A single occurrence of a chore: who does it this time, and whether it is done. */
@Entity(tableName = "chore_items", indices = [Index(value = ["key"], unique = true), Index(value = ["choreKey"])])
data class ChoreItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String,
    val choreKey: String,
    val date: Long,
    val assignee: String = "",
    val done: Boolean = false,
    val doneBy: String = "",
    val updatedAt: Long = 0
)

@Entity(tableName = "birthdays", indices = [Index(value = ["key"], unique = true)])
data class Birthday(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String,
    val name: String,
    val month: Int,
    val day: Int,
    /** 0 = unknown */
    val year: Int = 0,
    val updatedAt: Long = 0
)

@Dao
interface CouponDao {
    @Query("SELECT * FROM coupons ORDER BY used ASC, expiry IS NULL ASC, expiry ASC")
    fun all(): Flow<List<Coupon>>

    @Query("SELECT * FROM coupons WHERE used = 0")
    suspend fun active(): List<Coupon>

    @Query("SELECT * FROM coupons")
    suspend fun everything(): List<Coupon>

    @Query("SELECT * FROM coupons WHERE hash = :h LIMIT 1")
    suspend fun byHash(h: String): Coupon?

    @Query("SELECT * FROM coupon_uses WHERE couponId = :id ORDER BY usedAt ASC")
    suspend fun usesFor(id: Long): List<CouponUse>

    @Query("DELETE FROM coupon_uses WHERE couponId = :id")
    suspend fun deleteUses(id: Long)

    @Query("SELECT * FROM coupon_uses ORDER BY usedAt DESC")
    fun allUses(): Flow<List<CouponUse>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(c: Coupon): Long

    @Insert
    suspend fun insertUse(u: CouponUse)

    @Update
    suspend fun update(c: Coupon)

    @Delete
    suspend fun delete(c: Coupon)
}

@Dao
interface DeliveryDao {
    @Query("SELECT * FROM deliveries ORDER BY collected ASC, createdAt DESC")
    fun all(): Flow<List<Delivery>>

    @Query("SELECT * FROM deliveries WHERE collected = 0 ORDER BY createdAt DESC")
    suspend fun waiting(): List<Delivery>

    @Query("SELECT * FROM deliveries")
    suspend fun everything(): List<Delivery>

    @Query("SELECT * FROM deliveries WHERE hash = :h LIMIT 1")
    suspend fun byHash(h: String): Delivery?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(d: Delivery): Long

    @Update
    suspend fun update(d: Delivery)

    @Delete
    suspend fun delete(d: Delivery)
}

@Dao
interface ActivityDao {
    @Query("SELECT * FROM activities")
    fun all(): Flow<List<Activity>>

    @Query("SELECT * FROM activities")
    suspend fun everything(): List<Activity>

    @Query("SELECT * FROM activities WHERE `key` = :k LIMIT 1")
    suspend fun byKey(k: String): Activity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(a: Activity): Long

    @Update
    suspend fun update(a: Activity)

    @Delete
    suspend fun delete(a: Activity)
}

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions")
    fun all(): Flow<List<Session>>

    @Query("SELECT * FROM sessions")
    suspend fun everything(): List<Session>

    @Query("SELECT * FROM sessions WHERE `key` = :k LIMIT 1")
    suspend fun byKey(k: String): Session?

    @Query("SELECT * FROM sessions WHERE activityKey = :k")
    suspend fun forActivity(k: String): List<Session>

    @Query("DELETE FROM sessions WHERE activityKey = :k")
    suspend fun deleteForActivity(k: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(s: Session): Long

    @Update
    suspend fun update(s: Session)

    @Delete
    suspend fun delete(s: Session)
}

@Dao
interface MemberDao {
    @Query("SELECT * FROM members ORDER BY role ASC, name ASC")
    fun all(): Flow<List<Member>>

    @Query("SELECT * FROM members")
    suspend fun everything(): List<Member>

    @Query("SELECT * FROM members WHERE `key` = :k LIMIT 1")
    suspend fun byKey(k: String): Member?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(m: Member): Long

    @Update
    suspend fun update(m: Member)

    @Delete
    suspend fun delete(m: Member)
}

@Dao
interface ChoreDao {
    @Query("SELECT * FROM chores")
    fun all(): Flow<List<Chore>>

    @Query("SELECT * FROM chores")
    suspend fun everything(): List<Chore>

    @Query("SELECT * FROM chores WHERE `key` = :k LIMIT 1")
    suspend fun byKey(k: String): Chore?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(c: Chore): Long

    @Update
    suspend fun update(c: Chore)

    @Delete
    suspend fun delete(c: Chore)
}

@Dao
interface ChoreItemDao {
    @Query("SELECT * FROM chore_items")
    fun all(): Flow<List<ChoreItem>>

    @Query("SELECT * FROM chore_items")
    suspend fun everything(): List<ChoreItem>

    @Query("SELECT * FROM chore_items WHERE `key` = :k LIMIT 1")
    suspend fun byKey(k: String): ChoreItem?

    @Query("SELECT * FROM chore_items WHERE choreKey = :k")
    suspend fun forChore(k: String): List<ChoreItem>

    @Query("DELETE FROM chore_items WHERE choreKey = :k")
    suspend fun deleteForChore(k: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(i: ChoreItem): Long

    @Update
    suspend fun update(i: ChoreItem)

    @Delete
    suspend fun delete(i: ChoreItem)
}

@Dao
interface BirthdayDao {
    @Query("SELECT * FROM birthdays")
    fun all(): Flow<List<Birthday>>

    @Query("SELECT * FROM birthdays")
    suspend fun everything(): List<Birthday>

    @Query("SELECT * FROM birthdays WHERE `key` = :k LIMIT 1")
    suspend fun byKey(k: String): Birthday?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(b: Birthday): Long

    @Update
    suspend fun update(b: Birthday)

    @Delete
    suspend fun delete(b: Birthday)
}

@Database(entities = [Coupon::class, CouponUse::class, Delivery::class, Activity::class, Session::class, Member::class, Chore::class, ChoreItem::class, Birthday::class], version = 9, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun coupons(): CouponDao
    abstract fun deliveries(): DeliveryDao
    abstract fun activities(): ActivityDao
    abstract fun sessions(): SessionDao
    abstract fun members(): MemberDao
    abstract fun chores(): ChoreDao
    abstract fun choreItems(): ChoreItemDao
    abstract fun birthdays(): BirthdayDao

    companion object {
        @Volatile
        private var instance: AppDb? = null

        fun get(ctx: Context): AppDb =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(ctx.applicationContext, AppDb::class.java, "hub.db")
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
    }
}
