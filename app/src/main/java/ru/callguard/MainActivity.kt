package ru.callguard

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.callguard.ui.ArgusTheme
import ru.callguard.ui.LocalSupportColors
import kotlin.random.Random

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ArgusTheme {
                ArgusApp()
            }
        }
    }
}

/** Everything the screen renders, read from system state on each resume. */
private data class GuardState(
    val roleGranted: Boolean,
    val contactsGranted: Boolean,
    val enabled: Boolean,
    val silence: Boolean,
    val history: List<AppLog.Entry>
)

private fun readGuardState(context: Context, roleManager: RoleManager?): GuardState = GuardState(
    roleGranted = roleManager?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) == true,
    contactsGranted = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) ==
        PackageManager.PERMISSION_GRANTED,
    enabled = Prefs.isEnabled(context),
    silence = Prefs.isSilence(context),
    history = AppLog.snapshot()
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArgusApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val roleManager = remember { context.getSystemService(RoleManager::class.java) }

    var state by remember { mutableStateOf(readGuardState(context, roleManager)) }
    val refresh: () -> Unit = { state = readGuardState(context, roleManager) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val roleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { refresh() }

    val contactsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refresh() }

    var query by rememberSaveable { mutableStateOf("") }
    var queryBusy by remember { mutableStateOf(false) }
    var queryResult by remember { mutableStateOf<CheckResult?>(null) }
    val digits = query.count(Char::isDigit)

    val currentVersion = remember { UpdateChecker.currentVersion(context) }
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var updateNote by remember { mutableStateOf<String?>(null) }

    val checkUpdates: () -> Unit = {
        if (!checking) {
            checking = true
            updateNote = null
            scope.launch {
                val info = withContext(Dispatchers.IO) {
                    runCatching { UpdateChecker.latest() }.getOrNull()
                }
                if (info == null) {
                    update = null
                    updateNote = "Проверить не удалось. Попробуйте ещё раз"
                } else if (UpdateChecker.isNewer(context, info)) {
                    update = info
                } else {
                    update = null
                    updateNote = "Установлена последняя версия"
                }
                checking = false
            }
        }
    }

    LaunchedEffect(Unit) { checkUpdates() }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            LargeTopAppBar(
                title = { Text("Argus") },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            ProtectionHero(
                state = state,
                onToggle = {
                    Prefs.setEnabled(context, it)
                    refresh()
                },
                onGrantRole = {
                    roleManager
                        ?.takeIf { !it.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) }
                        ?.let { manager ->
                            roleLauncher.launch(
                                manager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
                            )
                        }
                }
            )

            Spacer(Modifier.height(28.dp))
            SectionHeading("Настройка")
            Spacer(Modifier.height(4.dp))

            SetupRow(
                title = "Роль определителя",
                granted = state.roleGranted,
                onGrant = {
                    roleManager
                        ?.takeIf { !it.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) }
                        ?.let { manager ->
                            roleLauncher.launch(
                                manager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
                            )
                        }
                }
            )
            DividedRow(
                title = "Доступ к контактам",
                supporting = "Номера из контактов не проверяются",
                granted = state.contactsGranted,
                onGrant = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) }
            )
            SwitchRow(
                title = "Заглушать спам",
                checked = state.silence,
                onCheckedChange = {
                    Prefs.setSilence(context, it)
                    refresh()
                }
            )

            Spacer(Modifier.height(28.dp))
            SectionHeading("Проверка номера")
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Номер телефона") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                isError = digits in 1..9,
                supportingText = if (digits in 1..9) {
                    { Text("Минимум 10 цифр") }
                } else {
                    null
                },
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(12.dp))

            Button(
                onClick = {
                    val number = query
                    queryBusy = true
                    queryResult = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { YandexChecker.check(number, 8000) }
                                .getOrElse { CheckResult(Verdict.UNKNOWN, "ошибка сети") }
                        }
                        AppLog.add(number, result.verdict, result.reason)
                        queryResult = result
                        queryBusy = false
                        refresh()
                    }
                },
                enabled = !queryBusy && digits >= 10,
                shape = MaterialTheme.shapes.large,
                contentPadding = ButtonDefaults.ContentPadding,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
            ) {
                AnimatedContent(
                    targetState = queryBusy,
                    transitionSpec = { fadeIn(tween(120)) togetherWith fadeOut(tween(120)) },
                    label = "checkButton"
                ) { busy ->
                    Text(if (busy) "Проверяю" else "Проверить номер")
                }
            }

            AnimatedVisibility(
                visible = queryResult != null,
                enter = fadeIn(tween(160)) + expandVertically(spring(dampingRatio = 0.8f)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(120))
            ) {
                queryResult?.let { result ->
                    Spacer(Modifier.height(12.dp))
                    VerdictNote(result)
                }
            }

            Spacer(Modifier.height(28.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionHeading("История", modifier = Modifier.weight(1f))
                if (state.history.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            AppLog.clear()
                            refresh()
                        }
                    ) {
                        Text("Очистить")
                    }
                }
            }

            if (state.history.isEmpty()) {
                Text(
                    text = "Проверок пока нет",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                state.history.forEachIndexed { index, entry ->
                    if (index > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            thickness = 0.5.dp
                        )
                    }
                    HistoryRow(entry)
                }
            }

            Spacer(Modifier.height(28.dp))
            SectionHeading("Обновление")

            UpdatesBlock(
                version = currentVersion,
                update = update,
                checking = checking,
                downloading = downloading,
                progress = progress,
                note = updateNote,
                onCheck = checkUpdates,
                onInstall = {
                    update?.let { info ->
                        downloading = true
                        progress = 0f
                        updateNote = null
                        scope.launch {
                            val file = withContext(Dispatchers.IO) {
                                runCatching {
                                    UpdateChecker.download(context, info.url, info.sha256) { value ->
                                        progress = value
                                    }
                                }.getOrNull()
                            }
                            downloading = false
                            if (file == null) {
                                updateNote = "Скачать не удалось. Проверьте соединение"
                            } else {
                                UpdateChecker.install(context, file)
                            }
                        }
                    }
                }
            )
        }
    }
}

/**
 * The eye is the whole product in one mark: open means the guard is watching, shut means
 * it is not. It blinks occasionally while active so the state reads as alive rather than
 * as a painted icon, and holds still when the system asks for reduced motion.
 */
@Composable
private fun ProtectionHero(
    state: GuardState,
    onToggle: (Boolean) -> Unit,
    onGrantRole: () -> Unit
) {
    val active = state.enabled && state.roleGranted
    val container by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "heroContainer"
    )
    val content by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        label = "heroContent"
    )

    val title = when {
        !state.roleGranted -> "Нужна роль определителя"
        !state.enabled -> "Защита выключена"
        else -> "Защита включена"
    }
    val supporting = when {
        !state.roleGranted -> "Без неё Argus не получает входящие звонки"
        !state.enabled -> "Звонки не проверяются"
        else -> "Незнакомые номера проверяются до гудка"
    }

    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = container,
        contentColor = content,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GuardEye(
                    open = active,
                    ink = content,
                    modifier = Modifier.size(64.dp)
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = supporting,
                        style = MaterialTheme.typography.bodyMedium,
                        color = content.copy(alpha = 0.78f)
                    )
                }
                Spacer(Modifier.width(8.dp))
                // Without the role the switch cannot take effect, so it stays disabled.
                Switch(
                    checked = state.enabled,
                    onCheckedChange = onToggle,
                    enabled = state.roleGranted
                )
            }

            AnimatedVisibility(
                visible = !state.roleGranted,
                enter = fadeIn(tween(160)) + expandVertically(spring(dampingRatio = 0.8f)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(120))
            ) {
                Button(
                    onClick = onGrantRole,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text("Разрешить роль")
                }
            }
        }
    }
}

@Composable
private fun GuardEye(open: Boolean, ink: Color, modifier: Modifier = Modifier) {
    val reduced = rememberReducedMotion()
    val openAmount by animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessLow),
        label = "eyeOpen"
    )
    val blink = remember { Animatable(0f) }

    LaunchedEffect(open, reduced) {
        if (!open || reduced) {
            blink.snapTo(0f)
            return@LaunchedEffect
        }
        while (true) {
            delay(3400L + Random.nextLong(2400L))
            blink.animateTo(1f, tween(durationMillis = 80, easing = FastOutSlowInEasing))
            blink.animateTo(0f, tween(durationMillis = 150, easing = FastOutSlowInEasing))
        }
    }

    val lid = ((1f - openAmount) + blink.value).coerceIn(0f, 1f)

    Canvas(modifier) {
        val width = size.width
        val height = size.height
        val cx = width / 2f
        val cy = height / 2f
        val halfWidth = width * 0.44f
        val open = 1f - lid
        val peak = height * 0.28f * open
        // Closed lid droops instead of collapsing into a flat dash.
        val bow = height * 0.10f * (1f - open)
        val strokeWidth = width * 0.055f

        val lidPath = Path().apply {
            moveTo(cx - halfWidth, cy)
            quadraticTo(cx, cy - 2f * peak + 2f * bow, cx + halfWidth, cy)
            quadraticTo(cx, cy + 2f * peak + 2f * bow, cx - halfWidth, cy)
        }
        drawPath(
            path = lidPath,
            color = ink,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        val iris = height * 0.19f * open
        if (iris > 0.5f) {
            drawCircle(
                color = ink,
                radius = iris,
                center = Offset(cx, cy + bow * 0.5f),
                style = Stroke(width = strokeWidth * 0.85f)
            )
            drawCircle(color = ink, radius = iris * 0.38f, center = Offset(cx, cy + bow * 0.5f))
        }
    }
}

@Composable
private fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}

@Composable
private fun SetupRow(title: String, granted: Boolean, onGrant: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f)
        )
        AnimatedContent(
            targetState = granted,
            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(90)) },
            label = "grantState"
        ) { isGranted ->
            if (isGranted) {
                Text(
                    text = "Разрешено",
                    style = MaterialTheme.typography.labelLarge,
                    color = LocalSupportColors.current.success
                )
            } else {
                FilledTonalButton(onClick = onGrant, shape = MaterialTheme.shapes.large) {
                    Text("Разрешить")
                }
            }
        }
    }
}

@Composable
private fun DividedRow(
    title: String,
    supporting: String,
    granted: Boolean,
    onGrant: () -> Unit
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = supporting,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        AnimatedContent(
            targetState = granted,
            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(90)) },
            label = "grantState"
        ) { isGranted ->
            if (isGranted) {
                Text(
                    text = "Разрешено",
                    style = MaterialTheme.typography.labelLarge,
                    color = LocalSupportColors.current.success
                )
            } else {
                FilledTonalButton(onClick = onGrant, shape = MaterialTheme.shapes.large) {
                    Text("Разрешить")
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            // Read as one control: "Заглушать спам, переключатель, включено".
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun VerdictNote(result: CheckResult) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            VerdictBadge(result.verdict)
            Spacer(Modifier.width(12.dp))
            Text(
                text = result.reason,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun HistoryRow(entry: AppLog.Entry) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = entry.time,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(44.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = entry.number, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = entry.detail.substringBefore(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        VerdictBadge(entry.verdict)
    }
}

@Composable
private fun VerdictBadge(verdict: Verdict) {
    val support = LocalSupportColors.current
    val background = when (verdict) {
        Verdict.SPAM -> MaterialTheme.colorScheme.errorContainer
        Verdict.CLEAN -> support.successContainer
        Verdict.UNKNOWN -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val foreground = when (verdict) {
        Verdict.SPAM -> MaterialTheme.colorScheme.onErrorContainer
        Verdict.CLEAN -> support.onSuccessContainer
        Verdict.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = background, contentColor = foreground, shape = MaterialTheme.shapes.small) {
        Text(
            text = verdictLabel(verdict),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun UpdatesBlock(
    version: String,
    update: UpdateInfo?,
    checking: Boolean,
    downloading: Boolean,
    progress: Float,
    note: String?,
    onCheck: () -> Unit,
    onInstall: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Версия $version",
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onCheck, enabled = !checking) {
            Text(if (checking) "Проверяю" else "Проверить обновления")
        }
    }

    if (note != null) {
        Text(
            text = note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp)
        )
    }

    AnimatedVisibility(
        visible = update != null,
        enter = fadeIn(tween(160)) + expandVertically(spring(dampingRatio = 0.8f)),
        exit = fadeOut(tween(120)) + shrinkVertically(tween(120))
    ) {
        update?.let { info ->
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Доступна версия ${info.version}",
                        style = MaterialTheme.typography.titleSmall
                    )
                    if (downloading) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("Скачиваю", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Button(
                            onClick = onInstall,
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Text("Обновить")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }
}

private fun verdictLabel(verdict: Verdict): String = when (verdict) {
    Verdict.SPAM -> "Спам"
    Verdict.CLEAN -> "Обычный"
    Verdict.UNKNOWN -> "Нет данных"
}
