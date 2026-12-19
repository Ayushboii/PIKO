package moe.rukamori.archivetune.access

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

sealed interface RedeemAccessCheck {
    data object LegacyInstall : RedeemAccessCheck
    data object NoCode : RedeemAccessCheck
    data object Expired : RedeemAccessCheck
    data class Active(val expiresAt: Long, val parentName: String) : RedeemAccessCheck
}

sealed interface RedeemResult {
    data class Success(val expiresAt: Long, val parentName: String) : RedeemResult
    data object Invalid : RedeemResult
    data object AlreadyUsed : RedeemResult
    data object NetworkError : RedeemResult
}

object RedeemAccessManager {
    private const val PreferencesName = "piko_redeem_access"
    private const val InitializedKey = "initialized"
    private const val LegacyInstallKey = "legacy_install"
    private const val CodeHashKey = "active_code_hash"
    private const val ExpiresAtKey = "expires_at"
    private const val ParentNameKey = "parent_name"
    private const val RedeemedHashesKey = "redeemed_hashes"
    private const val CodesUrl =
        "https://raw.githubusercontent.com/AyushBoii/PIKO/main/admin-data/redeem-codes.json"

    private data class CodeRecord(
        val hash: String,
        val parentName: String,
        val durationMillis: Long,
        val active: Boolean,
    )

    suspend fun check(context: Context): RedeemAccessCheck = withContext(Dispatchers.IO) {
        val preferences = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        initializeInstallState(context, preferences)

        if (preferences.getBoolean(LegacyInstallKey, false)) {
            return@withContext RedeemAccessCheck.LegacyInstall
        }

        val hash = preferences.getString(CodeHashKey, null).orEmpty()
        val expiresAt = preferences.getLong(ExpiresAtKey, 0L)
        val parentName = preferences.getString(ParentNameKey, "").orEmpty()
        if (hash.isBlank()) return@withContext RedeemAccessCheck.NoCode
        if (expiresAt <= System.currentTimeMillis()) {
            return@withContext RedeemAccessCheck.Expired
        }

        // The public list lets the admin revoke a code. If GitHub is temporarily
        // unreachable, an already activated code continues until its local expiry.
        val records = fetchRecords() ?: return@withContext RedeemAccessCheck.Active(expiresAt, parentName)
        if (records.none { it.hash == hash && it.active }) {
            clearActiveCode(preferences)
            return@withContext RedeemAccessCheck.Expired
        }
        RedeemAccessCheck.Active(expiresAt, parentName)
    }

    suspend fun redeem(context: Context, input: String): RedeemResult = withContext(Dispatchers.IO) {
        val normalized = input.filter(Char::isLetterOrDigit).uppercase().take(12)
        if (normalized.length != 12) return@withContext RedeemResult.Invalid

        val preferences = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        initializeInstallState(context, preferences)
        val hash = sha256(normalized)
        val usedHashes = preferences.getStringSet(RedeemedHashesKey, emptySet()).orEmpty()
        if (hash in usedHashes) return@withContext RedeemResult.AlreadyUsed

        val records = fetchRecords() ?: return@withContext RedeemResult.NetworkError
        val record = records.firstOrNull { it.hash == hash && it.active }
            ?: return@withContext RedeemResult.Invalid
        if (record.durationMillis <= 0L) return@withContext RedeemResult.Invalid

        val now = System.currentTimeMillis()
        val expiresAt = (now + record.durationMillis).coerceAtLeast(now)
        val updatedHashes = usedHashes.toMutableSet().apply { add(hash) }
        preferences.edit()
            .putString(CodeHashKey, hash)
            .putLong(ExpiresAtKey, expiresAt)
            .putString(ParentNameKey, record.parentName)
            .putStringSet(RedeemedHashesKey, updatedHashes)
            .apply()
        RedeemResult.Success(expiresAt, record.parentName)
    }

    private fun fetchRecords(): List<CodeRecord>? {
        return try {
            val url = URL("$CodesUrl?refresh=${System.currentTimeMillis()}")
            val connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 7_000
                readTimeout = 7_000
                setRequestProperty("Cache-Control", "no-cache")
            }
            try {
                if (connection.responseCode !in 200..299) {
                    return null
                }
                val payload = connection.inputStream.bufferedReader().use { it.readText() }
                val codes = JSONObject(payload).optJSONArray("codes") ?: return emptyList()
                buildList {
                    for (index in 0 until codes.length()) {
                        val entry = codes.optJSONObject(index) ?: continue
                        val hash = entry.optString("hash").lowercase()
                        val duration = entry.optLong("durationMillis", 0L)
                        if (hash.length == 64 && duration > 0L) {
                            add(
                                CodeRecord(
                                    hash = hash,
                                    parentName = entry.optString("parentName").ifBlank { "ASH" },
                                    durationMillis = duration,
                                    active = entry.optBoolean("active", true),
                                ),
                            )
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun initializeInstallState(
        context: Context,
        preferences: android.content.SharedPreferences,
    ) {
        if (preferences.getBoolean(InitializedKey, false)) return
        val packageInfo = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
        }.getOrNull()
        val firstInstall = packageInfo?.firstInstallTime ?: 0L
        val lastUpdate = packageInfo?.lastUpdateTime ?: firstInstall
        // Existing Piko installs keep working after updating. A fresh install has
        // firstInstallTime and lastUpdateTime nearly equal and must redeem a code.
        val isExistingInstall = firstInstall > 0L && lastUpdate - firstInstall > 10 * 60 * 1000L
        preferences.edit()
            .putBoolean(InitializedKey, true)
            .putBoolean(LegacyInstallKey, isExistingInstall)
            .apply()
    }

    private fun clearActiveCode(preferences: android.content.SharedPreferences) {
        preferences.edit()
            .remove(CodeHashKey)
            .remove(ExpiresAtKey)
            .remove(ParentNameKey)
            .apply()
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte) }
}
