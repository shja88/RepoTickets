package com.just4apps.tickets.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.just4apps.tickets.R
import com.just4apps.tickets.model.Rules
import com.just4apps.tickets.model.Snapshot
import com.just4apps.tickets.model.UiText

/** Goes back, after asking if there are unsaved changes */
val LocalBack = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
fun AppUi(model: AppViewModel) = AppTheme {
    val screen = model.screens.last()
    var confirmLeave by remember { mutableStateOf(false) }
    val back = {
        when {
            model.currentIsBusy() -> model.message = UiText(R.string.still_saving)
            model.currentHasUnsaved() -> confirmLeave = true
            else -> model.back()
        }
    }
    BackHandler(model.screens.size > 1, back)
    val saved = rememberSaveableStateHolder()
    CompositionLocalProvider(LocalBack provides back) {
        saved.SaveableStateProvider(screen.toString()) {
            when (screen) {
                Screen.Settings -> SettingsScreen(model)
                Screen.Projects -> ProjectsScreen(model)
                is Screen.ProjectHome -> ProjectScreen(model, screen.key)
                is Screen.ProjectSettings -> ProjectSettingsScreen(model, screen)
                is Screen.EditTicket -> TicketScreen(model, screen)
                is Screen.NewTicket -> NewTicketScreen(model, screen)
                is Screen.EditSprint -> SprintScreen(model, screen)
            }
        }
    }
    if (confirmLeave) {
        ConfirmDialog(stringResource(R.string.discard_question), stringResource(R.string.discard), onDismiss = { confirmLeave = false }) { model.back() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScaffold(
    model: AppViewModel,
    title: String,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    floatingButton: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    val message = model.message
    val text = message?.show()
    LaunchedEffect(message) {
        if (text != null) {
            snackbar.showSnackbar(text)
            model.message = null
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = { if (model.screens.size > 1) IconAction(R.drawable.ic_back, R.string.back, onClick = LocalBack.current) },
                actions = actions,
            )
        },
        bottomBar = { Box(Modifier.imePadding().navigationBarsPadding()) { bottomBar() } },
        floatingActionButton = floatingButton,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (model.working || model.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            content()
        }
    }
}

/** Shows the content once there is data, and problems with loading above it */
@Composable
fun WithData(model: AppViewModel, content: @Composable (Snapshot) -> Unit) {
    val data = model.data
    val failure = model.loadFailure
    if (data == null) {
        if (failure == null) Loading() else CenteredText(failure.show(), stringResource(R.string.retry), model::refresh)
        return
    }
    Column(Modifier.fillMaxSize()) {
        if (failure != null) Banner(stringResource(R.string.not_up_to_date, failure.show()), model::refresh)
        if (data.unreadable.isNotEmpty()) Banner(stringResource(R.string.unreadable_files, data.unreadable.joinToString(", ")))
        content(data)
    }
}

@Composable
private fun Banner(text: String, onRetry: (() -> Unit)? = null) = Surface(color = MaterialTheme.colorScheme.errorContainer) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        if (onRetry != null) TextButton(onRetry) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
fun SettingsScreen(model: AppViewModel) {
    var url by rememberSaveable { mutableStateOf(model.account?.url.orEmpty()) }
    // not saveable, so the token is never written to the saved state of the activity
    var token by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val askPermission = { if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
    AppScaffold(model, stringResource(R.string.settings)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            model.account?.let { Text(stringResource(R.string.signed_in, it.login, "${it.repo.owner}/${it.repo.name}")) }
            OutlinedTextField(
                url, { url = it }, Modifier.fillMaxWidth().testTag("url"), singleLine = true,
                label = { Text(stringResource(R.string.repo_url)) },
                placeholder = { Text("https://github.com/owner/repository") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                token, { token = it }, Modifier.fillMaxWidth().testTag("token"), singleLine = true,
                label = { Text(stringResource(R.string.token)) },
                supportingText = { Text(stringResource(if (model.account == null) R.string.token_help else R.string.token_keep)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Text(stringResource(R.string.repo_help), style = MaterialTheme.typography.bodySmall)
            model.connectFailure?.let { Text(it.show(), color = MaterialTheme.colorScheme.error) }
            Button({ model.connect(url, token) { askPermission() } }, Modifier.testTag("connect"), enabled = !model.working) {
                Text(stringResource(R.string.connect))
            }
            HorizontalDivider()
            Text(stringResource(R.string.notifications), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.notifications_help), style = MaterialTheme.typography.bodySmall)
            val notify = model.notify
            Toggle(R.string.notify_pref_assigned, notify.assigned) { model.changeNotify(notify.copy(assigned = it)); askPermission() }
            Toggle(R.string.notify_pref_changes, notify.changes) { model.changeNotify(notify.copy(changes = it)); askPermission() }
            Toggle(R.string.notify_pref_comments, notify.comments) { model.changeNotify(notify.copy(comments = it)); askPermission() }
            Toggle(R.string.notify_pref_new, notify.newTickets) { model.changeNotify(notify.copy(newTickets = it)); askPermission() }
        }
    }
}

@Composable
fun Toggle(label: Int, on: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(on, onChange)
    }

@Composable
fun ProjectsScreen(model: AppViewModel) {
    var adding by rememberSaveable { mutableStateOf(false) }
    AppScaffold(
        model, stringResource(R.string.projects),
        actions = {
            IconAction(R.drawable.ic_refresh, R.string.refresh, onClick = model::refresh)
            IconAction(R.drawable.ic_settings, R.string.settings) { model.open(Screen.Settings) }
        },
        floatingButton = { if (model.data != null) AddButton(R.string.new_project) { adding = true } },
    ) {
        WithData(model) { data ->
            if (data.projects.isEmpty()) CenteredText(stringResource(R.string.no_projects))
            else Refreshable(model) {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(data.projects, { it.key }) { project ->
                        val open = data.ticketsOf(project.key).count { !it.archived && !data.isDone(it) }
                        ListItem(
                            headlineContent = { Text(project.name) },
                            supportingContent = { Text(stringResource(R.string.open_tickets, open)) },
                            leadingContent = { Text(project.key, color = MaterialTheme.colorScheme.primary) },
                            modifier = Modifier.clickable { model.open(Screen.ProjectHome(project.key)) },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    if (adding) NewProjectDialog(model) { adding = false }
}

@Composable
private fun NewProjectDialog(model: AppViewModel, onDismiss: () -> Unit) {
    var key by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var failure by remember { mutableStateOf<UiText?>(null) }
    val valid = Rules.PROJECT_KEY.matches(key) && name.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.new_project)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.testTag("project-name"), singleLine = true, label = { Text(stringResource(R.string.field_name)) })
                OutlinedTextField(
                    key, { key = it.uppercase().trim() }, Modifier.testTag("project-key"), singleLine = true,
                    label = { Text(stringResource(R.string.project_key)) },
                    supportingText = { Text(stringResource(R.string.error_project_key)) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
                failure?.let { Text(it.show(), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton({ failure = null; model.createProject(key, name, { failure = it }, onDismiss) }, enabled = valid && !model.working) {
                Text(stringResource(R.string.create))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
