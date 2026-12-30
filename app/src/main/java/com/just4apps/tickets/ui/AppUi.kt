package com.just4apps.tickets.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.just4apps.tickets.KeyValueBl
import com.just4apps.tickets.R
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.repo.Answers
import com.just4apps.tickets.repo.ChildrenChoice
import com.just4apps.tickets.repo.ClosedParentQuestion
import com.just4apps.tickets.repo.DraftKind
import com.just4apps.tickets.repo.OpenChildrenQuestion
import com.just4apps.tickets.repo.RemovedFieldQuestion
import com.just4apps.tickets.repo.RepoPaths
import com.just4apps.tickets.repo.Version

/** Goes back, after asking if there are unsaved changes */
val LocalBack = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
fun AppUi(model: AppViewModel) = AppTheme {
    val screen = model.screens.last()
    var confirmLeave by remember(screen) { mutableStateOf(false) }
    val back = {
        when {
            // the second of two quick taps
            screen != model.screens.last() -> {}
            model.currentIsBusy() -> model.message = UiText(R.string.still_saving)
            model.currentHasUnsaved() -> confirmLeave = true
            else -> model.back(screen)
        }
    }
    BackHandler(model.screens.size > 1, back)
    val saved = rememberSaveableStateHolder()
    CompositionLocalProvider(LocalBack provides back) {
        saved.SaveableStateProvider(screen.toString()) {
            when (screen) {
                Screen.Settings -> SettingsScreen(model)
                Screen.CreateRepositories -> CreateRepositoriesScreen(model)
                Screen.Projects -> ProjectsScreen(model)
                is Screen.ProjectHome -> ProjectScreen(model, screen.key)
                is Screen.ProjectSettings -> ProjectSettingsScreen(model, screen.key)
                is Screen.Edit -> when (screen.key.kind) {
                    DraftKind.TICKET -> TicketScreen(model, screen.key)
                    DraftKind.NEW_TICKET -> NewTicketScreen(model, screen.key)
                    DraftKind.NEW_PROJECT -> NewProjectScreen(model, screen.key)
                    DraftKind.NEW_SPRINT, DraftKind.SPRINT -> SprintScreen(model, screen.key)
                    DraftKind.NEW_COLUMN, DraftKind.COLUMN -> ColumnScreen(model, screen.key)
                    DraftKind.NEW_FIELD -> NewFieldScreen(model, screen.key)
                    DraftKind.FIELD -> FieldScreen(model, screen.key)
                    // these are parts of other screens
                    DraftKind.PROJECT, DraftKind.COMMENT, DraftKind.NEW_COMMENT -> {}
                }
            }
        }
    }
    if (confirmLeave) {
        ConfirmDialog(stringResource(R.string.discard_question), stringResource(R.string.discard), onDismiss = { confirmLeave = false }) { model.back(screen) }
    }
    model.question?.let { QuestionDialog(model, it) }
}

@Composable
private fun QuestionDialog(model: AppViewModel, question: Question) {
    val about = question.about
    val answers: List<Pair<Int, () -> Unit>> = when (about) {
        is OpenChildrenQuestion -> {
            val shown = about.open.map { it.id }.toSet()
            fun answer(choice: ChildrenChoice) = { question.onAnswer(Answers(choice, shown)) }
            listOfNotNull(
                R.string.answer_done to answer(ChildrenChoice.DONE),
                R.string.answer_wont_do to answer(ChildrenChoice.WONT_DO),
                (R.string.answer_unlink to answer(ChildrenChoice.UNLINK)).takeIf { about.canUnlink },
            )
        }
        is ClosedParentQuestion -> listOf(R.string.answer_reopen to { question.onAnswer(Answers(reopen = about.closed.map { it.id }.toSet())) })
        is RemovedFieldQuestion -> listOf(R.string.answer_restore to question.onRestore, R.string.answer_add_new to question.onAddAnyway)
        else -> emptyList()
    }
    val cancel = { if (model.closeQuestion(question)) question.onCancel() }
    AlertDialog(
        onDismissRequest = cancel,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(about.text.show(), Modifier.padding(bottom = 8.dp))
                answers.forEach { (label, onAnswer) ->
                    TextButton({ if (model.closeQuestion(question)) onAnswer() }) { Text(stringResource(label)) }
                }
            }
        },
        confirmButton = { TextButton(cancel) { Text(stringResource(R.string.cancel)) } },
    )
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

/** Somebody could create hundreds of them with Git, and they would fill the screen */
private const val MAX_UNREADABLE = 5

/** Shows the content once there is data, and problems with loading above it */
@Composable
fun WithData(model: AppViewModel, content: @Composable (Version) -> Unit) {
    val data = model.data
    val failure = model.loadFailure
    if (data == null) {
        if (failure == null) Loading() else CenteredText(failure.show(), stringResource(R.string.retry), model::refresh)
        return
    }
    Column(Modifier.fillMaxSize()) {
        if (model.ticketsArePublic) Banner(stringResource(R.string.tickets_are_public, model.account?.tickets?.fullName.orEmpty()), weight = FontWeight.Bold)
        if (failure != null) Banner(stringResource(R.string.not_up_to_date, failure.show()), model::refresh)
        val unreadable = data.projects.flatMap { it.unreadable }
        if (unreadable.isNotEmpty()) Banner(stringResource(R.string.unreadable_tickets, unreadable.size, unreadable.take(MAX_UNREADABLE).joinToString(", ") + if (unreadable.size > MAX_UNREADABLE) ", …" else ""))
        content(data)
    }
}

@Composable
private fun Banner(text: String, onRetry: (() -> Unit)? = null, weight: FontWeight? = null) = Surface(color = MaterialTheme.colorScheme.errorContainer) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), fontWeight = weight, style = MaterialTheme.typography.bodySmall)
        if (onRetry != null) TextButton(onRetry) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
fun SettingsScreen(model: AppViewModel) {
    var url by rememberSaveable { mutableStateOf(model.account?.url.orEmpty()) }
    // not saveable, so the token is never written to the saved state of the activity
    var token by remember { mutableStateOf("") }
    var seconds by rememberSaveable { mutableStateOf(model.secondsBetweenChecks.toString()) }
    AppScaffold(model, stringResource(R.string.settings)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            model.account?.let {
                Text(stringResource(R.string.signed_in, it.login, it.settings.fullName))
                Text(stringResource(R.string.tickets_repo, it.tickets.fullName))
                Text(stringResource(if (it.isAdmin) R.string.you_are_admin else R.string.you_are_regular))
            }
            OutlinedTextField(
                url, { url = it }, Modifier.fillMaxWidth().testTag("url"), singleLine = true,
                label = { Text(stringResource(R.string.repo_url)) },
                placeholder = { Text("https://github.com/owner/repository") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                token, { token = it }, Modifier.fillMaxWidth().testTag("token"), singleLine = true,
                label = { Text(stringResource(R.string.token)) },
                supportingText = { Text(stringResource(if (model.hasToken) R.string.token_keep else R.string.token_help)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Text(stringResource(R.string.repo_help), style = MaterialTheme.typography.bodySmall)
            model.connectFailure?.let { Text(it.show(), color = MaterialTheme.colorScheme.error) }
            Button({ model.connect(url, token) }, Modifier.testTag("connect"), enabled = !model.working) {
                Text(stringResource(R.string.connect))
            }
            HorizontalDivider()
            val min = KeyValueBl.MIN_SECONDS_BETWEEN_CHECKS
            fun valid(text: String) = text.toIntOrNull()?.takeIf { it >= min }
            OutlinedTextField(
                seconds, { text -> seconds = text; valid(text)?.let(model::changeSecondsBetweenChecks) },
                Modifier.fillMaxWidth().testTag("seconds"), singleLine = true, isError = valid(seconds) == null,
                label = { Text(stringResource(R.string.seconds_between_checks)) },
                supportingText = {
                    Text(stringResource(if (valid(seconds) == null) R.string.seconds_problem else R.string.seconds_help, min))
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }
}

/** Explains what the two repositories are for before the app creates them */
@Composable
fun CreateRepositoriesScreen(model: AppViewModel) = AppScaffold(model, stringResource(R.string.create_repos)) {
    val setup = model.setup ?: return@AppScaffold
    val needs = setup.needs
    val isPublic = setup.isPublic
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.settings_repo_is, "${needs.owner}/${needs.name}"), fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.settings_repo_about))
        // GitHub reports a repository without access as missing
        if (needs.existing == null) Text(stringResource(R.string.settings_repo_missing))
        if (needs.existing == null) {
            Row(
                Modifier.fillMaxWidth().testTag("public").toggleable(setup.wantsPublic, !model.working, Role.Switch, onValueChange = setup::changePublic),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.public_settings), Modifier.weight(1f))
                Switch(setup.wantsPublic, null, enabled = !model.working)
            }
        }
        if (isPublic) PublicWarning(setup.understood, !model.working) { setup.understood = it }
        Text(
            stringResource(
                when {
                    needs.isOrganization -> if (isPublic) R.string.organization_public else R.string.organization_private
                    else -> if (isPublic) R.string.personal_public else R.string.personal_private
                }
            )
        )
        HorizontalDivider()
        OutlinedTextField(
            setup.ticketsName, { setup.ticketsName = it }, Modifier.fillMaxWidth().testTag("tickets-name"), enabled = !model.working, singleLine = true,
            label = { Text(stringResource(R.string.tickets_repo_name)) }, supportingText = { Text(stringResource(R.string.tickets_repo_about)) },
        )
        model.createFailure?.let { Text(it.show(), color = MaterialTheme.colorScheme.error) }
        Button(model::createRepositories, Modifier.testTag("create"), enabled = !model.working && (!isPublic || setup.understood)) {
            Text(stringResource(R.string.create))
        }
    }
}

@Composable
private fun PublicWarning(understood: Boolean, enabled: Boolean, onUnderstood: (Boolean) -> Unit) =
    WarningBox(stringResource(R.string.public_title), Modifier.testTag("public-warning")) {
        Text(stringResource(R.string.public_who), fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.public_what))
        Text(stringResource(R.string.public_forever), fontWeight = FontWeight.Bold)
        Row(
            Modifier.fillMaxWidth().testTag("understood").toggleable(understood, enabled, Role.Checkbox, onValueChange = onUnderstood),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            val colors = MaterialTheme.colorScheme
            Checkbox(understood, null, enabled = enabled, colors = CheckboxDefaults.colors(checkedColor = colors.error, uncheckedColor = colors.error, checkmarkColor = colors.onError))
            Text(stringResource(R.string.public_understood))
        }
    }

@Composable
fun ProjectsScreen(model: AppViewModel) = AppScaffold(
    model, stringResource(R.string.projects),
    actions = {
        IconAction(R.drawable.ic_refresh, R.string.refresh, onClick = model::refresh)
        IconAction(R.drawable.ic_settings, R.string.settings) { model.open(Screen.Settings) }
    },
    floatingButton = { if (model.data != null && model.isAdmin) AddButton(R.string.new_project) { model.openNew(DraftKind.NEW_PROJECT, "") } },
) {
    WithData(model) { data ->
        if (data.projects.isEmpty()) CenteredText(stringResource(if (model.isAdmin) R.string.no_projects else R.string.no_projects_regular))
        else Refreshable(model) {
            LazyColumn(Modifier.fillMaxSize()) {
                items(data.projects, { it.key }) { project ->
                    ListItem(
                        headlineContent = { Text(project.name) },
                        supportingContent = { Text(stringResource(R.string.open_tickets, project.tickets.values.count { !project.isClosed(it) })) },
                        leadingContent = { Text(project.key, color = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.testTag("project-${project.key}").clickable { model.open(Screen.ProjectHome(project.key)) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

/** Above every form that is saved in the settings repository */
@Composable
private fun SettingsNotice(model: AppViewModel) {
    val colors = MaterialTheme.colorScheme
    if (!model.isAdmin) Text(stringResource(R.string.only_admins), color = colors.error, fontWeight = FontWeight.Bold)
    if (!model.settingsArePublic) return
    Surface(Modifier.fillMaxWidth().testTag("public-notice"), RoundedCornerShape(8.dp), colors.errorContainer) {
        Row(Modifier.padding(12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            AppIcon(R.drawable.ic_warning, null)
            Text(stringResource(R.string.public_notice), fontWeight = FontWeight.Bold)
        }
    }
}

/** The screen of a form, with the bar that saves it */
@Composable
fun FormScreen(model: AppViewModel, key: FormKey, title: String, content: @Composable (Version, Editor) -> Unit) {
    val editor = model.editor(key)
    AppScaffold(
        model, title,
        bottomBar = { if (editor != null) SaveBar(editor, model.data?.project(key.project)) { model.save(editor) } },
    ) {
        WithData(model) { data ->
            if (editor == null) CenteredText(stringResource(R.string.error_gone))
            else Form {
                if (key.kind.isSetting) SettingsNotice(model)
                content(data, editor)
            }
        }
    }
}

@Composable
fun NewProjectScreen(model: AppViewModel, key: FormKey) = FormScreen(model, key, stringResource(R.string.new_project)) { _, editor ->
    TextFormField(editor, RepoPaths.NAME)
    TextFormField(editor, AppViewModel.KEY, help = stringResource(R.string.error_project_key)) { it.lowercase().trim() }
}
