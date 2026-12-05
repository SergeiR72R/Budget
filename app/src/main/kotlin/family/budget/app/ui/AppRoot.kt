package family.budget.app.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import family.budget.app.sms.SmsInbox
import family.budget.app.sync.SyncEngine
import androidx.compose.ui.graphics.vector.ImageVector
import family.budget.app.ai.Ai
import family.budget.app.ai.AiAssistant
import family.budget.app.data.Repository
import kotlinx.coroutines.Dispatchers
import family.budget.app.notify.DailyWorker
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

enum class Tab(val title: String, val icon: ImageVector) {
    HOME("Главная", Icons.Filled.Home),
    BUDGET("Бюджет", Icons.Filled.ShoppingCart),
    CALENDAR("Календарь", Icons.Filled.DateRange),
    RECURRING("Платежи", Icons.AutoMirrored.Filled.List),
    SETTINGS("Настройки", Icons.Filled.Settings),
}

@Composable
fun BudgetTheme(content: @Composable () -> Unit) {
    val scheme = lightColorScheme(
        primary = Color(0xFF1B6B4A),
        primaryContainer = Color(0xFFD5EFE0),
        onPrimaryContainer = Color(0xFF0B3D29),
        secondaryContainer = Color(0xFFD5EFE0),
        onSecondaryContainer = Color(0xFF0B3D29),
        background = Color(0xFFFBFDF9),
        surface = Color(0xFFFBFDF9),
        surfaceVariant = Color(0xFFE8EEE9),
        surfaceContainer = Color(0xFFEFF3EE),
        surfaceContainerHigh = Color(0xFFE9EEE9),
        surfaceContainerHighest = Color(0xFFE3E9E3),
        error = Color(0xFFB3261E),
    )
    val dark = darkColorScheme(
        primary = Color(0xFF7DD9AC),
        onPrimary = Color(0xFF00391F),
        primaryContainer = Color(0xFF12523A),
        onPrimaryContainer = Color(0xFFBDF0D4),
        secondaryContainer = Color(0xFF12523A),
        onSecondaryContainer = Color(0xFFBDF0D4),
        background = Color(0xFF101412),
        surface = Color(0xFF101412),
        surfaceVariant = Color(0xFF26302B),
        surfaceContainer = Color(0xFF1A201D),
        surfaceContainerHigh = Color(0xFF222926),
        surfaceContainerHighest = Color(0xFF2B3330),
        error = Color(0xFFFFB4AB),
    )
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else scheme, content = content)
}

@Composable
fun AppRoot(
    repository: Repository,
    today: LocalDate = LocalDate.now(),
    startTab: Tab = Tab.HOME,
    ai: Ai? = null,
    sync: SyncEngine? = null,
    /** При открытии запросить у ИИ совет на сегодня, если утренняя проверка ещё не успела. */
    autoAdvice: Boolean = false,
) {
    val state by repository.state.collectAsState()
    var tab by rememberSaveable { mutableStateOf(startTab) }
    // Журнал всех операций открывается поверх вкладки; нажатие на любую вкладку его закрывает.
    var journal by rememberSaveable { mutableStateOf(false) }
    var createOneTime by rememberSaveable { mutableStateOf(false) }
    // Экран «Динамика трат» тоже открывается поверх вкладки.
    var dynamics by rememberSaveable { mutableStateOf(false) }
    val forecast = remember(state, today) { repository.forecast(state, today) }
    val insight = remember(state, today) { repository.insight(state, today) }
    val assistant = remember(ai) { ai?.let { AiAssistant(repository, it) } }
    LaunchedEffect(autoAdvice, today) {
        if (autoAdvice && ai != null) withContext(Dispatchers.IO) { runCatching { DailyWorker.advise(repository, ai, today) } }
    }
    val context = LocalContext.current
    var smsConnected by remember { mutableStateOf(SmsInbox.hasPermission(context)) }
    // На втором телефоне семьи SMS не нужны: данные приходят синхронизацией.
    val smsElsewhere = !SmsInbox.supported(context) || (state.smsDevice != null && state.smsDevice != repository.device)
    LifecycleResumeEffect(Unit) {
        smsConnected = SmsInbox.hasPermission(context)
        onPauseOrDispose { }
    }
    val scope = rememberCoroutineScope()
    val askSms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        smsConnected = SmsInbox.hasPermission(context)
        if (smsConnected) {
            scope.launch(Dispatchers.IO) { runCatching { repository.importSms(SmsInbox.read(context, SmsInbox.HISTORY_DAYS)) } }
        } else {
            // Android отказал (так бывает у приложений, установленных из файла) — в настройках написано, что делать.
            tab = Tab.SETTINGS
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    val badge = if (t == Tab.RECURRING && state.suggestions.isNotEmpty()) " (${state.suggestions.size})" else ""
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t; journal = false; dynamics = false },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.title + badge) },
                    )
                }
            }
        },
    ) { padding ->
        if (journal) {
            JournalScreen(
                state, today, padding, onBack = { journal = false }, onSetCategory = repository::setCategory,
                onLink = { ids, plannedId, date, partial -> repository.linkToPlanned(ids, plannedId, date, partial) }, onUnlink = repository::unlink,
            )
            return@Scaffold
        }
        if (dynamics) {
            DynamicsScreen(
                state, insight, today, padding, onBack = { dynamics = false },
                prompt = { kind, question -> repository.prompt(kind, state, today, question) },
                assistant = assistant?.takeIf { ai?.hasKey == true },
                onSetAutoAdvice = { repository.setAiDailyOff(!it) },
            )
            return@Scaffold
        }
        when (tab) {
            Tab.HOME -> HomeScreen(
                state, forecast, padding,
                onSetBalance = { repository.setBalance(it, today) },
                onMarkSettled = repository::markSettled,
                onOpenImport = { tab = Tab.SETTINGS },
                smsConnected = smsConnected || smsElsewhere,
                smsElsewhere = smsElsewhere && !smsConnected,
                onOpenJournal = { journal = true },
                onConnectSms = {
                    askSms.launch(buildList {
                        add(Manifest.permission.READ_SMS)
                        add(Manifest.permission.RECEIVE_SMS)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }.toTypedArray())
                },
                onOpenCalendar = { tab = Tab.CALENDAR },
                onPlanPayment = { createOneTime = true; tab = Tab.RECURRING },
                insight = insight,
                onOpenDynamics = { dynamics = true },
            )
            Tab.BUDGET -> BudgetScreen(
                state, repository.period(state, today), remember(state, today) { repository.progress(state, today) }, today, padding,
                onSetLimit = repository::setLimit,
                onFillLimits = { repository.fillLimits(today) },
                onSetCategory = repository::setCategory,
                onOpenJournal = { journal = true },
                spendableCents = remember(state, today) { repository.spendable(state, today) }.takeIf { it < Long.MAX_VALUE / 8 },
                insight = insight,
                onOpenDynamics = { dynamics = true },
            )
            Tab.CALENDAR -> CalendarScreen(forecast, padding, balanceKnown = state.balanceDate != null)
            Tab.RECURRING -> RecurringScreen(
                state, today, padding,
                onSave = repository::savePlanned,
                onDelete = repository::deletePlanned,
                onAccept = repository::acceptSuggestion,
                onDismiss = repository::dismissSuggestion,
                createOneTime = createOneTime,
                onCreateHandled = { createOneTime = false },
            )
            Tab.SETTINGS -> SettingsScreen(
                state, padding,
                onSetBalance = { repository.setBalance(it, today) },
                onSetBuffer = repository::setBuffer,
                importCsv = repository::importCsv,
                importSms = { repository.importSms(it) },
                today = today,
                ai = ai,
                assistant = assistant,
                unknownPayees = remember(state) { repository.unknownPayees().size },
                onImported = { tab = Tab.RECURRING },
                sync = sync,
                smsElsewhere = smsElsewhere,
                onSetAutoAdvice = { repository.setAiDailyOff(!it) },
            )
        }
    }
}
