package com.afec.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.afec.app.data.AfecRepository
import com.afec.app.data.AppNotificationRecord
import com.afec.app.data.NotificationPreference
import com.afec.app.data.OrderRecord
import com.afec.app.data.SmsMessage
import com.afec.app.data.TrackedInstrument
import com.afec.app.data.WatchedApp
import com.afec.app.domain.OrderParser
import com.afec.app.sms.HistoricalSmsScanner
import com.afec.app.ui.theme.ThemeMode
import java.time.YearMonth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** MVVM ViewModel exposing StateFlow to Compose (PRD §07). */
class AfecViewModel(application: Application) : AndroidViewModel(application) {
    private val repo = AfecRepository(application)
    private val uiPrefs = application.getSharedPreferences("afec_ui", 0)

    val instruments: StateFlow<List<TrackedInstrument>> = repo.observeInstruments()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val queue: StateFlow<List<SmsMessage>> = repo.observeQueue()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val preferences: StateFlow<NotificationPreference> = repo.observePreferences()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NotificationPreference())

    /**
     * Orders tab. Quick-commerce orders are stored like any other but hidden while the
     * "skip quick commerce" setting is on, so flipping it never loses data.
     */
    val orders: StateFlow<List<OrderRecord>> =
        combine(repo.observeOrders(), preferences) { rows, pref ->
            if (pref.skipQuickCommerceOrders) {
                rows.filterNot { OrderParser.isQuickCommerce(it.sender, it.merchant) }
            } else rows
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Alerts tab: the followed apps and the feed they produced. Both are live from Room. */
    val watchedApps: StateFlow<List<WatchedApp>> = repo.observeWatchedApps()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val appNotifications: StateFlow<List<AppNotificationRecord>> =
        repo.observeAppNotifications()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val alertsSeenAt = MutableStateFlow(uiPrefs.getLong("alerts_seen_at", 0L))

    /**
     * Feed entries posted since the Alerts screen was last opened. Drives the bell badge
     * on the dashboard header, which is now the only way into the feed.
     */
    val unseenAlerts: StateFlow<Int> =
        combine(repo.observeAppNotifications(), alertsSeenAt) { rows, seenAt ->
            rows.count { it.postedAtEpoch > seenAt }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun markAlertsSeen() {
        val now = System.currentTimeMillis()
        uiPrefs.edit().putLong("alerts_seen_at", now).apply()
        alertsSeenAt.value = now
    }

    private val _onboardingDone = MutableStateFlow(uiPrefs.getBoolean("onboarding_done", false))
    val onboardingDone: StateFlow<Boolean> = _onboardingDone.asStateFlow()

    private val _themeMode = MutableStateFlow(
        runCatching { ThemeMode.valueOf(uiPrefs.getString("theme_mode", "SYSTEM")!!) }
            .getOrDefault(ThemeMode.SYSTEM)
    )
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    /** FR-14 Material You is opt-in; the PRD indigo/teal system is the default. */
    private val _dynamicColor = MutableStateFlow(uiPrefs.getBoolean("dynamic_color", false))
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    fun clearMessage() { _message.value = null }

    private val _selectedSms = MutableStateFlow<SmsMessage?>(null)
    val selectedSms: StateFlow<SmsMessage?> = _selectedSms.asStateFlow()

    /**
     * Screen 04 — read-only spend overview. Opens on the month list; a month then
     * expands into its days. Recomputed on every load, never cached.
     */
    private val _expenses = MutableStateFlow<ExpenseState>(ExpenseState.Loading)
    val expenses: StateFlow<ExpenseState> = _expenses.asStateFlow()

    fun loadExpenses() = viewModelScope.launch {
        _expenses.value = runCatching { repo.getSpendMonths() }
            .fold(
                onSuccess = { months ->
                    if (months.isEmpty()) ExpenseState.Empty(YearMonth.now())
                    else ExpenseState.Months(months)
                },
                onFailure = { ExpenseState.Empty(YearMonth.now()) }
            )
    }

    fun openExpenseMonth(month: YearMonth) = viewModelScope.launch {
        val days = runCatching { repo.getSpendDays(month) }.getOrDefault(emptyList())
        _expenses.value = ExpenseState.Days(month, days)
    }

    fun closeExpenseMonth() = loadExpenses()

    fun finishOnboarding() {
        uiPrefs.edit().putBoolean("onboarding_done", true).apply()
        _onboardingDone.value = true
    }

    fun setThemeMode(mode: ThemeMode) {
        uiPrefs.edit().putString("theme_mode", mode.name).apply()
        _themeMode.value = mode
    }

    fun setDynamicColor(enabled: Boolean) {
        uiPrefs.edit().putBoolean("dynamic_color", enabled).apply()
        _dynamicColor.value = enabled
    }

    fun saveInstrument(item: TrackedInstrument) = viewModelScope.launch {
        repo.saveInstrument(item)
        _message.value = "Saved ${item.title}"
    }

    fun markCompleted(item: TrackedInstrument) = viewModelScope.launch {
        repo.markCompleted(item); _message.value = "Marked completed"
    }

    fun renew(item: TrackedInstrument) = viewModelScope.launch {
        repo.renewYearly(item); _message.value = "Rolled over to next year"
    }

    fun archive(item: TrackedInstrument) = viewModelScope.launch {
        repo.archive(item); _message.value = "Archived (recoverable for 30 days)"
    }

    fun restore(item: TrackedInstrument) = viewModelScope.launch {
        repo.restore(item); _message.value = "Restored"
    }

    fun deleteForever(item: TrackedInstrument) = viewModelScope.launch {
        repo.deleteForever(item); _message.value = "Deleted permanently"
    }

    fun approve(msg: SmsMessage, draft: TrackedInstrument) = viewModelScope.launch {
        repo.approveSms(msg, draft); _message.value = "Added to Dashboard"
    }

    fun dismiss(msg: SmsMessage) = viewModelScope.launch { repo.dismissSms(msg) }

    fun markOrderDelivered(order: OrderRecord) = viewModelScope.launch {
        repo.markOrderDelivered(order)
        _message.value = "Marked delivered"
    }

    fun loadOrders() = viewModelScope.launch { repo.ensureOrderLedger() }

    fun setAppWatched(packageName: String, label: String, watched: Boolean) =
        viewModelScope.launch {
            repo.setAppWatched(packageName, label, watched)
            _message.value = if (watched) "Following $label" else "Stopped following $label"
        }

    fun clearAppNotifications() = viewModelScope.launch {
        repo.clearAppNotifications()
        _message.value = "Alerts cleared"
    }

    fun savePreferences(p: NotificationPreference) = viewModelScope.launch {
        repo.savePreferences(p); _message.value = "Alert settings saved"
    }

    fun loadSourceSms(item: TrackedInstrument) = viewModelScope.launch {
        _selectedSms.value = item.sourceSmsId?.let { repo.getSms(it) }
    }
    fun clearSourceSms() { _selectedSms.value = null }

    /** Historical 90-day scan after READ_SMS grant (PRD §04 onboarding). */
    fun rescanSms() = viewModelScope.launch {
        val app = getApplication<Application>()
        val debuggable =
            (app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val found = runCatching {
            // Debug-only corpus replay (emulator test hook); release builds always scan Telephony.
            val seeded = if (debuggable) com.afec.app.debug.CorpusSeeder.seedIfPresent(app) else 0
            if (seeded > 0) seeded else HistoricalSmsScanner.scanLast90Days(app)
        }.getOrDefault(0)
        // Explicit user request only: rebuild the stored spend ledger from SMS.
        runCatching { repo.rebuildSpendLedger() }
        runCatching { repo.rebuildOrderLedger() }
        loadExpenses() // the same scan feeds Expenses, so refresh the overview now
        _message.value = if (found > 0) "Scan complete — $found SMS stored"
        else "Scan complete — no matching SMS found"
    }

    fun resetAllData() = viewModelScope.launch {
        repo.resetAllData(); _message.value = "All local data erased"
    }
}
