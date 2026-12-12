package org.naslnoor

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.telephony.TelephonyManager
import androidx.work.*
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import org.naslnoor.data.*
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class NoorApplication : Application(), SingletonImageLoader.Factory {
    private val real by lazy { NoorDatabase(this) }
    private val demo by lazy { NoorDatabase(this, "nasl-noor-demo.db") }
    private val vault by lazy { AndroidSecretVault(this) }
    val repository by lazy {
        CatalogRepository(real, demo, vault, ParentAccess(vault, real, SystemClock::elapsedRealtime,
            System::currentTimeMillis), YoutubeDataApi(
            country = { runCatching { getSystemService(TelephonyManager::class.java)?.networkCountryIso }.getOrNull() },
            androidIdentity = ::androidIdentity), bundledKey = BuildConfig.BUNDLED_YOUTUBE_KEY)
    }

    override fun onCreate() {
        super.onCreate()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "nasl-noor-cache-expiration", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CacheMaintenanceWorker>(1, TimeUnit.DAYS).build()
        )
    }

    override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        // YouTube thumbnail URLs come from the SQLite data with their own expiration.
        // Keeping image bytes off disk avoids an independent, unbounded API cache.
        .diskCachePolicy(CachePolicy.DISABLED)
        .build()

    @Suppress("DEPRECATION")
    private fun androidIdentity(): Pair<String, String>? = runCatching {
        val signature = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners?.firstOrNull()
        } else {
            packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull()
        } ?: return null
        val sha = MessageDigest.getInstance("SHA-1").digest(signature.toByteArray())
            .joinToString("") { "%02X".format(it) }
        packageName to sha
    }.getOrNull()
}

class CacheMaintenanceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        (applicationContext as NoorApplication).repository.maintain()
        Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        Result.retry()
    }
}
