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
    val owner: String = ""
)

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

@Database(entities = [Coupon::class, CouponUse::class, Delivery::class], version = 2, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun coupons(): CouponDao
    abstract fun deliveries(): DeliveryDao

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
