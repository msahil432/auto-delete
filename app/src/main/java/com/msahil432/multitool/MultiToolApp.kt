package com.msahil432.multitool

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import com.msahil432.multitool.data.AppDatabase
import com.msahil432.multitool.tracking.UsageCollectorWorker
import com.msahil432.multitool.util.Breadcrumbs
import io.sentry.Sentry
import io.sentry.SentryReplayOptions.SentryReplayQuality
import io.sentry.android.core.SentryAndroid
import io.sentry.android.core.SentryAndroidOptions
import io.sentry.protocol.User
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.UUID

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Wallpaper-rotation settings. A separate file so it can be excluded from backup (spec 27, D3). */
val Context.wallpaperDataStore: DataStore<Preferences> by preferencesDataStore(name = "wallpaper_settings")

/**
 * Application class responsible for initializing Sentry error tracking, Room database instance,
 * periodic workers, and strict mode controllers.
 */
class MultiToolApp : Application() {
    private var _database: AppDatabase? = null
    val database: AppDatabase
        get() {
            return _database ?: synchronized(this) {
                _database ?: Room.databaseBuilder(
                    this,
                    AppDatabase::class.java,
                    "multi_tool_db" // DB file name kept as-is (see 01-rename-package.md decision)
                )
                    .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build().also { _database = it }
            }
        }

    override fun onCreate() {
        super.onCreate()

        initSentry()

        Breadcrumbs.record(
            category = Breadcrumbs.CAT_SYSTEM,
            message = "MultiToolApp onCreate: application initialized",
            data = mapOf("sentryConfigured" to BuildConfig.SENTRY_DSN.isNotBlank())
        )

        UsageCollectorWorker.schedule(this)

        val settingsRepo = com.msahil432.multitool.data.SettingsRepository(dataStore)
        com.msahil432.multitool.blocking.StrictModeController.init(this, settingsRepo)

        // Reset any failed or orphaned TRANSCODING jobs from a crash/failure back to PENDING (skip in unit tests)
        if (android.os.Build.FINGERPRINT != "robolectric") {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val downloadRepo = com.msahil432.multitool.data.DownloadRepository(database.downloadDao())
                    downloadRepo.resetFailedAndOrphanedTranscodes()
                    com.msahil432.multitool.downloader.H265TranscodeWorker.scheduleNextTranscodeIfAvailable(this@MultiToolApp)
                } catch (e: Exception) {
                    Sentry.captureException(e)
                }
            }
        }
    }

    /** Closes the persistent Room database instance if initialized. */
    fun closeDatabase() {
        synchronized(this) {
            _database?.close()
            _database = null
        }
    }

    override fun onTerminate() {
        super.onTerminate()
        closeDatabase()
    }

    private fun initSentry() {
        // Sentry auto-initializes via ContentProvider using the manifest DSN
        // (io.sentry.dsn meta-data) BEFORE Application.onCreate() — this catches
        // crashes that occur during class loading or early initialization.
        //
        // This manual init applies custom options on top of the auto-init.
        // If the DSN is empty (local dev without config), Sentry stays inactive.
        val dsn = BuildConfig.SENTRY_DSN
        if (dsn.isNotBlank()) {
            SentryAndroid.init(this) { options: SentryAndroidOptions ->
                options.dsn = dsn

                // Performance tracing — safe to sample 100% at our volume
                options.tracesSampleRate = 1.0

                // Session Replay (optional) — small free quota, useful at low volume
                options.sessionReplay.onErrorSampleRate = 1.0
                options.sessionReplay.sessionSampleRate = 0.5

                // This will reduce screenshot compression to 10 and bitrate to 50kbps
                options.sessionReplay.quality = SentryReplayQuality.LOW // defaults to MEDIUM

                // Only enable debug logging locally, never in release
                options.isDebug = BuildConfig.DEBUG

                // Attaches screenshots on crash (optional, helps debugging)
                options.isAttachScreenshot = true
            }

            // Set anonymous installation UUID so Sentry aggregates unique affected users
            val user = User().apply {
                id = getOrCreateInstallationId()
            }
            Sentry.setUser(user)
        }
    }

    /**
     * Returns a persistent anonymous installation UUID for Sentry user aggregation.
     * Persisted in SharedPreferences so it is synchronously available during early app startup.
     */
    private fun getOrCreateInstallationId(): String {
        val prefs = getSharedPreferences("app_install_meta", Context.MODE_PRIVATE)
        var installId = prefs.getString("install_id", null)
        if (installId.isNullOrBlank()) {
            installId = UUID.randomUUID().toString()
            prefs.edit().putString("install_id", installId).apply()
        }
        return installId
    }
}

