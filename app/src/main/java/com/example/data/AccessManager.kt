package com.example.data

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateConfig(
    val updateCommand: String = "",
    val latestVersionCode: Int = 0,
    val updateUrl: String = AccessManager.TELEGRAM_URL,
    val updateTitle: String = "",
    val updateMessage: String = "",
    val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    val currentVersionName: String = BuildConfig.VERSION_NAME
) {
    val isUpdateRequired: Boolean
        get() = updateCommand.trim().equals("Update", ignoreCase = true) &&
            latestVersionCode > currentVersionCode
}

class AccessManager(context: Context) {

    companion object {
        private const val TAG = "AccessManager"
        private const val PREFS_NAME = "moviefun_firebase_prefs"
        private const val KEY_CACHED_SMART_LINK = "firebase_smart_link_url"
        private const val KEY_CACHED_UPDATE_COMMAND = "firebase_update_command"
        private const val KEY_CACHED_LATEST_VERSION_CODE = "firebase_latest_version_code"
        private const val KEY_CACHED_UPDATE_URL = "firebase_update_url"
        private const val KEY_CACHED_UPDATE_TITLE = "firebase_update_title"
        private const val KEY_CACHED_UPDATE_MESSAGE = "firebase_update_message"

        // Firebase Web/RTDB Config provided by user
        private const val FIREBASE_API_KEY = "AIzaSyA3_Vo9bHv0VdRTE_df8IuCdenPj7Wmo6k"
        private const val FIREBASE_APP_ID = "1:1065286699951:web:8355cd50973723001abd5a"
        private const val FIREBASE_DB_URL = "https://movie-fun-box-default-rtdb.firebaseio.com"
        private const val FIREBASE_PROJECT_ID = "movie-fun-box"
        private const val FIREBASE_STORAGE_BUCKET = "movie-fun-box.firebasestorage.app"
        private const val FIREBASE_SENDER_ID = "1065286699951"

        private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        // Strictly populated from Firebase Realtime Database (no hardcoded fallback link)
        private val _dynamicSmartLink = MutableStateFlow("")
        val dynamicSmartLink: StateFlow<String> = _dynamicSmartLink.asStateFlow()

        private val _isFetchingLink = MutableStateFlow(false)
        val isFetchingLink: StateFlow<Boolean> = _isFetchingLink.asStateFlow()

        private val _appUpdateConfig = MutableStateFlow(AppUpdateConfig())
        val appUpdateConfig: StateFlow<AppUpdateConfig> = _appUpdateConfig.asStateFlow()

        @Volatile
        private var isListenerAttached = false

        @Volatile
        private var persistenceConfigured = false

        // Ad countdown timer in seconds (20 seconds as configured)
        const val AD_TIMER_SECONDS = 20
        const val TELEGRAM_URL = "https://t.me/+Z7rN0w2TOhg0ZWI1"

        private fun ensureFirebaseInitialized(appContext: Context): Boolean {
            return try {
                if (FirebaseApp.getApps(appContext).isEmpty()) {
                    val options = FirebaseOptions.Builder()
                        .setApiKey(FIREBASE_API_KEY)
                        .setApplicationId(FIREBASE_APP_ID)
                        .setDatabaseUrl(FIREBASE_DB_URL)
                        .setProjectId(FIREBASE_PROJECT_ID)
                        .setStorageBucket(FIREBASE_STORAGE_BUCKET)
                        .setGcmSenderId(FIREBASE_SENDER_ID)
                        .build()
                    FirebaseApp.initializeApp(appContext, options)
                }
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize FirebaseApp with FirebaseOptions", e)
                false
            }
        }

        private fun loadCachedSettings(appContext: Context) {
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (_dynamicSmartLink.value.isBlank()) {
                val cached = prefs.getString(KEY_CACHED_SMART_LINK, "").orEmpty().trim()
                if (cached.isNotBlank()) {
                    _dynamicSmartLink.value = cached
                }
            }

            val cachedCommand = prefs.getString(KEY_CACHED_UPDATE_COMMAND, "").orEmpty().trim()
            val cachedVersion = prefs.getInt(KEY_CACHED_LATEST_VERSION_CODE, 0)
            val cachedUrl = prefs.getString(KEY_CACHED_UPDATE_URL, TELEGRAM_URL)
                .orEmpty().trim().ifBlank { TELEGRAM_URL }
            val cachedTitle = prefs.getString(KEY_CACHED_UPDATE_TITLE, "").orEmpty().trim()
            val cachedMessage = prefs.getString(KEY_CACHED_UPDATE_MESSAGE, "").orEmpty().trim()

            _appUpdateConfig.value = AppUpdateConfig(
                updateCommand = cachedCommand,
                latestVersionCode = cachedVersion,
                updateUrl = cachedUrl,
                updateTitle = cachedTitle,
                updateMessage = cachedMessage
            )
        }

        fun initFirebaseListener(context: Context) {
            val appContext = context.applicationContext
            loadCachedSettings(appContext)

            if (!ensureFirebaseInitialized(appContext)) return

            if (!isListenerAttached) {
                try {
                    val database = FirebaseDatabase.getInstance(FIREBASE_DB_URL)
                    if (!persistenceConfigured) {
                        persistenceConfigured = true
                        try {
                            database.setPersistenceEnabled(true)
                        } catch (_: Exception) {
                            // Persistence may already be enabled
                        }
                    }

                    val settingsRef = database.getReference("settings")
                    settingsRef.keepSynced(true)
                    settingsRef.addValueEventListener(object : ValueEventListener {
                        override fun onDataChange(snapshot: DataSnapshot) {
                            val link = snapshot.child("smartLinkUrl").getValue(String::class.java)
                                ?.trim().orEmpty()
                            if (link.isNotBlank()) {
                                updateSmartLink(appContext, link)
                                Log.i(TAG, "Realtime smartLinkUrl synced: $link")
                            }

                            val updateCommand = parseSnapshotString(snapshot.child("updateCommand"))
                            val latestVersionCode = parseSnapshotInt(snapshot.child("latestVersionCode"))
                            val updateUrl = parseSnapshotString(snapshot.child("updateUrl"))
                                .ifBlank { TELEGRAM_URL }
                            val updateTitle = parseSnapshotString(snapshot.child("updateTitle"))
                            val updateMessage = parseSnapshotString(snapshot.child("updateMessage"))

                            updateAppUpdateConfig(
                                appContext = appContext,
                                config = AppUpdateConfig(
                                    updateCommand = updateCommand,
                                    latestVersionCode = latestVersionCode,
                                    updateUrl = updateUrl,
                                    updateTitle = updateTitle,
                                    updateMessage = updateMessage
                                )
                            )
                            Log.i(
                                TAG,
                                "Realtime update config synced: cmd=$updateCommand, latestCode=$latestVersionCode, localCode=${BuildConfig.VERSION_CODE}"
                            )
                        }

                        override fun onCancelled(error: DatabaseError) {
                            Log.e(TAG, "Firebase listener cancelled", error.toException())
                        }
                    })
                    isListenerAttached = true
                } catch (e: Exception) {
                    Log.e(TAG, "Error attaching Firebase listener", e)
                }
            }

            // Also perform an immediate REST fetch so settings & update check are ready in milliseconds
            ioScope.launch {
                refreshRemoteSettings(appContext)
            }
        }

        private fun parseSnapshotString(snapshot: DataSnapshot): String {
            return when (val raw = snapshot.value) {
                is String -> raw.trim()
                is Number, is Boolean -> raw.toString().trim()
                else -> ""
            }
        }

        private fun parseSnapshotInt(snapshot: DataSnapshot): Int {
            return when (val raw = snapshot.value) {
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull() ?: 0
                else -> 0
            }
        }

        private fun parseJsonInt(json: JSONObject, key: String): Int {
            if (!json.has(key) || json.isNull(key)) return 0
            return when (val raw = json.opt(key)) {
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull() ?: 0
                else -> 0
            }
        }

        suspend fun refreshRemoteSettings(context: Context) {
            val appContext = context.applicationContext
            _isFetchingLink.value = true
            withContext(Dispatchers.IO) {
                try {
                    val url = URL("$FIREBASE_DB_URL/settings.json")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 6000
                        readTimeout = 6000
                    }
                    try {
                        if (conn.responseCode in 200..299) {
                            val raw = conn.inputStream.bufferedReader().use { it.readText() }.trim()
                            if (raw.isNotEmpty() && raw != "null") {
                                val json = JSONObject(raw)
                                val cleanLink = json.optString("smartLinkUrl", "").trim()
                                if (cleanLink.isNotBlank()) {
                                    updateSmartLink(appContext, cleanLink)
                                    Log.i(TAG, "REST smartLinkUrl synced: $cleanLink")
                                }

                                val updateCommand = if (json.isNull("updateCommand")) "" else json.optString("updateCommand", "").trim()
                                val latestVersionCode = parseJsonInt(json, "latestVersionCode")
                                val updateUrl = if (json.isNull("updateUrl")) {
                                    TELEGRAM_URL
                                } else {
                                    json.optString("updateUrl", "").trim().ifBlank { TELEGRAM_URL }
                                }
                                val updateTitle = if (json.isNull("updateTitle")) "" else json.optString("updateTitle", "").trim()
                                val updateMessage = if (json.isNull("updateMessage")) "" else json.optString("updateMessage", "").trim()

                                updateAppUpdateConfig(
                                    appContext = appContext,
                                    config = AppUpdateConfig(
                                        updateCommand = updateCommand,
                                        latestVersionCode = latestVersionCode,
                                        updateUrl = updateUrl,
                                        updateTitle = updateTitle,
                                        updateMessage = updateMessage
                                    )
                                )
                            }
                        }
                    } finally {
                        conn.disconnect()
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "REST settings fetch failed", e)
                } finally {
                    _isFetchingLink.value = false
                }
            }
        }

        suspend fun fetchSmartLinkDirect(context: Context): String {
            refreshRemoteSettings(context)
            return _dynamicSmartLink.value
        }

        private fun updateSmartLink(appContext: Context, link: String) {
            _dynamicSmartLink.value = link
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CACHED_SMART_LINK, link)
                .apply()
        }

        private fun updateAppUpdateConfig(appContext: Context, config: AppUpdateConfig) {
            _appUpdateConfig.value = config
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CACHED_UPDATE_COMMAND, config.updateCommand)
                .putInt(KEY_CACHED_LATEST_VERSION_CODE, config.latestVersionCode)
                .putString(KEY_CACHED_UPDATE_URL, config.updateUrl)
                .putString(KEY_CACHED_UPDATE_TITLE, config.updateTitle)
                .putString(KEY_CACHED_UPDATE_MESSAGE, config.updateMessage)
                .apply()
        }

        fun getSmartLink(): String {
            return _dynamicSmartLink.value
        }
    }

    init {
        initFirebaseListener(context)
    }

    // Per-session unlock: user must watch an ad each time they exit and re-enter the app
    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    fun checkAccessValid(): Boolean {
        return _isUnlocked.value
    }

    fun unlockSession() {
        _isUnlocked.value = true
    }

    fun lockSession() {
        _isUnlocked.value = false
    }
}
