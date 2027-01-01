// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Olaf Drechsler
//
// This file is part of SleepGuard, free software licensed under the GNU General
// Public License v3.0 or later. See the LICENSE file in the project root.

package com.sleepguard

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import com.sleepguard.ui.theme.SleepGuardTheme

/**
 * Hauptbildschirm der SleepGuard-App (Jetpack Compose, Material 3).
 *
 * Bleibt eine AppCompatActivity, weil die Pro-App-Sprachumschaltung
 * (AppCompatDelegate.setApplicationLocales) den AppCompat-Unterbau braucht.
 * Die gesamte Logik (Einstellungen, Dienststart, Berechtigungen) entspricht
 * der frueheren View-Version; nur die Oberflaeche ist jetzt Compose.
 */
class MainActivity : AppCompatActivity() {

    private var intervalMinutes by mutableIntStateOf(5)
    private var timeoutSeconds by mutableIntStateOf(15)
    private var graceMinutes by mutableIntStateOf(5)
    private var positionIndex by mutableIntStateOf(0)
    private var isRunning by mutableStateOf(false)
    private var showOnboarding by mutableStateOf(false)
    private var permissionTick by mutableIntStateOf(0)
    // Startseite des Welcome-Flows; wird beim Start ohne Rechte auf die
    // passende Berechtigungs-Seite gesetzt.
    private var onboardingStartPage by mutableIntStateOf(0)
    // false = Video (Button + Sperre), true = Audio (Einschlaf-Timer, stoppt Wiedergabe)
    private var audioMode by mutableStateOf(false)

    // Die 8 moeglichen Positionen fuer den roten Kreis
    private val positionKeys = arrayOf(
        "right_center", "left_center", "top_center", "bottom_center",
        "top_right", "top_left", "bottom_right", "bottom_left"
    )

    // Die Sprachliste (Tags + native Autonyme) ist zentral am Dateiende
    // definiert: languageEntries / languageTags / languageLabelsNative.

    private lateinit var overlayPermissionLauncher: ActivityResultLauncher<Intent>
    private lateinit var deviceAdminLauncher: ActivityResultLauncher<Intent>
    private lateinit var batteryOptLauncher: ActivityResultLauncher<Intent>
    private lateinit var notificationPermissionLauncher: ActivityResultLauncher<String>

    // Merkt, ob die Benachrichtigungs-Berechtigung schon einmal abgefragt wurde
    // (zur Erkennung dauerhafter Ablehnung -> dann App-Einstellungen oeffnen).
    private var notificationRequested = false

    companion object {
        private const val PREFS_NAME = "sleepguard_prefs"
        private const val KEY_INTERVAL = "interval_minutes"
        private const val KEY_TIMEOUT = "timeout_seconds"
        private const val KEY_GRACE = "grace_minutes"
        private const val KEY_POSITION = "position_index"
        private const val KEY_MODE = "audio_mode"
        private const val KEY_ONBOARDING_DONE = "onboarding_done"
        private const val KEY_LANG_CHOSEN = "onboarding_lang_chosen"
        private const val KEY_LANG_INDEX = "language_index"
        // Zuletzt angezeigte Onboarding-Seite (Fortsetzen nach App-Neustart).
        private const val KEY_ONB_PAGE = "onboarding_page"
        private const val ONB_LAST_PAGE = 7
        private const val KEY_WELCOME_VERSION = "welcome_version"
        // Erhoehen, um nach einem Update den Welcome-Flow (v.a. die Sprachauswahl)
        // einmalig erneut zu erzwingen. 13 = Afrikaans alphabetisch vor allen
        // lateinischen Namen eingefuegt: dadurch verschieben sich saemtliche Indizes,
        // daher muessen Bestandsnutzer die Sprachauswahl erneut praesentiert bekommen.
        private const val WELCOME_VERSION = 13
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Ab targetSdk 36 erzwingt Android 16 Edge-to-Edge. Explizit aktivieren,
        // damit die System-Bars transparent sind UND ihr Icon-Kontrast automatisch
        // zum hellen/dunklen Theme passt. Die Insets werden in den Screens ueber
        // Scaffold/innerPadding konsumiert, daher ueberlappt nichts.
        enableEdgeToEdge()

        overlayPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { onPermissionResult() }
        deviceAdminLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { onPermissionResult() }
        batteryOptLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { onPermissionResult() }
        notificationPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) {
            // Egal ob gewaehrt oder abgelehnt — der Dienst funktioniert auch
            // ohne sichtbare Benachrichtigung; danach normal weitermachen.
            onPermissionResult()
        }

        loadSettings()
        isRunning = OverlayService.isRunning
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val onboardingDone = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        // Nach einem Update aus einer aelteren Version (gespeicherte welcome_version
        // < aktuell, bei Alt-Nutzern gar nicht gesetzt) den Welcome-Flow einmalig
        // erzwingen. So bekommt der Bestandsnutzer die neu sortierte Sprachauswahl
        // gezeigt, statt evtl. eine unpassende Sprache in der Haupt-GUI.
        val forceLangRepick = onboardingDone &&
            prefs.getInt(KEY_WELCOME_VERSION, 0) < WELCOME_VERSION
        showOnboarding = !onboardingDone || forceLangRepick
        // Beim erzwungenen Re-Pick immer auf der Sprachseite (0) starten; sonst
        // die Sprachseite ueberspringen, falls schon einmal gewaehlt, und beim
        // Erst-Onboarding auf der zuletzt angezeigten Seite weitermachen.
        onboardingStartPage = when {
            forceLangRepick || !prefs.getBoolean(KEY_LANG_CHOSEN, false) -> 0
            !onboardingDone -> prefs.getInt(KEY_ONB_PAGE, 1).coerceIn(1, ONB_LAST_PAGE)
            else -> 1
        }

        setContent {
            SleepGuardTheme {
                if (showOnboarding) {
                    OnboardingScreen(
                        startPage = onboardingStartPage,
                        permissionTick = permissionTick,
                        languageLabels = languageLabelsNative,
                        audioMode = audioMode,
                        onModeChange = { audioMode = it; saveSettings() },
                        isOverlayGranted = { Settings.canDrawOverlays(this) },
                        isAdminGranted = { isDeviceAdminActive() },
                        isBatteryGranted = { isIgnoringBatteryOptimizations() },
                        isNotifGranted = { isNotificationGranted() },
                        onPickLanguage = { onPickLanguage(it) },
                        onRequestOverlay = { requestOverlayPermission() },
                        onRequestAdmin = { requestDeviceAdmin() },
                        onRequestBattery = { requestBatteryExemption() },
                        onRequestNotif = { requestNotificationPermission() },
                        onPageChange = { saveOnboardingPage(it) },
                        onFinish = { finishOnboarding() }
                    )
                } else {
                    MainScreen(
                        intervalMinutes = intervalMinutes,
                        timeoutSeconds = timeoutSeconds,
                        graceMinutes = graceMinutes,
                        positionIndex = positionIndex,
                        positionLabels = positionLabels(),
                        isRunning = isRunning,
                        languageIndex = currentLanguageIndex(),
                        onIntervalChange = { intervalMinutes = it.coerceIn(1, 60) },
                        onTimeoutChange = { timeoutSeconds = it.coerceIn(5, 120) },
                        onGraceChange = { graceMinutes = it.coerceIn(0, 30) },
                        onPositionChange = { positionIndex = it; saveSettings() },
                        onToggle = { if (isRunning) stopService() else startService() },
                        onLanguageChange = { changeLanguage(it) },
                        onSupport = { openSupport() },
                        onUninstall = { uninstallApp() },
                        audioMode = audioMode,
                        onModeChange = { audioMode = it; saveSettings() }
                    )
                }
            }
        }
    }

    /**
     * Solange die Activity sichtbar ist, direkt auf Statusaenderungen des
     * Dienstes reagieren (z.B. Stop-Button in der Notification), statt erst
     * beim naechsten onResume().
     */
    override fun onStart() {
        super.onStart()
        OverlayService.onStateChanged = { isRunning = it }
    }

    override fun onStop() {
        super.onStop()
        OverlayService.onStateChanged = null
    }

    /**
     * Gleicht die Anzeige bei jedem Sichtbarwerden mit dem echten Dienst-Status
     * ab (der Dienst beendet sich nach dem Sperren selbst).
     */
    override fun onResume() {
        super.onResume()
        isRunning = OverlayService.isRunning
        permissionTick++ // Berechtigungsstatus im Onboarding aktualisieren
    }

    /** Nach Rueckkehr aus einer Berechtigungs-Einstellung: Onboarding-Status aktualisieren. */
    private fun onPermissionResult() {
        permissionTick++
    }

    private fun isDeviceAdminActive(): Boolean {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(ComponentName(this, SleepGuardDeviceAdmin::class.java))
    }

    /**
     * Gibt das Geraeteadmin-Recht ab (sonst sperrt Android die Deinstallation,
     * GitHub-Issue #6) und oeffnet die App-Info, wo der Nutzer deinstalliert.
     */
    private fun uninstallApp() {
        if (isRunning) return
        try {
            val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = ComponentName(this, SleepGuardDeviceAdmin::class.java)
            if (dpm.isAdminActive(admin)) dpm.removeActiveAdmin(admin)
        } catch (e: RuntimeException) { }
        try { startActivity(appDetailsIntent()) } catch (e: RuntimeException) { }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun requestOverlayPermission() {
        launchSafely(
            overlayPermissionLauncher,
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            appDetailsIntent()
        )
    }

    private fun requestDeviceAdmin() {
        val adminComponent = ComponentName(this, SleepGuardDeviceAdmin::class.java)
        launchSafely(
            deviceAdminLauncher,
            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
                putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.admin_description))
            },
            // Geraeteadmin-Apps sind meist unter "Sicherheit" gelistet.
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            appDetailsIntent()
        )
    }

    private fun requestBatteryExemption() {
        @Suppress("BatteryLife")
        launchSafely(
            batteryOptLauncher,
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            appDetailsIntent()
        )
    }

    private fun appDetailsIntent() =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    /**
     * Startet die erste verfuegbare Einstellungsseite. Manche Geraete/ROMs haben
     * einzelne Seiten nicht (ActivityNotFoundException) oder verbieten sie per
     * Richtlinie (SecurityException) — das darf die App nicht abstuerzen lassen.
     */
    private fun launchSafely(launcher: ActivityResultLauncher<Intent>, vararg intents: Intent) {
        for (intent in intents) {
            try {
                launcher.launch(intent)
                return
            } catch (e: RuntimeException) {
                // naechste Alternative versuchen
            }
        }
        permissionTick++
    }

    /** Vor Android 13 gibt es die Laufzeit-Berechtigung nicht — gilt als erteilt. */
    private fun isNotificationGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            permissionTick++
            return
        }
        // Wurde die Berechtigung dauerhaft abgelehnt, zeigt das System keinen
        // Dialog mehr -> stattdessen die App-Benachrichtigungseinstellungen oeffnen.
        if (notificationRequested &&
            !shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)
        ) {
            openAppNotificationSettings()
            return
        }
        notificationRequested = true
        notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openAppNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            try {
                startActivity(appDetailsIntent())
            } catch (e2: Exception) {
                permissionTick++
            }
        }
    }

    private fun onPickLanguage(index: Int) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_LANG_CHOSEN, true).apply()
        changeLanguage(index)
    }

    private fun finishOnboarding() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ONBOARDING_DONE, true)
            .putInt(KEY_WELCOME_VERSION, WELCOME_VERSION)
            .remove(KEY_ONB_PAGE)
            .apply()
        showOnboarding = false
    }

    /** Merkt die Seite nur waehrend des Erst-Onboardings (danach irrelevant). */
    private fun saveOnboardingPage(page: Int) {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ONBOARDING_DONE, false)) return
        prefs.edit().putInt(KEY_ONB_PAGE, page).apply()
    }

    private fun positionLabels(): List<String> = listOf(
        getString(R.string.pos_right_center),
        getString(R.string.pos_left_center),
        getString(R.string.pos_top_center),
        getString(R.string.pos_bottom_center),
        getString(R.string.pos_top_right),
        getString(R.string.pos_top_left),
        getString(R.string.pos_bottom_right),
        getString(R.string.pos_bottom_left)
    )

    private fun currentLanguageIndex(): Int {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_LANG_INDEX)) {
            return prefs.getInt(KEY_LANG_INDEX, 0).coerceIn(0, languageTags.size - 1)
        }
        // Fallback fuer Upgrades ohne gespeicherten Index: aus aktiver Locale ableiten.
        val locales = AppCompatDelegate.getApplicationLocales()
        if (locales.isEmpty) return 0
        val active = locales[0] ?: return 0
        return languageTags.indexOfFirst { tag ->
            tag.isNotEmpty() && java.util.Locale.forLanguageTag(tag).let { l ->
                l.language == active.language &&
                    (l.country.isEmpty() || l.country.equals(active.country, ignoreCase = true))
            }
        }.takeIf { it >= 0 } ?: 0
    }

    private fun changeLanguage(index: Int) {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_LANG_INDEX, 0) == index) return
        prefs.edit().putInt(KEY_LANG_INDEX, index).apply()
        saveSettings()
        val newTag = languageTags[index]
        val locales = if (newTag.isEmpty()) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(newTag)
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    private fun openSupport() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://paypal.me/OLEobjekt"))
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.support_no_browser, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Startet den Overlay-Dienst. Prueft vorher Overlay-, Geraeteadmin- und
     * (einmalig) Akku-Berechtigung.
     */
    private fun startService() {
        // Fehlt eine Berechtigung, zeigen wir zuerst den passenden Welcome-Flow-
        // Screen, statt direkt in die Android-Einstellungen zu springen. Das
        // erklaert das Recht und verhindert die Endlosschleife App-Liste <-> App.
        val missingPage = firstMissingPermissionPage()
        if (missingPage != null) {
            onboardingStartPage = missingPage
            showOnboarding = true
            return
        }

        saveSettings()

        val intent = Intent(this, OverlayService::class.java).apply {
            putExtra("interval_minutes", intervalMinutes)
            putExtra("timeout_seconds", timeoutSeconds)
            putExtra("grace_minutes", graceMinutes)
            putExtra("position", positionKeys[positionIndex])
            putExtra("audio_mode", audioMode)
        }
        startForegroundService(intent)
        isRunning = true
    }

    /**
     * Onboarding-Seite der ersten fehlenden Berechtigung – oder null, wenn alle
     * noetigen Rechte vorhanden sind. Seiten-Indizes wie im Welcome-Flow:
     * 3 = Overlay, 4 = Geraeteadmin, 5 = Akku, 6 = Benachrichtigung.
     * Alle vier sind erforderlich: ohne Akku-Ausnahme kann das System den Dienst
     * beenden, daher blockiert jedes fehlende Recht den Start.
     */
    private fun firstMissingPermissionPage(): Int? {
        if (!Settings.canDrawOverlays(this)) return 3
        if (!isDeviceAdminActive()) return 4
        if (!isIgnoringBatteryOptimizations()) return 5
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !isNotificationGranted()) return 6
        return null
    }

    private fun stopService() {
        stopService(Intent(this, OverlayService::class.java))
        isRunning = false
    }

    private fun saveSettings() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putInt(KEY_INTERVAL, intervalMinutes)
            putInt(KEY_TIMEOUT, timeoutSeconds)
            putInt(KEY_GRACE, graceMinutes)
            putInt(KEY_POSITION, positionIndex)
            putBoolean(KEY_MODE, audioMode)
            apply()
        }
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        intervalMinutes = prefs.getInt(KEY_INTERVAL, 5)
        timeoutSeconds = prefs.getInt(KEY_TIMEOUT, 15)
        graceMinutes = prefs.getInt(KEY_GRACE, 5)
        positionIndex = prefs.getInt(KEY_POSITION, 0)
        audioMode = prefs.getBoolean(KEY_MODE, false)
    }
}

// Zentrale Auswahlliste der Sprachen: (BCP-47-Tag, natives Autonym).
// "" = System-Standard. Reihenfolge: System zuerst, danach alphabetisch nach
// Autonym — lateinische Namen A–Z, anschliessend nach Schrift gruppiert
// (Griechisch, Kyrillisch, Arabisch, Devanagari, Bengali, Tamil, Telugu,
// CJK, Koreanisch). WICHTIG: Der In-App-Umschalter speichert den LISTEN-INDEX
// (KEY_LANG_INDEX), nicht den Tag. Wird die Reihenfolge geaendert, waehlen
// bestehende Nutzer ihre Sprache ggf. neu — bewusst in Kauf genommen.
// Skript-Gruppen in Unicode-Block-Reihenfolge; innerhalb jeder Gruppe alphabetisch
// nach dem nativen Namen sortiert. Der Tag muss zum res/values-<tag>-Ordner passen
// (Android normalisiert Alt-Codes automatisch: he→iw, id→in).
private val languageEntries: List<Pair<String, String>> = listOf(
    "" to "System",
    // Lateinisch
    "af" to "Afrikaans",
    "az" to "Azərbaycan",
    "ca" to "Català",
    "cs" to "Čeština",
    "da" to "Dansk",
    "de" to "Deutsch",
    "et" to "Eesti",
    "en" to "English",
    "es" to "Español",
    "eu" to "Euskara",
    "fil" to "Filipino",
    "fr" to "Français",
    "ga" to "Gaeilge",
    "gl" to "Galego",
    "hr" to "Hrvatski",
    "id" to "Indonesia",
    "zu" to "isiZulu",
    "is" to "Íslenska",
    "it" to "Italiano",
    "sw" to "Kiswahili",
    "lv" to "Latviešu",
    "lt" to "Lietuvių",
    "hu" to "Magyar",
    "mt" to "Malti",
    "ms" to "Melayu",
    "nl" to "Nederlands",
    "nb" to "Norsk",
    "pl" to "Polski",
    "pt" to "Português",
    "ro" to "Română",
    "rm" to "Rumantsch",
    "sq" to "Shqip",
    "sk" to "Slovenčina",
    "sl" to "Slovenščina",
    "fi" to "Suomi",
    "sv" to "Svenska",
    "vi" to "Tiếng Việt",
    "tr" to "Türkçe",
    // Griechisch
    "el" to "Ελληνικά",
    // Kyrillisch
    "be" to "Беларуская",
    "bg" to "Български",
    "ky" to "Кыргызча",
    "kk" to "Қазақ",
    "mk" to "Македонски",
    "mn" to "Монгол",
    "ru" to "Русский",
    "sr" to "Српски",
    "uk" to "Українська",
    // Armenisch
    "hy" to "Հայերեն",
    // Hebräisch
    "he" to "עברית",
    // Arabisch
    "ur" to "اردو",
    "ar" to "العربية",
    "fa" to "فارسی",
    // Devanagari
    "ne" to "नेपाली",
    "mr" to "मराठी",
    "hi" to "हिन्दी",
    // Bengali
    "bn" to "বাংলা",
    // Gurmukhi
    "pa" to "ਪੰਜਾਬੀ",
    // Gujarati
    "gu" to "ગુજરાતી",
    // Tamil
    "ta" to "தமிழ்",
    // Telugu
    "te" to "తెలుగు",
    // Kannada
    "kn" to "ಕನ್ನಡ",
    // Malayalam
    "ml" to "മലയാളം",
    // Singhalesisch
    "si" to "සිංහල",
    // Thai
    "th" to "ไทย",
    // Laotisch
    "lo" to "ລາວ",
    // Birmanisch
    "my" to "မြန်မာ",
    // Georgisch
    "ka" to "ქართული",
    // Amharisch
    "am" to "አማርኛ",
    // Khmer
    "km" to "ខ្មែរ",
    // CJK
    "zh-CN" to "中文 (简体)",
    "zh-TW" to "中文 (繁體)",
    "zh-HK" to "中文 (香港)",
    "ja" to "日本語",
    "ko" to "한국어"
)

// Aus languageEntries abgeleitet — parallele Arrays fuer Dropdown und Onboarding.
private val languageTags: Array<String> = languageEntries.map { it.first }.toTypedArray()
private val languageLabelsNative: List<String> = languageEntries.map { it.second }

@Composable
private fun MainScreen(
    intervalMinutes: Int,
    timeoutSeconds: Int,
    graceMinutes: Int,
    positionIndex: Int,
    positionLabels: List<String>,
    isRunning: Boolean,
    languageIndex: Int,
    onIntervalChange: (Int) -> Unit,
    onTimeoutChange: (Int) -> Unit,
    onGraceChange: (Int) -> Unit,
    onPositionChange: (Int) -> Unit,
    onToggle: () -> Unit,
    onLanguageChange: (Int) -> Unit,
    onSupport: () -> Unit,
    onUninstall: () -> Unit,
    audioMode: Boolean,
    onModeChange: (Boolean) -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    var confirmUninstall by remember { mutableStateOf(false) }

    if (confirmUninstall) {
        AlertDialog(
            onDismissRequest = { confirmUninstall = false },
            title = { Text(stringResource(R.string.menu_uninstall)) },
            text = { Text(stringResource(R.string.uninstall_text)) },
            confirmButton = {
                TextButton(onClick = { confirmUninstall = false; onUninstall() }) {
                    Text(stringResource(R.string.menu_uninstall))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmUninstall = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }

    // Start/Stop sitzt fest am unteren Rand (ausserhalb des Scrollbereichs),
    // damit er im Video-Modus mit seinen zusaetzlichen Karten nicht unter den
    // Bildschirmrand rutscht (GitHub-Issue #5).
    Scaffold(
        // Selten gebrauchte Aktionen im ⋮-Menue, weit weg vom Start-Button.
        topBar = {
            Box(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(end = 4.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.menu_more))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.menu_uninstall)) },
                            enabled = !isRunning,
                            onClick = { menuOpen = false; confirmUninstall = true }
                        )
                    }
                }
            }
        },
        bottomBar = {
            Button(
                onClick = onToggle,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp)
                    .fillMaxWidth()
                    .height(56.dp)
            ) {
                Text(
                    text = stringResource(if (isRunning) R.string.btn_stop else R.string.btn_start),
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(if (isRunning) R.string.status_running else R.string.status_stopped),
                style = MaterialTheme.typography.titleMedium,
                color = if (isRunning) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(24.dp))

            ModeSelector(audioMode = audioMode, onModeChange = onModeChange)

            Spacer(Modifier.height(24.dp))

            StepperCard(
                label = stringResource(R.string.title_interval),
                value = intervalMinutes.toString(),
                onMinus = { onIntervalChange(intervalMinutes - 1) },
                onPlus = { onIntervalChange(intervalMinutes + 1) },
                hint = stringResource(
                    if (audioMode) R.string.hint_interval_audio else R.string.hint_interval_video
                )
            )

            // Timeout und Position sind nur im Video-Modus relevant
            // (im Audio-Modus gibt es keinen Button und keine Sperre).
            if (!audioMode) {
                Spacer(Modifier.height(16.dp))
                StepperCard(
                    label = stringResource(R.string.title_timeout),
                    value = timeoutSeconds.toString(),
                    onMinus = { onTimeoutChange(timeoutSeconds - 5) },
                    onPlus = { onTimeoutChange(timeoutSeconds + 5) },
                    hint = stringResource(R.string.hint_timeout)
                )

                Spacer(Modifier.height(16.dp))
                StepperCard(
                    label = stringResource(R.string.title_grace),
                    value = graceMinutes.toString(),
                    onMinus = { onGraceChange(graceMinutes - 1) },
                    onPlus = { onGraceChange(graceMinutes + 1) },
                    hint = stringResource(R.string.hint_grace),
                    description = stringResource(R.string.desc_grace)
                )

                Spacer(Modifier.height(16.dp))
                DropdownField(
                    label = stringResource(R.string.title_position),
                    options = positionLabels,
                    selectedIndex = positionIndex,
                    onSelect = onPositionChange
                )
            }

            Spacer(Modifier.height(28.dp))
            DropdownField(
                label = stringResource(R.string.title_language),
                options = languageLabelsNative,
                selectedIndex = languageIndex,
                onSelect = onLanguageChange
            )

            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onSupport) {
                Icon(Icons.Rounded.Favorite, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.btn_support))
            }
        }
    }
}

@Composable
private fun ModeSelector(audioMode: Boolean, onModeChange: (Boolean) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = stringResource(R.string.title_mode), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ModeButton("Video", selected = !audioMode, onClick = { onModeChange(false) }, modifier = Modifier.weight(1f))
            ModeButton("Audio", selected = audioMode, onClick = { onModeChange(true) }, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(if (audioMode) R.string.mode_audio_desc else R.string.mode_video_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ModeButton(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier) { Text(text) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) { Text(text) }
    }
}

@Composable
private fun StepperCard(
    label: String,
    value: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    hint: String? = null,
    description: String? = null
) {
    val hintColor = MaterialTheme.colorScheme.onSurfaceVariant
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = buildAnnotatedString {
                    append(label)
                    if (!hint.isNullOrEmpty()) {
                        withStyle(SpanStyle(color = hintColor)) { append("  –  $hint") }
                    }
                },
                style = MaterialTheme.typography.labelLarge
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                FilledTonalIconButton(onClick = onMinus) {
                    Icon(Icons.Rounded.Remove, contentDescription = "minus")
                }
                Text(
                    text = value,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                FilledTonalIconButton(onClick = onPlus) {
                    Icon(Icons.Rounded.Add, contentDescription = "plus")
                }
            }
            if (!description.isNullOrEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = hintColor
                )
            }
        }
    }
}

@Composable
private fun DropdownField(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    // Menuehoehe begrenzen: bei ~50 Sprachen fuellt das Menue sonst den ganzen
    // Bildschirm und die unterste Zeile wird am Rand abgeschnitten. 60 % der
    // Bildschirmhoehe laesst oben/unten einen Rand -> sauber scrollbar.
    val maxMenuHeight = (LocalConfiguration.current.screenHeightDp * 0.6f).dp
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = label, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(8.dp))
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = options.getOrElse(selectedIndex) { "" },
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Start
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.heightIn(max = maxMenuHeight)
            ) {
                options.forEachIndexed { index, option ->
                    DropdownMenuItem(
                        text = { Text(option) },
                        onClick = {
                            onSelect(index)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}
