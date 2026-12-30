package dev.orcawatch

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.format.DateUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.orcawatch.critter.Look
import dev.orcawatch.orca.AGENT_SESSION_ID_PATTERN
import dev.orcawatch.orca.Answer
import dev.orcawatch.orca.Approval
import dev.orcawatch.orca.Ask
import dev.orcawatch.orca.Automation
import dev.orcawatch.orca.BOTS_OFFER_ANSWER_CAP
import dev.orcawatch.orca.BOT_IMPORT_ACCEPT_ANSWER
import dev.orcawatch.orca.BOT_OFFER_DISMISS_ANSWER
import dev.orcawatch.orca.BROWSER_MOBILE_STOP_CAP
import dev.orcawatch.orca.BROWSER_STOP_HARD_RELOAD_CAP
import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.BotChat
import dev.orcawatch.orca.BotState
import dev.orcawatch.orca.BotWorker
import dev.orcawatch.orca.Chat
import dev.orcawatch.orca.Coder
import dev.orcawatch.orca.FILES_EXPLORER_MUTATIONS_CAP
import dev.orcawatch.orca.FILES_READ_DOC_PREVIEW_CAP
import dev.orcawatch.orca.FILES_WRITE_IF_UNCHANGED_CAP
import dev.orcawatch.orca.GOOGLE_CONNECT_CAP
import dev.orcawatch.orca.GitHubProjectItemRow
import dev.orcawatch.orca.HOST_NOTIFICATION_SETTINGS_CAP
import dev.orcawatch.orca.Item
import dev.orcawatch.orca.Line
import dev.orcawatch.orca.MOBILE_PROJECT_ADMISSION_CAP
import dev.orcawatch.orca.Picture
import dev.orcawatch.orca.PrChangedFile
import dev.orcawatch.orca.Progress
import dev.orcawatch.orca.Prompt
import dev.orcawatch.orca.SESSION_TAB_CLOSE_FORCE_CAP
import dev.orcawatch.orca.SESSION_TERMINAL_SCROLLBACK_CAP
import dev.orcawatch.orca.STAGED_TARGET_SELECTION_CAP
import dev.orcawatch.orca.SessionTabSummary
import dev.orcawatch.orca.Suggestion
import dev.orcawatch.orca.TEXT_ATTACHMENT_READ_CAP
import dev.orcawatch.orca.WorkerApproval
import dev.orcawatch.orca.buildCompactFileDiffLines
import dev.orcawatch.orca.extractMarkdownHttpsImages
import dev.orcawatch.orca.extractVisualFileRefs
import dev.orcawatch.orca.extractVisualImageSrcs
import dev.orcawatch.orca.isConcreteLinearWorkspaceId
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** What a tap can do. */
interface Actions {
    fun open(page: Page)
    fun refresh()
    fun talk(page: Page.ChatPage)
    fun showAsks(bot: Bot)
    fun dictate(onHeard: (String) -> Unit)
    fun redraw()
    fun readAloud(text: String)
    fun answerItem(page: Page.ItemPage, text: String, asAnswer: Boolean)
    fun sendChat(page: Page.ChatPage, text: String)
    fun approve(page: Page.ChatPage, prompt: Prompt.Approve, allow: Boolean)
    fun approveWorker(page: Page.ChatPage, prompt: Prompt.WorkerApprove, allow: Boolean)
    fun answerChat(page: Page.ChatPage, prompt: Prompt.Question, answers: Map<Int, Answer>)
    fun setChatOption(page: Page.ChatPage, key: String, value: String)
    fun runConversationCommand(page: Page.ChatPage, command: String)
    fun sendQueuedMessage(page: Page.ChatPage, messageId: String)
    fun beginEditQueuedMessage(page: Page.ChatPage, msg: dev.orcawatch.orca.QueuedMessage)
    fun moveQueuedMessageBefore(page: Page.ChatPage, messageId: String, beforeMessageId: String?)
    fun moveQueuedMessageAfter(page: Page.ChatPage, messageId: String, afterMessageId: String)
    fun deleteQueuedMessage(page: Page.ChatPage, messageId: String)
    fun resumeQueuedMessages(page: Page.ChatPage)
    fun sendAllQueuedMessages(page: Page.ChatPage)
    fun loadFullLine(page: Page.ChatPage, itemId: String)
    fun skipAsyncQuestion(page: Page.ChatPage, itemId: String)
    fun setUsageLimitContinue(page: Page.ChatPage, turnItemId: String, resetsAt: Long, resume: Boolean)
    fun setThreadGoal(page: Page.ChatPage, objective: String)
    fun setThreadGoalStatus(page: Page.ChatPage, status: String)
    fun clearThreadGoal(page: Page.ChatPage)
    fun renameChat(page: Page.ChatPage, sessionId: String, name: String)
    fun refreshWorkers(page: Page.ChatPage)
    fun openWorker(page: Page.ChatPage, entry: dev.orcawatch.orca.WorkerDockEntry)
    fun loadOlderHistory(page: Page.ChatPage)
    fun checkRewindCheckpoint(page: Page.ChatPage, itemId: String, expectedEpoch: String, expectedSeq: Long?)
    fun rewindChat(page: Page.ChatPage, itemId: String, expectedEpoch: String, restoreFiles: Boolean = false)
    fun loadSessionCommands(page: Page.ChatPage)
    fun loadSessionMcp(page: Page.ChatPage)
    fun reconnectSessionMcp(page: Page.ChatPage, server: String)
    fun toggleSessionMcp(page: Page.ChatPage, server: String, enabled: Boolean)
    fun assistantSettings()
    fun continueChat(page: Page.ChatPage)
    fun halt(page: Page.ChatPage)
    fun handsFree(on: Boolean)
    fun speakReplies(on: Boolean)
    fun instant(on: Boolean)
    fun reconnect()
    fun away(page: Page.Away, on: Boolean)
    fun write(
        presets: List<String> = emptyList(),
        initial: String = "",
        showPresets: Boolean = true,
        trim: Boolean = true,
        allowEmpty: Boolean = false,
        onTextChanged: ((String) -> Unit)? = null,
        hintText: String? = null,
        onWords: (String) -> Unit,
    )
    fun written(page: Page.Write, words: String)
    fun loadPicture(page: Page.ItemPage, picture: Picture)
    fun runAutomation(page: Page.AutomationPage)
    fun enableAutomation(page: Page.AutomationPage, on: Boolean)
    fun deleteAutomation(page: Page.AutomationPage)
    fun refreshAutomationDetail(page: Page.AutomationPage)
    fun createAutomation(page: Page.NewAutomationPage)
    fun startSuggestion(page: Page.SuggestionPage)
    fun dismissSuggestion(page: Page.SuggestionPage)
    fun pauseBot(page: Page.More, bot: Bot, paused: Boolean)
    fun setAsksBeforeActing(page: Page.More, bot: Bot, asks: Boolean)
    fun searchChats(page: Page.SearchChatsPage, query: String)
    fun rememberFact(page: Page.MemoryPage, text: String)
    fun forgetMemoryFact(page: Page.MemoryPage, fact: String)
    fun rewordMemoryFact(page: Page.MemoryPage, oldFact: String, newText: String)
    fun undoMemoryChange(page: Page.MemoryPage, changeId: String)
    fun tidyUpNow(page: Page.MemoryPage)
    fun undoTidyUp(page: Page.MemoryPage, rowId: String)
    fun checkBotTools(page: Page.ToolsPage)
    fun setBotHostMcp(page: Page.ToolsPage, enabled: Boolean)
    fun refreshSkills(page: Page.SkillsPage)
    fun refreshGroup(page: Page.GroupChatPage)
    fun sendGroupMessage(page: Page.GroupChatPage, text: String)
    fun stopGroup(page: Page.GroupChatPage)
    fun selectGroupThread(page: Page.GroupChatPage, threadId: String?)
    fun newGroupThread(page: Page.GroupChatPage)
    fun renameGroupThread(page: Page.GroupChatPage, title: String)
    fun setGroupReplyMode(page: Page.GroupChatPage, mentionsOnly: Boolean)
    fun deleteGroup(page: Page.GroupChatPage)
    fun createGroup(page: Page.NewGroupPage, name: String, botIds: List<String>)
    fun refreshVault(page: Page.VaultPage)
    fun searchVault(page: Page.VaultPage, query: String?)
    fun refreshVaultSearchStatus(page: Page.VaultPage)
    fun refreshArtifacts(page: Page.ArtifactsPage, cursor: String? = null)
    fun refreshWebhooks(page: Page.WebhooksPage)
    fun refreshWebhookCalls(page: Page.WebhookPage)
    fun setWebhookPaused(page: Page.WebhookPage, paused: Boolean)
    fun refreshAccessRequests(page: Page.AccessRequestsPage)
    fun decideAccessRequest(page: Page.AccessRequestPage, allow: Boolean)
    fun decidePairedServerAsk(page: Page.PairedServerAskPage, decision: String)
    fun setJiraFilter(page: Page.JiraIssuesPage, filter: String)
    fun searchJiraIssues(page: Page.JiraIssuesPage, query: String?)
    fun refreshJiraIssue(page: Page.JiraIssuePage)
    fun refreshActivity(page: Page.ActivityPage)
    fun setLookAround(page: Page.LookAroundPage, on: Boolean? = null, every: String? = null, weekdaysOnly: Boolean? = null, focus: String? = null)
    fun lookNow(page: Page.More, bot: Bot)
    fun resetHomeChat(page: Page.More, bot: Bot)
    fun moveItem(page: Page.ItemPage, status: String)
    fun snoozeItem(page: Page.ItemPage, until: Long?)
    fun clearItemAlert(page: Page.ItemPage)
    fun startCoder(page: Page.StartCoder, agent: String, prompt: String)
    fun toggleWorkerKeepOpen(page: Page.ChatPage, keep: Boolean)
    fun refreshTerminal(page: Page.TerminalPage)
    fun inspectTerminalProcess(page: Page.TerminalPage)
    fun retryBotKickoff(page: Page.More, bot: Bot)
    fun refreshRestartResumable(page: Page.RestartResumablePage)
    fun continueRestartOffers(page: Page.RestartResumablePage, host: dev.orcawatch.orca.Host?, sessionIds: List<String>?)
    fun dismissRestartOffers(page: Page.RestartResumablePage, host: dev.orcawatch.orca.Host?, sessionIds: List<String>?)
    fun refreshTaskFolder(page: Page.StartCoder)
    fun refreshHostHealth(page: Page.HostHealthPage)
    fun refreshHostAgents(page: Page.HostHealthPage)
    fun refreshUpdates(page: Page.UpdatesPage, preserveNote: Boolean = false)
    fun checkHostUpdate(page: Page.UpdatesPage, host: dev.orcawatch.orca.Host)
    fun downloadHostUpdate(page: Page.UpdatesPage, host: dev.orcawatch.orca.Host)
    fun installHostUpdate(page: Page.UpdatesPage, host: dev.orcawatch.orca.Host, expectedVersion: String?)
    fun runCliUpdate(page: Page.UpdatesPage, host: dev.orcawatch.orca.Host, agent: String)
    fun activateWorktree(page: Page.StartCoder)
    fun clearQuietActivity(page: Page.Coders)
    fun refreshPairedServers(page: Page.PairedServersPage)
    fun refreshSshTargets(page: Page.SshTargetsPage)
    fun refreshSshTargetState(page: Page.SshTargetsPage, targetId: String)
    fun checkRemoteSshAgents(page: Page.SshTargetsPage, targetId: String)
    fun connectSshTarget(page: Page.SshTargetsPage, targetId: String)
    fun loadManagedServerStatus(page: Page.SshTargetsPage, environmentId: String, userInitiated: Boolean = false)
    fun updateManagedServer(
        page: Page.SshTargetsPage,
        environmentId: String,
        label: String,
        deferred: dev.orcawatch.orca.ManagedServerUpdateOutcome.Deferred? = null,
        incumbentVersion: String? = null,
        confirmation: dev.orcawatch.orca.ManagedServerDeferralConfirm? = null,
    )
    fun refreshAccounts(page: Page.AccountsPage, staleRefresh: Boolean, force: Boolean = false, refreshUsage: Boolean = false, refreshProvider: String? = null)
    fun selectAccount(page: Page.AccountsPage, provider: String, option: dev.orcawatch.orca.ManagedAccountOption)
    fun renameAccount(page: Page.AccountsPage, provider: String, accountId: String, displayName: String)
    fun refreshGitLabTodos(page: Page.GitLabTodosPage, wakeWsl: Boolean)
    fun openGitLabTodo(page: Page.GitLabTodosPage, todo: dev.orcawatch.orca.GitLabTodo)
    fun refreshGitLabWorkItems(page: Page.GitLabWorkItemsPage, wakeWsl: Boolean, force: Boolean = false)
    fun refreshGitLabWorkItem(page: Page.GitLabWorkItemPage, wakeWsl: Boolean)
    fun retryGitLabJob(page: Page.GitLabWorkItemPage, job: dev.orcawatch.orca.GitLabPipelineJob)
    fun mergeGitLabMR(page: Page.GitLabWorkItemPage, method: String = "merge")
    fun markGitLabMRReady(page: Page.GitLabWorkItemPage)
    fun updateGitLabMRState(page: Page.GitLabWorkItemPage, state: String)
    fun refreshGitLabAssignableUsers(page: Page.GitLabMRReviewersPage)
    fun toggleGitLabMRReviewer(page: Page.GitLabMRReviewersPage, user: dev.orcawatch.orca.GitLabUser, add: Boolean)
    fun createGitLabIssue(page: Page.GitLabWorkItemsPage, title: String)
    fun updateGitLabIssueState(page: Page.GitLabWorkItemPage, state: String)
    fun resolveGitLabDiscussion(page: Page.GitLabWorkItemPage, discussionId: String, resolved: Boolean)
    fun resolveGitConflict(page: Page.StartCoder, filePath: String, resolution: String)
    fun commentOnGitLabWorkItem(page: Page.GitLabWorkItemPage, body: String)
    fun refreshGitLabJobTrace(page: Page.GitLabJobTracePage)
    fun openCreatePr(page: Page.StartCoder)
    fun draftPrFields(page: Page.StartCoder)
    fun cancelDraftPr(page: Page.StartCoder)
    fun createPr(page: Page.StartCoder)
    fun refreshRepoPrs(page: Page.PrsPage)
    fun searchRepoPrs(page: Page.PrsPage, query: String?)
    fun rerunPrChecks(page: Page.PrPage)
    fun commentOnPr(page: Page.PrPage, text: String)
    fun replyToPrReviewThread(page: Page.PrPage, comment: dev.orcawatch.orca.PrComment, body: String)
    fun resolvePrThread(page: Page.PrPage, threadId: String, resolve: Boolean)
    fun markPrReady(page: Page.PrPage)
    fun togglePrReviewer(page: Page.PrReviewersPage, login: String, request: Boolean)
    fun updatePrTitle(page: Page.PrPage, title: String)
    fun markPrDraft(page: Page.PrPage)
    fun setPrState(page: Page.PrPage, state: String)
    fun mergePr(page: Page.PrPage)
    fun setPrAutoMerge(page: Page.PrPage, enabled: Boolean)
    fun syncGit(page: Page.StartCoder, push: Boolean)
    fun publishBranch(page: Page.StartCoder)
    fun fastForwardGit(page: Page.StartCoder)
    fun rebaseFromBase(page: Page.StartCoder, baseRef: String)
    fun completeMerge(page: Page.StartCoder)
    fun gitFetch(page: Page.StartCoder)
    fun abortConflict(page: Page.StartCoder, operation: String)
    fun searchFiles(page: Page.SearchFilesPage, query: String)
    fun searchCode(page: Page.SearchCodePage, query: String)
    fun setFileStaged(page: Page.DiffPage, staged: Boolean)
    fun discardFile(page: Page.DiffPage)
    fun stageAllFiles(page: Page.StartCoder)
    fun unstageAllFiles(page: Page.StartCoder)
    fun draftCommitMessage(page: Page.StartCoder)
    fun cancelDraftCommit(page: Page.StartCoder)
    fun gitCommit(page: Page.StartCoder, message: String)
    fun checkoutBranch(page: Page.BranchesPage, branch: String)
    fun setWorkspacePinned(page: Page.StartCoder, pinned: Boolean)
    fun setWorkspaceMuted(page: Page.StartCoder, muted: Boolean)
    fun setWorkspaceNote(page: Page.StartCoder, note: String)
    fun sleepWorkspace(page: Page.StartCoder)
    fun checkAtRiskBeforeArchive(page: Page.StartCoder)
    fun archiveWorkspace(page: Page.StartCoder)
    fun commentOnIssue(page: Page.IssuePage, text: String)
    fun setIssueState(page: Page.IssuePage, state: String)
    fun updateIssueTitle(page: Page.IssuePage, title: String)
    fun toggleIssueLabel(page: Page.IssueLabelsPage, label: String, add: Boolean)
    fun toggleIssueAssignee(page: Page.IssueAssigneesPage, login: String, add: Boolean)
    fun workOnIssue(page: Page.IssuePage)
    fun createIssue(page: Page.IssuesPage, title: String)
    fun searchRepoIssues(page: Page.IssuesPage, query: String?)
    fun commentOnLinearIssue(page: Page.LinearIssuePage, text: String)
    fun workOnLinearIssue(page: Page.LinearIssuePage)
    fun setLinearIssueState(page: Page.LinearIssuePage, state: dev.orcawatch.orca.LinearWorkflowState)
    fun setLinearIssuePriority(page: Page.LinearIssuePage, priority: Int)
    fun refreshLinearProjects(page: Page.LinearProjectsPage, force: Boolean = false)
    fun refreshLinearProjectIssues(page: Page.LinearProjectIssuesPage, force: Boolean = false)
    fun openLinearLabels(page: Page.LinearIssuePage)
    fun toggleLinearIssueLabel(page: Page.LinearIssuePage, label: dev.orcawatch.orca.LinearLabel, add: Boolean)
    fun openLinearAssignee(page: Page.LinearIssuePage)
    fun setLinearIssueAssignee(page: Page.LinearIssuePage, member: dev.orcawatch.orca.LinearMember?)
    fun setLinearFilter(page: Page.LinearIssuesPage, filter: String)
    fun searchLinearIssues(page: Page.LinearIssuesPage, query: String?)
    fun createLinearIssue(page: Page.LinearIssuesPage, team: dev.orcawatch.orca.LinearTeam, title: String)

    fun refreshSharedBots(page: Page.SharedBotsPage)
    fun answerSharedBot(page: Page.SharedBotsPage, shareId: String, accept: Boolean)
    fun refreshRelayedWorktrees(page: Page.RelayedWorktreesPage)
    fun refreshSessionTabs(page: Page.SessionTabsPage)
    fun refreshMarkdownTab(page: Page.MarkdownTabPage)
    fun prepareVaultHandoff(page: Page.VaultSessionPage)
    fun selectCoderAgent(page: Page.StartCoder, agent: String)
    fun refreshAgents(page: Page.AgentsPage)
    fun refreshAgentConversation(page: Page.AgentConversationPage)
    fun refreshWorktrees(page: Page.WorktreeListPage)
    fun refreshWorktreeInfo(page: Page.WorktreeInfoPage)
    fun refreshLinearViews(page: Page.LinearViewsPage, model: String = page.model, force: Boolean = false)
    fun refreshLinearCustomView(page: Page.LinearCustomViewPage, force: Boolean = false)
    fun refreshWebhookCard(page: Page.WebhookPage)
    fun openGitHubWorkItemPreview(host: dev.orcawatch.orca.Host, repoId: String, owner: String, ownerRepo: String, number: Int, type: String, hostName: String?)
    fun refreshGitHubWorkItemPreview(page: Page.GitHubWorkItemPreviewPage)
    fun toggleSlackMirror(page: Page.ChatPage, on: Boolean)
    fun actSlackMirrorPost(page: Page.ChatPage, itemId: String, action: String)
    fun openMarkdownImage(page: Page.MarkdownTabPage, url: String, title: String)
    fun setLinearMcpFilter(page: Page.LinearIssuesPage, priority: Int?, orderBy: String, loadMore: Boolean = false)
    fun selectLinearWorkspace(page: Page.LinearIssuesPage, workspaceId: String)
    fun selectLinearProjectsWorkspace(page: Page.LinearProjectsPage, workspaceId: String)
    fun startCreateLinearProject(page: Page.LinearProjectsPage)
    fun confirmCreateLinearProject(page: Page.LinearProjectsPage)
    fun toggleJiraQuickFilter(page: Page.JiraIssuesPage, status: String)
    fun selectJiraSavedFilter(page: Page.JiraIssuesPage, id: String?)
    fun sendWebhookSample(page: Page.WebhookPage)
    fun refreshPrFileDiff(page: Page.PrFileDiffPage)
    fun togglePrFileViewed(page: Page.PrPage, file: PrChangedFile)
    fun togglePrFileDiffViewed(page: Page.PrFileDiffPage)
    fun resolvePrCheckoutBase(page: Page.PrPage)
    fun resolveMrCheckoutBase(page: Page.GitLabWorkItemPage)
    fun refreshGitHubProjects(page: Page.GitHubProjectsPage)
    fun refreshGitHubProject(page: Page.GitHubProjectPage, viewId: String? = page.selectedViewId)
    fun openGitHubProjectItemDetail(page: Page.GitHubProjectPage, item: GitHubProjectItemRow)
    fun refreshMcpServers(page: Page.McpServersPage)
    fun selectMcpServer(page: Page.McpServersPage, id: String)
    fun discoverCommitModels(page: Page.StartCoder)
    fun runForkSync(page: Page.StartCoder)
    fun toggleShowAllBotChats(page: Page.More)
    fun selectBotTool(page: Page.ToolsPage, name: String)
    fun cancelBotToolCheck(page: Page.ToolsPage)
    fun loadGroupTurnRows(page: Page.GroupChatPage, operationId: String)
    fun reorderBotGroup(page: Page.GroupsPage, groupId: String, newOrder: Int)
    fun checkMcpProblems(page: Page.McpServersPage, scope: String = "remote")
    fun cancelMcpProblems(page: Page.McpServersPage)
    fun toggleMcpServerAgent(page: Page.McpServersPage, serverId: String, agent: String, enabled: Boolean)
    fun toggleMcpServerSharedProcess(page: Page.McpServersPage, serverId: String, enabled: Boolean)
    fun setMcpServerAllWorkspaces(page: Page.McpServersPage, serverId: String, allOn: Boolean)
    fun toggleMcpAgentFileAllowed(page: Page.McpServersPage, agent: String, allowed: Boolean)
    fun restartStaleMcpSessions(page: Page.McpServersPage)
    fun openGitHubProjectByRef(page: Page.GitHubProjectsPage)
    fun updateGitHubProjectItemField(page: Page.GitHubProjectPage, fieldId: String, valueKind: String, value: String)
    fun clearGitHubProjectItemField(page: Page.GitHubProjectPage, fieldId: String)
    fun updateGitHubProjectIssue(page: Page.GitHubProjectPage, state: String? = null, addLabels: List<String>? = null, removeLabels: List<String>? = null, addAssignees: List<String>? = null, removeAssignees: List<String>? = null)
    fun updateGitHubProjectPrState(page: Page.GitHubProjectPage, state: String)
    fun commentGitHubProjectItem(page: Page.GitHubProjectPage)
    fun loadGitHubProjectItemPickers(page: Page.GitHubProjectPage, labels: Boolean, assignees: Boolean)
    fun activateSessionTab(page: Page.SessionTabsPage, tabId: String)
    fun reopenClosedSessionTab(page: Page.SessionTabsPage)
    fun selectDataAccount(page: Page.AccountsPage, provider: String, accountId: String?)
    fun revealAgentSession(page: Page.SearchChatsPage, sessionId: String)
    fun readChatVisual(page: Page.ChatPage, file: String)
    fun cycleTerminalAutoRestoreFit(page: Page.TerminalPage)
    fun viewBotAvatar(page: Page.More)
    fun checkBotRequestOutcome(page: Page.ChatPage, messageId: String)
    fun sendBotRunAgain(page: Page.ChatPage, runId: String)
    fun answerBotOffer(page: Page.ChatPage, text: String)
    fun setChatTargetAgent(page: Page.ChatPage, agent: String?)
    fun openChatVisualImage(page: Page.ChatPage, src: String)
    fun loadMoreTextAttachment(page: Page.ChatPage, path: String)
    fun openChatImage(page: Page.ChatPage, path: String)
    fun reopenWorkerInOrca(page: Page.ChatPage, address: String, paneKey: String)
    fun loadGitHubProjectIssueTypes(page: Page.GitHubProjectPage)
    fun updateGitHubProjectIssueType(page: Page.GitHubProjectPage, issueTypeId: String?)
    fun editGitHubProjectComment(page: Page.GitHubProjectPage, commentId: Long, currentBody: String)
    fun editGitHubPrDetails(page: Page.PrPage)
    fun commentOnPrDiffLine(page: Page.PrFileDiffPage, line: Int)
    fun toggleFlatFilesMode(page: Page.FilesPage)
    fun loadNextFileChunk(page: Page.FilePreviewPage)
    fun openFileDocLink(page: Page.FilePreviewPage, targetRelativePath: String)
    fun openFileOnHost(page: Page.FilePreviewPage)
    fun openFileInSessionTab(page: Page.FilePreviewPage)
    fun openDiffOnHost(page: Page.StartCoder, relativePath: String, staged: Boolean = false)
    fun moveSessionTab(page: Page.SessionTabsPage, tabId: String, delta: Int)
    fun prepareVaultResume(page: Page.VaultSessionPage, fork: Boolean = false)
    fun searchRepoRefs(page: Page.BranchesPage)
    fun renameTerminal(page: Page.TerminalPage)
    fun saveMarkdownTabAppend(page: Page.MarkdownTabPage)
    fun toggleTerminalTranscript(page: Page.TerminalPage)
    fun loadOlderTerminalTranscript(page: Page.TerminalPage)
    fun loadTerminalScrollback(page: Page.TerminalPage, ref: String)
    fun addTerminalQuickCommand(page: Page.TerminalPage)
    fun loadVaultTranscript(page: Page.VaultSessionPage, older: Boolean)
    fun toggleGlobalSetting(page: Page.HostHealthPage, key: String, nextValue: Boolean)
    fun toggleUiFilter(page: Page.Projects, key: String, nextValue: Boolean)
    fun createDraftAgentChat(page: Page.StartCoder)
    fun revokeRepoHookTrust(page: Page.WorktreeInfoPage)
    fun createSessionTerminalTab(page: Page.SessionTabsPage, shell: String? = null)
    fun closeSessionTab(page: Page.SessionTabsPage, tabId: String, force: Boolean, terminal: String?)
    fun cleanupExitedSessionTab(page: Page.SessionTabsPage, tabId: String, terminal: String)
    fun closeAgentSession(page: Page.ChatPage)
    fun selectOrcaOrg(page: Page.AccountsPage, orgId: String)
    fun refreshGoogleStatus(page: Page.AccountsPage, check: Boolean)
    fun setDefaultGoogleAccount(page: Page.AccountsPage, email: String)
    fun toggleBotGoogleAccess(page: Page.ToolsPage, on: Boolean)
    fun refreshDirectEndpoints(page: Page.Connection)
    fun cycleGlobalSetting(page: Page.HostHealthPage, key: String, nextValue: String)
    fun toggleHostNotification(page: Page.HostHealthPage, key: String, nextValue: Boolean)
    fun openTerminalTab(page: Page.SessionTabsPage, tab: SessionTabSummary)
    fun loadBotIntegrations(page: Page.ToolsPage)
    fun setBotGitHubDefault(page: Page.ToolsPage, botId: String?, userId: String?)
    fun setBotLinearDefault(page: Page.ToolsPage, workspaceId: String, botId: String?)
    fun checkBotComposioLimit(page: Page.ToolsPage)
    fun reviewSharedBotLink(page: Page.SharedBotsPage, shareId: String)
    fun viewSharedBotPart(page: Page.SharedBotsPage, botId: String, candidateId: String, part: String)
    fun previewMcpPasteConfig(page: Page.McpServersPage)
    fun copyDiscoveredMcpServer(page: Page.McpServersPage, key: String)
    fun saveRepoSparsePresetAction(page: Page.WorktreeInfoPage)
    fun updateRepoSafePref(page: Page.WorktreeInfoPage, displayName: String? = null, forkSyncMode: String? = null, issueSourcePreference: String? = null)
    fun createFolderWorkspaceAction(page: Page.Projects, projectGroupId: String)
    fun browseServerDirectory(page: Page.FilesPage, path: String)
    fun createWorkspaceEntry(page: Page.FilesPage, isDir: Boolean)
    fun renameWorkspaceEntry(page: Page.FilesPage, oldRelativePath: String)
    fun copyWorkspaceEntry(page: Page.FilesPage, sourceRelativePath: String)
    fun resolveAndPreviewTerminalPath(page: Page.TerminalPage, pathText: String)
    fun focusTerminalPane(page: Page.TerminalPage)
    fun toggleTerminalDisplayMode(page: Page.TerminalPage, mode: String)
    fun syncTerminalViewport(page: Page.TerminalPage)
    fun loadTerminalArtifact(page: Page.FilePreviewPage)
    fun browserBackAction(page: Page.BrowserPage)
    fun browserForwardAction(page: Page.BrowserPage)
    fun browserReloadAction(page: Page.BrowserPage, ignoreCache: Boolean)
    fun browserStopAction(page: Page.BrowserPage)
    fun browserGotoAction(page: Page.BrowserPage)
    fun browserCreateTabAction(page: Page.BrowserPage)
    fun browserDismissDialogAction(page: Page.BrowserPage)
    fun browserSetViewportAction(page: Page.BrowserPage, width: Int?, height: Int?, mobile: Boolean?, reset: Boolean)
    fun checkRepoCloneTargetAction(page: Page.HostHealthPage)
    fun addExistingRepoAction(page: Page.HostHealthPage)
    fun createNewRepoAction(page: Page.HostHealthPage)
    fun updateSpeechDictationAction(page: Page.HostHealthPage, enabled: Boolean?, modelId: String?, dictationMode: String?)
    fun editFileIfUnchangedAction(page: Page.FilePreviewPage)
    fun waitTerminalAction(page: Page.TerminalPage, condition: String)
    fun cancelWaitTerminalAction(page: Page.TerminalPage)

    /** Goes to [bot], and opens [page] there. */
    fun openNeed(bot: Bot, page: Page)
}

private val MD_HEADING_REGEX = Regex("""(?m)^[ \t]*#{1,6}[ \t]+""")

internal fun stripMarkdownLinks(s: String): String {
    if ('[' !in s) return s
    val len = s.length
    val out = StringBuilder(len)
    var i = 0
    while (i < len) {
        val c = s[i]
        val isImage = c == '!' && i + 1 < len && s[i + 1] == '['
        if (c == '[' || isImage) {
            val bracketStart = if (isImage) i + 1 else i
            val closeBracket = s.indexOf(']', bracketStart + 1)
            if (closeBracket < 0) {
                out.append(s, i, len)
                break
            }
            if (closeBracket + 1 >= len || s[closeBracket + 1] != '(') {
                out.append(s, i, closeBracket + 1)
                i = closeBracket + 1
                continue
            }
            val closeParen = s.indexOf(')', closeBracket + 2)
            if (closeParen < 0) {
                out.append(s, i, len)
                break
            }
            out.append(s, bracketStart + 1, closeBracket)
            i = closeParen + 1
        } else {
            out.append(c)
            i++
        }
    }
    return out.toString()
}

/** Markdown as plain words, for reading and for speech. */
internal fun String.plain(): String = stripMarkdownLinks(replace(MD_HEADING_REGEX, ""))
    .replace("**", "").replace("`", "").trim()

internal fun String.shorten(limit: Int): String {
    if (limit <= 0) return ""
    val trimmed = trim()
    if (trimmed.length <= limit) return trimmed
    val window = trimmed.take(limit + 1)
    val lastBreak = window.indexOfLast(Char::isWhitespace)
    var cut = (if (lastBreak >= limit / 2) window.substring(0, lastBreak) else trimmed.take(limit)).trimEnd()
    if (cut.isEmpty()) cut = trimmed.take(limit).trimEnd()
    if (cut.isNotEmpty() && Character.isHighSurrogate(cut.last())) cut = cut.dropLast(1)
    return "$cut…"
}

/** When a snoozed question may come back, soonest first. */
internal fun snoozeTimes(now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Pair<String, Long>> {
    val here = Instant.ofEpochMilli(now).atZone(zone)
    fun at(day: LocalDate, hour: Int) = day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
    val evening = at(here.toLocalDate(), 18)
    return listOfNotNull(
        "In an hour" to now + 3_600_000L,
        ("This evening" to evening).takeIf { evening > now + 3_600_000L },
        "Tomorrow morning" to at(here.toLocalDate().plusDays(1), 9),
        ("Monday morning" to at(here.toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY)), 9)).takeIf { here.dayOfWeek != DayOfWeek.SUNDAY },
    )
}

/** One thing a bot waits on you for, and the page that answers it, if the watch can. */
class Need(val words: String, val open: (() -> Page)?)

/** The words of the current page, as one scrolling column in front of the character. */
@SuppressLint("ViewConstructor")
class PageView(context: Context, private val hub: Hub, private val actions: Actions) : ScrollView(context) {
    private val link = hub.link
    private val density = resources.displayMetrics.density
    private val screen = resources.displayMetrics.heightPixels
    private val isRound = resources.configuration.isScreenRound
    private var shown: Page? = null

    /** What was just said could not be made out. */
    var missed = false

    /** The current bot's own bright colour. */
    private var accent = Look.WATCH.accent

    /** Replies arrive at any moment, so nothing is redrawn under a finger; the newest redraw waits here. */
    private var touching = false
    private var late: Runnable? = null
    private var pendingShow: Runnable? = null

    fun isDeferring(page: Page): Boolean = touching && shown === page

    private fun cancelDeferredShow() {
        late = null
        pendingShow?.let(::removeCallbacks)
        pendingShow = null
    }

    /** When the buttons last changed. A tap just after that was meant for what was there before. */
    private var movedAt = 0L
    private var labels = ArrayList<String>()

    /** Long messages the person opened up, bounded so chats don't grow forever in memory. */
    private val unfolded = object : LinkedHashMap<String, Boolean>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > MAX_UNFOLDED
    }
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        // Room to scroll the last button up from the round bottom edge.
        setPadding(0, 0, 0, if (isRound) screen / 4 else screen / 5)
    }

    /** The part of a bot's page that shares the screen with its large character. */
    private var hero: View? = null
    private var writeErrorView: TextView? = null
    private val bubble = Bubble(context)
    private var bubbled: String? = null

    /** 1 while the character is small at the top; words then fade out before they reach it. */
    var dock = 0f
        set(value) {
            if (field == value) return
            field = value
            hero?.alpha = (1 - value * 1.7f).coerceIn(0f, 1f)
            invalidate()
        }
    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val maskMatrix = Matrix()
    private var maskShader: LinearGradient? = null
    private var lastMaskH = -1
    private var lastMaskDock = -1f

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        // The bezel scrolls whichever view has focus.
        isFocusable = true
        isFocusableInTouchMode = true
        defaultFocusHighlightEnabled = false
        addView(column)
    }

    override fun draw(canvas: Canvas) {
        if (dock < 0.02f || width <= 0 || height <= 0) return super.draw(canvas)
        val sy = scrollY.toFloat()
        val w = width.toFloat()
        val h = height.toFloat()
        val layer = canvas.saveLayer(0f, sy, w, sy + h, null)
        super.draw(canvas)
        canvas.translate(0f, sy)
        var shader = maskShader
        if (shader == null || height != lastMaskH) {
            lastMaskH = height
            lastMaskDock = -1f
            shader = LinearGradient(0f, 0f, 0f, h * 0.055f, 0, Color.BLACK, Shader.TileMode.CLAMP)
            maskShader = shader
            mask.shader = shader
        }
        if (dock != lastMaskDock) {
            lastMaskDock = dock
            maskMatrix.setTranslate(0f, h * 0.23f * dock)
            shader.setLocalMatrix(maskMatrix)
        }
        canvas.drawRect(0f, 0f, w, h, mask)
        canvas.restoreToCount(layer)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            touching = true
            pendingShow?.let { pending ->
                removeCallbacks(pending)
                if (late == null) late = pending
                pendingShow = null
            }
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            touching = false
            val r = late
            late = null
            if (r != null) {
                pendingShow?.let(::removeCallbacks)
                pendingShow = r
                post(r) // after the tap itself, which is also posted
            }
        }
        return handled
    }

    override fun onDetachedFromWindow() {
        touching = false
        cancelDeferredShow()
        super.onDetachedFromWindow()
    }

    fun clear() {
        touching = false
        cancelDeferredShow()
        bubble.animate().cancel()
        (bubble.parent as? FrameLayout)?.removeView(bubble)
        bubbled = null
        shown = null
        hero = null
        writeErrorView = null
        column.removeAllViews()
    }

    fun show(page: Page, look: Look, isAssistant: Boolean) {
        if (touching && shown === page) {
            pendingShow?.let(::removeCallbacks)
            pendingShow = null
            late = Runnable {
                pendingShow = null
                if (!isAttachedToWindow || shown !== page) return@Runnable
                show(page, look, isAssistant)
            }
            return
        }
        cancelDeferredShow()
        accent = look.accent
        val same = shown === page
        if (same && page is Page.Write) {
            val ev = writeErrorView
            if (ev != null) {
                val prevText = if (ev.visibility == View.VISIBLE) ev.text?.toString() else null
                val nextError = page.errorNote
                val (visible, shouldScrollTop) = nextWriteErrorState(prevText, nextError)
                ev.text = if (visible) nextError.orEmpty() else ""
                ev.visibility = if (visible) View.VISIBLE else View.GONE
                if (shouldScrollTop) smoothScrollTo(0, 0)
            }
            return
        }
        // Nothing on it changes by itself, and drawing it again would close the keyboard.
        if (same && page is Page.PicturePage) return
        if (!same) {
            shown?.scroll = scrollY
            writeErrorView = null
            // The old page's words must not stay while the new ones fade in.
            if (shown != null && page.isDetail) {
                column.translationY = screen * 0.16f
                column.alpha = 0f
                column.animate().translationY(0f).alpha(1f).setDuration(280).start()
            }
        }
        val keep = if (same) scrollY else page.scroll
        val before = labels
        labels = ArrayList()
        shown = page
        hero = null
        column.removeAllViews()
        if (page.isDetail) space((screen * 0.255f).toInt())
        when (page) {
            is Page.Empty -> empty()
            is Page.Asks -> asks(page)
            is Page.More -> more(page, isAssistant)
            is Page.ItemPage -> item(page)
            is Page.ChatPage -> if (page.isHome) home(page) else chat(page)
            is Page.Write -> write(page)
            is Page.Coders -> coders(page)
            is Page.RestartResumablePage -> restartResumablePage(page)
            is Page.TerminalPage -> terminalPage(page)
            is Page.Projects -> projects(page)
            is Page.StartCoder -> startCoder(page)
            is Page.IssuesPage -> issuesPage(page)
            is Page.IssuePage -> issuePage(page)
            is Page.IssueLabelsPage -> issueLabelsPage(page)
            is Page.IssueAssigneesPage -> issueAssigneesPage(page)
            is Page.LinearIssuesPage -> linearIssuesPage(page)
            is Page.LinearIssuePage -> linearIssuePage(page)
            is Page.LinearProjectsPage -> linearProjectsPage(page)
            is Page.LinearProjectIssuesPage -> linearProjectIssuesPage(page)
            is Page.PrsPage -> prsPage(page)
            is Page.PrPage -> prPage(page)
            is Page.PrReviewersPage -> prReviewersPage(page)
            is Page.PrCheckPage -> prCheckPage(page)
            is Page.DiffPage -> diffPage(page)
            is Page.BranchComparePage -> branchComparePage(page)
            is Page.FilesPage -> filesPage(page)
            is Page.FilePreviewPage -> filePreviewPage(page)
            is Page.SearchFilesPage -> searchFilesPage(page)
            is Page.SearchCodePage -> searchCodePage(page)
            is Page.CommitsPage -> commitsPage(page)
            is Page.CommitPage -> commitPage(page)
            is Page.BranchesPage -> branchesPage(page)
            is Page.PicturePage -> picture(page)
            is Page.Away -> away(page)
            is Page.Connection -> connectionPage(page)
            is Page.HostHealthPage -> hostHealthPage(page)
            is Page.UpdatesPage -> updatesPage(page)
            is Page.PairedServersPage -> pairedServersPage(page)
            is Page.SshTargetsPage -> sshTargetsPage(page)
            is Page.AccountsPage -> accountsPage(page)
            is Page.GitLabTodosPage -> gitlabTodosPage(page)
            is Page.GitLabWorkItemsPage -> gitlabWorkItemsPage(page)
            is Page.GitLabWorkItemPage -> gitlabWorkItemPage(page)
            is Page.GitLabMRReviewersPage -> gitlabMRReviewersPage(page)
            is Page.GitLabJobTracePage -> gitlabJobTracePage(page)
            is Page.AutomationPage -> automation(page)
            is Page.AutomationRunPage -> automationRunPage(page)
            is Page.NewAutomationPage -> newAutomationPage(page)
            is Page.SuggestionPage -> suggestionPage(page)
            is Page.SearchChatsPage -> searchChatsPage(page)
            is Page.MemoryPage -> memoryPage(page)
            is Page.BotNotePage -> botNotePage(page)
            is Page.ToolsPage -> toolsPage(page)
            is Page.SkillsPage -> skillsPage(page)
            is Page.GroupsPage -> groupsPage(page)
            is Page.NewGroupPage -> newGroupPage(page)
            is Page.GroupChatPage -> groupChatPage(page)
            is Page.VaultPage -> vaultPage(page)
            is Page.VaultSessionPage -> vaultSessionPage(page)
            is Page.ArtifactsPage -> artifactsPage(page)
            is Page.WebhooksPage -> webhooksPage(page)
            is Page.WebhookPage -> webhookPage(page)
            is Page.AccessRequestsPage -> accessRequestsPage(page)
            is Page.AccessRequestPage -> accessRequestPage(page)
            is Page.PairedServerAskPage -> pairedServerAskPage(page)
            is Page.JiraIssuesPage -> jiraIssuesPage(page)
            is Page.JiraIssuePage -> jiraIssuePage(page)
            is Page.ActivityPage -> activityPage(page)
            is Page.LookAroundPage -> lookAroundPage(page)
            is Page.SharedBotsPage -> sharedBotsPage(page)
            is Page.RelayedWorktreesPage -> relayedWorktreesPage(page)
            is Page.AgentsPage -> agentsPage(page)
            is Page.AgentConversationPage -> agentConversationPage(page)
            is Page.WorktreeListPage -> worktreeListPage(page)
            is Page.WorktreeInfoPage -> worktreeInfoPage(page)
            is Page.LinearViewsPage -> linearViewsPage(page)
            is Page.LinearCustomViewPage -> linearCustomViewPage(page)
            is Page.GitHubWorkItemPreviewPage -> gitHubWorkItemPreviewPage(page)
            is Page.SessionTabsPage -> sessionTabsPage(page)
            is Page.MarkdownTabPage -> markdownTabPage(page)
            is Page.PrFileDiffPage -> prFileDiffPage(page)
            is Page.GitHubProjectsPage -> gitHubProjectsPage(page)
            is Page.GitHubProjectPage -> gitHubProjectPage(page)
            is Page.McpServersPage -> mcpServersPage(page)
            is Page.BrowserPage -> browserPage(page)
        }
        hero?.alpha = (1 - dock * 1.7f).coerceIn(0f, 1f)
        if (labels != before) movedAt = SystemClock.uptimeMillis()
        if (!same || scrollY != keep) post { if (isAttachedToWindow && shown === page) scrollTo(0, keep) }
        requestFocus()
    }

    // Pages

    private fun empty() {
        val problem = link.problem
        hero(if (problem != null) "Can't reach Orca" else "Waking up…", problem, onStatus = null) {
            if (problem != null) round(R.drawable.ic_again, "Try again", big = true) { actions.refresh() }
        }
    }

    /** A bot's own page: its character, its Home chat, and what it waits for. */
    private fun home(page: Page.ChatPage) {
        val state = link.bots.find { it.bot.key == page.bot.key }
        val chat = page.chat
        val connected = chat != null && link.problem == null && !link.connecting
        if (page.showingWorkers || page.showingMcp || page.showingCommands || page.showingQueue || page.showingGoal || page.pickingOptions) {
            title(page.bot.name)
            connection()
            page.problem?.let { note(it, WARN) }
            chat?.problem?.let { note(it, WARN) }
            page.commandNote?.let { note(it, GOOD) }
            if (connected) {
                when {
                    page.showingWorkers -> chatWorkers(page, chat)
                    page.showingMcp -> chatMcp(page, chat)
                    page.showingCommands -> chatCommands(page, chat)
                    page.showingQueue -> chatQueue(page, chat)
                    page.showingGoal -> chatGoal(page, chat)
                    else -> chatOptions(page, chat)
                }
            } else {
                quiet("Back") {
                    page.showingWorkers = false
                    page.showingMcp = false
                    page.expandedMcpServer = null
                    page.showingCommands = false
                    page.showingQueue = false
                    page.queueNotice = null
                    page.showingGoal = false
                    page.goalDraft = null
                    page.confirmingClearGoal = false
                    page.pickingOptions = false
                    page.confirmingCommand = null
                    scrollTo(0, 0)
                    actions.redraw()
                }
            }
            return
        }
        val needs = needs(page.bot, state, page)
        val draft = page.draft
        val done = (chat?.progress as? Progress.Done)?.reply
        val last = chat?.lines?.lastOrNull { it.who == page.bot.name }?.text
        val busy = state?.chats?.filterNot { it.closed }?.flatMap { it.busyWith }.orEmpty()
        val asking = { actions.showAsks(page.bot) }
        val words = when {
            missed -> "I didn't catch that"
            link.problem != null -> link.problem
            link.searching -> SEARCHING
            chat?.rewinding == true || chat?.awaitingRewindReset == true -> "Rewinding…"
            draft != null -> "“$draft”"
            page.problem != null -> page.problem
            chat?.problem != null -> chat.problem
            waitsHere(page) != null -> needs.first().words
            chat?.unsent != null || chat?.progress == Progress.Working -> doing(chat) ?: "On it…"
            chat?.canContinue == true -> "Interrupted — tap to continue"
            done != null -> done
            page.tell && last != null -> last
            needs.isNotEmpty() -> needs.first().words
            chat?.working == true || state?.home?.replying == true -> chat?.let(::doing) ?: "Thinking…"
            busy.isNotEmpty() -> "Working on ${busy.first()}"
            page.bot.paused -> "Paused"
            else -> "Tap me to talk"
        }.orEmpty().plain()
        val talk = { actions.talk(page) }
        val onStatus: (() -> Unit)? = when {
            draft == null && needs.isNotEmpty() && words == needs.first().words.plain() -> asking
            draft == null && connected && chat.canContinue && words == "Interrupted — tap to continue" -> { { actions.continueChat(page) } }
            else -> null
        }
        hero(page.bot.name, words, onStatus) {
            when {
                draft != null -> {
                    if (chat?.rewinding != true && chat?.awaitingRewindReset != true) round(R.drawable.ic_mic, "Say again", big = false, onTap = talk)
                    val sendLabel = if (chat?.working == true && chat.canQueue) "Queue for ${page.bot.name}" else "Send to ${page.bot.name}"
                    if (link.problem == null && chat != null && !chat.rewinding && !chat.awaitingRewindReset) round(R.drawable.ic_send, sendLabel, big = true) { actions.sendChat(page, draft) }
                }
                link.problem != null -> round(R.drawable.ic_again, "Try again", big = true) { actions.refresh() }
                chat?.rewinding == true || chat?.awaitingRewindReset == true -> Unit
                else -> {
                    if (chat?.canStop == true) {
                        round(R.drawable.ic_stop, "Stop ${page.bot.name}", big = false) { actions.halt(page) }
                    } else {
                        gap()
                    }
                    round(R.drawable.ic_mic, "Talk to ${page.bot.name}", big = true, onTap = talk)
                    round(R.drawable.ic_keys, "Write to ${page.bot.name}", big = false) { actions.write { page.draft = it } }
                }
            }
        }
        ask(page, needs, asking)
        if (draft != null && draft.length > SHORT_DRAFT) card(draft, tint(0.36f), Gravity.END)
        page.commandNote?.let { note(it, GOOD) }
        if (connected && chat.continuing) note("Continuing…", accent)
        if (connected && !chat.rewinding && !chat.awaitingRewindReset && chat.canContinue) strong("Continue") { actions.continueChat(page) }
        if (connected) {
            liveStatusCards(page, chat)
            goalStrip(page, chat)
            workersStrip(page, chat)
            queueStrip(page, chat)
            botOfferControls(page, chat)
            botRequestCardsSection(page, chat)
        }

        val elsewhere = link.bots.filter { it.bot.key != page.bot.key }.sumOf { it.waitingCount }
        if (needs.isEmpty() && elsewhere > 0) row("$elsewhere from other bots", "What they wait on you for", dot = AMBER) { actions.open(Page.Asks(page.bot.key, page)) }
        row("New chat", "For something separate") { actions.open(Page.ChatPage(page.bot, "New chat", null, fresh = true)) }
        val others = state?.chats.orEmpty().count { !it.closed && !it.isHome }
        val unseen = state?.upNextUnseen ?: 0
        val moreSub = listOfNotNull(
            others.takeIf { it > 0 }?.let { "$it other ${if (it == 1) "chat" else "chats"}" },
            unseen.takeIf { it > 0 }?.let { "$it new idea${if (it == 1) "" else "s"}" },
        ).joinToString(" · ").ifEmpty { null }
        row("Items and chats", moreSub, dot = accent.takeIf { unseen > 0 && needs.isEmpty() }) { actions.open(Page.More(page.bot.key)) }
        val waiting = link.directory?.waitingCoders.orEmpty().size
        val busyCoders = link.directory?.coders.orEmpty().count { it.status == Coder.Status.WORKING }
        val now = if (waiting > 0) "$waiting need${if (waiting == 1) "s" else ""} you" else if (busyCoders > 0) "$busyCoders working" else "In your projects"
        row("Coding agents", now, dot = AMBER.takeIf { waiting > 0 }) { actions.open(Page.Coders()) }
        visualPreviewCard(page)
        textAttachmentCard(page)
        verifiedPathsSection(page)
        if (chat != null && chat.lines.isNotEmpty()) {
            failedRunBanner(page, chat)
            heading("Conversation")
            chatLines(page, chat.lines, chat)
        } else {
            if (chat != null) failedRunBanner(page, chat)
            note("Nothing said here yet")
        }
        if (chat != null && connected && !chat.rewinding && !chat.awaitingRewindReset) chatOptionsRow(page, chat)
        val homeMeta = listOfNotNull(
            page.bot.host.name.ifEmpty { null },
            permission(chat?.asksBeforeActing ?: page.bot.asksBeforeActing),
            chat?.contextPercent?.takeIf { !(connected && chat.loaded) }?.let { "$it% context" },
            chat?.accountUsage?.takeIf { !(connected && chat.loaded) }?.summary,
        ).joinToString(" · ")
        note(homeMeta)
    }

    private fun doing(chat: BotChat): String? = chat.doing?.let { it.plain().shorten(SHORT_TITLE).removeSuffix("…") + "…" }

    /** The bubble at the character's right side, there only while it asks something. */
    private fun ask(page: Page.ChatPage, needs: List<Need>, onTap: () -> Unit) {
        val frame = hero as FrameLayout
        if (needs.isEmpty() || page.draft != null) {
            bubble.animate().cancel()
            (bubble.parent as? FrameLayout)?.removeView(bubble)
            bubbled = null
            frame.touchDelegate = null
            return
        }
        (bubble.parent as? FrameLayout)?.removeView(bubble)
        bubble.words = if (needs.size == 1) "?" else "${needs.size}"
        bubble.contentDescription = if (needs.size == 1) "Asks you something" else "Asks you ${needs.size} things"
        bubble.setOnClickListener { settled(onTap) }
        bubble.asButtonRole()
        labels += "bubble"
        val size = (screen * 0.205f).toInt()
        frame.addView(bubble, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.END).apply {
            topMargin = (screen * 0.165f).toInt()
            marginEnd = (screen * 0.055f).toInt()
        })
        val minTap = (TAP_HEIGHT * density).toInt()
        if (size < minTap) {
            frame.post {
                if (bubble.parent !== frame || !frame.isAttachedToWindow) return@post
                val hit = Rect()
                bubble.getHitRect(hit)
                if (hit.isEmpty) {
                    frame.touchDelegate = null
                    return@post
                }
                val extraW = ((minTap - hit.width()).coerceAtLeast(0) + 1) / 2
                val extraH = ((minTap - hit.height()).coerceAtLeast(0) + 1) / 2
                hit.inset(-extraW, -extraH)
                if (!hit.intersect(0, 0, frame.width, frame.height) || hit.isEmpty) {
                    frame.touchDelegate = null
                    return@post
                }
                frame.touchDelegate = TouchDelegate(hit, bubble)
            }
        } else {
            frame.touchDelegate = null
        }
        if (bubbled == page.bot.key) return
        bubbled = page.bot.key
        bubble.pivotX = 0f
        bubble.pivotY = size * 0.8f
        bubble.scaleX = 0f
        bubble.scaleY = 0f
        bubble.animate().scaleX(1f).scaleY(1f).setStartDelay(260).setDuration(420).setInterpolator(OvershootInterpolator(2.4f)).start()
    }

    /** What the chat on [page] waits on right now, which the list of bots learns only later. */
    private fun waitsHere(page: Page.ChatPage): Prompt? = page.chat?.prompt?.takeIf { it != page.answered && link.problem == null }

    /** Everything [bot] waits on you for, the most pressing first. */
    fun needs(bot: Bot, state: BotState?, home: Page.ChatPage): List<Need> {
        val prompt = waitsHere(home)
        val session = home.chat?.sessionId
        val here = if (prompt == null || session == null) emptyList() else {
            val words = when (prompt) {
                is Prompt.Approve -> "Approve: ${prompt.approval.title}"
                is Prompt.WorkerApprove -> "${prompt.approval.workerName}: ${prompt.approval.title}"
                is Prompt.Question -> prompt.asks.first().prompt
                is Prompt.InOrca -> prompt.why
            }
            listOf(Need(words) { Page.ChatPage(bot, "Home chat", session) })
        }
        // Once the chat itself is open it knows best.
        val known = home.chat?.loaded == true
        return here + listed(
            bot,
            state?.copy(
                chats = state.chats.map {
                    if (it.isHome && known) it.copy(needsYou = false, waitingWorkers = if (prompt is Prompt.WorkerApprove) emptyList() else it.waitingWorkers) else it
                },
            ),
        )
    }

    private fun listed(bot: Bot, state: BotState?): List<Need> {
        if (state == null) return emptyList()
        val pairedNeeds = state.pairedAsks.map { ask ->
            val label = if (ask.waitingCount > 1) "${ask.serverName} (${ask.waitingCount} waiting)" else "${ask.serverName} asks to message"
            Need(label) { Page.PairedServerAskPage(bot.host, bot.name, ask) }
        }
        val canApproveWorkers = BotChat.WORKER_APPROVALS in liveCapabilities(bot.host)
        val workerNeeds = state.chats.filterNot { it.closed }.flatMap { chat ->
            chat.waitingWorkers.map { worker ->
                if (canApproveWorkers) {
                    Need("Approve worker: $worker") { Page.ChatPage(bot, if (chat.isHome) "Home chat" else chat.title, chat.sessionId) }
                } else {
                    Need("“$worker” waits for you in Orca", null)
                }
            }
        }
        return pairedNeeds +
            workerNeeds +
            state.waitingChats.map { chat -> Need(if (chat.isHome) "Asks you in your chat" else chat.title) { Page.ChatPage(bot, if (chat.isHome) "Home chat" else chat.title, chat.sessionId) } } +
            state.needsYou.map { item -> Need(item.gist ?: item.title) { Page.ItemPage(bot, item.uid, item.number) } }
    }

    private fun asks(page: Page.Asks) {
        val state = link.bots.find { it.bot.key == page.key } ?: return note("This bot is gone")
        val needs = needs(state.bot, state, page.home)
        title(if (needs.isEmpty()) "Nothing from ${state.bot.name}" else "${needs.size} for you")
        needs.forEach { needRow(state.bot, it) }
        link.bots.filter { it.bot.key != page.key }.forEach { other -> section(other.bot.name, listed(other.bot, other)) { needRow(other.bot, it) } }
    }

    /** Where to type; the watch's keyboard opens on it, and its send key hands the words over. */
    @SuppressLint("ClickableViewAccessibility")
    private fun field(
        initial: String = "",
        commandMode: Boolean = false,
        codeMode: Boolean = false,
        trim: Boolean = true,
        allowEmpty: Boolean = false,
        onTextChanged: ((String) -> Unit)? = null,
        onWords: (String) -> Unit,
    ) = EditText(context).apply {
        labels += "field"
        hint = "Type here"
        textSize = 15f
        setTextColor(Color.WHITE)
        setHintTextColor(MUTED)
        inputType = when {
            codeMode -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            commandMode -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            !trim -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        }
        val multiline = codeMode || (!trim && !commandMode)
        if (multiline) setHorizontallyScrolling(false)
        if (codeMode) {
            typeface = Typeface.MONOSPACE
            gravity = Gravity.TOP or Gravity.START
            maxHeight = (screen * 0.42f).toInt()
            isVerticalScrollBarEnabled = true
            filters = arrayOf(Utf8ByteLengthFilter(MAX_WATCH_EDIT_UTF8_BYTES))
            val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
            var downY = 0f
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downY = event.y
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = event.y - downY
                        if (kotlin.math.abs(dy) > touchSlop) {
                            v.parent?.requestDisallowInterceptTouchEvent(
                                v.canScrollVertically(if (dy > 0f) -1 else 1),
                            )
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                false
            }
        }
        imeOptions = if (codeMode) EditorInfo.IME_ACTION_NONE else EditorInfo.IME_ACTION_SEND
        minHeight = (TAP_HEIGHT * density).toInt()
        val inset = (16 * density).toInt()
        val padV = if (multiline) (10 * density).toInt() else 0
        setPadding(inset, padV, inset, padV)
        val corner = if (multiline) 16 * density else TAP_HEIGHT * density / 2
        background = pressable(CARD, corner, accent)
        if (initial.isNotEmpty()) {
            setText(initial)
            setSelection(initial.length)
        }
        if (onTextChanged != null) {
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    onTextChanged(s?.toString().orEmpty())
                }
            })
        }
        setOnEditorActionListener { _, _, _ ->
            if (codeMode) return@setOnEditorActionListener false
            val raw = text.toString()
            val words = if (trim) raw.trim() else raw
            if (allowEmpty || words.isNotEmpty()) {
                context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
                onWords(words)
            }
            true
        }
    }

    private fun coders(page: Page.Coders) {
        title("Coding agents")
        connection()
        page.activityNote?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        link.directory?.coderProblems?.forEach { note(it, WARN) }
        val restartWaiting = link.directory?.restartResumable.orEmpty().size
        val restartFailed = link.directory?.restartResumeFailed.orEmpty().size
        if (restartWaiting + restartFailed > 0) {
            val label = if (restartWaiting > 0) {
                if (restartWaiting == 1) "1 interrupted after restart" else "$restartWaiting interrupted after restart"
            } else {
                if (restartFailed == 1) "1 restart retry failed" else "$restartFailed restart retries failed"
            }
            val sub = if (restartWaiting > 0 && restartFailed > 0) "$restartFailed couldn't resume · Tap to review" else "Tap to resume or dismiss"
            row(label, sub, dot = AMBER) { actions.open(Page.RestartResumablePage()) }
        }
        val all = link.directory?.coders ?: return note(if (link.problem == null) "Loading…" else "")
        page.liveTerminals?.terminals?.takeIf { it.isNotEmpty() }?.let { terms ->
            val runningCount = terms.count { it.isRunningAgent }
            val hint = if (runningCount > 0) {
                "${terms.size} live terminal${if (terms.size == 1) "" else "s"} · $runningCount agent"
            } else {
                "${terms.size} live terminal${if (terms.size == 1) "" else "s"}"
            }
            note(hint, MUTED)
        }
        if (link.problem == null && link.directory?.projects != null) {
            if (all.any { it.needsYou }) quiet("Start an agent") { actions.open(Page.Projects()) }
            else strong("Start an agent") { actions.open(Page.Projects()) }
        }
        if (link.problem == null) {
            quiet("Linear issues") { actions.open(Page.LinearIssuesPage()) }
            quiet("Jira issues") { actions.open(Page.JiraIssuesPage()) }
            quiet("GitLab todos") { actions.open(Page.GitLabTodosPage()) }
            quiet("GitLab MRs & issues") { actions.open(Page.GitLabWorkItemsPage()) }
            quiet("Past sessions") { actions.open(Page.VaultPage()) }
        }
        if (all.isEmpty()) note("No agent chats in your projects")
        fun rows(name: String, status: Coder.Status, most: Int) = section(name, all.filter { it.status == status }.take(most)) { coder ->
            val dot = when (status) {
                Coder.Status.NEEDS_YOU -> AMBER
                Coder.Status.WORKING -> accent
                Coder.Status.QUIET -> null
            }
            val sub = listOfNotNull(
                coder.workspace,
                "Terminal".takeIf { coder.isTerminal } ?: coder.asBot.name,
                coder.doing.takeIf { status == Coder.Status.WORKING },
            ).joinToString(" · ")
            row(coder.title.plain().shorten(SHORT_TITLE), sub, dot = dot) {
                val handle = coder.terminalHandle
                if (handle != null) {
                    val incarnationId = resolveTerminalIncarnationId(link.directory, coder.host.id, page.liveTerminals, handle)
                    actions.open(Page.TerminalPage(coder, handle, incarnationId = incarnationId))
                } else {
                    actions.open(
                        Page.ChatPage(
                            coder.asBot,
                            coder.title.plain().shorten(SHORT_TITLE),
                            coder.sessionId,
                            paneKey = coder.paneKey,
                            sortAt = coder.sortAt,
                        ).apply { tell = status == Coder.Status.NEEDS_YOU },
                    )
                }
            }
        }
        rows("Needs you", Coder.Status.NEEDS_YOU, MAX_CODERS)
        rows("Working", Coder.Status.WORKING, MAX_CODERS)
        rows("Quiet", Coder.Status.QUIET, MAX_CHATS)
        val quietWithKeys = all.filter { it.status == Coder.Status.QUIET && it.clearable && !it.paneKey.isNullOrBlank() }
        if (link.problem == null && quietWithKeys.isNotEmpty()) {
            when {
                page.clearingActivity -> note("Clearing quiet activity…", accent)
                page.confirmingClearActivity -> {
                    note("Clear ${quietWithKeys.size} quiet item${if (quietWithKeys.size == 1) "" else "s"}?", WARN)
                    strong("Yes, clear") { actions.clearQuietActivity(page) }
                    quiet("Cancel") {
                        page.confirmingClearActivity = false
                        actions.redraw()
                    }
                }
                else -> quiet("Clear quiet activity") {
                    page.confirmingClearActivity = true
                    page.activityNote = null
                    page.problem = null
                    actions.redraw()
                }
            }
        }
    }

    private fun restartResumablePage(page: Page.RestartResumablePage) {
        title("After restart")
        connection()
        page.note?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        val waiting = link.directory?.restartResumable.orEmpty()
        val failed = link.directory?.restartResumeFailed.orEmpty()
        if (waiting.isEmpty() && failed.isEmpty()) {
            note("Nothing waiting after restart")
        } else {
            if (page.busy) {
                note(if (page.busySessionId != null) "Working…" else "Updating…", accent)
            } else if (link.problem == null && waiting.isNotEmpty()) {
                when {
                    page.confirmingDismissAll -> {
                        strong("Yes, dismiss all (${waiting.size})") {
                            actions.dismissRestartOffers(page, host = null, sessionIds = null)
                        }
                        quiet("Keep") {
                            page.confirmingDismissAll = false
                            actions.redraw()
                        }
                    }
                    else -> {
                        strong("Resume all (${waiting.size})") {
                            actions.continueRestartOffers(page, host = null, sessionIds = null)
                        }
                        quiet("Dismiss all") {
                            page.confirmingDismissAll = true
                            page.selectedKey = null
                            actions.redraw()
                        }
                    }
                }
            }
            section("Interrupted", waiting) { c ->
                val itemKey = "w:${c.host.id}:${c.sessionId}"
                val sub = listOfNotNull(
                    Coder.agentName(c.agent),
                    c.triggerLabel,
                    "Terminal".takeIf { c.isTerminal },
                    c.host.name.ifEmpty { null },
                ).joinToString(" · ")
                row(c.latestPrompt.plain().shorten(SHORT_TITLE), sub, dot = AMBER.takeIf { c.waitingForAnswer }) {
                    if (!page.busy) {
                        page.selectedKey = if (page.selectedKey == itemKey) null else itemKey
                        page.confirmingDismissAll = false
                        actions.redraw()
                    }
                }
                if (page.selectedKey == itemKey && !page.busy && link.problem == null) {
                    strong("Resume") { actions.continueRestartOffers(page, c.host, listOf(c.sessionId)) }
                    quiet("Dismiss") { actions.dismissRestartOffers(page, c.host, listOf(c.sessionId)) }
                    if (!c.isTerminal) {
                        quiet("Open chat") {
                            actions.open(
                                Page.ChatPage(
                                    Coder.asBot(c.host, c.sessionId, c.agent),
                                    c.latestPrompt.plain().shorten(SHORT_TITLE),
                                    c.sessionId,
                                ).apply { tell = c.waitingForAnswer },
                            )
                        }
                    }
                }
            }
            section("Couldn't resume", failed) { f ->
                val c = f.candidate
                val itemKey = "f:${c.host.id}:${c.sessionId}"
                val sub = listOfNotNull(
                    f.reason.shorten(SHORT_TITLE),
                    Coder.agentName(c.agent),
                    c.host.name.ifEmpty { null },
                ).joinToString(" · ")
                row(c.latestPrompt.plain().shorten(SHORT_TITLE), sub, dot = BAD) {
                    if (!page.busy) {
                        page.selectedKey = if (page.selectedKey == itemKey) null else itemKey
                        page.confirmingDismissAll = false
                        actions.redraw()
                    }
                }
                if (page.selectedKey == itemKey && !page.busy && link.problem == null) {
                    if (f.reason.length > SHORT_TITLE) note(f.reason, WARN)
                    if (f.retryable) {
                        strong("Retry") { actions.continueRestartOffers(page, c.host, listOf(c.sessionId)) }
                    }
                    quiet("Dismiss") { actions.dismissRestartOffers(page, c.host, listOf(c.sessionId)) }
                }
            }
        }
        if (link.problem == null && !page.busy) {
            quiet("Refresh") { actions.refreshRestartResumable(page) }
        }
    }

    private fun projects(page: Page.Projects) {
        title("Pick a project")
        connection()
        page.problem?.let { note(it, WARN) }
        link.directory?.coderProblems?.forEach { note(it, WARN) }
        val unseenTotal = page.unseenByBotId.values.sum()
        if (unseenTotal > 0) {
            note(if (unseenTotal == 1) "1 unseen bot chat" else "$unseenTotal unseen bot chats", accent)
        }
        page.projectGroups.map { it.name }.takeIf { it.isNotEmpty() }?.let {
            note("Groups: ${it.joinToString(", ").shorten(SHORT_GIST)}", MUTED)
        }
        if (link.problem == null && link.directory != null) {
            val primaryHost = link.directory?.host(null) ?: dev.orcawatch.orca.Host(null, "")
            val liveTotal = page.liveTabCountsByWorktree.values.sum().takeIf { page.liveTabCountsByWorktree.isNotEmpty() }
            val tabTotal = liveTotal ?: page.allTabs?.snapshots?.sumOf { it.tabCount }
            val worktreesSub = tabTotal?.let { count ->
                when (count) {
                    0 -> "No open tabs"
                    1 -> "1 open tab"
                    else -> "$count open tabs"
                }
            } ?: "Managed workspaces"
            row("Active agents", "Open conversations") { actions.open(Page.AgentsPage(primaryHost)) }
            row("All worktrees", worktreesSub) { actions.open(Page.WorktreeListPage(primaryHost)) }
            row("GitHub Projects", "Boards & views") { actions.open(Page.GitHubProjectsPage()) }
        }
        val open = link.directory?.projects
        val repos = link.directory?.repos
        if (open == null && repos == null) return note(if (link.problem == null) "Loading…" else "")
        val hiddenRepos = page.projectSections?.repos?.filter { it.hidden }.orEmpty()
        fun isHidden(project: dev.orcawatch.orca.Project): Boolean {
            val repoId = project.repoId ?: return false
            if (hiddenRepos.isEmpty()) return false
            return hiddenRepos.any { repo ->
                repo.id == repoId && if (repo.executionHostId == null || repo.executionHostId == "local") {
                    project.host.id == null
                } else {
                    project.host.id == repo.executionHostId || project.host.id == "runtime:${repo.executionHostId}"
                }
            }
        }
        val openList = open.orEmpty()
            .filterNot(::isHidden)
            .let { list ->
                if (page.projectSections?.projectOrderBy == "recent") {
                    list.sortedWith(compareByDescending<dev.orcawatch.orca.Project> { it.pinned }.thenByDescending { it.lastActivityAt })
                } else {
                    list
                }
            }
            .take(MAX_PROJECTS)
        val repoList = repos.orEmpty()
            .filterNot(::isHidden)
            .take(MAX_PROJECTS)
        val activeFolders = page.folderWorkspaces.filter { !it.isArchived }
        if (openList.isEmpty() && repoList.isEmpty() && activeFolders.isEmpty()) {
            note("No open projects in Orca")
        } else {
            val orcaById = HashMap<String, dev.orcawatch.orca.OrcaProjectSummary>()
            val orcaByRepoId = HashMap<String, dev.orcawatch.orca.OrcaProjectSummary>()
            page.orcaProjects.forEach { summary ->
                orcaById[summary.id] = summary
                summary.sourceRepoIds.forEach { repoId -> orcaByRepoId.putIfAbsent(repoId, summary) }
            }
            val setupByRepoId = HashMap<String, dev.orcawatch.orca.ProjectHostSetupSummary>()
            val setupByProjectId = HashMap<String, dev.orcawatch.orca.ProjectHostSetupSummary>()
            page.hostSetups.forEach { setup ->
                if (setup.badgeLabel != null || setup.repoId !in setupByRepoId) {
                    setupByRepoId[setup.repoId] = setup
                }
                if (setup.badgeLabel != null || setup.projectId !in setupByProjectId) {
                    setupByProjectId[setup.projectId] = setup
                }
            }
            fun setupBadge(project: dev.orcawatch.orca.Project): String? {
                val setup = project.repoId?.let { setupByRepoId[it] }
                    ?: setupByRepoId[project.id]
                    ?: setupByProjectId[project.id]
                    ?: return null
                return setup.badgeLabel
            }
            fun orcaHint(project: dev.orcawatch.orca.Project): String? {
                val match = orcaById[project.id]
                    ?: project.repoId?.let { orcaByRepoId[it] ?: orcaById[it] }
                    ?: orcaByRepoId[project.id]
                    ?: return null
                val code = match.shortCode?.takeIf { it.isNotBlank() }
                val display = match.displayName.takeIf { it.isNotBlank() && !it.equals(project.name, ignoreCase = true) }
                return when {
                    code != null && display != null -> "$code · $display"
                    code != null -> code
                    else -> display
                }
            }
            fun projectSub(project: dev.orcawatch.orca.Project): String? {
                val liveTabs = page.liveTabCountsByWorktree[project.id]?.takeIf { it > 0 }
                    ?: page.allTabs?.snapshots?.firstOrNull { it.worktreeId == project.id }?.tabCount?.takeIf { it > 0 }
                val tabBadge = liveTabs?.let { if (it == 1) "1 tab" else "$it tabs" }
                return listOfNotNull(
                    orcaHint(project),
                    setupBadge(project),
                    tabBadge,
                    project.detail,
                    link.directory?.parentLabelOf(project)?.let { "From $it" },
                ).joinToString(" · ").ifEmpty { null }
            }
            fun repoSub(repo: dev.orcawatch.orca.Project): String = listOfNotNull(
                orcaHint(repo),
                setupBadge(repo),
                repo.host.name.ifEmpty { "Fresh branch" },
            ).joinToString(" · ")
            fun iconFor(project: dev.orcawatch.orca.Project): Bitmap? =
                link.directory?.iconIdOf(project)?.let { page.repoIconBitmaps[it] }
            if (repoList.isEmpty()) {
                openList.forEach { project ->
                    row(project.name.shorten(SHORT_TITLE), projectSub(project), dot = accent.takeIf { project.pinned }, icon = iconFor(project)) { actions.open(Page.StartCoder(project)) }
                }
            } else {
                section("Open workspaces", openList) { project ->
                    row(project.name.shorten(SHORT_TITLE), projectSub(project), dot = accent.takeIf { project.pinned }, icon = iconFor(project)) { actions.open(Page.StartCoder(project)) }
                }
                section("New workspace", repoList) { repo ->
                    row(repo.name.shorten(SHORT_TITLE), repoSub(repo), icon = iconFor(repo)) { actions.open(Page.StartCoder(repo)) }
                }
            }
            if (activeFolders.isNotEmpty()) {
                heading("Folders")
                activeFolders.forEach { fw ->
                    val folderName = fw.folderPath.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifEmpty { null }
                    val sub = listOfNotNull(fw.workspaceStatus, folderName).joinToString(" · ").ifEmpty { null }
                    infoRow(fw.name.shorten(SHORT_TITLE), sub, dot = if (fw.isPinned) accent else null)
                }
            }
        }
        if (link.problem == null && page.projectGroups.isNotEmpty()) {
            val hostCaps = link.directory?.host(null)?.capabilities.orEmpty()
            if (MOBILE_PROJECT_ADMISSION_CAP in hostCaps) {
                val firstGroupId = page.projectGroups.first().id
                if (page.creatingFolderWorkspace) note("Creating folder…", accent)
                else quiet("New folder") { actions.createFolderWorkspaceAction(page, firstGroupId) }
            }
        }
        if (link.problem == null && link.directory != null) {
            val activeFilterCount = listOf(
                page.showActiveOnly,
                page.hideSleepingWorkspaces,
                page.otherDevicesFilterSupported && page.hideWorkspacesFromOtherDevices,
            ).count { it }
            val filterLabel = if (activeFilterCount > 0) "Filters · $activeFilterCount on" else "Filters"
            val filterSub = if (page.filtersExpanded) "Tap to hide" else "Tap to change"
            row(filterLabel, filterSub, dot = accent.takeIf { activeFilterCount > 0 }) {
                page.filtersExpanded = !page.filtersExpanded
                actions.redraw()
            }
            if (page.filtersExpanded) {
                if (page.updatingUiFilter) note("Updating filter…", accent)
                pillPair(
                    firstLabel = "Active only",
                    firstActive = page.showActiveOnly,
                    firstEnabled = !page.updatingUiFilter,
                    onFirst = { actions.toggleUiFilter(page, "showActiveOnly", !page.showActiveOnly) },
                    secondLabel = "Hide asleep",
                    secondActive = page.hideSleepingWorkspaces,
                    secondEnabled = !page.updatingUiFilter,
                    onSecond = { actions.toggleUiFilter(page, "hideSleepingWorkspaces", !page.hideSleepingWorkspaces) },
                )
                if (page.otherDevicesFilterSupported) {
                    pillPair(
                        firstLabel = "This device",
                        firstActive = page.hideWorkspacesFromOtherDevices,
                        firstEnabled = !page.updatingUiFilter,
                        onFirst = {
                            actions.toggleUiFilter(
                                page,
                                "hideWorkspacesFromOtherDevices",
                                !page.hideWorkspacesFromOtherDevices,
                            )
                        },
                    )
                }
            }
        }
    }

    private fun startCoder(page: Page.StartCoder) {
        val headerMeta = listOfNotNull(
            page.project.detail,
            link.directory?.parentLabelOf(page.project)?.let { "From $it" },
        ).joinToString(" · ")
        if (headerMeta.isNotEmpty()) note(headerMeta)
        title(page.project.name.shorten(SHORT_TITLE))
        page.project.note?.let { note(it.plain().shorten(SHORT_GIST), SOFT) }
        connection()
        page.started?.let { note(it, GOOD) }
        if (page.creatingPr) {
            createPrPanel(page)
            return
        }
        val selectedRepo = page.selectedRepoRootPath?.let { root -> page.taskFolder?.repositories?.find { it.rootPath == root } }
        selectedRepo?.let { repo ->
            heading(repo.displayName.shorten(SHORT_TITLE))
            val branchLine = listOfNotNull(
                repo.branch?.ifEmpty { null },
                repo.ahead.takeIf { it > 0 }?.let { "↑$it" },
                repo.behind.takeIf { it > 0 }?.let { "↓$it" },
            ).joinToString(" · ")
            if (branchLine.isNotEmpty()) note(branchLine)
            repo.error?.let { note(it, WARN) }
            if (repo.changes.isEmpty() && repo.error == null) {
                note("Clean working tree")
            } else {
                repo.changes.forEach { change ->
                    val stats = listOfNotNull(
                        "Staged".takeIf { change.staged },
                        change.tag,
                    ).joinToString(" · ")
                    row(change.name.shorten(SHORT_TITLE), stats, dot = GOOD.takeIf { change.staged }) {
                        if (link.problem == null) {
                            actions.open(
                                Page.DiffPage(
                                    page.project,
                                    change.toChangedFile(),
                                    oldPath = change.oldPath,
                                    memberRootPath = repo.rootPath,
                                    memberUntracked = change.untracked,
                                ),
                            )
                        }
                    }
                }
                if (repo.changes.isNotEmpty()) note("Read-only preview")
            }
            if (link.problem == null && !page.loadingTaskFolder) {
                quiet("Refresh") { actions.refreshTaskFolder(page) }
            }
            quiet("Back") {
                page.selectedRepoRootPath = null
                post { if (isAttachedToWindow && shown === page) scrollTo(0, page.repoReturnScroll) }
                actions.redraw()
            }
            return
        }
        if (page.showingChanges) {
            heading("Changed files")
            page.commitNote?.let { note(it, GOOD) }
            page.problem?.let { note(it, WARN) }
            val files = page.git?.files.orEmpty()
            if (files.isEmpty()) {
                note("Clean working tree")
            } else {
                files.forEach { file ->
                    val stats = listOfNotNull(
                        "Staged".takeIf { file.staged },
                        file.tag,
                        file.added?.takeIf { it > 0 }?.let { "+$it" },
                        file.removed?.takeIf { it > 0 }?.let { "−$it" },
                    ).joinToString(" · ")
                    row(file.name.shorten(SHORT_TITLE), stats, dot = GOOD.takeIf { file.staged }) {
                        actions.open(Page.DiffPage(page.project, file))
                    }
                    if (link.problem == null && !page.project.createInRepo && !page.project.id.startsWith("folder:")) {
                        if (page.openingDiffPath == file.path) {
                            note("Opening diff on Mac…", accent)
                        } else {
                            quiet("Open diff on Mac") {
                                actions.openDiffOnHost(page, file.path, staged = file.staged)
                            }
                        }
                    }
                }
            }
            val hasUnstaged = files.any { !it.staged }
            val hasStaged = files.any { it.staged }
            if (link.problem == null && page.git?.conflictOperation == null) {
                if (hasUnstaged) {
                    if (page.stagingAll) {
                        note("Staging all…", accent)
                    } else {
                        quiet("Stage all") { actions.stageAllFiles(page) }
                    }
                }
                if (hasStaged) {
                    if (page.unstagingAll) {
                        note("Unstaging all…", accent)
                    } else {
                        quiet("Unstage all") { actions.unstageAllFiles(page) }
                    }
                }
            }
            if (link.problem == null && hasStaged && page.git?.conflictOperation == null) {
                heading("Commit staged")
                page.commitDraft?.let { msg ->
                    text("“$msg”", 15f)
                    if (page.committing) {
                        note("Committing…", accent)
                    } else {
                        strong("Commit") { actions.gitCommit(page, msg) }
                    }
                }
                if (!page.committing) {
                    if (page.draftingCommit) {
                        note("Drafting message…", accent)
                        quiet("Cancel") { actions.cancelDraftCommit(page) }
                    } else {
                        quiet("Draft with AI") { actions.draftCommitMessage(page) }
                    }
                    say(if (page.commitDraft == null) "Speak commit" else "Say again", presets = COMMIT_WORDS) {
                        actions.cancelDraftCommit(page)
                        page.commitDraft = it
                        page.commitNote = null
                        page.problem = null
                    }
                }
            }
            quiet("Back") {
                page.showingChanges = false
                scrollTo(0, 0)
                actions.cancelDraftCommit(page)
            }
            return
        }
        if (link.directory?.canLaunchCoder(page.project.host) == false) {
            return note("Update Orca on this computer to start an agent from here.", WARN)
        }
        val agents = page.agents
        if (agents == null) {
            page.problem?.let { note(it, WARN) } ?: if (link.problem == null) note("Checking agents…") else Unit
            return
        }
        if (agents.isEmpty()) return note("No coding agents found on this computer", WARN)
        val selected = page.agent?.takeIf { it in agents } ?: agents.first().also { page.agent = it }
        if (page.pickingAgent) {
            heading("Agent")
            agents.forEach { id ->
                row(Coder.agentName(id), "Terminal only".takeIf { !Coder.hasChat(id) }, picked = id == selected) {
                    page.pickingAgent = false
                    actions.selectCoderAgent(page, id)
                }
            }
            quiet("Back") {
                page.pickingAgent = false
                actions.redraw()
            }
            return
        }
        if (agents.size > 1) {
            row(Coder.agentName(selected), "Tap to change agent") {
                page.pickingAgent = true
                scrollTo(0, 0)
                actions.redraw()
            }
        } else {
            note("Using ${Coder.agentName(selected)}")
        }
        page.createSupport?.let { cs ->
            if (!cs.supported) {
                note("Chat unavailable: ${cs.reason ?: "unsupported"}", WARN)
            } else if (link.problem == null) {
                if (page.creatingDraftChat) {
                    note("Opening chat…", accent)
                } else {
                    quiet("Open chat") { actions.createDraftAgentChat(page) }
                }
            }
        }
        page.modelCatalog?.models?.takeIf { it.isNotEmpty() }?.let {
            note("${it.size} models available", MUTED)
        }
        page.warning?.let { note(it, WARN) }
        val forkReasonMatchesProblem = page.forkSyncResult?.reason?.trim()?.let { it.isNotEmpty() && it == page.problem?.trim() } == true
        page.problem?.takeUnless { forkReasonMatchesProblem }?.let { note(it, WARN) }
        if (page.starting) {
            page.draft?.let { text("“$it”", 15f) }
            note("Starting ${Coder.agentName(selected)}…", accent)
            return
        }
        page.draft?.let { words ->
            text("“$words”", 15f)
            if (link.problem == null) strong("Start ${Coder.agentName(selected)}") { actions.startCoder(page, selected, words) }
        }
        if (link.problem == null) {
            say(if (page.draft == null) "Say what to do" else "Say again", presets = AGENT_WORDS) {
                page.draft = it
                page.started = null
                page.warning = null
                page.problem = null
            }
        }
        val hasGitOrPr = page.git != null || page.upstreamInfo?.hasUpstream == true || page.upstreamInfo?.warningLabel != null || page.taskFolder?.repositories?.isNotEmpty() == true || page.taskFolderError != null || page.pr != null || page.hostedReview != null || page.project.linkedLinear != null || (page.project.linkedIssue != null && page.project.repoId != null) || page.commitModels != null || page.loadingCommitModels || page.forkSyncResult != null
        if (hasGitOrPr) heading("Git & PR")
        page.git?.conflictLabel?.let { note(it, WARN) }
        val conflictFeedback = page.gitNote?.takeIf { it == "Kept file" || it == "Kept deletion" }
        conflictFeedback?.let { note(it, GOOD) }
        if (link.problem == null && (page.git?.conflictedFiles ?: 0) > 0) {
            val conflictFiles = page.git?.files?.filter { it.safeConflictResolutions.isNotEmpty() }.orEmpty()
            val nameCounts = conflictFiles.groupingBy { it.name }.eachCount()
            val twoSegCounts = conflictFiles.groupingBy { file ->
                val parts = file.path.split('/').filter { it.isNotEmpty() }
                if (parts.size >= 2) "${parts[parts.size - 2]}/${parts.last()}" else file.path
            }.eachCount()
            fun conflictDisplay(file: dev.orcawatch.orca.ChangedFile): String {
                val base = if ((nameCounts[file.name] ?: 0) > 1) {
                    val parts = file.path.split('/').filter { it.isNotEmpty() }
                    val twoSeg = if (parts.size >= 2) "${parts[parts.size - 2]}/${parts.last()}" else file.path
                    if ((twoSegCounts[twoSeg] ?: 0) > 1 && parts.size >= 3) {
                        "${parts[parts.size - 3]}/$twoSeg"
                    } else {
                        twoSeg
                    }
                } else {
                    file.name
                }
                return base.shorten(SHORT_TITLE)
            }
            conflictFiles.forEach { file ->
                val confirm = page.confirmingResolve
                val shownName = conflictDisplay(file)
                when {
                    page.resolvingPath == file.path -> note("Resolving $shownName…", accent)
                    confirm != null && confirm.first == file.path -> {
                        val res = confirm.second
                        val yesLabel = if (res == "keep_file") "Yes, keep file" else "Yes, keep deletion"
                        note(shownName, WARN)
                        strong(yesLabel) { actions.resolveGitConflict(page, file.path, res) }
                        quiet("Cancel") {
                            page.confirmingResolve = null
                            actions.redraw()
                        }
                    }
                    page.resolvingPath == null -> {
                        infoRow(shownName, file.conflictKind?.replace('_', ' ') ?: "Conflict", dot = BAD)
                        file.safeConflictResolutions.forEach { res ->
                            val label = if (res == "keep_file") "Keep file" else "Keep deletion"
                            quiet(label) {
                                page.confirmingResolve = file.path to res
                                page.confirmingAbort = false
                                page.confirmingMergeComplete = false
                                actions.redraw()
                            }
                        }
                    }
                }
            }
        }
        val conflictOp = page.git?.conflictOperation
        if (link.problem == null && conflictOp == "merge" && page.git?.conflictedFiles == 0) {
            when {
                page.completingMerge -> note("Completing merge…", accent)
                page.confirmingMergeComplete -> {
                    strong("Yes, complete merge") { actions.completeMerge(page) }
                    quiet("Cancel") {
                        page.confirmingMergeComplete = false
                        actions.redraw()
                    }
                }
                else -> strong("Complete merge") {
                    page.confirmingMergeComplete = true
                    page.confirmingAbort = false
                    page.confirmingResolve = null
                    actions.redraw()
                }
            }
        }
        if (link.problem == null && (conflictOp == "merge" || conflictOp == "rebase")) {
            when {
                page.abortingConflict -> note("Aborting $conflictOp…", accent)
                page.confirmingAbort -> {
                    strong("Yes, abort $conflictOp") { actions.abortConflict(page, conflictOp) }
                    quiet("Keep going") {
                        page.confirmingAbort = false
                        actions.redraw()
                    }
                }
                else -> quiet("Abort $conflictOp", WARN) {
                    page.confirmingAbort = true
                    page.confirmingMergeComplete = false
                    page.confirmingResolve = null
                    actions.redraw()
                }
            }
        }
        page.project.linkedLinear?.let { linearId ->
            row(linearId, "Linked Linear issue") {
                actions.open(Page.LinearIssuePage(page.project, linearId))
            }
        }
        page.project.linkedIssue?.takeIf { page.project.repoId != null }?.let { num ->
            row("Issue #$num", "Linked GitHub issue") {
                actions.open(Page.IssuePage(page.project, num))
            }
        }
        page.prCreateNote?.let { note(it, GOOD) }
        page.pr?.let { pr ->
            val dot = when {
                pr.conflicting || pr.checksFailed > 0 || pr.checksStatus == "failure" -> BAD
                pr.checksPending > 0 || pr.checksStatus == "pending" || pr.reviewDecision == "CHANGES_REQUESTED" -> AMBER
                pr.state == "merged" || pr.checksStatus == "success" || pr.reviewDecision == "APPROVED" -> GOOD
                else -> null
            }
            row("PR #${pr.number} · ${pr.stateLabel}", pr.summaryLine ?: pr.title?.shorten(SHORT_TITLE), dot = dot) {
                actions.open(Page.PrPage(page.project, pr, needsDetails = true))
            }
        }
        page.hostedReview?.takeIf { page.pr == null && it.provider != "github" }?.let { review ->
            val dot = when {
                review.mergeable == "CONFLICTING" || review.failedChecks > 0 || review.status == "failure" -> BAD
                review.pendingChecks > 0 || review.status == "pending" || review.reviewDecision == "CHANGES_REQUESTED" -> AMBER
                review.state == "merged" || review.status == "success" || review.reviewDecision == "APPROVED" -> GOOD
                else -> null
            }
            val sub = listOfNotNull(
                review.title.shorten(SHORT_TITLE).ifEmpty { null },
                review.totalChecks.takeIf { it > 0 }?.let { "${review.passedChecks}/$it checks" },
            ).joinToString(" · ").ifEmpty { null }
            infoRow("${review.providerLabel} #${review.number} · ${review.state.replaceFirstChar(Char::uppercase)}", sub, dot = dot)
        }
        val hideCreatePr = page.pr != null || page.hostedReview?.isOpenOrDraft == true || (page.hostedReview != null && page.hostedReview?.provider != "github")
        if (link.problem == null && !hideCreatePr && page.git != null && !page.project.createInRepo && !page.project.id.startsWith("folder:") && page.project.repoId != null && page.project.branch.isNotEmpty() && page.git?.conflictOperation == null) {
            quiet("Create PR") { actions.openCreatePr(page) }
        }
        page.git?.let { git ->
            if (git.count == 0) {
                note(listOfNotNull("Clean working tree", git.lineStats).joinToString(" · "))
            } else {
                val label = if (git.count == 1) "1 changed file" else "${git.count} changed files"
                row(label, git.lineStats ?: "Tap to see files") {
                    page.showingChanges = true
                    scrollTo(0, 0)
                    actions.redraw()
                }
            }
            page.gitNote?.takeUnless { it == "Kept file" || it == "Kept deletion" }?.let { note(it, GOOD) }
            if (link.problem == null && git.conflictOperation == null && git.hasUpstream == false && page.project.branch.isNotEmpty()) {
                when {
                    page.syncingGit -> note("Publishing branch…", accent)
                    page.confirmingPublish -> {
                        strong("Yes, publish branch") { actions.publishBranch(page) }
                        quiet("Cancel") {
                            page.confirmingPublish = false
                            actions.redraw()
                        }
                    }
                    else -> quiet("Publish branch") {
                        page.confirmingPublish = true
                        page.confirmingGit = null
                        page.gitNote = null
                        actions.redraw()
                    }
                }
            }
            if (link.problem == null && git.conflictOperation == null && (git.ahead > 0 || git.behind > 0)) {
                when {
                    page.syncingGit -> note("Syncing Git…", accent)
                    page.confirmingGit == "push" -> {
                        strong("Yes, push ↑${git.ahead}") { actions.syncGit(page, push = true) }
                        quiet("Cancel") {
                            page.confirmingGit = null
                            actions.redraw()
                        }
                    }
                    page.confirmingGit == "pull" -> {
                        strong("Yes, pull ↓${git.behind}") { actions.syncGit(page, push = false) }
                        quiet("Cancel") {
                            page.confirmingGit = null
                            actions.redraw()
                        }
                    }
                    page.confirmingGit == "ff" -> {
                        strong("Yes, fast-forward ↓${git.behind}") { actions.fastForwardGit(page) }
                        quiet("Cancel") {
                            page.confirmingGit = null
                            actions.redraw()
                        }
                    }
                    else -> {
                        if (git.ahead > 0) quiet("Push (↑${git.ahead})") {
                            page.confirmingGit = "push"
                            page.gitNote = null
                            actions.redraw()
                        }
                        if (git.behind > 0 && git.ahead == 0) quiet("Fast-forward (↓${git.behind})") {
                            page.confirmingGit = "ff"
                            page.gitNote = null
                            actions.redraw()
                        }
                        if (git.behind > 0) quiet("Pull (↓${git.behind})") {
                            page.confirmingGit = "pull"
                            page.gitNote = null
                            actions.redraw()
                        }
                    }
                }
            }
        }
        page.upstreamInfo?.let { up ->
            if (up.hasUpstream) {
                note(up.summaryLabel(includeCounts = page.git == null))
            }
            up.warningLabel?.let { note(it, WARN) }
        }
        if (link.problem == null && !page.project.createInRepo && !page.project.id.startsWith("folder:")) {
            if (page.loadingCommitModels) {
                note("Checking commit models…", accent)
            } else {
                quiet("AI commit models") { actions.discoverCommitModels(page) }
            }
            page.commitModels?.let { cm ->
                val modelLines = when {
                    !cm.success -> listOf(cm.error?.shorten(SHORT_GIST) ?: "Could not load models")
                    cm.models.isEmpty() -> listOf("No commit models found")
                    else -> cm.models.take(5).map { m ->
                        val def = if (m.isDefault || m.id == cm.defaultModelId) " (default)" else ""
                        "• ${m.label.shorten(28)}$def"
                    } + listOfNotNull("+${cm.models.size - 5} more".takeIf { cm.models.size > 5 })
                }
                infoCard(modelLines.joinToString("\n"), ink = if (cm.success) SOFT else WARN)
            }
            if (page.upstreamInfo?.hasUpstream == true || page.project.repoId != null) {
                when {
                    page.syncingFork -> note("Syncing fork…", accent)
                    page.confirmingForkSync -> {
                        strong("Confirm sync") { actions.runForkSync(page) }
                        quiet("Cancel") {
                            page.confirmingForkSync = false
                            actions.redraw()
                        }
                    }
                    else -> quiet("Sync fork") {
                        page.confirmingForkSync = true
                        page.forkSyncResult = null
                        actions.redraw()
                    }
                }
            }
            page.forkSyncResult?.let { fs ->
                val statusLabel = fs.status.replace('-', ' ').replace('_', ' ').replaceFirstChar(Char::uppercase)
                val header = listOfNotNull(statusLabel, fs.branchName).joinToString(" · ")
                val counts = listOfNotNull(
                    fs.ahead.takeIf { it > 0 }?.let { "↑$it" },
                    fs.behind.takeIf { it > 0 }?.let { "↓$it" },
                ).joinToString(" ").ifEmpty { null }
                val remotes = if (fs.upstreamRemote != null && fs.originRemote != null) {
                    "${fs.upstreamRemote} → ${fs.originRemote}"
                } else {
                    null
                }
                val lines = listOfNotNull(header, counts, remotes, humanizeForkSyncReason(fs.reason)?.shorten(SHORT_GIST))
                val ok = fs.status.lowercase(Locale.ROOT) in setOf("synced", "updated", "up-to-date", "up_to_date", "ok")
                infoCard(lines.joinToString("\n"), ink = if (ok) GOOD else WARN)
            }
        }
        page.taskFolderError?.let { err ->
            note(err, WARN)
            if (link.problem == null && !page.loadingTaskFolder) {
                quiet("Retry repos") { actions.refreshTaskFolder(page) }
            }
        }
        page.taskFolder?.let { tf ->
            if (tf.repositories.isNotEmpty()) {
                heading("Repositories")
                tf.repositories.forEach { repo ->
                    val statusText = repo.error?.shorten(SHORT_TITLE) ?: listOfNotNull(
                        repo.branch?.ifEmpty { null },
                        repo.ahead.takeIf { it > 0 }?.let { "↑$it" },
                        repo.behind.takeIf { it > 0 }?.let { "↓$it" },
                        when (repo.changes.size) {
                            0 -> "Clean"
                            1 -> "1 changed"
                            else -> "${repo.changes.size} changed"
                        },
                    ).joinToString(" · ")
                    val dot = when {
                        repo.error != null -> BAD
                        repo.changes.any { it.unmerged } -> AMBER
                        repo.changes.isNotEmpty() && repo.changes.all { it.staged } -> GOOD
                        repo.changes.isNotEmpty() -> accent
                        else -> null
                    }
                    row(repo.displayName.shorten(SHORT_TITLE), statusText, dot = dot) {
                        page.repoReturnScroll = scrollY
                        page.selectedRepoRootPath = repo.rootPath
                        scrollTo(0, 0)
                        actions.redraw()
                    }
                }
                if (link.problem == null && !page.loadingTaskFolder) {
                    quiet("Refresh repos") { actions.refreshTaskFolder(page) }
                }
            }
        }
        if (link.problem == null && (!page.project.createInRepo || page.project.repoId != null)) {
            heading("Workspace")
        }
        if (link.problem == null && !page.project.createInRepo) {
            if (page.muteSupported && page.project.host.id == null) {
                if (page.savingMute) {
                    note("Saving mute…", accent)
                } else {
                    val isMuted = page.muted == true
                    row(
                        "Mute alerts",
                        if (isMuted) "Muted for this workspace" else "Alerts on for this workspace",
                        picked = isMuted,
                    ) {
                        actions.setWorkspaceMuted(page, !isMuted)
                    }
                }
            }
            if (link.problem == null && !page.project.createInRepo && !page.project.id.startsWith("folder:")) {
                row("Workspace info", "Details & links") { actions.open(Page.WorktreeInfoPage(page.project)) }
                if (page.activating) {
                    note(if (page.project.host.id == null) "Opening on Mac…" else "Opening in Orca…", accent)
                } else {
                    row(if (page.project.host.id == null) "Open on Mac" else "Open in Orca", "Focus workspace in Orca") {
                        actions.activateWorktree(page)
                    }
                }
            }
            if (page.pinning) {
                note("Saving…", accent)
            } else {
                row("Pinned", if (page.project.pinned) "Shown first in Projects" else "Tap to pin to top", picked = page.project.pinned) {
                    actions.setWorkspacePinned(page, !page.project.pinned)
                }
            }
            if (page.savingNote) {
                note("Saving note…", accent)
            } else {
                row(
                    if (page.project.note == null) "Add note" else "Edit note",
                    page.project.note?.plain()?.shorten(SHORT_TITLE) ?: "Shown in Orca sidebar",
                ) {
                    actions.write(NOTE_WORDS) { text -> actions.setWorkspaceNote(page, text) }
                }
                if (page.project.note != null) {
                    quiet("Clear note") { actions.setWorkspaceNote(page, "") }
                }
            }
        }
        if (link.problem == null && !page.project.createInRepo) {
            row("Browse files", "Read workspace files") { actions.open(Page.FilesPage(page.project)) }
            if (!page.project.id.startsWith("folder:")) {
                quiet("Open tabs") { actions.open(Page.SessionTabsPage(page.project)) }
            }
        }
        if (link.problem == null && page.project.repoId != null) {
            quiet("Pull requests") { actions.open(Page.PrsPage(page.project)) }
            quiet("GitHub issues") { actions.open(Page.IssuesPage(page.project)) }
        }
        if (link.problem == null && !page.project.createInRepo && !page.project.id.startsWith("folder:")) {
            if (page.git?.conflictOperation == null) {
                if (page.fetching) {
                    note("Fetching remote…", accent)
                } else {
                    quiet("Fetch remote") { actions.gitFetch(page) }
                }
                val baseRef = page.pr?.baseRef ?: "origin/main"
                val baseLabel = baseRef.removePrefix("origin/")
                when {
                    page.rebasing -> note("Rebasing onto $baseLabel…", accent)
                    page.confirmingRebase -> {
                        strong("Yes, rebase onto $baseLabel") { actions.rebaseFromBase(page, baseRef) }
                        quiet("Cancel") {
                            page.confirmingRebase = false
                            actions.redraw()
                        }
                    }
                    else -> quiet("Rebase onto $baseLabel") {
                        page.confirmingRebase = true
                        page.gitNote = null
                        actions.redraw()
                    }
                }
                row("Switch branch", page.project.branch.ifEmpty { "Local branches" }) {
                    actions.open(Page.BranchesPage(page.project))
                }
            }
            quiet("Recent commits") { actions.open(Page.CommitsPage(page.project)) }
            when {
                page.sleeping -> note("Putting workspace to sleep…", accent)
                page.confirmingSleep -> {
                    strong("Yes, sleep workspace") { actions.sleepWorkspace(page) }
                    quiet("Cancel") {
                        page.confirmingSleep = false
                        actions.redraw()
                    }
                }
                else -> quiet("Sleep workspace") {
                    page.confirmingSleep = true
                    page.confirmingArchive = false
                    page.checkingAtRisk = false
                    page.atRiskFiles = null
                    page.gitNote = null
                    actions.redraw()
                }
            }
            val clean = page.git?.let { it.count == 0 && it.conflictOperation == null } == true
            if (clean && !page.project.isMainWorktree) {
                when {
                    page.archiving -> note("Archiving…", accent)
                    page.checkingAtRisk -> note("Checking local files…", accent)
                    page.confirmingArchive -> {
                        if (page.atRiskFiles?.hasRisk == true) {
                            page.atRiskFiles?.warningLabel?.let { note(it, WARN) }
                        }
                        strong("Yes, archive") { actions.archiveWorkspace(page) }
                        quiet("Keep it") {
                            page.confirmingArchive = false
                            page.atRiskFiles = null
                            actions.redraw()
                        }
                    }
                    else -> quiet("Archive workspace", WARN) {
                        actions.checkAtRiskBeforeArchive(page)
                    }
                }
            }
        }
    }

    private fun issuesPage(page: Page.IssuesPage) {
        page.project.detail?.let { note(it) }
        title("GitHub issues")
        connection()
        page.createdNote?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        page.draft?.let { draft ->
            text("“$draft”", 15f)
            if (page.creating) {
                note("Creating issue…", accent)
            } else if (link.problem == null) {
                strong("Create issue") { actions.createIssue(page, draft) }
            }
        }
        if (link.problem == null && !page.creating) {
            say(if (page.draft == null) "New issue" else "Say again", presets = NEW_ISSUE_WORDS) {
                page.draft = it
                page.createdNote = null
                page.problem = null
            }
            quiet(if (page.query == null) "Search issues" else "Search again") {
                actions.write(GITHUB_SEARCH_WORDS) { actions.searchRepoIssues(page, it) }
            }
            page.query?.let { q ->
                note("Filter: “${q.shorten(SHORT_TITLE)}”", accent)
                quiet("Clear search") { actions.searchRepoIssues(page, null) }
            }
        }
        val all = page.issues
        if (all == null) {
            if (page.problem == null && link.problem == null) note(if (page.query != null) "Searching…" else "Loading issues…")
            return
        }
        if (all.isEmpty()) return note(if (page.query != null) "No matching issues" else "No open issues")
        val count = page.totalCount?.takeIf { it > 0 && it >= all.size }
        heading(
            when {
                page.query != null && count != null -> "Matches ($count)"
                page.query != null -> "Matches"
                count != null -> "Open ($count)"
                else -> "Open"
            },
        )
        all.forEach { issue ->
            val sub = listOfNotNull(
                "#${issue.number}",
                issue.labels.take(2).joinToString(" · ").ifEmpty { null },
            ).joinToString(" · ")
            row(issue.title.plain().shorten(SHORT_TITLE), sub, dot = if (issue.state == "closed") MUTED else GOOD) {
                actions.open(Page.IssuePage(page.project, issue.number))
            }
        }
    }

    private fun issuePage(page: Page.IssuePage) {
        val issue = page.issue
        note("#${page.number}" + (issue?.let { " · ${it.stateLabel}" } ?: ""))
        connection()
        page.problem?.let { note(it, WARN) }
        if (issue == null) {
            if (page.problem == null && link.problem == null) note("Loading issue…")
            return
        }
        title(issue.title.plain().shorten(SHORT_GIST))
        if (issue.labels.isNotEmpty()) note(issue.labels.joinToString(" · "), accent)
        if (issue.assignees.isNotEmpty()) note("Assigned: ${issue.assignees.joinToString(", ")}")
        issue.description?.plain()?.ifBlank { null }?.let { body ->
            text(body.shorten(MAX_LINE), 13f, SOFT)
        } ?: note("No description")
        if (link.problem == null && link.directory?.canLaunchCoder(page.project.host) == true) {
            strong("Work on this") { actions.workOnIssue(page) }
        }
        if (link.problem == null) {
            row("Labels", issue.labels.joinToString(", ").ifEmpty { "Add labels" }.shorten(SHORT_TITLE)) {
                actions.open(Page.IssueLabelsPage(page.project, issue))
            }
            row("Assignees", issue.assignees.joinToString(", ").ifEmpty { "Assign someone" }.shorten(SHORT_TITLE)) {
                actions.open(Page.IssueAssigneesPage(page.project, issue))
            }
        }
        heading(if (issue.comments.isEmpty()) "Comments" else "Comments (${issue.comments.size})")
        page.postedNote?.let { note(it, GOOD) }
        page.draft?.let { draft ->
            text("“$draft”", 15f)
            if (page.posting) {
                note("Posting…", accent)
            } else if (link.problem == null) {
                strong("Post comment") { actions.commentOnIssue(page, draft) }
            }
        }
        if (link.problem == null && !page.posting) {
            say(if (page.draft == null) "Speak comment" else "Say again", presets = ISSUE_WORDS) {
                page.draft = it
                page.postedNote = null
                page.problem = null
            }
        }
        if (issue.comments.isEmpty()) {
            note("No comments yet")
        } else {
            issue.comments.takeLast(MAX_PR_COMMENTS).reversed().forEachIndexed { idx, comment ->
                val plain = comment.body.plain()
                val key = "issue:${page.project.id}:${issue.number}:${if (comment.id > 0L) comment.id else idx}"
                val long = plain.length > SHORT_LINE
                val shown = if (long && key !in unfolded) plain.shorten(SHORT_LINE) else plain.shorten(MAX_LINE)
                note(comment.author)
                card(
                    shown,
                    CARD,
                    Gravity.START,
                    Color.WHITE,
                    onTap = if (long) {
                        {
                            if (unfolded.remove(key) == null) unfolded[key] = true
                            actions.redraw()
                        }
                    } else null,
                )
            }
        }
        if (link.problem == null) {
            heading("Status")
            if (page.renamingTitle) {
                note("Updating title…", accent)
            } else {
                quiet("Edit title") {
                    actions.write(NEW_ISSUE_WORDS) { actions.updateIssueTitle(page, it) }
                }
            }
            val closing = issue.state != "closed"
            when {
                page.updatingState -> note("Updating…", accent)
                page.confirmingState != null -> {
                    val nextState = page.confirmingState!!
                    strong(if (nextState == "closed") "Yes, close issue" else "Yes, reopen issue") {
                        actions.setIssueState(page, nextState)
                    }
                    quiet("Cancel") {
                        page.confirmingState = null
                        actions.redraw()
                    }
                }
                else -> quiet(if (closing) "Close issue" else "Reopen issue", if (closing) WARN else Color.WHITE) {
                    page.confirmingState = if (closing) "closed" else "open"
                    actions.redraw()
                }
            }
        }
    }

    private fun issueLabelsPage(page: Page.IssueLabelsPage) {
        note("Issue #${page.issue.number}")
        title("Labels")
        connection()
        page.problem?.let { note(it, WARN) }
        val all = page.labels
        if (all == null) {
            if (page.problem == null && link.problem == null) note("Loading labels…")
            return
        }
        val active = page.issue.labels.map { it.lowercase() }.toSet()
        val combined = (all + page.issue.labels).distinctBy { it.lowercase() }
        if (combined.isEmpty()) {
            note("No labels in this repo")
            return
        }
        combined.take(MAX_REVIEWERS).forEach { label ->
            val on = label.lowercase() in active
            val saving = page.updatingLabel?.equals(label, ignoreCase = true) == true
            val sub = when {
                saving -> "Saving…"
                on -> "Applied · tap to remove"
                else -> "Tap to add"
            }
            row(label.shorten(SHORT_TITLE), sub, picked = on) {
                if (link.problem == null && page.updatingLabel == null) {
                    actions.toggleIssueLabel(page, label, add = !on)
                }
            }
        }
    }

    private fun issueAssigneesPage(page: Page.IssueAssigneesPage) {
        note("Issue #${page.issue.number}")
        title("Assignees")
        connection()
        page.problem?.let { note(it, WARN) }
        val users = page.users
        if (users == null) {
            if (page.problem == null && link.problem == null) note("Loading collaborators…")
            return
        }
        val assigned = page.issue.assignees.map { it.lowercase() }.toSet()
        if (users.isEmpty()) {
            note("No collaborators found")
            return
        }
        users.take(MAX_REVIEWERS).forEach { user ->
            val on = user.login.lowercase() in assigned
            val saving = page.updatingLogin?.equals(user.login, ignoreCase = true) == true
            val sub = when {
                saving -> "Saving…"
                on -> "Assigned · tap to remove"
                user.name != null -> user.name
                else -> "Tap to assign"
            }
            row(user.login.shorten(SHORT_TITLE), sub.shorten(SHORT_TITLE), picked = on) {
                if (link.problem == null && page.updatingLogin == null) {
                    actions.toggleIssueAssignee(page, user.login, add = !on)
                }
            }
        }
    }

    private fun linearIssuesPage(page: Page.LinearIssuesPage) {
        title("Linear issues")
        connection()
        page.status?.let { st ->
            st.bannerLabel?.let { note(it, WARN) } ?: st.scopeLabel?.let { note(it) }
        }
        page.createdNote?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        if (link.problem == null) {
            val ws = page.status?.selectedWorkspaceId?.takeIf { dev.orcawatch.orca.isConcreteLinearWorkspaceId(it) }
            val trackerHost = link.directory?.host(null) ?: dev.orcawatch.orca.Host(null, "")
            quiet("Projects") {
                actions.open(Page.LinearProjectsPage(ws))
            }
            quiet("Views") {
                actions.open(Page.LinearViewsPage(trackerHost, workspaceId = ws))
            }
        }
        if (page.agentSearchPartial || page.agentSearchErrors.isNotEmpty()) {
            val msg = page.agentSearchErrors.takeIf { it.isNotEmpty() }
                ?.let { "Partial results: ${it.joinToString(" · ").shorten(SHORT_GIST)}" }
                ?: "Partial search results"
            note(msg, WARN)
        }
        val teams = page.teams.orEmpty()
        val selectedTeam = teams.getOrNull(page.teamIndex % teams.size.coerceAtLeast(1))
        if (selectedTeam != null) {
            page.draft?.let { draft ->
                text("“$draft”", 15f)
                if (teams.size > 1) {
                    row("Team: ${selectedTeam.key}", "${selectedTeam.name} · Tap to change") {
                        page.teamIndex = (page.teamIndex + 1) % teams.size
                        actions.redraw()
                    }
                }
                if (page.creating) {
                    note("Creating issue…", accent)
                } else if (link.problem == null) {
                    strong("Create in ${selectedTeam.key}") { actions.createLinearIssue(page, selectedTeam, draft) }
                }
            }
            if (link.problem == null && !page.creating) {
                say(if (page.draft == null) "New issue" else "Say again", presets = NEW_ISSUE_WORDS) {
                    page.draft = it
                    page.createdNote = null
                    page.problem = null
                }
            }
        }
        if (page.switchingWorkspace) {
            note("Switching workspace…", accent)
        }
        val statusWorkspaces = page.status?.workspaces.orEmpty().filter { isConcreteLinearWorkspaceId(it.id) }
        if (link.problem == null && statusWorkspaces.size > 1) {
            heading("Workspace")
            val activeWs = page.status?.selectedWorkspaceId ?: page.status?.activeWorkspaceId
            val allSelected = activeWs == null || activeWs.equals("all", ignoreCase = true)
            row("All workspaces", null, picked = allSelected, dimmed = page.switchingWorkspace) {
                if (!page.switchingWorkspace && !allSelected) actions.selectLinearWorkspace(page, "all")
            }
            statusWorkspaces.forEach { ws ->
                val isSelected = activeWs == ws.id
                row(ws.name.shorten(SHORT_TITLE), null, picked = isSelected, dimmed = page.switchingWorkspace) {
                    if (!page.switchingWorkspace && !isSelected) actions.selectLinearWorkspace(page, ws.id)
                }
            }
        }
        if (link.problem == null && !page.loading) {
            if (page.query == null) {
                val assignedOnly = page.filter == "assigned"
                row(
                    if (assignedOnly) "Assigned to me" else "All issues",
                    if (assignedOnly) "Tap for all issues" else "Tap for assigned only",
                    picked = assignedOnly,
                ) {
                    actions.setLinearFilter(page, if (assignedOnly) "all" else "assigned")
                }
            } else {
                note("Search: “${page.query!!.shorten(SHORT_TITLE)}”", accent)
                quiet("Clear search") { actions.searchLinearIssues(page, null) }
            }
            val isUrgent = page.mcpPriority == 1
            val isHigh = page.mcpPriority == 2
            val nextOrder = if (page.mcpOrderBy == "createdAt") "updatedAt" else "createdAt"
            val orderLabel = if (page.mcpOrderBy == "createdAt") "Sort: Created" else "Sort: Updated"
            pillPair(
                firstLabel = "Urgent",
                firstActive = isUrgent,
                onFirst = {
                    actions.setLinearMcpFilter(page, if (isUrgent) null else 1, page.mcpOrderBy, loadMore = false)
                },
                secondLabel = "High",
                secondActive = isHigh,
                onSecond = {
                    actions.setLinearMcpFilter(page, if (isHigh) null else 2, page.mcpOrderBy, loadMore = false)
                },
            )
            quiet(orderLabel) {
                actions.setLinearMcpFilter(page, page.mcpPriority, nextOrder, loadMore = false)
            }
            quiet(if (page.query == null) "Search issues" else "Search again") {
                actions.write(LINEAR_SEARCH_WORDS) { actions.searchLinearIssues(page, it) }
            }
        }
        if (page.loading || (page.issues == null && page.problem == null && link.problem == null)) {
            return note("Loading issues…")
        }
        val issues = page.issues ?: return
        if (issues.isEmpty()) return note(if (page.query != null) "No matching issues" else "No Linear issues")
        heading(if (page.query != null) (if (issues.size == 1) "1 match" else "${issues.size} matches") else if (page.filter == "assigned") "Assigned" else "Recent")
        issues.forEach { issue ->
            val sub = listOfNotNull(issue.identifier, issue.stateName, issue.priorityLabel).joinToString(" · ")
            val dot = when (issue.stateType) {
                "completed" -> GOOD
                "started" -> accent
                "canceled" -> BAD
                else -> null
            }
            row(issue.title.plain().shorten(SHORT_TITLE), sub, dot = dot) {
                actions.open(
                    Page.LinearIssuePage(project = null, identifier = issue.identifier).apply {
                        this.issue = issue
                        this.needsFullIssue = true
                        this.workspaceId = issue.workspaceId
                    },
                )
            }
        }
        if (page.loadingMoreMcp) {
            note("Loading more…", accent)
        } else if (page.mcpNextCursor != null && link.problem == null && !page.loading) {
            quiet("Load more") {
                actions.setLinearMcpFilter(page, page.mcpPriority, page.mcpOrderBy, loadMore = true)
            }
        }
    }

    private fun linearIssuePage(page: Page.LinearIssuePage) {
        val issue = page.issue
        val meta = listOfNotNull(
            issue?.identifier ?: page.identifier,
            issue?.stateName,
            issue?.priorityLabel,
        ).joinToString(" · ")
        note(meta)
        connection()
        page.problem?.let { note(it, WARN) }
        if (issue == null) {
            if (page.problem == null && link.problem == null) note("Loading issue…")
            return
        }
        title(issue.title.plain().shorten(SHORT_GIST))
        listOfNotNull(
            issue.assignee?.let { "Assignee: $it" },
            issue.labels.takeIf { it.isNotEmpty() }?.joinToString(" · "),
        ).joinToString(" · ").ifEmpty { null }?.let { note(it, accent) }
        issue.description?.plain()?.ifBlank { null }?.let { body ->
            text(body.shorten(MAX_LINE), 13f, SOFT)
        } ?: note("No description")
        if (link.problem == null && page.project != null && link.directory?.canLaunchCoder(page.project.host) == true) {
            strong("Work on this") { actions.workOnLinearIssue(page) }
        }
        val states = page.states.orEmpty()
        if (link.problem == null && (page.updatingState || states.isNotEmpty())) {
            heading("Status")
            when {
                page.updatingState -> note("Updating status…", accent)
                page.pickingState -> {
                    states.forEach { state ->
                        val current = state.name == issue.stateName
                        val dot = when (state.type) {
                            "completed" -> GOOD
                            "started" -> accent
                            "canceled" -> BAD
                            else -> null
                        }
                        row(state.name, "Current".takeIf { current }, dot = dot, picked = current) {
                            if (current) {
                                page.pickingState = false
                                actions.redraw()
                            } else {
                                actions.setLinearIssueState(page, state)
                            }
                        }
                    }
                    quiet("Cancel") {
                        page.pickingState = false
                        actions.redraw()
                    }
                }
                else -> {
                    val dot = when (issue.stateType) {
                        "completed" -> GOOD
                        "started" -> accent
                        "canceled" -> BAD
                        else -> null
                    }
                    row("Change status", issue.stateName, dot = dot) {
                        page.pickingState = true
                        actions.redraw()
                    }
                }
            }
        }
        if (link.problem == null) {
            heading("Priority")
            when {
                page.updatingPriority -> note("Updating priority…", accent)
                page.pickingPriority -> {
                    dev.orcawatch.orca.LINEAR_PRIORITY_OPTIONS.forEach { opt ->
                        val isCurrent = (issue.priority ?: 0) == opt.value
                        row(opt.label, "Current".takeIf { isCurrent }, picked = isCurrent) {
                            if (isCurrent) {
                                page.pickingPriority = false
                                actions.redraw()
                            } else {
                                actions.setLinearIssuePriority(page, opt.value)
                            }
                        }
                    }
                    quiet("Cancel") {
                        page.pickingPriority = false
                        actions.redraw()
                    }
                }
                else -> row("Change priority", issue.priorityLabel ?: "None") {
                    page.pickingPriority = true
                    page.pickingState = false
                    page.pickingLabels = false
                    page.pickingAssignee = false
                    actions.redraw()
                }
            }
        }
        if (link.problem == null && issue.teamId != null) {
            heading("Labels")
            when {
                page.needsFullIssue -> note("Loading full issue…", MUTED)
                page.updatingLabels -> note("Updating labels…", accent)
                page.labelsLoading -> note("Loading labels…", accent)
                page.pickingLabels -> {
                    if (page.labelsError != null) {
                        note(page.labelsError!!, WARN)
                        quiet("Retry") {
                            page.labels = null
                            page.labelsError = null
                            actions.openLinearLabels(page)
                        }
                    } else {
                        val allLabels = page.labels.orEmpty()
                        if (allLabels.isEmpty()) {
                            note("No labels found")
                        } else {
                            val currentIds = issue.labelIds.toSet()
                            allLabels.forEach { label ->
                                val isOn = label.id in currentIds
                                row(label.name.shorten(SHORT_TITLE), "Applied · tap to remove".takeIf { isOn } ?: "Tap to add", picked = isOn) {
                                    actions.toggleLinearIssueLabel(page, label, add = !isOn)
                                }
                            }
                        }
                    }
                    quiet("Done") {
                        page.pickingLabels = false
                        actions.redraw()
                    }
                }
                else -> row("Edit labels", issue.labels.takeIf { it.isNotEmpty() }?.joinToString(", ")?.shorten(SHORT_TITLE) ?: "None") {
                    actions.openLinearLabels(page)
                }
            }
            heading("Assignee")
            when {
                page.updatingAssignee -> note("Updating assignee…", accent)
                page.membersLoading -> note("Loading members…", accent)
                page.pickingAssignee -> {
                    if (page.membersError != null) {
                        note(page.membersError!!, WARN)
                        quiet("Retry") {
                            page.members = null
                            page.membersError = null
                            actions.openLinearAssignee(page)
                        }
                    } else {
                        val isUnassigned = issue.assigneeId == null
                        row("Unassigned", "Current".takeIf { isUnassigned }, picked = isUnassigned) {
                            if (isUnassigned) {
                                page.pickingAssignee = false
                                actions.redraw()
                            } else {
                                actions.setLinearIssueAssignee(page, null)
                            }
                        }
                        page.members.orEmpty().forEach { member ->
                            val isCurrent = member.id == issue.assigneeId
                            row(member.displayName.shorten(SHORT_TITLE), "Current".takeIf { isCurrent }, picked = isCurrent) {
                                if (isCurrent) {
                                    page.pickingAssignee = false
                                    actions.redraw()
                                } else {
                                    actions.setLinearIssueAssignee(page, member)
                                }
                            }
                        }
                    }
                    quiet("Cancel") {
                        page.pickingAssignee = false
                        actions.redraw()
                    }
                }
                else -> row("Change assignee", issue.assignee ?: "Unassigned") {
                    actions.openLinearAssignee(page)
                }
            }
        }
        val ctx = page.context
        if (ctx != null && (ctx.children.isNotEmpty() || ctx.relations.isNotEmpty() || ctx.attachments.isNotEmpty())) {
            heading("Context")
            val summary = listOfNotNull(
                ctx.children.takeIf { it.isNotEmpty() }?.let { "${it.size} sub-issue${if (it.size == 1) "" else "s"}" },
                ctx.relations.takeIf { it.isNotEmpty() }?.let { "${it.size} relation${if (it.size == 1) "" else "s"}" },
                ctx.attachments.takeIf { it.isNotEmpty() }?.let { "${it.size} attachment${if (it.size == 1) "" else "s"}" },
            ).joinToString(" · ")
            note(summary, MUTED)
            ctx.children.take(3).forEach { child ->
                val sub = listOfNotNull(child.identifier, child.state).joinToString(" · ")
                row(child.title.plain().shorten(SHORT_TITLE), sub) {
                    actions.open(Page.LinearIssuePage(page.project, child.identifier))
                }
            }
            ctx.relations.take(3).forEach { rel ->
                val sub = listOfNotNull(rel.type.replace('_', ' '), rel.state).joinToString(" · ")
                val relTitle = rel.title?.let { " · ${it.plain().shorten(26)}" }.orEmpty()
                row("${rel.identifier}$relTitle", sub) {
                    actions.open(Page.LinearIssuePage(page.project, rel.identifier))
                }
            }
            ctx.attachments.take(3).forEach { att ->
                infoRow(att.title.plain().shorten(SHORT_TITLE), att.subtitle?.plain()?.shorten(SHORT_TITLE))
            }
        }
        heading("Comment")
        page.postedNote?.let { note(it, GOOD) }
        page.draft?.let { draft ->
            text("“$draft”", 15f)
            if (page.posting) {
                note("Posting…", accent)
            } else if (link.problem == null) {
                strong("Post comment") { actions.commentOnLinearIssue(page, draft) }
            }
        }
        if (link.problem == null && !page.posting) {
            say(if (page.draft == null) "Speak comment" else "Say again", presets = ISSUE_WORDS) {
                page.draft = it
                page.postedNote = null
                page.problem = null
            }
        }
        val comments = page.comments
        when {
            page.commentsError != null -> note(page.commentsError!!, WARN)
            comments == null -> if (link.problem == null) note("Loading comments…")
            comments.isNotEmpty() -> {
                heading(if (comments.size == 1) "1 comment" else "${comments.size} comments")
                comments.takeLast(8).reversed().forEach { comment ->
                    infoRow(
                        comment.body.plain().shorten(SHORT_LINE),
                        comment.author ?: "Comment",
                    )
                }
            }
        }
    }

    private fun prsPage(page: Page.PrsPage) {
        page.project.repo.ifEmpty { page.project.name }.let { note(it) }
        title("Pull requests")
        connection()
        page.problem?.let { note(it, WARN) }
        if (link.problem == null) {
            quiet(if (page.query == null) "Search PRs" else "Search again") {
                actions.write(GITHUB_SEARCH_WORDS) { actions.searchRepoPrs(page, it) }
            }
            page.query?.let { q ->
                note("Filter: “${q.shorten(SHORT_TITLE)}”", accent)
                quiet("Clear search") { actions.searchRepoPrs(page, null) }
            }
        }
        val all = page.prs
        if (all == null) {
            if (page.problem == null && link.problem == null) note(if (page.query != null) "Searching…" else "Loading pull requests…")
            return
        }
        if (all.isEmpty()) {
            note(if (page.query != null) "No matching pull requests" else "No open pull requests")
        } else {
            page.totalCount?.takeIf { it > 0 && it >= all.size }?.let { count ->
                note(
                    when {
                        count > all.size -> "Showing ${all.size} of $count"
                        page.query != null -> "$count ${if (count == 1) "match" else "matches"}"
                        else -> "$count open"
                    },
                )
            }
            all.forEach { pr ->
                val dot = when {
                    pr.conflicting || pr.checksFailed > 0 || pr.checksStatus == "failure" -> BAD
                    pr.state == "draft" || pr.checksPending > 0 || pr.checksStatus == "pending" || pr.reviewDecision == "CHANGES_REQUESTED" -> AMBER
                    pr.state == "merged" || pr.checksStatus == "success" || pr.reviewDecision == "APPROVED" -> GOOD
                    pr.state == "closed" -> MUTED
                    else -> accent
                }
                val sub = listOfNotNull(
                    "#${pr.number}",
                    pr.stateLabel.takeIf { pr.state != "open" },
                    pr.author,
                    pr.checksLabel,
                    pr.reviewLabel,
                ).joinToString(" · ")
                row((pr.title ?: "PR #${pr.number}").plain().shorten(SHORT_TITLE), sub, dot = dot) {
                    actions.open(Page.PrPage(page.project, pr, needsDetails = true))
                }
            }
        }
        if (link.problem == null) {
            quiet("Refresh") { actions.refreshRepoPrs(page) }
        }
    }

    private fun prPage(page: Page.PrPage) {
        val pr = page.pr
        note("PR #${pr.number} · ${pr.stateLabel}")
        title((pr.title ?: page.project.name).plain().shorten(SHORT_GIST))
        connection()
        if (pr.conflicting) note("Merge conflicts — resolve in Orca", BAD)
        if (link.problem == null && !page.project.createInRepo && !page.project.id.startsWith("folder:") && (pr.branchName == null || pr.branchName == page.project.branch)) {
            val baseRef = pr.baseRef ?: "origin/main"
            row("Changed files", "Compare with ${baseRef.removePrefix("origin/")}") {
                actions.open(Page.BranchComparePage(page.project, baseRef))
            }
        }
        if (link.problem == null) {
            if (page.resolvingBase) {
                note("Resolving checkout base…", accent)
            } else {
                quiet("Checkout base") { actions.resolvePrCheckoutBase(page) }
            }
        }
        page.resolvedBase?.let { rb ->
            val baseLines = listOfNotNull(
                rb.baseBranch?.let { "Base: $it" },
                rb.compareBaseRef?.let { "Compare: $it" },
                rb.pushTarget?.let { "Push: $it" },
                "Read-only fork (maintainers can't push)".takeIf { rb.maintainerCanModify == false },
                rb.error?.let { "Error: ${it.shorten(SHORT_GIST)}" },
            )
            if (baseLines.isNotEmpty()) {
                infoCard(baseLines.joinToString("\n"), ink = if (rb.error != null || rb.maintainerCanModify == false) WARN else SOFT)
            }
        }
        if (link.problem == null && (pr.state == "open" || pr.state == "draft")) {
            val who = pr.requestedReviewers.joinToString(", ").ifEmpty { "Request reviewers" }
            row("Reviewers", who.shorten(SHORT_TITLE)) {
                actions.open(Page.PrReviewersPage(page.project, pr))
            }
        }
        if (link.problem == null && pr.state == "draft") {
            when {
                page.markingReady -> note("Marking ready…", accent)
                page.confirmingReady -> {
                    strong("Yes, mark ready") { actions.markPrReady(page) }
                    quiet("Keep draft") {
                        page.confirmingReady = false
                        actions.redraw()
                    }
                }
                else -> quiet("Mark ready for review") {
                    page.confirmingReady = true
                    actions.redraw()
                }
            }
        }
        if (link.problem == null && pr.state == "open" && !pr.conflicting && pr.canMerge) {
            when {
                page.merging -> note("Merging PR…", accent)
                page.confirmingMerge -> {
                    if (pr.checksFailed > 0 || pr.checksStatus == "failure") note("Warning: checks are failing", WARN)
                    else if (pr.checksPending > 0 || pr.checksStatus == "pending") note("Checks are still running", WARN)
                    strong("Yes, ${pr.mergeLabel.lowercase()}") { actions.mergePr(page) }
                    quiet("Cancel") {
                        page.confirmingMerge = false
                        actions.redraw()
                    }
                }
                else -> quiet(pr.mergeLabel) {
                    page.confirmingMerge = true
                    actions.redraw()
                }
            }
            if (pr.autoMergeAllowed || pr.autoMergeEnabled) {
                if (page.togglingAutoMerge) {
                    note(if (pr.autoMergeEnabled) "Turning off auto-merge…" else "Turning on auto-merge…", accent)
                } else {
                    row(
                        "Auto-merge",
                        if (pr.autoMergeEnabled) "Merges when checks pass" else "Tap to merge when checks pass",
                        picked = pr.autoMergeEnabled,
                    ) {
                        actions.setPrAutoMerge(page, !pr.autoMergeEnabled)
                    }
                }
            }
        }
        pr.reviewLabel?.let {
            note(it, when (pr.reviewDecision) {
                "APPROVED" -> GOOD
                "CHANGES_REQUESTED" -> WARN
                else -> MUTED
            })
        }
        pr.checksLabel?.let {
            val color = when {
                pr.checksFailed > 0 || pr.checksStatus == "failure" -> BAD
                pr.checksPending > 0 || pr.checksStatus == "pending" -> AMBER
                pr.checksStatus == "success" || pr.checksTotal > 0 -> GOOD
                else -> MUTED
            }
            note(it, color)
        }
        if (pr.files.isNotEmpty()) {
            heading(if (pr.files.size == 1) "1 file" else "${pr.files.size} files")
            val repoId = page.project.repoId
            val headSha = pr.headSha?.takeIf(String::isNotBlank)
            val baseSha = pr.baseSha?.takeIf(String::isNotBlank)
            val canToggleViewed = !pr.pullRequestId.isNullOrBlank()
            val prRepo = if (pr.prRepoOwner != null && pr.prRepoName != null) {
                dev.orcawatch.orca.GitHubOwnerRepo(owner = pr.prRepoOwner, repo = pr.prRepoName, host = pr.prRepoHost)
            } else {
                null
            }
            val visibleFiles = if (page.showAllFiles) pr.files else pr.files.take(6)
            visibleFiles.forEach { file ->
                val shortName = file.path.substringAfterLast('/').shorten(SHORT_TITLE)
                val meta = listOfNotNull(
                    file.status.replace('_', ' '),
                    "+${file.additions} -${file.deletions}",
                    "✓".takeIf { canToggleViewed && file.viewed },
                ).joinToString(" · ")
                val dot = if (canToggleViewed && file.viewed) GOOD else accent
                if (repoId != null && headSha != null && baseSha != null) {
                    row(shortName, meta, dot = dot) {
                        actions.open(
                            Page.PrFileDiffPage(
                                host = page.project.host,
                                repoId = repoId,
                                prNumber = pr.number,
                                file = file,
                                headSha = headSha,
                                baseSha = baseSha,
                                pullRequestId = pr.pullRequestId,
                                prRepo = prRepo,
                            ),
                        )
                    }
                } else {
                    infoRow(shortName, meta, dot = dot)
                    if (link.problem == null && canToggleViewed) {
                        if (page.togglingFilePath == file.path) {
                            note("Saving viewed…", accent)
                        } else {
                            quiet(if (file.viewed) "Viewed ✓" else "Mark viewed") {
                                actions.togglePrFileViewed(page, file)
                            }
                        }
                    }
                }
            }
            if (!page.showAllFiles && pr.files.size > 6) {
                quiet("Show all (${pr.files.size})") {
                    page.showAllFiles = true
                    actions.redraw()
                }
            } else if (page.showAllFiles && pr.files.size > 6) {
                quiet("Show fewer") {
                    page.showAllFiles = false
                    actions.redraw()
                }
            }
        }
        heading("Checks")
        page.problem?.let { note(it, WARN) }
        val checks = page.checks
        if (checks == null) {
            if (page.problem == null && link.problem == null) note("Loading checks…")
        } else {
            val open = pr.state == "open" || pr.state == "draft"
            val hasFailed = checks.any { it.isFailed } || pr.checksFailed > 0 || pr.checksStatus == "failure"
            page.rerunNote?.let { note(it, GOOD) }
            if (link.problem == null && open && hasFailed) {
                if (page.rerunning) {
                    note("Rerunning failed checks…", accent)
                } else {
                    strong("Rerun failed checks") { actions.rerunPrChecks(page) }
                }
            }
            if (checks.isEmpty()) {
                note("No CI checks reported")
            } else {
                checks.take(MAX_CHECKS).forEach { check ->
                    val dot = when {
                        check.isFailed -> BAD
                        check.isPending -> AMBER
                        check.isPassed -> GOOD
                        else -> MUTED
                    }
                    row(check.name.shorten(SHORT_TITLE), check.statusLabel, dot = dot) {
                        actions.open(Page.PrCheckPage(page.project, check))
                    }
                }
            }
        }
        heading("Comments")
        page.postedNote?.let { note(it, GOOD) }
        page.commentsError?.let { note(it, WARN) }
        page.draft?.let { draft ->
            text("“$draft”", 15f)
            if (page.posting) {
                note("Posting…", accent)
            } else if (link.problem == null) {
                strong("Post comment") { actions.commentOnPr(page, draft) }
            }
        }
        if (link.problem == null && !page.posting) {
            say(if (page.draft == null) "Speak comment" else "Say again", presets = PR_WORDS) {
                page.draft = it
                page.postedNote = null
                page.commentsError = null
            }
        }
        val comments = page.comments
        if (comments == null) {
            if (page.commentsError == null && link.problem == null) note("Loading comments…")
        } else if (comments.isEmpty()) {
            note("No comments yet")
        } else {
            comments.takeLast(MAX_PR_COMMENTS).reversed().forEachIndexed { idx, comment ->
                val plain = comment.body.plain()
                val key = "pr:${page.project.id}:${pr.number}:${if (comment.id > 0L) comment.id else idx}"
                val long = plain.length > SHORT_LINE
                val shown = if (long && key !in unfolded) plain.shorten(SHORT_LINE) else plain.shorten(MAX_LINE)
                note(comment.header)
                card(
                    shown,
                    CARD,
                    Gravity.START,
                    if (comment.resolved) MUTED else Color.WHITE,
                    onTap = if (long) {
                        {
                            if (unfolded.remove(key) == null) unfolded[key] = true
                            actions.redraw()
                        }
                    } else null,
                )
                val tid = comment.threadId
                if (link.problem == null && tid != null) {
                    if (comment.id > 0L) {
                        if (page.replyingCommentId == comment.id) {
                            note("Posting reply…", accent)
                        } else {
                            quiet("Reply") {
                                actions.write(PR_REPLY_WORDS) { actions.replyToPrReviewThread(page, comment, it) }
                            }
                        }
                    }
                    if (page.resolvingThread == tid) {
                        note(if (comment.resolved) "Reopening…" else "Resolving…", accent)
                    } else {
                        quiet(if (comment.resolved) "Reopen thread" else "Resolve thread") {
                            actions.resolvePrThread(page, tid, !comment.resolved)
                        }
                    }
                }
            }
        }
        if (link.problem == null && pr.state != "merged") {
            heading("PR state")
            if (page.renamingTitle) {
                note("Updating title…", accent)
            } else {
                quiet("Edit title") {
                    actions.write(PR_TITLE_WORDS) { actions.updatePrTitle(page, it) }
                }
            }
            if (page.updatingPrBody) {
                note("Updating PR details…", accent)
            } else {
                quiet("Edit PR") { actions.editGitHubPrDetails(page) }
            }
            if (pr.state == "open") {
                when {
                    page.markingDraft -> note("Converting to draft…", accent)
                    page.confirmingDraft -> {
                        strong("Yes, convert to draft") { actions.markPrDraft(page) }
                        quiet("Cancel") {
                            page.confirmingDraft = false
                            actions.redraw()
                        }
                    }
                    else -> quiet("Convert to draft") {
                        page.confirmingDraft = true
                        page.confirmingPrState = null
                        actions.redraw()
                    }
                }
            }
            val nextState = if (pr.state == "closed") "open" else "closed"
            when {
                page.updatingPrState -> note(if (nextState == "closed") "Closing PR…" else "Reopening PR…", accent)
                page.confirmingPrState == nextState -> {
                    strong(if (nextState == "closed") "Yes, close PR" else "Yes, reopen PR") {
                        actions.setPrState(page, nextState)
                    }
                    quiet("Cancel") {
                        page.confirmingPrState = null
                        actions.redraw()
                    }
                }
                else -> quiet(if (nextState == "closed") "Close PR" else "Reopen PR", if (nextState == "closed") WARN else SOFT) {
                    page.confirmingPrState = nextState
                    page.confirmingDraft = false
                    actions.redraw()
                }
            }
        }
    }

    private fun prReviewersPage(page: Page.PrReviewersPage) {
        note("PR #${page.pr.number}")
        title("Reviewers")
        connection()
        page.problem?.let { note(it, WARN) }
        val users = page.users
        if (users == null) {
            if (page.problem == null && link.problem == null) note("Loading collaborators…")
            return
        }
        val author = page.pr.author
        val requested = page.pr.requestedReviewers.map { it.lowercase() }.toSet()
        val candidates = users.filterNot { author != null && it.login.equals(author, ignoreCase = true) }
        if (candidates.isEmpty()) {
            note("No collaborators found")
            return
        }
        candidates.take(MAX_REVIEWERS).forEach { user ->
            val isRequested = user.login.lowercase() in requested
            val saving = page.updatingLogin?.equals(user.login, ignoreCase = true) == true
            val sub = when {
                saving -> "Saving…"
                isRequested -> "Requested · tap to remove"
                user.name != null -> user.name
                else -> "Tap to request"
            }
            row(user.login.shorten(SHORT_TITLE), sub.shorten(SHORT_TITLE), picked = isRequested) {
                if (link.problem == null && page.updatingLogin == null) {
                    actions.togglePrReviewer(page, user.login, request = !isRequested)
                }
            }
        }
    }

    private fun prCheckPage(page: Page.PrCheckPage) {
        val check = page.check
        val statusColor = when {
            check.isFailed -> BAD
            check.isPending -> AMBER
            check.isPassed -> GOOD
            else -> MUTED
        }
        note(check.statusLabel, statusColor)
        title(check.name.shorten(SHORT_TITLE))
        connection()
        val details = page.details
        page.problem?.let {
            if (details != null) note(it, WARN) else return note(it, WARN)
        }
        if (details == null) return note(if (link.problem == null) "Loading details…" else "")
        details.title?.takeIf { !it.equals(check.name, ignoreCase = true) }?.let { text(it.plain().shorten(SHORT_GIST), 14f, bold = true) }
        details.summary?.let { text(it.plain().shorten(SHORT_BACKGROUND), 13f, SOFT) }
        section("Failed steps", details.failingSteps) { step ->
            infoRow(step.shorten(SHORT_TITLE), "Failed", BAD)
        }
        section("Annotations", details.annotations) { ann ->
            card(ann.plain().shorten(SHORT_LINE), CARD, Gravity.START, WARN)
        }
        details.logTail?.let { tail ->
            heading("Log tail")
            val log = TextView(context).apply {
                text = tail
                textSize = 10.5f
                typeface = Typeface.MONOSPACE
                setTextColor(SOFT)
                setLineSpacing(0f, 1.15f)
                background = GradientDrawable().apply {
                    cornerRadius = 14 * density
                    setColor(CARD)
                }
                val inset = (10 * density).toInt()
                setPadding(inset, inset, inset, inset)
            }
            add(log, 6)
        }
        if (details.title == null && details.summary == null && details.failingSteps.isEmpty() && details.annotations.isEmpty() && details.logTail == null) {
            note("No extra details reported. View full run in Orca.")
        }
    }

    private fun commitsPage(page: Page.CommitsPage) {
        page.project.detail?.let { note(it) }
        title("Recent commits")
        connection()
        val all = page.commits
        page.problem?.let {
            if (all != null) note(it, WARN) else return note(it, WARN)
        }
        if (all == null) return note(if (link.problem == null) "Loading commits…" else "")
        if (all.isEmpty()) return note("No commits yet")
        val now = System.currentTimeMillis()
        all.forEach { commit ->
            val age = if (commit.timestamp > 0) {
                DateUtils.getRelativeTimeSpanString(commit.timestamp, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
            } else {
                null
            }
            val stats = listOfNotNull(
                commit.added?.takeIf { it > 0 }?.let { "+$it" },
                commit.removed?.takeIf { it > 0 }?.let { "−$it" },
            ).joinToString(" ").ifEmpty { null }
            val meta = listOfNotNull(commit.shortId, commit.author, age, stats).joinToString(" · ")
            if (commit.oid != null) {
                row(commit.subject.shorten(SHORT_GIST), meta) {
                    actions.open(Page.CommitPage(page.project, commit))
                }
            } else {
                infoRow(commit.subject.shorten(SHORT_GIST), meta, dot = null)
            }
        }
    }

    private fun commitPage(page: Page.CommitPage) {
        val commit = page.commit
        val age = if (commit.timestamp > 0) {
            DateUtils.getRelativeTimeSpanString(commit.timestamp, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        } else {
            null
        }
        note(listOfNotNull(commit.shortId, commit.author, age).joinToString(" · "))
        title(commit.subject.shorten(SHORT_GIST))
        connection()
        commit.body?.let { text(it.shorten(MAX_LINE), 13f, SOFT) }
        page.remoteUrl?.trim()?.ifEmpty { null }?.let { url ->
            infoRow("Remote link", shortenRemoteUrl(url))
        }
        val compare = page.compare
        page.problem?.let {
            if (compare != null) note(it, WARN) else return note(it, WARN)
        }
        if (compare == null) return note(if (link.problem == null) "Loading files…" else "")
        if (compare.files.isEmpty()) return note("No changed files")
        heading(if (compare.totalFiles == 1) "1 changed file" else "${compare.totalFiles} changed files")
        compare.files.forEach { file ->
            val stats = listOfNotNull(
                file.added?.takeIf { it > 0 }?.let { "+$it" },
                file.removed?.takeIf { it > 0 }?.let { "−$it" },
            ).joinToString(" ").ifEmpty { null }
            val sub = listOfNotNull(file.tag, stats, file.path.takeIf { it != file.name }?.shorten(SHORT_TITLE)).joinToString(" · ")
            val dot = when (file.tag) {
                "A", "C" -> GOOD
                "D" -> BAD
                else -> accent
            }
            row(file.name.shorten(SHORT_TITLE), sub, dot = dot) {
                actions.open(Page.DiffPage(page.project, file.toChangedFile(), commitOid = compare.commitOid, parentOid = compare.parentOid, oldPath = file.oldPath))
            }
        }
        if (compare.totalFiles > compare.files.size) note("Showing first ${compare.files.size} files")
    }

    private fun branchesPage(page: Page.BranchesPage) {
        page.project.detail?.let { note(it) }
        title("Branches")
        connection()
        page.problem?.let { note(it, WARN) }
        if (link.problem == null) {
            if (page.searchingRefs) {
                note("Searching refs…", accent)
            } else {
                quiet("Search refs") { actions.searchRepoRefs(page) }
            }
        }
        page.refSearchResults?.let { res ->
            heading(if (res.refs.isEmpty()) "No matching refs" else "Matching refs")
            val localSet = page.branches?.branches.orEmpty().toSet()
            val busySet = page.branches?.busyElsewhere.orEmpty()
            res.refs.take(20).forEach { ref ->
                if (ref in localSet && ref !in busySet && ref != page.branches?.current) {
                    row(ref.shorten(SHORT_TITLE), "Tap to checkout") {
                        actions.checkoutBranch(page, ref)
                    }
                } else {
                    infoRow(ref.shorten(SHORT_TITLE), "Current".takeIf { ref == page.branches?.current })
                }
            }
            if (res.truncated || res.refs.size > 20) note("More refs in Orca", MUTED)
        }
        if (page.switchingTo != null) return note("Switching to ${page.switchingTo}…", accent)
        val local = page.branches ?: return note(if (link.problem == null) "Loading branches…" else "")
        if (local.branches.isEmpty()) return note("No local branches")
        local.branches.forEach { branch ->
            val current = branch == local.current
            val busy = branch in local.busyElsewhere
            if (busy) {
                infoRow(branch.shorten(SHORT_TITLE), "In another workspace")
            } else {
                row(branch.shorten(SHORT_TITLE), "Current".takeIf { current }, picked = current) {
                    if (!current) actions.checkoutBranch(page, branch)
                }
            }
        }
    }

    private fun branchComparePage(page: Page.BranchComparePage) {
        val baseLabel = (page.compare?.baseRef ?: page.baseRef).removePrefix("origin/")
        val counts = page.compare?.let { cmp ->
            listOfNotNull(
                cmp.commitsAhead?.takeIf { it > 0 }?.let { "↑$it" },
                cmp.commitsBehind?.takeIf { it > 0 }?.let { "↓$it" },
            ).joinToString(" ").ifEmpty { null }
        }
        note(listOfNotNull("vs $baseLabel", counts).joinToString(" · "))
        title("Branch changes")
        connection()
        val compare = page.compare
        page.problem?.let {
            if (compare != null) note(it, WARN) else return note(it, WARN)
        }
        if (compare == null) return note(if (link.problem == null) "Comparing branch…" else "")
        if (compare.files.isEmpty()) return note("No changes vs $baseLabel")
        heading(if (compare.totalFiles == 1) "1 changed file" else "${compare.totalFiles} changed files")
        compare.files.forEach { file ->
            val stats = listOfNotNull(
                file.added?.takeIf { it > 0 }?.let { "+$it" },
                file.removed?.takeIf { it > 0 }?.let { "−$it" },
            ).joinToString(" ").ifEmpty { null }
            val sub = listOfNotNull(file.tag, stats, file.path.takeIf { it != file.name }?.shorten(SHORT_TITLE)).joinToString(" · ")
            val dot = when (file.tag) {
                "A", "C" -> GOOD
                "D" -> BAD
                else -> accent
            }
            row(file.name.shorten(SHORT_TITLE), sub, dot = dot) {
                actions.open(Page.DiffPage(page.project, file.toChangedFile(), oldPath = file.oldPath, branchCompare = compare))
            }
        }
        if (compare.totalFiles > compare.files.size) note("Showing first ${compare.files.size} files")
    }

    private fun filesPage(page: Page.FilesPage) {
        val dir = page.relativePath.trim('/')
        val canMutateExplorer = FILES_EXPLORER_MUTATIONS_CAP in liveCapabilities(page.project.host)
        note(if (dir.isEmpty()) page.project.name.shorten(SHORT_TITLE) else dir.shorten(SHORT_TITLE))
        title(if (dir.isEmpty()) "Files" else dir.substringAfterLast('/').shorten(SHORT_TITLE))
        connection()
        if (dir.isEmpty() && link.problem == null) {
            row(
                "Flat list",
                when {
                    page.loadingFlat -> "Loading all files…"
                    page.flatMode -> "Showing all files"
                    else -> "Browse folder by folder"
                },
                picked = page.flatMode,
                dimmed = page.loadingFlat,
            ) {
                if (!page.loadingFlat) actions.toggleFlatFilesMode(page)
            }
            quiet("Find file") { actions.open(Page.SearchFilesPage(page.project)) }
            quiet("Search code") { actions.open(Page.SearchCodePage(page.project)) }
            if (page.loadingServerDir) {
                note("Loading host folder…", accent)
            } else {
                quiet("Browse host") { actions.browseServerDirectory(page, "/") }
            }
        }
        if (link.problem == null) {
            if (page.mutatingFile) {
                note("Updating files…", accent)
            } else if (canMutateExplorer) {
                pillPair(
                    firstLabel = "New folder",
                    firstActive = false,
                    onFirst = { actions.createWorkspaceEntry(page, true) },
                    secondLabel = "New file",
                    secondActive = false,
                    onSecond = { actions.createWorkspaceEntry(page, false) },
                )
            } else {
                quiet("New file") { actions.createWorkspaceEntry(page, false) }
            }
        }
        val hasLoadedContent = page.serverDirListing != null || page.flatFiles != null || page.entries != null
        page.problem?.let {
            if (hasLoadedContent) note(it, WARN) else return note(it, WARN)
        }
        if (dir.isEmpty()) {
            page.serverDirListing?.let { listing ->
                heading("Host folder")
                val header = listOfNotNull(
                    listing.resolvedPath.shorten(SHORT_GIST),
                    "git repo".takeIf { listing.isGitRepo },
                ).joinToString(" · ")
                note(header, MUTED)
                val sep = if (listing.pathFlavor == "windows") '\\' else '/'
                val trimmedPath = listing.resolvedPath.trimEnd('/', '\\')
                val atRoot = trimmedPath.isEmpty() ||
                    (listing.pathFlavor == "windows" && WINDOWS_DRIVE_ROOT_REGEX.matches(trimmedPath))
                val rawUp = trimmedPath.substringBeforeLast(sep, "")
                val upPath = when {
                    listing.pathFlavor == "windows" && WINDOWS_DRIVE_ROOT_REGEX.matches(rawUp) -> "$rawUp\\"
                    rawUp.isEmpty() -> if (listing.pathFlavor == "windows") "\\" else "/"
                    else -> rawUp
                }
                pillPair(
                    firstLabel = "Up",
                    firstActive = false,
                    firstEnabled = link.problem == null && !page.loadingServerDir && !atRoot,
                    onFirst = { actions.browseServerDirectory(page, upPath) },
                    secondLabel = "Close",
                    secondActive = false,
                    onSecond = {
                        page.serverDirListing = null
                        actions.redraw()
                    },
                )
                if (listing.entries.isEmpty()) {
                    note("Empty folder", MUTED)
                } else {
                    listing.entries.take(20).forEach { srv ->
                        val label = if (srv.isDirectory) "${srv.name.shorten(SHORT_TITLE)}/" else srv.name.shorten(SHORT_TITLE)
                        val sub = listOfNotNull(
                            "Folder".takeIf { srv.isDirectory },
                            "git".takeIf { srv.isGitRepo },
                        ).joinToString(" · ").ifEmpty { null }
                        if (srv.isDirectory && link.problem == null && !page.loadingServerDir) {
                            val nextPath = listing.resolvedPath.trimEnd('/', '\\') + sep + srv.name
                            row(label, sub, dot = accent.takeIf { srv.isGitRepo }) {
                                actions.browseServerDirectory(page, nextPath)
                            }
                        } else {
                            infoRow(label, sub, dot = accent.takeIf { srv.isGitRepo })
                        }
                    }
                    if (listing.entries.size > 20) note("+${listing.entries.size - 20} more entries", MUTED)
                }
            }
        }
        if (dir.isEmpty() && page.flatMode) {
            val flat = page.flatFiles
            when {
                page.loadingFlat && flat == null -> note("Loading flat list…", accent)
                flat == null -> note("No file list loaded")
                flat.files.isEmpty() -> note("No files found")
                else -> {
                    heading(if (flat.totalCount == 1) "1 file" else "${flat.totalCount} files")
                    flat.files.take(60).forEach { entry ->
                        val parent = entry.relativePath.substringBeforeLast('/', "").ifEmpty { null }
                        val sub = listOfNotNull(
                            parent?.shorten(SHORT_TITLE),
                            entry.kind.takeIf { it != "text" },
                        ).joinToString(" · ").ifEmpty { null }
                        row(entry.basename.shorten(SHORT_TITLE), sub) {
                            actions.open(Page.FilePreviewPage(page.project, entry.relativePath))
                        }
                    }
                    if (flat.truncated || flat.files.size > 60) note("More files in Orca", MUTED)
                }
            }
            return
        }
        val entries = page.entries ?: return note(if (link.problem == null) "Loading files…" else "")
        if (entries.isEmpty()) return note("Empty folder")
        entries.forEach { entry ->
            val child = if (dir.isEmpty()) entry.name else "$dir/${entry.name}"
            val ignored = child in page.ignoredPaths || "$child/" in page.ignoredPaths
            val displayName = if (entry.isDirectory) "${entry.name.shorten(SHORT_TITLE)}/" else entry.name.shorten(SHORT_TITLE)
            val sub = when {
                entry.isDirectory && ignored -> "Folder · ignored"
                entry.isDirectory -> "Folder"
                ignored -> "ignored"
                else -> null
            }
            val dot = if (entry.isDirectory) (if (ignored) MUTED else accent) else null
            val openEntry: () -> Unit = {
                if (entry.isDirectory) {
                    actions.open(Page.FilesPage(page.project, child))
                } else {
                    actions.open(Page.FilePreviewPage(page.project, child))
                }
            }
            if (canMutateExplorer && link.problem == null && !page.mutatingFile) {
                val isSelected = page.selectedActionPath == child
                labels += displayName
                val words = SpannableStringBuilder(displayName)
                if (sub != null) {
                    words.append("\n").append(sub)
                    words.setSpan(RelativeSizeSpan(0.84f), displayName.length, words.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    words.setSpan(ForegroundColorSpan(MUTED), displayName.length, words.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                val entryRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val mainCard = label(words, 14f, if (ignored) MUTED else Color.WHITE).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    minimumHeight = (TAP_HEIGHT * density).toInt()
                    val inset = (13 * density).toInt()
                    setPadding(inset, inset * 2 / 3, inset, inset * 2 / 3)
                    background = pressable(if (ignored) CARD_DIM else CARD, 20 * density)
                    if (dot != null) {
                        compoundDrawablePadding = (9 * density).toInt()
                        setCompoundDrawablesRelative(Mark(dot, true, density, small = true), null, null, null)
                    }
                    asButtonRole()
                    setOnClickListener { settled(openEntry) }
                }
                val toggleLabel = if (isSelected) "×" else "⋯"
                labels += toggleLabel
                val toggleBtn = label(toggleLabel, 14f, if (isSelected) DARK else Color.WHITE, bold = true).apply {
                    minimumHeight = (TAP_HEIGHT * density).toInt()
                    minimumWidth = (TAP_HEIGHT * density).toInt()
                    background = pressable(if (isSelected) accent else CARD, 20 * density)
                    contentDescription = if (isSelected) "Hide actions for ${entry.name}" else "Actions for ${entry.name}"
                    asButtonRole()
                    setOnClickListener {
                        settled {
                            page.selectedActionPath = if (isSelected) null else child
                            actions.redraw()
                        }
                    }
                }
                val gapPx = (5 * density).toInt()
                entryRow.addView(
                    mainCard,
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = gapPx },
                )
                entryRow.addView(toggleBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                add(entryRow, 6)
                if (isSelected) {
                    pillPair(
                        firstLabel = "Rename",
                        firstActive = false,
                        onFirst = { actions.renameWorkspaceEntry(page, child) },
                        secondLabel = "Duplicate",
                        secondActive = false,
                        onSecond = { actions.copyWorkspaceEntry(page, child) },
                    )
                }
            } else {
                row(displayName, sub, dot = dot, dimmed = ignored, onTap = openEntry)
            }
        }
        if (page.hasMore) note("More files in Orca")
    }

    private fun filePreviewPage(page: Page.FilePreviewPage) {
        val cleanPath = page.relativePath.trim('/')
        val name = cleanPath.substringAfterLast('/')
        val parent = cleanPath.substringBeforeLast('/', "").ifEmpty { page.project.name }
        note(parent.shorten(SHORT_TITLE))
        title(name.shorten(SHORT_TITLE))
        page.stat?.let { st ->
            val statLine = listOfNotNull(st.formattedSize, st.modeOctal).joinToString(" · ")
            if (statLine.isNotEmpty()) note(statLine, MUTED)
        }
        connection()
        page.hostOpenNote?.let { note(it, GOOD) }
        page.writeNotice?.let { note(it, GOOD) }
        if (page.loadingDocLink) note("Opening link…", accent)
        fun renderArtifactButton() {
            if (page.artifactGrantId != null) {
                when {
                    page.loadingArtifact -> note("Loading artifact…", accent)
                    link.problem == null -> quiet("Load artifact") { actions.loadTerminalArtifact(page) }
                }
            }
        }
        val hasLoadedContent = page.preview != null || page.rawRead != null
        page.problem?.let {
            note(it, WARN)
            if (!hasLoadedContent) {
                renderArtifactButton()
                return
            }
        }
        if (link.problem == null && !page.project.createInRepo) {
            if (page.openingOnHost) {
                note("Opening on Mac…", accent)
            } else {
                pillPair(
                    firstLabel = "Open on Mac",
                    firstActive = false,
                    onFirst = { actions.openFileOnHost(page) },
                    secondLabel = "Open in tab",
                    secondActive = false,
                    onSecond = { actions.openFileInSessionTab(page) },
                )
            }
        }
        renderArtifactButton()
        page.artifactStat?.let { art ->
            val artLine = listOfNotNull(
                "Artifact",
                dev.orcawatch.orca.HostMemorySnapshot.formatBytes(art.size),
                if (art.isDirectory) "Folder" else "File",
            ).joinToString(" · ")
            note(artLine, MUTED)
        }
        val preview = page.preview
        if (preview == null && page.rawRead == null) return note(if (link.problem == null) "Loading file…" else "")
        if (preview?.imageBase64 != null) {
            return when (val shot = page.cachedShot) {
                is Shot.Here -> if (!shot.bitmap.isRecycled) strong("View image") { actions.open(Page.PicturePage(name, shot.bitmap)) } else note("Image unavailable", WARN)
                is Shot.Lost -> note(shot.why, WARN)
                else -> note("Loading image…")
            }
        }
        if (preview?.isBinary == true && page.rawRead == null) return note("Binary file. View in Orca.")
        val baseContent = page.rawRead?.content ?: page.preview?.text.orEmpty()
        val fullContent = if (page.extraChunkText.isNotEmpty()) baseContent + page.extraChunkText else baseContent
        val startLine = preview?.startLine ?: 1
        val isTruncated = preview?.truncated == true || page.rawRead?.truncated == true
        val editableContent = page.rawRead?.content ?: page.preview?.text
        val editableByteLength = editableByteLength(page.rawRead?.byteLength, page.stat?.size)
        val canEdit = link.problem == null &&
            !page.project.createInRepo &&
            canEditFileInWatch(
                hasCap = FILES_WRITE_IF_UNCHANGED_CAP in liveCapabilities(page.project.host),
                isBinary = preview?.isBinary == true,
                truncated = isTruncated,
                artifactGrantId = page.artifactGrantId,
                byteLength = editableByteLength,
                content = editableContent,
            )
        if (canEdit) {
            if (page.savingEdit) note("Saving edit…", accent)
            else quiet("Edit") { actions.editFileIfUnchangedAction(page) }
        }
        if (fullContent.isEmpty()) return note("Empty file")
        val focus = page.focusLine
        val display: CharSequence = if (focus != null) {
            val sb = SpannableStringBuilder()
            fullContent.split('\n').forEachIndexed { idx, line ->
                if (idx > 0) sb.append('\n')
                val lineNum = startLine + idx
                val start = sb.length
                sb.append(lineNum.toString()).append("  ").append(line)
                if (lineNum == focus) {
                    sb.setSpan(ForegroundColorSpan(accent), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            sb
        } else {
            fullContent
        }
        val code = TextView(context).apply {
            text = display
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(SOFT)
            setLineSpacing(0f, 1.15f)
            background = GradientDrawable().apply {
                cornerRadius = 14 * density
                setColor(CARD)
            }
            val inset = (10 * density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        add(code, 8)
        if (link.problem == null && page.chunkingAllowed && !page.chunkEof && (isTruncated || page.chunkOffset > 0)) {
            if (page.loadingChunk) {
                note("Loading next chunk…", accent)
            } else {
                quiet("Load next chunk") { actions.loadNextFileChunk(page) }
            }
        }
        if (isTruncated) note(if (startLine > 1) "Showing lines from $startLine" else "Showing start of file")
        val docLinks = if (link.problem == null && FILES_READ_DOC_PREVIEW_CAP in liveCapabilities(page.project.host) && cleanPath.lowercase(Locale.ROOT).endsWith(".md")) {
            extractRelativeMarkdownLinks(fullContent, cleanPath)
        } else {
            emptyList()
        }
        if (docLinks.isNotEmpty()) {
            heading("Doc links")
            docLinks.forEach { (lbl, target) ->
                row(lbl.shorten(SHORT_TITLE), target.shorten(SHORT_GIST)) {
                    actions.openFileDocLink(page, target)
                }
            }
        }
    }

    private fun searchFilesPage(page: Page.SearchFilesPage) {
        note(page.project.name.shorten(SHORT_TITLE))
        title("Find file")
        connection()
        page.problem?.let { note(it, WARN) }
        if (link.problem == null && !page.searching) {
            say(if (page.query == null) "Speak filename" else "Search again", presets = FILE_SEARCH_WORDS) {
                actions.searchFiles(page, it)
            }
        }
        val query = page.query ?: return
        if (page.searching) return note("Searching “${query.shorten(SHORT_TITLE)}”…", accent)
        val matches = page.matches ?: return
        if (matches.isEmpty()) return note("No files match “${query.shorten(SHORT_TITLE)}”")
        heading(if (matches.size == 1) "1 file" else "${matches.size} files")
        matches.forEach { file ->
            val sub = listOfNotNull(
                file.parent?.shorten(SHORT_TITLE),
                "Binary".takeIf { file.isBinary },
            ).joinToString(" · ").ifEmpty { null }
            row(file.basename.shorten(SHORT_TITLE), sub) {
                actions.open(Page.FilePreviewPage(page.project, file.relativePath))
            }
        }
        if (page.truncated) note("More matches in Orca")
    }

    private fun searchCodePage(page: Page.SearchCodePage) {
        note(page.project.name.shorten(SHORT_TITLE))
        title("Search code")
        connection()
        page.problem?.let { note(it, WARN) }
        if (link.problem == null && !page.searching) {
            say(if (page.query == null) "Speak to search" else "Search again", presets = CODE_SEARCH_WORDS) {
                actions.searchCode(page, it)
            }
        }
        val query = page.query ?: return
        if (page.searching) return note("Searching “${query.shorten(SHORT_TITLE)}”…", accent)
        val matches = page.matches ?: return
        if (matches.isEmpty()) return note("No matches for “${query.shorten(SHORT_TITLE)}”")
        heading(if (matches.size == 1) "1 match" else "${matches.size} matches")
        matches.forEach { hit ->
            row("${hit.basename.shorten(SHORT_TITLE)}:${hit.line}", hit.preview.shorten(SHORT_TITLE).ifEmpty { hit.relativePath.shorten(SHORT_TITLE) }) {
                actions.open(Page.FilePreviewPage(page.project, hit.relativePath, focusLine = hit.line))
            }
        }
        if (page.truncated) note("More matches in Orca")
    }

    private fun diffPage(page: Page.DiffPage) {
        val scopeTag = page.commitOid?.take(7)?.let { "Commit $it" }
            ?: page.branchCompare?.baseRef?.removePrefix("origin/")?.let { "vs $it" }
            ?: page.memberRootPath?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
        val pathNote = page.file.path.takeIf { it != page.file.name }?.shorten(SHORT_TITLE)
        listOfNotNull(scopeTag, pathNote).joinToString(" · ").ifEmpty { null }?.let { note(it) }
        title(page.file.name.shorten(SHORT_TITLE))
        connection()
        page.stagedNote?.let { note(it, GOOD) }
        val lines = page.lines
        page.problem?.let {
            if (lines != null) note(it, WARN) else return note(it, WARN)
        }
        if (lines == null) return note(if (link.problem == null) "Loading diff…" else "")
        page.note?.let { note(it) }
        if (lines.isNotEmpty()) {
            val body = SpannableStringBuilder()
            lines.forEachIndexed { idx, line ->
                if (idx > 0) body.append('\n')
                val start = body.length
                body.append(line.kind).append(' ').append(line.text.take(90))
                val color = when (line.kind) {
                    '+' -> GOOD
                    '-' -> BAD
                    else -> MUTED
                }
                body.setSpan(ForegroundColorSpan(color), start, body.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val code = TextView(context).apply {
                text = body
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setLineSpacing(0f, 1.15f)
                background = GradientDrawable().apply {
                    cornerRadius = 14 * density
                    setColor(CARD)
                }
                val inset = (10 * density).toInt()
                setPadding(inset, inset, inset, inset)
            }
            add(code, 8)
        }
        if (link.problem == null && !page.isReadOnly) {
            when {
                page.staging -> note(if (page.file.staged) "Unstaging…" else "Staging…", accent)
                page.discarding -> note("Discarding…", accent)
                page.confirmingDiscard -> {
                    strong("Yes, discard") { actions.discardFile(page) }
                    quiet("Keep changes") {
                        page.confirmingDiscard = false
                        actions.redraw()
                    }
                }
                page.file.staged -> quiet("Unstage file") { actions.setFileStaged(page, staged = false) }
                else -> {
                    strong("Stage file") { actions.setFileStaged(page, staged = true) }
                    quiet("Discard changes", BAD) {
                        page.confirmingDiscard = true
                        actions.redraw()
                    }
                }
            }
        } else if (page.memberRootPath != null) {
            note("Read-only preview")
        }
    }

    private fun away(page: Page.Away) {
        title("Away from home")
        connection()
        val on = link.reachesFromAway
        text(
            if (on) "When home is out of reach, the watch goes through Orca's relay on the internet. Orca encrypts everything, so the relay can't read it."
            else "Lets this watch reach your computer from anywhere, through Orca's relay on the internet. Orca encrypts everything, so the relay can't read it. Your computer must be awake and signed in to Orca.",
            13f,
        )
        if (link.isAway) note("In use now", GOOD)
        page.problem?.let { note(it, WARN) }
        when {
            page.sending -> note("Asking Orca…")
            on -> quiet("Turn off") { actions.away(page, false) }
            else -> strong("Turn on") { actions.away(page, true) }
        }
    }

    private fun connectionPage(page: Page.Connection) {
        title("Connection")
        when {
            link.problem != null -> note(link.problem!!, WARN)
            link.searching -> note(SEARCHING)
            link.connecting -> note("Connecting…")
            link.isAway -> note("Connected via Orca relay", GOOD)
            else -> note("Connected on home Wi-Fi", GOOD)
        }
        link.homeAddress?.let { note("Computer: $it") }
        if (link.lastSyncedAt > 0) {
            note("Updated ${DateUtils.getRelativeTimeSpanString(link.lastSyncedAt, System.currentTimeMillis(), DateUtils.SECOND_IN_MILLIS)}")
        }
        link.directory?.problems?.forEach { note(it, WARN) }
        strong("Reconnect") { actions.reconnect() }
        row("Away from home", if (link.reachesFromAway) "On" else "Off") { actions.open(Page.Away()) }
        if (link.problem == null && link.directory != null) {
            val primaryHost = link.directory?.connectedHosts?.firstOrNull { it.id == null } ?: dev.orcawatch.orca.Host(null, "")
            heading("Orca")
            row("MCP servers", "Servers & status") { actions.open(Page.McpServersPage(primaryHost)) }
            row("Browser", "Tabs, URL & viewport") { actions.open(Page.BrowserPage(primaryHost)) }
            row("Host health", "RAM, load and stats") { actions.open(Page.HostHealthPage()) }
            row("Usage & accounts", "Active logins and limits") { actions.open(Page.AccountsPage()) }
            row("Orca updates", "Version and restart impact") { actions.open(Page.UpdatesPage()) }
            row("Paired servers", "Access policy for remote asks") {
                actions.open(Page.PairedServersPage(primaryHost))
            }
            row("SSH targets", "Remote hosts and status") {
                actions.open(Page.SshTargetsPage(primaryHost))
            }
            if (page.artifactsAvailable == true) {
                row("Shared artifacts", "Published HTML & Markdown") { actions.open(Page.ArtifactsPage()) }
            }
        }
        if (link.problem == null) {
            val epCount = page.directEndpoints.size
            val epSummary = when {
                page.loadingDirectEndpoints -> "Checking…"
                !page.directEndpointsChecked -> "Not checked yet"
                epCount == 0 -> "No direct LAN endpoints"
                else -> page.directEndpoints.take(2).joinToString(", ") { redactUrlForDisplay(it) }.let { shown ->
                    if (epCount > 2) "$shown (+${epCount - 2})" else shown
                }.shorten(SHORT_GIST)
            }
            heading("Direct LAN")
            infoCard(epSummary, ink = if (page.directEndpointsChecked && epCount == 0) MUTED else SOFT)
            if (!page.loadingDirectEndpoints) {
                quiet("Check LAN") { actions.refreshDirectEndpoints(page) }
            }
        }
    }

    private fun hostHealthPage(page: Page.HostHealthPage) {
        note("This computer")
        title("Host health")
        connection()
        page.problem?.let { note(it, WARN) }
        val primaryHost = link.directory?.host(null) ?: dev.orcawatch.orca.Host(null, "")
        val staleCount = page.staleMcp?.count ?: 0
        val mcpSub = if (staleCount > 0) {
            "$staleCount stale session${if (staleCount == 1) "" else "s"}"
        } else {
            "Servers & status"
        }
        row("MCP servers", mcpSub, dot = AMBER.takeIf { staleCount > 0 }) {
            actions.open(Page.McpServersPage(primaryHost))
        }
        page.speechModels?.let { sm ->
            heading("Dictation")
            val installedCount = sm.models.count { it.installed }
            val isEnabled = sm.enabled ?: sm.ready
            val lines = buildList {
                add(
                    when {
                        !isEnabled && sm.ready -> "Status: Off (model ready)"
                        isEnabled && sm.ready -> "Status: Ready"
                        else -> "Status: Not ready"
                    },
                )
                if (sm.models.isNotEmpty()) {
                    add("$installedCount/${sm.models.size} models installed")
                    sm.models.take(4).forEach { m ->
                        val size = m.sizeLabel?.let { " ($it)" }.orEmpty()
                        val mark = if (m.installed) "✓" else "○"
                        add("$mark ${m.name}$size")
                    }
                }
            }
            infoCard(lines.joinToString("\n"), ink = if (isEnabled && sm.ready) SOFT else if (sm.ready) MUTED else WARN)
            if (link.problem == null) {
                if (page.updatingSpeechSetup) {
                    note("Updating dictation…", accent)
                } else {
                    row(
                        "Enabled",
                        if (isEnabled) "Tap to turn off" else "Tap to enable dictation",
                        picked = isEnabled,
                    ) {
                        actions.updateSpeechDictationAction(page, enabled = !isEnabled, modelId = null, dictationMode = null)
                    }
                    pillPair(
                        firstLabel = "Toggle",
                        firstActive = sm.dictationMode == "toggle",
                        onFirst = { actions.updateSpeechDictationAction(page, enabled = null, modelId = null, dictationMode = "toggle") },
                        secondLabel = "Hold",
                        secondActive = sm.dictationMode == "hold",
                        onSecond = { actions.updateSpeechDictationAction(page, enabled = null, modelId = null, dictationMode = "hold") },
                    )
                    val installedModels = sm.models.filter { it.installed }
                    if (installedModels.isNotEmpty()) {
                        installedModels.take(4).forEach { m ->
                            val isSelected = m.id == sm.selectedModelId
                            val sub = when {
                                isSelected -> m.sizeLabel?.let { "Selected · $it" } ?: "Selected"
                                else -> m.sizeLabel?.let { "Use · $it" } ?: "Use model"
                            }
                            row(m.name.shorten(SHORT_TITLE), sub, picked = isSelected) {
                                actions.updateSpeechDictationAction(page, enabled = null, modelId = m.id, dictationMode = null)
                            }
                        }
                    }
                }
            }
        }
        val mem = page.memory
        val stats = page.stats
        val liveEntries = link.directory?.agentAvailability(null).orEmpty()
        if (page.loading && mem == null && stats == null) {
            note("Reading health…", accent)
        }
        page.memoryError?.let { note("Memory: $it", WARN) }
        mem?.let { m ->
            heading("Memory & CPU")
            val ramColor = when {
                m.memoryUsagePercent >= 90.0 -> BAD
                m.memoryUsagePercent >= 75.0 -> AMBER
                else -> GOOD
            }
            note(m.summaryLine, ramColor)
            val lines = listOfNotNull(
                "Used: ${dev.orcawatch.orca.HostMemorySnapshot.formatBytes(m.hostUsedBytes)} / ${dev.orcawatch.orca.HostMemorySnapshot.formatBytes(m.hostTotalBytes)}",
                "Available: ${dev.orcawatch.orca.HostMemorySnapshot.formatBytes(m.hostAvailableBytes)}",
                "Orca app: ${dev.orcawatch.orca.HostMemorySnapshot.formatBytes(m.appMemoryBytes)}",
                m.agentMemoryBytes?.let { "AI agents: ${dev.orcawatch.orca.HostMemorySnapshot.formatBytes(it)}" },
            )
            infoCard(lines.joinToString("\n"))
            if (m.topWorktrees.isNotEmpty()) {
                heading("Top workspaces")
                infoCard(
                    m.topWorktrees.joinToString("\n") { (name, bytes) ->
                        "${name.shorten(SHORT_TITLE)}: ${dev.orcawatch.orca.HostMemorySnapshot.formatBytes(bytes)}"
                    },
                )
            }
        }
        page.statsError?.let { note("Stats: $it", WARN) }
        stats?.let { s ->
            heading("Totals")
            val statLines = listOf(
                "Agents started: ${s.totalAgentsSpawned}",
                "PRs created: ${s.totalPRsCreated}",
                "Agent time: ${s.agentTimeLabel}",
            )
            infoCard(statLines.joinToString("\n"))
        }
        if (page.platform != null || page.shells != null) {
            val envLines = listOfNotNull(
                page.platform?.displayLabel,
                page.shells?.summaryLineFor(page.platform),
            )
            if (envLines.isNotEmpty()) {
                heading("Environment")
                infoCard(envLines.joinToString("\n"))
            }
        }
        if (page.preflight != null || page.detectedAgents != null || page.registeredAgents.isNotEmpty() || liveEntries.isNotEmpty() || page.agentRefreshNote != null || page.refreshingAgents) {
            heading("CLI & agents")
            page.preflight?.summaryLine?.let { note(it, SOFT) }
            if (liveEntries.isNotEmpty()) {
                val (available, others) = liveEntries.partition {
                    it.state == "available" && it.chatProgram != "missing" && it.chatProgram != "installable"
                }
                if (available.isNotEmpty()) {
                    infoCard("Available: ${available.joinToString(", ") { Coder.agentName(it.agent) }}", ink = GOOD)
                }
                others.forEach { entry ->
                    val (dot, detail) = when {
                        entry.state == "refused" -> BAD to (entry.reason?.takeIf { it.isNotBlank() }?.let { "Refused · ${it.shorten(SHORT_TITLE)}" } ?: "Refused")
                        entry.chatProgram == "missing" -> WARN to "Missing"
                        entry.chatProgram == "installable" -> AMBER to "Installable"
                        else -> MUTED to entry.state.replaceFirstChar(Char::uppercase)
                    }
                    infoRow(Coder.agentName(entry.agent), detail, dot = dot)
                }
            } else {
                val names = LinkedHashSet<String>()
                page.detectedAgents?.forEach { names += it }
                page.registeredAgents.forEach { names += it.agent }
                when {
                    names.isNotEmpty() -> note("Agents: ${names.joinToString(", ") { Coder.agentName(it) }}", SOFT)
                    page.detectedAgents != null -> note("Agents: none detected", MUTED)
                }
            }
            page.agentRefreshNote?.let { note(it, accent) }
            if (link.problem == null) {
                if (page.refreshingAgents) note("Refreshing agents…", accent)
                else quiet("Refresh agents") { actions.refreshHostAgents(page) }
            }
        }
        page.orcaAccount?.let { oa ->
            heading("Orca account")
            val stateLabel = oa.state.replace('-', ' ').replaceFirstChar(Char::uppercase)
            val lines = listOfNotNull(
                oa.email?.let { "Email: ${it.shorten(SHORT_TITLE)}" } ?: oa.displayName?.let { "Name: ${it.shorten(SHORT_TITLE)}" },
                oa.orgName?.let { "Org: ${it.shorten(SHORT_TITLE)}" },
                "Status: $stateLabel",
                "Reconnect required in Orca".takeIf { oa.needsReconnect },
                oa.storageKind?.takeIf { oa.storageWarning }?.let { "Storage warning: ${humanizeStorageKind(it)}" },
            )
            infoCard(lines.joinToString("\n"), ink = if (oa.needsReconnect || oa.storageWarning) WARN else SOFT)
        }
        page.agentLaunch?.let { launch ->
            val lines = listOfNotNull(
                launch.defaultAgent?.let { "Default: ${agentDisplayName(it)}" },
                if (launch.autoPermissionMode) "Permissions: auto" else launch.permissionMode?.let { "Permissions: ${it.replaceFirstChar { c -> c.uppercase() }}" },
                launch.disabledAgents.takeIf { it.isNotEmpty() }?.let { "Disabled: ${it.joinToString(", ") { a -> agentDisplayName(a) }}" },
            )
            if (lines.isNotEmpty()) {
                heading("Launch defaults")
                infoCard(lines.joinToString("\n"))
            }
        }
        page.quickCommands?.takeIf { it.isNotEmpty() }?.let { cmds ->
            heading("Quick commands")
            val preview = cmds.take(5).joinToString(", ") { it.label.shorten(22) }
            val extra = if (cmds.size > 5) " (+${cmds.size - 5})" else ""
            infoCard("${cmds.size} saved: $preview$extra")
        }
        page.allTabs?.let { tabs ->
            val total = tabs.snapshots.sumOf { it.tabCount }
            val wsCount = tabs.snapshots.count { it.tabCount > 0 }
            heading("Open tabs")
            infoCard("$total ${if (total == 1) "tab" else "tabs"} across $wsCount ${if (wsCount == 1) "workspace" else "workspaces"}")
        }
        page.globalSettings?.let { gs ->
            val canToggleBots = link.problem == null && gs.botsEnabled != null && !gs.botsBlockedByTeam
            val lines = listOfNotNull(
                gs.defaultAgent?.let { "Default agent: ${agentDisplayName(it)}" },
                if (!canToggleBots) gs.botsEnabled?.let { "Bots: ${if (it) "Enabled" else "Off"}" } else null,
                "Bots blocked by team".takeIf { gs.botsBlockedByTeam },
                gs.theme?.let { "Theme: ${it.replaceFirstChar(Char::uppercase)}" },
                gs.notificationsEnabled?.let { "Notifications: ${if (it) "On" else "Off"}" },
                gs.autoUpdate?.let { "Auto-update: ${if (it) "On" else "Off"}" },
            )
            if (lines.isNotEmpty() || canToggleBots || link.problem == null) {
                heading("Host settings")
                if (lines.isNotEmpty()) {
                    infoCard(lines.joinToString("\n"), ink = if (gs.botsBlockedByTeam) WARN else SOFT)
                }
                if (canToggleBots) {
                    val botsOn = gs.botsEnabled == true
                    if (page.updatingSetting == "botsEnabled") {
                        note("Updating bots…", accent)
                    } else {
                        row(
                            "Bots",
                            if (botsOn) "Enabled" else "Off",
                            picked = botsOn,
                            dimmed = page.updatingSetting != null,
                        ) {
                            if (page.updatingSetting == null) {
                                actions.toggleGlobalSetting(page, "botsEnabled", !botsOn)
                            }
                        }
                    }
                }
                if (link.problem == null) {
                    val settingBusy = page.updatingSetting != null
                    if (page.updatingSetting == "compactWorktreeCards" || page.updatingSetting == "nativeChatResumeWorkOnRestart") {
                        note("Updating setting…", accent)
                    }
                    pillPair(
                        firstLabel = "Compact",
                        firstActive = gs.compactWorktreeCards,
                        firstEnabled = !settingBusy,
                        onFirst = { actions.toggleGlobalSetting(page, "compactWorktreeCards", !gs.compactWorktreeCards) },
                        secondLabel = "Resume",
                        secondActive = gs.nativeChatResumeWorkOnRestart,
                        secondEnabled = !settingBusy,
                        onSecond = {
                            actions.toggleGlobalSetting(
                                page,
                                "nativeChatResumeWorkOnRestart",
                                !gs.nativeChatResumeWorkOnRestart,
                            )
                        },
                    )
                    val curFollowUp = gs.botFollowUps ?: "queue"
                    val nextFollowUp = if (curFollowUp == "steer") "queue" else "steer"
                    row(
                        "Bot follow-ups",
                        if (page.updatingSetting == "botFollowUps") "Updating…" else curFollowUp.replaceFirstChar(Char::uppercase),
                        dimmed = settingBusy,
                    ) {
                        if (!settingBusy) actions.cycleGlobalSetting(page, "botFollowUps", nextFollowUp)
                    }
                    val prModes = listOf("default", "reduced", "minimal", "off")
                    val curPr = gs.prAutoRefresh ?: "default"
                    val curPrIdx = prModes.indexOf(curPr).takeIf { it >= 0 } ?: 0
                    val nextPr = prModes[(curPrIdx + 1) % prModes.size]
                    row(
                        "PR auto-refresh",
                        if (page.updatingSetting == "prAutoRefresh") "Updating…" else curPr.replaceFirstChar(Char::uppercase),
                        dimmed = settingBusy,
                    ) {
                        if (!settingBusy) actions.cycleGlobalSetting(page, "prAutoRefresh", nextPr)
                    }
                    val hn = gs.hostNotifications
                    if (HOST_NOTIFICATION_SETTINGS_CAP in primaryHost.capabilities && hn != null) {
                        heading("Host notifications")
                        if (page.updatingSetting?.startsWith("hostNotifications.") == true) {
                            note("Updating alerts…", accent)
                        }
                        pillPair(
                            firstLabel = "Alerts",
                            firstActive = hn.enabled,
                            firstEnabled = !settingBusy,
                            onFirst = { actions.toggleHostNotification(page, "enabled", !hn.enabled) },
                            secondLabel = "Task done",
                            secondActive = hn.agentTaskComplete,
                            secondEnabled = !settingBusy,
                            onSecond = { actions.toggleHostNotification(page, "agentTaskComplete", !hn.agentTaskComplete) },
                        )
                        pillPair(
                            firstLabel = "Input",
                            firstActive = hn.agentNeedsInput,
                            firstEnabled = !settingBusy,
                            onFirst = { actions.toggleHostNotification(page, "agentNeedsInput", !hn.agentNeedsInput) },
                            secondLabel = "Bell",
                            secondActive = hn.terminalBell,
                            secondEnabled = !settingBusy,
                            onSecond = { actions.toggleHostNotification(page, "terminalBell", !hn.terminalBell) },
                        )
                    }
                }
            }
        }
        val canAdmitRepo = link.problem == null && MOBILE_PROJECT_ADMISSION_CAP in primaryHost.capabilities
        if (page.gitAvailable != null || page.defaultCreateParent != null || link.problem == null || page.repoAdmissionNote != null || page.cloneCheckResult != null) {
            val lines = listOfNotNull(
                page.gitAvailable?.let { "Git CLI: ${if (it) "Available" else "Missing"}" },
                page.defaultCreateParent?.let { "Projects root: $it" },
            )
            heading("Git & projects")
            if (lines.isNotEmpty()) {
                infoCard(lines.joinToString("\n"), ink = if (page.gitAvailable == false) WARN else SOFT)
            }
            page.repoAdmissionNote?.let { note(it, GOOD) }
            page.cloneCheckResult?.let { chk ->
                val checkLines = listOfNotNull(
                    "Clone check: ${chk.status}",
                    "Folder: ${chk.folderName.shorten(SHORT_TITLE)}",
                    "Folder already exists".takeIf { chk.existingDirectory },
                    chk.reason?.shorten(SHORT_GIST),
                    chk.suggestedFolderName?.let { "Suggested: ${it.shorten(SHORT_TITLE)}" },
                )
                val checkInk = when {
                    chk.status in setOf("ready", "ok", "available") && !chk.existingDirectory -> GOOD
                    chk.existingDirectory || chk.reason != null -> WARN
                    else -> SOFT
                }
                infoCard(checkLines.joinToString("\n"), ink = checkInk)
            }
            if (link.problem == null) {
                if (page.repoAdmissionBusy) {
                    note("Working on project…", accent)
                } else {
                    if (canAdmitRepo) {
                        quiet("Add folder/repo") { actions.addExistingRepoAction(page) }
                        quiet("New project") { actions.createNewRepoAction(page) }
                    }
                    quiet("Check clone") { actions.checkRepoCloneTargetAction(page) }
                }
            }
        }
        if (page.autoRestoreFitLoaded) {
            heading("Terminal auto-fit")
            infoCard("Hold delay: ${formatAutoRestoreFit(page.autoRestoreFitMs, loaded = true)}")
        }
        importSourcesSection(page.importSources)
        page.roster?.takeIf { it.bots.isNotEmpty() }?.let { roster ->
            heading("Bots (${roster.bots.size})")
            roster.bots.take(6).forEach { entry ->
                val meta = listOfNotNull(
                    entry.specialty?.shorten(28),
                    entry.linked.takeIf { it.isNotEmpty() }?.joinToString(", "),
                    entry.agent?.let { agentDisplayName(it) },
                    "Paused".takeIf { entry.paused },
                ).joinToString(" · ").ifEmpty { null }
                infoRow(entry.name.shorten(SHORT_TITLE), meta, dot = if (entry.paused) MUTED else GOOD)
            }
            if (roster.bots.size > 6) note("+${roster.bots.size - 6} more bots", MUTED)
        }
        page.botAgentChoices?.let { choices ->
            val lines = listOfNotNull(
                choices.defaultAgent?.let { "Default: ${agentDisplayName(it)}" },
                choices.agents.takeIf { it.isNotEmpty() }?.let { "Ready: ${it.joinToString(", ") { a -> agentDisplayName(a) }}" },
                choices.unavailable.takeIf { it.isNotEmpty() }?.let { "Unavailable: ${it.keys.joinToString(", ") { a -> agentDisplayName(a) }}" },
                "Bots disabled".takeIf { choices.botsEnabled == false },
            )
            if (lines.isNotEmpty()) {
                heading("Bot agents")
                infoCard(lines.joinToString("\n"), ink = if (choices.botsEnabled == false) WARN else SOFT)
            }
        }
        page.browserProfiles?.let { bp ->
            heading("Browser profiles")
            val text = if (bp.profiles.isEmpty()) {
                "No browser profiles"
            } else {
                bp.profiles.joinToString("\n") { p ->
                    if (p.isDefault) "${p.name} (default)" else p.name
                }
            }
            infoCard(text)
            if (link.problem == null) {
                row("Open browser", "Tabs, URL & viewport") {
                    actions.open(
                        Page.BrowserPage(primaryHost).apply {
                            profiles = bp.profiles
                            profileId = bp.defaultProfileId ?: bp.profiles.firstOrNull { it.isDefault }?.id
                        },
                    )
                }
            }
        }
        if (link.problem == null) {
            if (page.loading) {
                if (mem != null || stats != null) note("Refreshing…", accent)
            } else {
                quiet("Refresh") { actions.refreshHostHealth(page) }
            }
        }
    }

    private fun browserPage(page: Page.BrowserPage) {
        page.host.name.ifEmpty { null }?.let { note(it) }
        title("Browser")
        connection()
        page.lastNotice?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        if (page.busy) note("Working…", accent)
        val stateLines = listOfNotNull(
            page.currentTitle?.trim()?.ifEmpty { null }?.shorten(SHORT_TITLE),
            page.currentUrl?.trim()?.ifEmpty { null }?.let { redactUrlForDisplay(it).shorten(SHORT_GIST) },
            page.browserPageId?.let { "Page: ${it.shorten(28)}" },
            page.viewportLabel?.let { "Viewport: ${it.shorten(28)}" },
        )
        if (stateLines.isNotEmpty()) {
            infoCard(stateLines.joinToString("\n"))
        } else if (link.problem == null && page.problem == null) {
            note("No active page info yet", MUTED)
        }
        fun renderProfiles() {
            if (page.profiles.isNotEmpty()) {
                heading("Profiles")
                val activeProfileId = page.profileId ?: page.profiles.firstOrNull { it.isDefault }?.id
                page.profiles.take(8).chunked(2).forEach { pair ->
                    val first = pair[0]
                    val second = pair.getOrNull(1)
                    pillPair(
                        firstLabel = first.name.shorten(18),
                        firstActive = activeProfileId == first.id,
                        firstEnabled = !page.busy,
                        onFirst = {
                            page.profileId = first.id
                            page.lastNotice = "Profile for new tabs: ${first.name}"
                            actions.redraw()
                        },
                        secondLabel = second?.name?.shorten(18),
                        secondActive = second != null && activeProfileId == second.id,
                        secondEnabled = !page.busy,
                        onSecond = second?.let { p ->
                            {
                                page.profileId = p.id
                                page.lastNotice = "Profile for new tabs: ${p.name}"
                                actions.redraw()
                            }
                        },
                    )
                }
            }
        }
        fun renderControls() {
            if (link.problem == null) {
                val caps = liveCapabilities(page.host)
                val canStop = BROWSER_MOBILE_STOP_CAP in caps
                val canHardReload = BROWSER_STOP_HARD_RELOAD_CAP in caps
                val enabled = !page.busy
                heading("Controls")
                pillPair(
                    firstLabel = "+ Tab",
                    firstActive = false,
                    firstEnabled = enabled,
                    onFirst = { actions.browserCreateTabAction(page) },
                    secondLabel = "Go to URL",
                    secondActive = false,
                    secondEnabled = enabled,
                    onSecond = { actions.browserGotoAction(page) },
                )
                pillPair(
                    firstLabel = "Back",
                    firstActive = false,
                    firstEnabled = enabled,
                    onFirst = { actions.browserBackAction(page) },
                    secondLabel = "Forward",
                    secondActive = false,
                    secondEnabled = enabled,
                    onSecond = { actions.browserForwardAction(page) },
                )
                pillPair(
                    firstLabel = "Reload",
                    firstActive = false,
                    firstEnabled = enabled,
                    onFirst = { actions.browserReloadAction(page, false) },
                    secondLabel = if (canStop) "Stop" else null,
                    secondActive = false,
                    secondEnabled = enabled,
                    onSecond = if (canStop) ({ actions.browserStopAction(page) }) else null,
                )
                if (canHardReload) {
                    quiet("Hard reload", enabled = enabled) { actions.browserReloadAction(page, true) }
                }
                quiet("Dismiss dialog", enabled = enabled) { actions.browserDismissDialogAction(page) }
                heading("Viewport")
                val vpLabel = page.viewportLabel.orEmpty()
                pillPair(
                    firstLabel = "Phone",
                    firstActive = vpLabel.contains("390x844"),
                    firstEnabled = enabled,
                    onFirst = { actions.browserSetViewportAction(page, width = 390, height = 844, mobile = true, reset = false) },
                    secondLabel = "Desktop",
                    secondActive = vpLabel.contains("1280x720"),
                    secondEnabled = enabled,
                    onSecond = { actions.browserSetViewportAction(page, width = 1280, height = 720, mobile = false, reset = false) },
                )
                if (page.viewportLabel != null) {
                    quiet("Reset viewport", enabled = enabled) { actions.browserSetViewportAction(page, width = null, height = null, mobile = null, reset = true) }
                }
            }
        }
        if (stateLines.isEmpty()) {
            renderControls()
            renderProfiles()
        } else {
            renderProfiles()
            renderControls()
        }
    }

    private fun updatesPage(page: Page.UpdatesPage) {
        title("Orca updates")
        connection()
        page.note?.let { note(it, if (page.noteIsError) WARN else GOOD) }
        page.problem?.let { note(it, WARN) }
        val list = page.statuses
        val cliResults = page.cliUpdates
        if (list == null && cliResults.isEmpty()) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Checking updates…")
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshUpdates(page) }
            return
        }
        if (list != null) {
            if (list.isEmpty()) {
                note("No host reports update status")
            } else {
                val canInstallAny = list.any { (h, u) -> u.canInstall && link.directory?.canControlUpdater(h) == true }
                val needsDesktopInstall = list.any { (h, u) -> u.isDownloaded && (!u.canInstall || link.directory?.canControlUpdater(h) != true) }
                list.forEach { (host, upd) ->
                    val key = host.id ?: "__local__"
                    val name = host.name.ifEmpty { "This computer" }
                    val dot = when {
                        upd.state == "error" -> BAD
                        upd.isDownloaded -> AMBER
                        upd.hasUpdate -> accent
                        else -> GOOD
                    }
                    val ver = upd.appVersion.takeIf { it.isNotBlank() }?.let { "v$it · " }.orEmpty()
                    infoRow(name.shorten(SHORT_TITLE), "$ver${upd.stateLabel}", dot = dot)
                    upd.supportLabel?.let { note(it) }
                    upd.message?.takeIf { it.isNotBlank() }?.let { note(it.shorten(SHORT_GIST), if (upd.state == "error") WARN else MUTED) }
                    val isRestarting = key in page.restartingHostIds
                    val isConfirming = page.confirmingInstallHostId == key
                    if (!isConfirming && !isRestarting) {
                        page.impacts[host.id]?.takeIf { !it.isEmpty }?.let { impact ->
                            note("Restart affects: ${impact.summaryLine}", AMBER)
                        }
                    }
                    val pinned = upd.pinnedVersion?.trim()?.ifEmpty { null }
                    val expectedVersion = pinned ?: upd.version
                    val pinMismatch = pinned != null && !upd.version.isNullOrBlank() && pinned != upd.version
                    if (link.problem == null && link.directory?.canControlUpdater(host) == true) {
                        when {
                            isRestarting -> note("Restarting Orca…", accent)
                            page.installingHostId == key -> note("Installing & restarting…", accent)
                            page.downloadingHostId == key -> note("Downloading update…", accent)
                            page.checkingHostId == key -> note("Checking for updates…", accent)
                            isConfirming -> {
                                val impact = page.impacts[host.id]?.takeIf { !it.isEmpty }
                                note(impact?.let { "Restart affects: ${it.summaryLine}" } ?: "Orca will restart to install", WARN)
                                strong("Yes, install & restart") { actions.installHostUpdate(page, host, expectedVersion) }
                                quiet("Cancel") {
                                    page.confirmingInstallHostId = null
                                    actions.redraw()
                                }
                            }
                            !page.busy && !page.loading -> {
                                if (upd.canInstall && pinMismatch) {
                                    note("Update version changed — refresh", WARN)
                                } else if (upd.canInstall) {
                                    strong("Install & restart") {
                                        page.confirmingInstallHostId = key
                                        page.confirmingCliUpdate = null
                                        page.note = null
                                        page.noteIsError = false
                                        page.problem = null
                                        actions.redraw()
                                    }
                                } else if (upd.canDownload) {
                                    strong("Download update") { actions.downloadHostUpdate(page, host) }
                                }
                                quiet("Check for updates") { actions.checkHostUpdate(page, host) }
                            }
                        }
                    }
                }
                if (needsDesktopInstall || (!canInstallAny && list.any { it.second.isDownloaded })) {
                    note("Install in Orca on desktop")
                }
            }
        }
        if (cliResults.isNotEmpty() || page.cliError != null) {
            val entries = cliResults.entries.flatMap { (hostId, res) ->
                val hostObj = link.directory?.host(hostId)
                val hostLabel = hostObj?.name?.ifEmpty { "This computer" }
                    ?: if (hostId == null) "This computer" else hostId
                res.updates.map { Triple(hostId to hostObj, hostLabel, it) }
            }
            val currentCount = cliResults.values.sumOf { it.currentCount }
            if (entries.isNotEmpty() || currentCount > 0 || page.cliError != null) {
                heading("Agent CLIs")
                page.cliError?.let { note("Agent CLIs: $it", WARN) }
                if (entries.isEmpty() && currentCount > 0 && page.cliError == null) {
                    note("Agent CLIs up to date", GOOD)
                } else {
                    val showHost = cliResults.size > 1
                    entries.forEach { (hostPair, hostLabel, item) ->
                        val (hostId, hostObj) = hostPair
                        val cliKey = "${hostId ?: "__local__"}:${item.agent}"
                        val label = item.agent.replaceFirstChar(Char::uppercase)
                        val sub = if (showHost) "$hostLabel · ${item.summaryLabel}" else item.summaryLabel
                        val canRun = link.problem == null && item.runnable && hostObj != null && link.directory?.canCheckCliUpdates(hostObj) == true
                        when {
                            page.updatingCliKey == cliKey -> note("Updating $label…", accent)
                            canRun && page.confirmingCliUpdate == (hostId to item.agent) -> {
                                note("Update $label?", WARN)
                                strong("Yes, update") { actions.runCliUpdate(page, hostObj, item.agent) }
                                quiet("Cancel") {
                                    page.confirmingCliUpdate = null
                                    actions.redraw()
                                }
                            }
                            canRun && !page.busy && !page.loading -> {
                                row(label, "$sub · Tap to update", dot = accent) {
                                    page.confirmingCliUpdate = hostId to item.agent
                                    page.confirmingInstallHostId = null
                                    page.note = null
                                    page.noteIsError = false
                                    page.problem = null
                                    actions.redraw()
                                }
                            }
                            else -> infoRow(
                                label,
                                if (!item.runnable && !item.message.isNullOrBlank()) item.message.shorten(SHORT_GIST) else sub,
                                dot = if (item.runnable) accent else AMBER,
                            )
                        }
                    }
                }
            }
        }
        if (link.problem == null && !page.busy) {
            if (page.loading) note("Refreshing…", accent)
            else quiet("Refresh") { actions.refreshUpdates(page) }
        }
    }

    private fun pairedServersPage(page: Page.PairedServersPage) {
        note(page.host.name.ifEmpty { "This computer" })
        title("Paired servers")
        connection()
        page.problem?.let { note(it, WARN) }
        val servers = page.servers
        if (servers == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading servers…")
        } else if (servers.isEmpty()) {
            note("No paired servers")
        } else {
            servers.forEach { s ->
                val dot = when (s.access) {
                    "allowed" -> GOOD
                    "dismissed" -> BAD
                    else -> AMBER
                }
                val sub = listOfNotNull(
                    s.accessLabel,
                    s.platformLabel,
                    s.supportLabel,
                    s.sharedAgentName?.let { "Shared: $it" },
                ).joinToString(" · ")
                infoRow(s.serverName.shorten(SHORT_TITLE), sub, dot = dot)
            }
            note("Change access in Orca Settings › Bots")
        }
        if (link.problem == null && page.host.id == null) {
            row("Shared agents", "Shares & pending requests") { actions.open(Page.SharedBotsPage()) }
            val relayed = LinkedHashMap<String, Pair<String, String?>>()
            link.directory?.managedServerHosts.orEmpty().forEach { mh ->
                relayed[mh.hostId] = mh.label to if (mh.available) "Managed server" else "Unavailable"
            }
            link.directory?.connectedHosts.orEmpty().forEach { h ->
                val id = h.id ?: return@forEach
                relayed.putIfAbsent(id, h.name.ifEmpty { id } to "Connected host")
            }
            if (relayed.isNotEmpty()) {
                heading("Relayed hosts")
                relayed.forEach { (hostId, meta) ->
                    val (label, sub) = meta
                    row(label.shorten(SHORT_TITLE), sub) {
                        actions.open(Page.RelayedWorktreesPage(hostId, label))
                    }
                }
            }
        }
        if (link.problem == null && !page.loading) {
            quiet("Refresh") { actions.refreshPairedServers(page) }
        }
    }

    private fun sshTargetsPage(page: Page.SshTargetsPage) {
        note(page.host.name.ifEmpty { "This computer" })
        title("SSH targets")
        connection()
        page.notice?.let { note(it, if (page.noticeIsOk) GOOD else AMBER) }
        page.problem?.let { note(it, WARN) }
        val busy = page.loading || page.connectingId != null || page.checkingStateId != null
        val targets = page.targets
        if (targets == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading targets…")
        } else if (targets.isEmpty()) {
            note("No SSH targets configured")
        } else {
            targets.forEach { t ->
                val dot = when {
                    t.isConnected -> GOOD
                    t.isConnecting -> accent
                    t.isFailed -> BAD
                    else -> null
                }
                val sub = when {
                    page.connectingId == t.id -> "Connecting…"
                    page.checkingStateId == t.id -> "Checking state…"
                    t.isAuthFailed -> "Auth failed · Tap to retry"
                    !t.isConnected && !t.isConnecting && link.problem == null -> "${t.subtitle} · Tap"
                    else -> t.subtitle
                }
                when {
                    link.problem == null && page.confirmingConnectId == t.id -> {
                        note("Connect ${t.label.shorten(SHORT_TITLE)}?", WARN)
                        strong("Yes, connect") { actions.connectSshTarget(page, t.id) }
                        quiet("Cancel") {
                            page.confirmingConnectId = null
                            actions.redraw()
                        }
                    }
                    link.problem == null -> {
                        row(t.label.shorten(SHORT_TITLE), sub.shorten(SHORT_GIST), dot = dot) {
                            if (busy) return@row
                            page.notice = null
                            page.problem = null
                            if (!t.isConnected && !t.isConnecting) {
                                page.confirmingConnectId = t.id
                                actions.redraw()
                            } else {
                                actions.refreshSshTargetState(page, t.id)
                            }
                        }
                    }
                    else -> infoRow(t.label.shorten(SHORT_TITLE), sub.shorten(SHORT_GIST), dot = dot)
                }
                if (t.isConnected && link.problem == null && !busy) {
                    val agents = page.remoteAgents[t.id]
                    when {
                        agents != null -> note("Agents: ${if (agents.isEmpty()) "none" else agents.joinToString(", ")}", MUTED)
                        page.checkingRemoteAgentsId == t.id -> note("Checking agents…", accent)
                        else -> quiet("Check agents") { actions.checkRemoteSshAgents(page, t.id) }
                    }
                }
            }
            note("Edit SSH hosts in Orca on desktop")
        }
        if (page.removedLabels.isNotEmpty()) {
            heading("Removed on desktop")
            page.removedLabels.values.forEach { label ->
                infoRow(label.shorten(SHORT_TITLE), "Removed")
            }
        }
        if (page.host.id == null && dev.orcawatch.orca.MANAGED_SERVER_MOBILE in liveCapabilities(page.host)) {
            val managedHosts = link.directory?.managedServerHosts.orEmpty()
            if (managedHosts.isNotEmpty()) {
                heading("Managed servers")
                managedHosts.forEach { mh ->
                    val mStatus = page.managedStatuses[mh.environmentId]
                    val mError = page.managedErrors[mh.environmentId]
                    val mConfirm = page.confirmingManagedUpdate
                    when {
                        link.problem == null && mConfirm != null && mConfirm.environmentId == mh.environmentId -> {
                            if (mConfirm.deferred != null) {
                                note(mh.label.shorten(SHORT_TITLE), MUTED)
                                if (mConfirm.confirmation == dev.orcawatch.orca.ManagedServerDeferralConfirm.UNCOUNTED) {
                                    note("Can't verify terminals — may end in-process terminals", WARN)
                                } else {
                                    note(
                                        mConfirm.deferred.reason
                                            ?: mConfirm.deferred.liveTerminalCount?.let { "$it live terminal${if (it == 1) "" else "s"}" }
                                            ?: "Live terminals running",
                                        WARN,
                                    )
                                }
                                strong("Update anyway") {
                                    actions.updateManagedServer(
                                        page,
                                        mh.environmentId,
                                        mh.label,
                                        mConfirm.deferred,
                                        mConfirm.incumbentVersion,
                                        mConfirm.confirmation,
                                    )
                                }
                            } else {
                                val availableVersion = mStatus?.availableUpdateVersion
                                val deferredReason = mStatus?.deferredReason
                                val updatePrompt = if (availableVersion == null && deferredReason != null) {
                                    "Update ${mh.label.shorten(SHORT_TITLE)}? ($deferredReason)"
                                } else {
                                    "Update ${mh.label.shorten(SHORT_TITLE)} to ${availableVersion ?: "latest"}?"
                                }
                                note(updatePrompt, WARN)
                                strong("Yes, update server") {
                                    actions.updateManagedServer(
                                        page,
                                        mh.environmentId,
                                        mh.label,
                                        null,
                                        mStatus?.activeVersion,
                                        null,
                                    )
                                }
                            }
                            quiet("Cancel") {
                                page.confirmingManagedUpdate = null
                                actions.redraw()
                            }
                        }
                        page.updatingManagedId == mh.environmentId -> {
                            note("Updating ${mh.label.shorten(SHORT_TITLE)}…", accent)
                        }
                        else -> {
                            infoRow(
                                mh.label.shorten(SHORT_TITLE),
                                when {
                                    !mh.available -> "Unavailable"
                                    mStatus != null -> mStatus.summaryLabel
                                    else -> "Managed over SSH"
                                },
                                dot = when {
                                    !mh.available -> MUTED
                                    mStatus?.offersUpdate == true -> AMBER
                                    else -> GOOD
                                },
                            )
                            if (mh.available && mError != null) note(mError, WARN)
                            if (link.problem == null && mh.available && page.updatingManagedId == null && !busy) {
                                if (mStatus != null && mStatus.offersUpdate) {
                                    quiet("Update server") {
                                        page.confirmingManagedUpdate = ManagedServerConfirmState(
                                            mh.environmentId,
                                            mh.label,
                                            null,
                                            mStatus.activeVersion,
                                            null,
                                        )
                                        page.confirmingConnectId = null
                                        actions.redraw()
                                    }
                                } else if (mStatus == null) {
                                    quiet("Check server") {
                                        actions.loadManagedServerStatus(page, mh.environmentId, userInitiated = true)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (link.problem == null && !page.loading && page.connectingId == null && page.checkingStateId == null) {
            quiet("Refresh") { actions.refreshSshTargets(page) }
        }
    }

    private fun accountsPage(page: Page.AccountsPage) {
        note("This computer")
        title("Usage & accounts")
        connection()
        page.notice?.let { note(it, GOOD) }
        if (page.switching) note("Switching…", accent)
        page.problem?.let { note(it, WARN) }
        val overview = page.overview
        if (overview == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Reading accounts…")
            orcaAccountSection(page)
            extraAccountSections(page)
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshAccounts(page, staleRefresh = true) }
            return
        }
        val confirming = page.confirming
        if (confirming != null && link.problem == null) {
            val (provider, option) = confirming
            val provLabel = if (provider == "claude") "Claude" else "Codex"
            heading("Switch $provLabel?")
            val targetInfo = listOfNotNull(option.label, option.laneLabel).joinToString(" · ")
            note(targetInfo, accent)
            if (provider == "claude") {
                note("Keeps running sessions open")
            } else if (option.isWsl && option.wslDistro == null && option.isSystemDefault) {
                note("Clears all WSL Codex lanes", WARN)
            }
            strong("Yes, switch") { actions.selectAccount(page, provider, option) }
            quiet("Cancel") {
                page.confirming = null
                actions.redraw()
            }
            return
        }
        if (overview.claudeNeedsSignIn != null || overview.codexNeedsSignIn != null || overview.accounts.any { it.needsSignIn != null }) {
            note("Sign in on Orca desktop to refresh auth", WARN)
        }
        val primaryAccounts = overview.accounts.filter { it.provider != "opencode" && it.provider != "devin" }
        val profileAccounts = overview.accounts.filter { it.provider == "opencode" || it.provider == "devin" }
        val profileRows = listOf(
            "opencode" to "OpenCode",
            "devin" to "Devin",
        ).mapNotNull { (provider, providerTitle) ->
            val acc = profileAccounts.firstOrNull { it.provider == provider }
            val managed = if (provider == "opencode") overview.opencodeAccounts else overview.devinAccounts
            if (acc == null && (managed == null || managed.options.size <= 1)) null
            else Triple(provider, providerTitle, acc to managed)
        }
        if (primaryAccounts.isEmpty() && profileRows.isEmpty()) {
            note("No accounts or limits reported")
        }
        if (primaryAccounts.isNotEmpty()) {
            heading("Claude & Codex")
            primaryAccounts.forEach { acc ->
                val dot = when {
                    acc.needsSignIn != null -> BAD
                    acc.quotaSummary != null -> GOOD
                    else -> null
                }
                val signInLabel = acc.needsSignIn?.let {
                    when (it) {
                        "missing" -> "Sign in needed"
                        "expired" -> "Sign-in expired"
                        else -> "Sign in"
                    }
                }
                val managed = when (acc.provider) {
                    "claude" -> overview.claudeAccounts
                    "codex" -> overview.codexAccounts
                    else -> null
                }
                val canSwitch = link.problem == null && !page.switching && managed != null && managed.options.size > 1
                val sub = when {
                    acc.quotaSummary != null -> listOfNotNull(signInLabel, acc.quotaSummary).joinToString(" · ")
                    signInLabel != null -> signInLabel
                    canSwitch -> "Tap to switch"
                    else -> null
                }
                if (canSwitch) {
                    row(acc.label.shorten(SHORT_TITLE), sub, dot = dot) {
                        page.pickingProvider = if (page.pickingProvider == acc.provider) null else acc.provider
                        page.notice = null
                        actions.redraw()
                    }
                } else {
                    infoRow(acc.label.shorten(SHORT_TITLE), sub, dot = dot)
                }
                if (canSwitch && page.pickingProvider == acc.provider) {
                    managed.options.forEach { opt ->
                        val optSub = listOfNotNull(
                            opt.laneLabel,
                            "Active".takeIf { opt.active },
                            "Sign in needed".takeIf { opt.needsSignIn != null },
                        ).joinToString(" · ").ifEmpty { null }
                        row(opt.label.shorten(SHORT_TITLE), optSub, picked = opt.active) {
                            if (link.problem != null || page.switching) return@row
                            if (opt.active) {
                                page.pickingProvider = null
                                actions.redraw()
                            } else {
                                page.confirming = acc.provider to opt
                                page.notice = null
                                scrollTo(0, 0)
                                actions.redraw()
                            }
                        }
                        val optId = opt.accountId
                        if (optId != null) {
                            if (page.renamingAccountId == optId) {
                                note("Renaming…", accent)
                            } else if (page.renamingAccountId == null) {
                                quiet("Rename ${opt.label.shorten(18)}") {
                                    actions.write(
                                        initial = opt.label,
                                        showPresets = false,
                                        allowEmpty = true,
                                        hintText = "Blank resets to sign-in email",
                                    ) { newName ->
                                        actions.renameAccount(page, acc.provider, optId, newName)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        orcaAccountSection(page)
        if (profileRows.isNotEmpty()) {
            heading("Agent profiles")
            profileRows.forEach { (provider, providerTitle, accAndManaged) ->
                val (acc, managed) = accAndManaged
                val activeOpt = managed?.options?.find { it.active }
                val profileName = activeOpt?.label?.takeIf { it.isNotBlank() }
                    ?: acc?.label?.takeIf { it.isNotBlank() && !it.equals(providerTitle, ignoreCase = true) }
                    ?: "System default"
                val isBusy = page.selectingDataProvider == provider
                val canSwitch = link.problem == null && !isBusy && managed != null && managed.options.size > 1
                val canResetData = !canSwitch && link.problem == null && !page.switching && profileName != "System default"
                val dot = when {
                    acc?.needsSignIn != null -> BAD
                    activeOpt != null || acc?.quotaSummary != null -> GOOD
                    else -> null
                }
                val sub = when {
                    isBusy -> "Updating…"
                    acc?.needsSignIn != null -> "Sign in needed"
                    else -> profileName.shorten(SHORT_TITLE)
                }
                if (canSwitch) {
                    row(providerTitle, sub, dot = dot, dimmed = isBusy) {
                        page.pickingProvider = if (page.pickingProvider == provider) null else provider
                        page.notice = null
                        actions.redraw()
                    }
                } else if (canResetData) {
                    row(providerTitle, sub, dot = dot, dimmed = isBusy) {
                        if (page.selectingDataProvider == null) {
                            actions.selectDataAccount(page, provider, null)
                        }
                    }
                } else {
                    infoRow(providerTitle, sub, dot = dot)
                }
                if (canSwitch && page.pickingProvider == provider) {
                    managed.options.forEach { opt ->
                        val optSub = listOfNotNull(
                            opt.laneLabel,
                            "Active".takeIf { opt.active },
                            "Sign in needed".takeIf { opt.needsSignIn != null },
                        ).joinToString(" · ").ifEmpty { null }
                        row(opt.label.shorten(SHORT_TITLE), optSub, picked = opt.active) {
                            if (link.problem != null || page.selectingDataProvider == provider) return@row
                            page.pickingProvider = null
                            page.notice = null
                            if (opt.active) {
                                actions.redraw()
                            } else {
                                actions.selectDataAccount(page, provider, opt.accountId)
                            }
                        }
                    }
                }
            }
        }
        extraAccountSections(page)
        if (link.problem == null && !page.switching) {
            if (page.loading) note("Refreshing…", accent)
            else {
                quiet("Refresh") { actions.refreshAccounts(page, staleRefresh = true) }
                quiet("Force refresh usage") { actions.refreshAccounts(page, staleRefresh = false, force = true, refreshUsage = true) }
            }
        }
    }

    private fun orcaAccountSection(page: Page.AccountsPage) {
        page.orcaAccount?.let { oa ->
            heading("Orca account")
            val stateLabel = oa.state.replace('-', ' ').replaceFirstChar(Char::uppercase)
            val summary = listOfNotNull(
                (oa.email ?: oa.displayName)?.shorten(SHORT_TITLE),
                oa.orgName?.shorten(SHORT_TITLE),
                stateLabel,
            ).joinToString(" · ")
            infoCard(summary, ink = if (oa.needsReconnect || oa.storageWarning) WARN else SOFT)
            if (oa.orgs.size > 1) {
                if (page.selectingOrg) note("Switching org…", accent)
                oa.orgs.forEach { org ->
                    val isCurrent = oa.orgId != null && oa.orgId == org.orgId
                    val label = org.name.shorten(SHORT_TITLE)
                    when {
                        isCurrent -> infoRow(label, listOfNotNull("Current", org.role).joinToString(" · "), dot = GOOD)
                        link.problem != null -> infoRow(label, org.role)
                        page.confirmSelectOrgId == org.orgId -> {
                            note("Switch to $label?", WARN)
                            pillPair(
                                firstLabel = "Switch",
                                firstActive = true,
                                firstEnabled = !page.selectingOrg,
                                onFirst = { actions.selectOrcaOrg(page, org.orgId) },
                                secondLabel = "Cancel",
                                secondActive = false,
                                secondEnabled = !page.selectingOrg,
                                onSecond = {
                                    page.confirmSelectOrgId = null
                                    actions.redraw()
                                },
                            )
                        }
                        else -> row(
                            label,
                            listOfNotNull("Tap to switch", org.role).joinToString(" · "),
                            dimmed = page.selectingOrg,
                        ) {
                            if (!page.selectingOrg) {
                                page.confirmSelectOrgId = org.orgId
                                actions.redraw()
                            }
                        }
                    }
                }
            } else if (oa.organizations.size > 1) {
                note("Orgs: ${oa.organizations.joinToString(", ").shorten(SHORT_GIST)}", MUTED)
            }
            if (oa.needsReconnect) note("Reconnect required in Orca", WARN)
            if (oa.storageWarning) {
                oa.storageKind?.let { note("Storage warning: ${humanizeStorageKind(it)}", WARN) }
            }
        }
    }

    private fun extraAccountSections(page: Page.AccountsPage) {
        val primaryHost = link.directory?.host(null)
        val googleCapable = primaryHost != null && GOOGLE_CONNECT_CAP in primaryHost.capabilities
        val google = page.googleStatus
        if (google != null || page.loadingGoogle || googleCapable) {
            heading("Google")
            when {
                page.loadingGoogle && google == null -> note("Checking Google…", accent)
                google != null -> {
                    if (google.clientKey == "gone") {
                        note("Google app key removed in Orca", WARN)
                    }
                    when {
                        !google.hasClient -> note("Not configured in Orca", MUTED)
                        google.accounts.isEmpty() -> note("No Google accounts connected", MUTED)
                        else -> google.accounts.forEach { acc ->
                            val isDefault = google.defaultAccount != null && google.defaultAccount.equals(acc.email, ignoreCase = true)
                            val readyCount = acc.services.count { it.state == "ready" }
                            val svcTag = if (acc.services.isNotEmpty()) "$readyCount/${acc.services.size} ready" else null
                            val statusTag = when (acc.status) {
                                "reconnect" -> "Reconnect"
                                "connected" -> "Connected"
                                else -> acc.status.replaceFirstChar(Char::uppercase)
                            }
                            val sub = listOfNotNull(
                                "Default".takeIf { isDefault },
                                statusTag,
                                svcTag,
                            ).joinToString(" · ")
                            val dot = when {
                                acc.googleError != null || acc.status == "reconnect" -> BAD
                                isDefault -> GOOD
                                else -> null
                            }
                            if (!isDefault && link.problem == null) {
                                when {
                                    page.updatingGoogleDefault && page.confirmGoogleDefault == acc.email -> note("Setting default…", accent)
                                    page.confirmGoogleDefault == acc.email -> {
                                        note("Set ${acc.email.shorten(SHORT_TITLE)} as default?", WARN)
                                        pillPair(
                                            firstLabel = "Yes, switch",
                                            firstActive = false,
                                            onFirst = { actions.setDefaultGoogleAccount(page, acc.email) },
                                            secondLabel = "Cancel",
                                            secondActive = false,
                                            onSecond = {
                                                page.confirmGoogleDefault = null
                                                actions.redraw()
                                            },
                                        )
                                    }
                                    else -> row(acc.email.shorten(SHORT_TITLE), sub, dot = dot) {
                                        page.confirmGoogleDefault = acc.email
                                        actions.redraw()
                                    }
                                }
                            } else {
                                infoRow(acc.email.shorten(SHORT_TITLE), sub, dot = dot)
                            }
                            acc.googleError?.takeIf { it.isNotBlank() }?.let { note(it.shorten(SHORT_GIST), WARN) }
                            if (acc.services.isNotEmpty()) {
                                val badges = acc.services.joinToString(" · ") { svc ->
                                    val mark = if (svc.state == "ready") "✓" else "○"
                                    "$mark ${svc.service}"
                                }
                                note(badges, MUTED)
                            }
                        }
                    }
                }
            }
            if (link.problem == null) {
                if (page.loadingGoogle && google != null) note("Checking…", accent)
                else if (!page.loadingGoogle) quiet("Check now") { actions.refreshGoogleStatus(page, check = true) }
            }
        }
        page.antigravity?.let { agy ->
            heading("Antigravity")
            if (agy.chatAgySignedOut == true) {
                note("Antigravity chat signed out", WARN)
            }
            if (agy.accounts.isEmpty()) {
                val hint = when {
                    agy.agyInstalled == false -> "Not installed"
                    agy.chatAgyVersion != null -> "No saved accounts · v${agy.chatAgyVersion}"
                    else -> "No saved accounts"
                }
                note(hint, MUTED)
            } else {
                agy.accounts.forEach { entry ->
                    val titleText = (entry.label ?: entry.email ?: entry.id).shorten(SHORT_TITLE)
                    val warnTag = when {
                        entry.cannotRefresh -> "Can't refresh"
                        entry.expiredAt != null -> "Expired"
                        else -> null
                    }
                    val sub = listOfNotNull(
                        entry.email?.takeIf { entry.label != null },
                        "Active".takeIf { entry.isActive },
                        warnTag,
                    ).joinToString(" · ").ifEmpty { null }
                    val dot = when {
                        entry.cannotRefresh || entry.expiredAt != null -> BAD
                        entry.isActive -> GOOD
                        else -> null
                    }
                    infoRow(titleText, sub, dot = dot)
                }
            }
        }
    }

    private fun linearProjectsPage(page: Page.LinearProjectsPage) {
        title("Linear projects")
        connection()
        page.createdProjectNote?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        page.partialErrors.forEach { err -> note(err, WARN) }
        if (page.confirmingCreateProject) {
            heading("Create project?")
            page.pendingProjectName?.let { infoCard("Name: ${it.shorten(SHORT_GIST)}") }
            if (page.creatingProject) {
                note("Creating project…", accent)
            } else if (link.problem == null) {
                strong("Confirm create") { actions.confirmCreateLinearProject(page) }
                quiet("Cancel") {
                    page.confirmingCreateProject = false
                    page.pendingProjectName = null
                    page.pendingProjectTeamId = null
                    actions.redraw()
                }
            }
        } else if (page.creatingProject) {
            note("Creating project…", accent)
        } else if (link.problem == null) {
            quiet("+ New project") { actions.startCreateLinearProject(page) }
        }
        val statusWorkspaces = page.status?.workspaces.orEmpty().filter { isConcreteLinearWorkspaceId(it.id) }
        if (link.problem == null && statusWorkspaces.size > 1) {
            heading("Workspace")
            val activeWs = page.workspaceId ?: page.status?.selectedWorkspaceId
            val allSelected = activeWs == null || activeWs.equals("all", ignoreCase = true)
            row("All workspaces", null, picked = allSelected) {
                if (!allSelected) actions.selectLinearProjectsWorkspace(page, "all")
            }
            statusWorkspaces.forEach { ws ->
                val isSelected = activeWs == ws.id
                row(ws.name.shorten(SHORT_TITLE), null, picked = isSelected) {
                    if (!isSelected) actions.selectLinearProjectsWorkspace(page, ws.id)
                }
            }
        }
        val projects = page.projects
        if (projects == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading projects…", accent)
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshLinearProjects(page, force = true) }
            return
        }
        if (projects.isEmpty()) {
            note("No Linear projects found")
        } else {
            projects.forEach { proj ->
                val dot = when (proj.health) {
                    "onTrack" -> GOOD
                    "atRisk" -> AMBER
                    "offTrack" -> BAD
                    else -> null
                }
                row(proj.name.plain().shorten(SHORT_TITLE), proj.subtitle.shorten(SHORT_GIST), dot = dot) {
                    actions.open(Page.LinearProjectIssuesPage(proj))
                }
            }
        }
        if (page.hasMore) note("More items in Orca", MUTED)
        if (link.problem == null && !page.loading) {
            quiet("Refresh") { actions.refreshLinearProjects(page, force = true) }
        }
    }

    private fun linearProjectIssuesPage(page: Page.LinearProjectIssuesPage) {
        note(page.project.workspaceName ?: "Linear")
        title(page.project.name.plain().shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        page.partialErrors.forEach { err -> note(err, WARN) }
        val detail = page.detail
        if (detail != null) {
            note(detail.summary.detailSubtitle.shorten(SHORT_GIST))
            detail.latestUpdate?.plain()?.takeIf(String::isNotBlank)?.let {
                heading("Latest update")
                val updateCard = label(it.shorten(240), 13f, SOFT).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = GradientDrawable().apply {
                        cornerRadius = 16 * density
                        setColor(CARD)
                    }
                    val inset = (11 * density).toInt()
                    setPadding(inset, inset * 3 / 4, inset, inset * 3 / 4)
                }
                add(updateCard, 6)
            }
            if (detail.milestones.isNotEmpty()) {
                note("Milestones: ${detail.milestones.joinToString(", ")}", MUTED)
            }
        }
        val issues = page.issues
        if (issues == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading issues…", accent)
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshLinearProjectIssues(page, force = true) }
            return
        }
        if (issues.isEmpty()) {
            note("No issues in this project")
        } else {
            issues.forEach { issue ->
                val sub = listOfNotNull(issue.identifier, issue.stateName, issue.priorityLabel).joinToString(" · ")
                val dot = when (issue.stateType) {
                    "completed" -> GOOD
                    "started" -> accent
                    "canceled" -> BAD
                    else -> null
                }
                row(issue.title.plain().shorten(SHORT_TITLE), sub, dot = dot) {
                    actions.open(
                        Page.LinearIssuePage(project = null, identifier = issue.identifier).apply {
                            this.issue = issue
                            this.workspaceId = issue.workspaceId ?: page.project.workspaceId
                        },
                    )
                }
            }
        }
        if (page.hasMore) note("More items in Orca", MUTED)
        if (link.problem == null && !page.loading) {
            quiet("Refresh") { actions.refreshLinearProjectIssues(page, force = true) }
        }
    }

    private fun connectionSummary() = when {
        link.problem != null -> "Offline"
        link.searching -> "Searching…"
        link.connecting -> "Connecting…"
        link.isAway -> "Away (relay)"
        else -> "Home Wi-Fi"
    }

    private fun automationRow(bot: Bot, automation: Automation, now: Long) =
        row(automation.name.shorten(SHORT_TITLE), nextRun(automation, now)) { actions.open(Page.AutomationPage(bot, automation.id)) }

    private fun workerRow(bot: Bot, worker: BotWorker) {
        val status = when {
            worker.needsYou -> "Needs you"
            worker.working -> "Working"
            else -> "Running"
        }
        val dot = when {
            worker.needsYou -> AMBER
            worker.working -> accent
            else -> null
        }
        val sid = worker.sessionId
        if (sid != null) {
            row(worker.title.plain().shorten(SHORT_TITLE), status, dot = dot) {
                val asBot = Coder.asBot(bot.host, sid, worker.agent)
                actions.open(Page.ChatPage(asBot, worker.title.plain().shorten(SHORT_TITLE), sid).apply { tell = worker.needsYou })
            }
        } else {
            card("${worker.title.plain().shorten(SHORT_TITLE)}\n$status", CARD, Gravity.START, SOFT)
        }
    }

    private fun nextRun(automation: Automation, now: Long) = when {
        !automation.enabled -> "Paused"
        automation.nextRunAt in now..now + YEAR_MS -> "Next: " + DateUtils.formatDateTime(context, automation.nextRunAt, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL)
        else -> "When something happens"
    }

    private fun newAutomationPage(page: Page.NewAutomationPage) {
        note(page.bot.name)
        title("New automation")
        connection()
        page.problem?.let { note(it, WARN) }
        page.createdNote?.let { note(it, GOOD) }
        val prompt = page.prompt?.trim()?.ifEmpty { null }
        val displayName = page.name?.trim()?.ifEmpty { null } ?: prompt?.shorten(SHORT_TITLE)
        val schedulePresets = listOf(
            "Every 4h" to "0 */4 * * *",
            "Daily 9am" to "FREQ=DAILY;BYHOUR=9;BYMINUTE=0",
            "Weekdays 9am" to "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9;BYMINUTE=0",
        )
        val scheduleLabel = schedulePresets.firstOrNull { it.second == page.rrule }?.first ?: page.rrule
        if (page.creating) {
            note("Creating automation…", accent)
            return
        }
        if (page.confirming && prompt != null && link.problem == null) {
            heading("Review")
            infoRow(displayName ?: "Automation", scheduleLabel)
            card(prompt.plain().shorten(SHORT_LINE), CARD, Gravity.START, SOFT)
            strong("Yes, create") { actions.createAutomation(page) }
            quiet("Back") {
                page.confirming = false
                actions.redraw()
            }
            return
        }
        heading("Prompt")
        if (prompt != null) {
            card(prompt.plain().shorten(SHORT_LINE), CARD, Gravity.START, Color.WHITE)
        } else {
            note("What should ${page.bot.name} do?")
        }
        if (link.problem == null) {
            say(if (prompt == null) "Speak prompt" else "Edit prompt", presets = AUTOMATION_PROMPT_WORDS) {
                page.prompt = it
                page.problem = null
                page.createdNote = null
                page.confirming = false
            }
        }
        heading("Name")
        note(displayName ?: "Defaults to prompt")
        if (link.problem == null) {
            quiet(if (page.name.isNullOrBlank()) "Set name" else "Edit name") {
                actions.write(
                    initial = page.name.orEmpty(),
                    showPresets = false,
                    allowEmpty = true,
                    hintText = "Optional name",
                ) {
                    page.name = it.trim().ifEmpty { null }
                    page.problem = null
                    page.createdNote = null
                    page.confirming = false
                }
            }
        }
        heading("Schedule")
        schedulePresets.forEach { (label, rule) ->
            row(label, null, picked = page.rrule == rule) {
                page.rrule = rule
                page.problem = null
                page.createdNote = null
                page.confirming = false
                actions.redraw()
            }
        }
        if (prompt != null && link.problem == null) {
            strong("Review") {
                page.confirming = true
                page.problem = null
                scrollTo(0, 0)
                actions.redraw()
            }
        }
    }

    private fun automation(page: Page.AutomationPage) {
        val state = link.bots.find { it.bot.key == page.bot.key }
        val isWait = state?.waits.orEmpty().any { it.id == page.id }
        val found = (state?.automations.orEmpty() + state?.waits.orEmpty()).find { it.id == page.id }
        title(found?.name ?: "Automation")
        connection()
        if (found == null) return note(if (link.directory?.loading == true) "Loading…" else "This is gone")
        val now = System.currentTimeMillis()
        if (page.said == null || found.enabled) note(nextRun(found, now))
        if (found.lastRunAt > 0) {
            val how = when (found.lastStatus) {
                "completed", "dispatched" -> "Ran"
                "pending", "dispatching" -> "Starting"
                "dispatch_failed" -> "Failed"
                else -> "Skipped"
            }
            note("$how ${DateUtils.getRelativeTimeSpanString(found.lastRunAt, now, DateUtils.MINUTE_IN_MILLIS)}", if (how == "Failed") WARN else MUTED)
        }
        page.said?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        when {
            page.sending -> note("Sending…")
            page.confirmingDelete -> {
                note(if (isWait) "Cancel this scheduled wait?" else "Delete this automation?", WARN)
                strong(if (isWait) "Confirm cancel" else "Confirm delete") { actions.deleteAutomation(page) }
                quiet("Keep it") {
                    page.confirmingDelete = false
                    actions.redraw()
                }
            }
            else -> {
                strong("Run it now") { actions.runAutomation(page) }
                quiet(if (found.enabled) "Pause" else "Turn on") { actions.enableAutomation(page, !found.enabled) }
                if (link.problem == null) {
                    quiet(if (isWait) "Cancel wait" else "Delete", WARN) {
                        page.confirmingDelete = true
                        page.problem = null
                        actions.redraw()
                    }
                }
            }
        }
        val detail = page.detail
        if (detail != null || page.detailProblem != null || page.loadingDetail || link.problem == null) {
            heading("Details")
            if (page.loadingDetail) {
                note("Loading details…", accent)
            } else {
                page.detailProblem?.let { note(it, WARN) }
            }
            if (detail != null) {
                val meta = listOfNotNull(
                    detail.agentId?.let { "Agent: $it" },
                    detail.rrule?.let { if (detail.timezone != null) "$it (${detail.timezone})" else it },
                    detail.ownerLabel?.let { "Owner: $it" },
                )
                if (meta.isNotEmpty()) note(meta.joinToString(" · "))
                detail.prompt?.let { card(it.plain().shorten(SHORT_LINE), CARD, Gravity.START, SOFT) }
            }
            if (link.problem == null && !page.loadingDetail) {
                quiet("Refresh details") { actions.refreshAutomationDetail(page) }
            }
        }
        heading("Recent runs")
        page.runsProblem?.let { return note(it, WARN) }
        val runs = page.runs
        if (runs == null) {
            if (link.problem == null) note("Loading runs…")
            return
        }
        if (runs.isEmpty()) return note("No runs yet")
        runs.forEach { run ->
            val dot = when {
                run.needsYou -> AMBER
                run.failed -> BAD
                run.status == "completed" -> GOOD
                run.active -> accent
                else -> null
            }
            val triggerTag = when (run.trigger) {
                "manual" -> "Manual"
                "event" -> "Event"
                else -> null
            }
            val countTag = if (run.occurrenceCount > 1) "×${run.occurrenceCount}" else null
            val head = listOfNotNull(run.statusLabel, countTag, triggerTag).joinToString(" · ")
            val age = if (run.at > 0) {
                DateUtils.getRelativeTimeSpanString(run.at, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
            } else {
                null
            }
            val sub = listOfNotNull(age, run.snippet?.plain()?.shorten(SHORT_TITLE)).joinToString(" · ").ifEmpty { null }
            val sid = run.chatSessionId
            when {
                sid != null -> row(head, sub, dot = dot) {
                    actions.open(Page.ChatPage(page.bot, found.name.shorten(SHORT_TITLE), sid).apply { tell = run.needsYou })
                }
                run.error != null || run.output != null -> row(head, sub, dot = dot) {
                    actions.open(Page.AutomationRunPage(page.bot, found.name, run))
                }
                else -> infoRow(head, sub, dot = dot)
            }
        }
    }

    private fun automationRunPage(page: Page.AutomationRunPage) {
        val run = page.run
        val now = System.currentTimeMillis()
        val age = if (run.at > 0) {
            DateUtils.getRelativeTimeSpanString(run.at, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        } else {
            null
        }
        val triggerTag = when (run.trigger) {
            "manual" -> "Manual"
            "event" -> "Event"
            else -> "Scheduled"
        }
        note(listOfNotNull(page.automationName.shorten(SHORT_TITLE), triggerTag, age).joinToString(" · "))
        title(run.statusLabel)
        connection()
        run.error?.let { card(it.plain().shorten(MAX_LINE), CARD, Gravity.START, WARN) }
        run.output?.let { out ->
            heading("Output")
            val box = TextView(context).apply {
                text = out.plain().shorten(MAX_LINE)
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                setTextColor(SOFT)
                setLineSpacing(0f, 1.15f)
                background = GradientDrawable().apply {
                    cornerRadius = 14 * density
                    setColor(CARD)
                }
                val inset = (10 * density).toInt()
                setPadding(inset, inset, inset, inset)
            }
            add(box, 6)
        }
        val sid = run.chatSessionId
        if (sid != null) {
            strong("Open chat") {
                actions.open(Page.ChatPage(page.bot, page.automationName.shorten(SHORT_TITLE), sid).apply { tell = run.needsYou })
            }
        }
    }

    private fun suggestionRow(bot: Bot, suggestion: Suggestion) {
        val sub = suggestion.sourceLabel ?: suggestion.why.plain().shorten(SHORT_TITLE).ifEmpty { null }
        row(suggestion.title.plain().shorten(SHORT_TITLE), sub, dot = accent.takeIf { suggestion.isNew }) {
            actions.open(Page.SuggestionPage(bot, suggestion))
        }
    }

    private fun suggestionPage(page: Page.SuggestionPage) {
        page.suggestion.sourceLabel?.let { note(it) }
        title(page.suggestion.title.plain())
        connection()
        if (page.suggestion.why.isNotBlank()) text(page.suggestion.why.plain().shorten(MAX_LINE), 14f, SOFT)
        page.problem?.let { note(it, WARN) }
        if (page.sending) return note("Sending…")
        strong("Start it") { actions.startSuggestion(page) }
        quiet("Dismiss") { actions.dismissSuggestion(page) }
    }

    private fun searchChatsPage(page: Page.SearchChatsPage) {
        note(page.bot.name)
        title("Search chats")
        connection()
        page.problem?.let { note(it, WARN) }
        if (link.problem == null && !page.searching) {
            say(if (page.query == null) "Speak to search" else "Search again", presets = SEARCH_WORDS) {
                actions.searchChats(page, it)
            }
        }
        val query = page.query ?: return
        if (page.searching) return note("Searching “${query.shorten(SHORT_TITLE)}”…", accent)
        val results = page.results ?: return
        if (results.isEmpty()) return note("No chats match “${query.shorten(SHORT_TITLE)}”")
        heading(if (results.size == 1) "1 match" else "${results.size} matches")
        results.forEach { chat ->
            val line = listOfNotNull(
                when {
                    chat.closed -> "Closed"
                    chat.needsYou -> "Asks you something"
                    chat.working -> "Working"
                    chat.isHome -> "Home chat"
                    chat.origin == "automation" -> "Automation"
                    else -> null
                },
                "Home chat".takeIf { chat.closed && chat.isHome },
            ).joinToString(" · ").ifEmpty { null }
            val dot = if (chat.closed) null else if (chat.needsYou) AMBER else accent.takeIf { chat.working }
            row(chat.title.shorten(SHORT_TITLE), line, dot = dot) {
                actions.open(Page.ChatPage(page.bot, if (chat.isHome && !chat.closed) "Home chat" else chat.title, chat.sessionId))
            }
            if (link.problem == null && AGENT_SESSION_ID_PATTERN.matches(chat.sessionId)) {
                if (page.revealingSessionId == chat.sessionId) {
                    note("Opening in Orca…", accent)
                } else {
                    quiet("Open in Orca") { actions.revealAgentSession(page, chat.sessionId) }
                }
            }
        }
        if (page.more > 0) note("${page.more} more in Orca")
    }

    private fun memoryPage(page: Page.MemoryPage) {
        note(page.bot.name)
        title("Memory")
        connection()
        page.savedNote?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        page.draft?.let { draft ->
            text("“$draft”", 15f)
            if (page.saving) {
                note("Saving…", accent)
            } else if (link.problem == null) {
                strong("Save to memory") { actions.rememberFact(page, draft) }
            }
        }
        if (link.problem == null && !page.saving) {
            say(if (page.draft == null) "Remember something" else "Say again", presets = MEMORY_WORDS) {
                page.draft = it
                page.savedNote = null
                page.problem = null
            }
        }
        val facts = page.facts
        if (facts != null && facts.isNotEmpty()) {
            heading("Remembered (${facts.size})")
            facts.take(12).forEach { fact ->
                val sub = listOfNotNull(fact.date, fact.source?.let { "from $it" }).joinToString(" · ").ifEmpty { null }
                if (link.problem == null) {
                    row(fact.text.plain().shorten(SHORT_GIST), sub) {
                        page.confirmingForget = if (page.confirmingForget == fact.text) null else fact.text
                        actions.redraw()
                    }
                    when {
                        page.forgetting == fact.text -> note("Forgetting…", accent)
                        page.rewording == fact.text -> note("Updating…", accent)
                        page.confirmingForget == fact.text -> {
                            quiet("Reword") {
                                actions.write(MEMORY_WORDS) { updated ->
                                    actions.rewordMemoryFact(page, fact.text, updated)
                                }
                            }
                            strong("Forget this fact") { actions.forgetMemoryFact(page, fact.text) }
                            quiet("Cancel") {
                                page.confirmingForget = null
                                actions.redraw()
                            }
                        }
                    }
                } else {
                    infoRow(fact.text.plain().shorten(SHORT_GIST), sub)
                }
            }
        }
        if (page.bot.folderWorkspaceId != null && link.problem == null) {
            heading("Notes")
            row("Persona (SOUL.md)", "Bot instructions & style") {
                actions.open(Page.BotNotePage(page.bot, "SOUL.md", "Persona"))
            }
            page.topics.orEmpty().take(8).forEach { file ->
                row(file.removeSuffix(".md").replace('-', ' ').replace('_', ' '), "memory/$file") {
                    actions.open(Page.BotNotePage(page.bot, "memory/$file", file.removeSuffix(".md")))
                }
            }
        }
        val tidy = page.tidyUp
        if (tidy != null) {
            heading("Tidy-up")
            val now = System.currentTimeMillis()
            val lastMeta = if (tidy.lastAt > 0) {
                val age = DateUtils.getRelativeTimeSpanString(tidy.lastAt, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
                listOfNotNull(tidy.lastSummary, "Undone".takeIf { tidy.lastUndone }, age).joinToString(" · ")
            } else {
                null
            }
            note(listOfNotNull(tidy.scheduleLabel, lastMeta).joinToString(" · "))
            tidy.error?.let { note(it, WARN) }
            if (link.problem == null) {
                when {
                    page.tidying || tidy.running -> note("Tidying memory…", accent)
                    page.confirmingUndoTidy && tidy.lastRowId != null -> {
                        strong("Yes, undo tidy-up") { actions.undoTidyUp(page, tidy.lastRowId) }
                        quiet("Cancel") {
                            page.confirmingUndoTidy = false
                            actions.redraw()
                        }
                    }
                    else -> {
                        quiet("Tidy up now") { actions.tidyUpNow(page) }
                        if (tidy.lastRowId != null && !tidy.lastUndone) {
                            quiet("Undo last tidy-up", WARN) {
                                page.confirmingUndoTidy = true
                                actions.redraw()
                            }
                        }
                    }
                }
            }
        }
        val rows = page.rows
        if (rows == null) {
            if (page.problem == null && link.problem == null) note("Loading memory…")
            return
        }
        if (rows.isEmpty()) return note("No recent memory changes")
        heading("Recent changes")
        val now = System.currentTimeMillis()
        rows.take(12).forEach { change ->
            val age = if (change.at > 0) {
                DateUtils.getRelativeTimeSpanString(change.at, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
            } else {
                null
            }
            val sub = listOfNotNull(change.byLabel, age).joinToString(" · ")
            val dot = when {
                change.isAddition -> GOOD
                change.isRemoval -> BAD
                else -> accent
            }
            if (change.undoable && link.problem == null) {
                row(change.summary.plain().shorten(SHORT_GIST), sub, dot = dot) {
                    page.confirmingUndo = if (page.confirmingUndo == change.id) null else change.id
                    actions.redraw()
                }
                when {
                    page.undoing == change.id -> note("Undoing…", accent)
                    page.confirmingUndo == change.id -> {
                        strong("Undo this change") { actions.undoMemoryChange(page, change.id) }
                        quiet("Cancel") {
                            page.confirmingUndo = null
                            actions.redraw()
                        }
                    }
                }
            } else {
                infoRow(change.summary.plain().shorten(SHORT_GIST), sub, dot = dot)
            }
        }
    }

    private fun botNotePage(page: Page.BotNotePage) {
        note("${page.bot.name} · ${page.relativePath}")
        title(page.heading.shorten(SHORT_TITLE))
        connection()
        val content = page.content
        page.problem?.let {
            if (content != null) note(it, WARN) else return note(it, WARN)
        }
        if (page.missing) return note("No ${page.relativePath} yet")
        if (content == null) return note(if (link.problem == null) "Loading note…" else "")
        card(content.plain().shorten(MAX_NOTE), CARD, Gravity.START, Color.WHITE)
    }

    private fun toolsPage(page: Page.ToolsPage) {
        note(page.bot.name)
        title("Tools & MCP")
        page.toolsContext?.let { ctx ->
            val ctxLine = listOfNotNull(
                ctx.agent?.let { agentDisplayName(it) },
                humanizePlatform(ctx.platform),
                ctx.folder?.split('/', '\\')?.lastOrNull { it.isNotBlank() },
            ).joinToString(" · ")
            if (ctxLine.isNotEmpty()) note(ctxLine, MUTED)
        }
        connection()
        page.problem?.let { note(it, WARN) }
        val view = page.tools
        if (view == null) {
            if (page.problem == null && link.problem == null) note("Loading tools…")
            return
        }
        val problems = page.problems
        if (view.own.isNotEmpty()) {
            when {
                page.checking -> {
                    note("Checking health…", accent)
                    if (link.problem == null) {
                        quiet("Cancel check") { actions.cancelBotToolCheck(page) }
                    }
                }
                problems == null -> Unit
                problems.isEmpty() -> note("All ${view.own.size} tools healthy", GOOD)
                else -> note(if (problems.size == 1) "1 tool needs attention" else "${problems.size} tools need attention", WARN)
            }
            heading("Bot tools")
            view.own.forEach { tool ->
                val prob = problems?.get(tool.name)
                val dot = when {
                    prob?.kind == "failed" -> BAD
                    prob != null || tool.keyMissing -> AMBER
                    problems != null -> GOOD
                    else -> null
                }
                val sub = prob?.message?.let { redactEmbeddedUrls(it) }
                    ?: "Saved key missing".takeIf { tool.keyMissing }
                    ?: tool.detail?.shorten(SHORT_TITLE)
                val isSelected = page.selectedToolName == tool.name
                row(tool.name.shorten(SHORT_TITLE), sub, dot = dot, picked = true.takeIf { isSelected }) {
                    if (link.problem == null) actions.selectBotTool(page, tool.name)
                }
                if (isSelected) {
                    if (page.loadingToolDetails) {
                        note("Loading details…", accent)
                    } else {
                        page.selectedToolSignIn?.stateLabel?.let { stateLabel ->
                            val ink = when (page.selectedToolSignIn?.status) {
                                "done" -> GOOD
                                "failed" -> WARN
                                else -> accent
                            }
                            note("Sign-in: $stateLabel", ink)
                        }
                        page.selectedToolDetails?.takeIf { it.name == tool.name }?.let { d ->
                            val detailLines = listOfNotNull(
                                displayVersion(d.version)?.let { "Version: $it" },
                                "Transport: ${d.transport}",
                                d.url?.let { "URL: ${redactUrlForDisplay(it).shorten(SHORT_GIST)}" },
                                d.command?.let { cmd ->
                                    val args = redactArgsForDisplay(d.args)
                                    "Cmd: ${redactInlineSecrets(cmd)}${if (args.isNotEmpty()) " $args" else ""}".shorten(SHORT_GIST)
                                },
                                d.headers.takeIf { it.isNotEmpty() }?.let { hdrs ->
                                    "Headers:\n" + hdrs.joinToString("\n") { "  ${if (it.configured) "✓" else "○"} ${it.key}" }
                                },
                                d.env.takeIf { it.isNotEmpty() }?.let { envs ->
                                    "Env:\n" + envs.joinToString("\n") { "  ${if (it.configured) "✓" else "○"} ${it.key}" }
                                },
                            )
                            if (detailLines.isNotEmpty()) infoCard(detailLines.joinToString("\n"))
                        }
                    }
                }
            }
            if (link.problem == null && !page.checking) {
                quiet("Check health") { actions.checkBotTools(page) }
            }
        } else if (view.inherited.isEmpty()) {
            note("No MCP tools configured")
        }
        if (view.inherited.isNotEmpty()) {
            heading("From computer")
            view.inherited.forEach { tool ->
                infoRow(tool.name.shorten(SHORT_TITLE), tool.detail)
            }
        }
        val hostMcp = view.hostMcpServers
        val google = page.googleStatus
        if ((hostMcp != null || google != null) && link.problem == null) {
            heading("Sharing")
            if (hostMcp != null) {
                if (page.togglingHostMcp) {
                    note("Saving…", accent)
                } else {
                    row(
                        "Host MCP servers",
                        if (hostMcp) "Uses computer's MCP servers" else "Bot's own tools only",
                        picked = hostMcp,
                    ) {
                        actions.setBotHostMcp(page, !hostMcp)
                    }
                }
            }
            if (google != null) {
                val botEntry = google.bots.firstOrNull { it.id == page.bot.id }
                val currentlyOn = botEntry != null
                val botAccounts = botEntry?.accounts
                if (page.updatingGoogleBot) {
                    note("Saving Google access…", accent)
                } else {
                    val sub = when {
                        !currentlyOn -> "Off"
                        botAccounts == null -> "All Google accounts"
                        botAccounts.size == 1 -> botAccounts.first().shorten(28)
                        else -> "${botAccounts.size} Google accounts"
                    }
                    row("Google access", sub, picked = currentlyOn) {
                        actions.toggleBotGoogleAccess(page, !currentlyOn)
                    }
                }
            }
        }
        val hasAnyIntegration = page.githubState != null ||
            page.linearState != null ||
            page.slackState != null ||
            page.composioStatus != null ||
            page.composioKeyInfo != null ||
            page.composioConnections.isNotEmpty() ||
            page.composioApps.isNotEmpty() ||
            page.googleSetup != null ||
            page.integrationErrors.isNotEmpty()
        heading("Integrations")
        if (link.problem == null) {
            if (page.loadingIntegrations) {
                note("Loading integrations…", accent)
            } else {
                quiet(if (hasAnyIntegration) "Reload integrations" else "Load integrations") {
                    actions.loadBotIntegrations(page)
                }
            }
        }
        if (page.integrationErrors.isNotEmpty()) {
            page.integrationErrors.entries.take(6).forEach { (connector, err) ->
                val label = connector.replaceFirstChar(Char::uppercase).shorten(24)
                note("$label: ${err.shorten(SHORT_GIST)}", WARN)
            }
        }
        page.githubState?.let { gh ->
            if (!gh.ok) {
                infoRow("GitHub", gh.error ?: "Error", dot = BAD)
            } else {
                val isDefault = gh.defaultBotId == page.bot.id
                val otherDefaultName = gh.defaultBotId?.takeIf { it != page.bot.id }?.let { id ->
                    link.bots.firstOrNull { it.bot.id == id }?.bot?.name ?: id
                }
                val ghSub = listOfNotNull(
                    gh.account,
                    gh.ghStatus,
                    "IP blocked".takeIf { gh.ipAllowListBlocked },
                    when {
                        isDefault -> "Default"
                        otherDefaultName != null -> "Default: $otherDefaultName"
                        else -> null
                    },
                ).joinToString(" · ").ifEmpty { "Connected" }
                infoRow("GitHub", ghSub, dot = if (gh.ipAllowListBlocked) WARN else GOOD)
                if (link.problem == null) {
                    if (page.updatingIntegration) {
                        note("Updating default…", accent)
                    } else {
                        quiet(if (isDefault) "Clear default" else "Make default") {
                            actions.setBotGitHubDefault(page, if (isDefault) null else page.bot.id, null)
                        }
                    }
                }
            }
        }
        page.linearState?.let { lin ->
            if (!lin.ok) {
                infoRow("Linear", lin.error ?: "Error", dot = BAD)
            } else if (lin.workspaces.isEmpty()) {
                infoRow("Linear", "No workspaces", dot = MUTED)
            } else {
                lin.workspaces.take(4).forEach { ws ->
                    val isDefault = ws.defaultBotId == page.bot.id
                    val otherDefaultName = ws.defaultBotId?.takeIf { it != page.bot.id }?.let { id ->
                        link.bots.firstOrNull { it.bot.id == id }?.bot?.name ?: id
                    }
                    val sub = listOfNotNull(
                        "Installed".takeIf { ws.installed },
                        ws.userName,
                        when {
                            isDefault -> "Default"
                            otherDefaultName != null -> "Default: $otherDefaultName"
                            else -> null
                        },
                    ).joinToString(" · ").ifEmpty { "Linked" }
                    infoRow("Linear · ${ws.name.shorten(20)}", sub, dot = if (ws.installed) GOOD else MUTED)
                    if (link.problem == null && !page.updatingIntegration) {
                        quiet(if (isDefault) "Clear default" else "Make default") {
                            actions.setBotLinearDefault(page, ws.workspaceId, if (isDefault) null else page.bot.id)
                        }
                    }
                }
            }
        }
        page.slackState?.let { sl ->
            if (!sl.ok) {
                infoRow("Slack", sl.error ?: "Error", dot = BAD)
            } else {
                val sub = listOfNotNull(
                    sl.state,
                    sl.teamName,
                    sl.teamCount.takeIf { it > 1 }?.let { "$it teams" },
                ).joinToString(" · ").ifEmpty { "Configured" }
                val slackDot = when (sl.state) {
                    "installed" -> GOOD
                    "grant_expired" -> WARN
                    "created", "uncertain" -> AMBER
                    else -> null
                }
                infoRow("Slack", sub, dot = slackDot)
            }
        }
        page.composioStatus?.let { cs ->
            val csSub = listOfNotNull(
                cs.keyState,
                "added".takeIf { cs.added },
                "${page.composioConnections.size} conn".takeIf { page.composioConnections.isNotEmpty() },
                "${page.composioApps.size} apps".takeIf { page.composioApps.isNotEmpty() },
            ).joinToString(" · ")
            infoRow("Composio", csSub, dot = AMBER.takeIf { cs.retryAt != null })
        }
        page.composioKeyInfo?.let { ki ->
            val keyLines = listOfNotNull(
                "Key: ${ki.keyState}",
                ki.hint?.takeIf { it.isNotBlank() }?.let { "Ends in: …${it.takeLast(4)}" },
                when {
                    ki.eventsHere && ki.eventsElsewhere -> "Events: here & elsewhere"
                    ki.eventsHere -> "Events: here"
                    ki.eventsElsewhere -> "Events: elsewhere"
                    else -> null
                },
            )
            infoCard(keyLines.joinToString("\n"))
        }
        page.composioLimitNote?.let { msg ->
            val lower = msg.lowercase(Locale.ROOT)
            val ink = if (listOf("limit", "error", "fail", "wait").any { it in lower }) WARN else GOOD
            note(msg, ink)
        }
        if (link.problem == null && page.composioStatus != null && !page.updatingIntegration) {
            quiet("Check limit") { actions.checkBotComposioLimit(page) }
        }
        if (page.composioConnections.isNotEmpty()) {
            page.composioConnections.take(4).forEach { conn ->
                val sub = listOfNotNull(conn.app, conn.status, conn.label).joinToString(" · ")
                infoRow(conn.name.shorten(SHORT_TITLE), sub)
            }
        }
        if (page.composioApps.isNotEmpty()) {
            note("Apps: ${page.composioApps.take(6).joinToString(", ") { it.name.shorten(18) }}", MUTED)
        }
        page.googleSetup?.let { gs ->
            val gsSub = listOfNotNull(
                gs.status ?: if (gs.hasRun) "In progress" else "Not started",
                gs.blocker?.let { "Blocked: $it" },
                "Key missing".takeIf { gs.keyMissing },
            ).joinToString(" · ")
            infoRow(
                "Google setup",
                gsSub,
                dot = when {
                    gs.keyMissing || gs.blocker != null -> WARN
                    gs.status == "done" -> GOOD
                    else -> null
                },
            )
        }
    }

    private fun groupsPage(page: Page.GroupsPage) {
        page.host.name.ifEmpty { null }?.let { note(it) }
        title("Group chats")
        connection()
        if (link.problem == null && link.bots.any { it.bot.host.id == page.host.id }) {
            quiet("New group") { actions.open(Page.NewGroupPage(page.host)) }
        }
        val loadedGroups = page.groups
        page.problem?.let {
            if (loadedGroups != null) note(it, WARN) else return note(it, WARN)
        }
        if (loadedGroups == null) return note(if (link.problem == null) "Loading groups…" else "")
        val all = loadedGroups
            .sortedWith(compareBy<dev.orcawatch.orca.BotGroup>({ it.sidebarOrder?.toLong() ?: Long.MIN_VALUE }, { -it.createdAt }))
        if (all.isEmpty()) return note("No group chats yet")
        all.forEachIndexed { idx, group ->
            val preview = group.latestText?.plain()?.shorten(SHORT_TITLE)?.let { line ->
                if (group.latestAuthor != null) "${group.latestAuthor}: $line" else "You: $line"
            }
            val botsLabel = if (group.memberCount == 1) "1 bot" else "${group.memberCount} bots"
            val threadsLabel = when (val n = group.threads.size) {
                0 -> null
                1 -> "1 thread"
                else -> "$n threads"
            }
            val sub = listOfNotNull(botsLabel, threadsLabel, preview).joinToString(" · ")
            row(group.name.shorten(SHORT_TITLE), sub) {
                actions.open(Page.GroupChatPage(page.host, group))
            }
            if (link.problem == null && all.size > 1) {
                if (page.reorderingGroupId == group.id) {
                    note("Reordering…", accent)
                } else if (page.reorderingGroupId == null) {
                    pillPair(
                        firstLabel = "Up",
                        firstActive = false,
                        firstEnabled = idx > 0,
                        onFirst = { actions.reorderBotGroup(page, group.id, idx - 1) },
                        secondLabel = "Down",
                        secondActive = false,
                        secondEnabled = idx < all.lastIndex,
                        onSecond = { actions.reorderBotGroup(page, group.id, idx + 1) },
                    )
                }
            }
        }
    }

    private fun newGroupPage(page: Page.NewGroupPage) {
        page.host.name.ifEmpty { null }?.let { note(it) }
        title("New group")
        connection()
        page.problem?.let { note(it, WARN) }
        val hostBots = link.bots.map { it.bot }.filter { it.host.id == page.host.id }
        if (hostBots.isEmpty()) return note("No bots on this computer")
        heading("Bots (${page.pickedIds.size})")
        hostBots.forEach { bot ->
            val picked = bot.id in page.pickedIds
            row(bot.name.shorten(SHORT_TITLE), null, picked = picked) {
                if (picked) page.pickedIds.remove(bot.id) else page.pickedIds.add(bot.id)
                page.problem = null
                actions.redraw()
            }
        }
        heading("Name")
        page.draft?.let { text("“$it”", 15f) }
        if (link.problem == null && !page.creating) {
            say(if (page.draft == null) "Name group" else "Rename", presets = GROUP_NAME_WORDS) {
                page.draft = it
                page.problem = null
            }
        }
        val name = page.draft?.trim()?.ifEmpty { null }
        if (page.creating) {
            note("Creating group…", accent)
        } else if (link.problem == null && name != null && page.pickedIds.isNotEmpty()) {
            strong("Create group") { actions.createGroup(page, name, page.pickedIds.toList()) }
        }
    }

    private fun groupChatPage(page: Page.GroupChatPage) {
        val group = page.group
        val activeThread = page.threadId?.let { id -> group.threads.find { it.id == id } }
        val botsLabel = if (group.memberCount == 1) "1 bot" else "${group.memberCount} bots"
        val headerSub = if (page.threadId == null) {
            botsLabel
        } else {
            val threadLabel = activeThread?.title?.shorten(SHORT_TITLE) ?: "New thread"
            "$botsLabel · $threadLabel"
        }
        note(headerSub)
        title(group.name.shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        val transcript = page.transcript
        if (transcript == null) {
            if (page.problem == null && link.problem == null) note("Loading room…")
            return
        }
        if (transcript.lines.isEmpty()) {
            note("No messages yet")
        } else {
            transcript.lines.forEach { line ->
                val text = if (line.mine) line.text.plain().shorten(MAX_LINE) else "${line.author}: ${line.text.plain().shorten(MAX_LINE)}"
                val color = when {
                    line.error -> WARN
                    line.working -> accent
                    else -> Color.WHITE
                }
                val opId = line.operationId?.takeIf { !line.mine && link.problem == null }
                card(
                    text,
                    if (line.mine) tint(0.36f) else CARD,
                    if (line.mine) Gravity.END else Gravity.START,
                    color,
                    onTap = opId?.let { id -> { actions.loadGroupTurnRows(page, id) } },
                )
            }
            if (link.problem == null && transcript.lines.any { !it.mine && it.operationId != null }) {
                note("Tap a bot reply for turn details", MUTED)
            }
        }
        if (page.loadingTurnRows) {
            note("Loading turn details…", accent)
        } else {
            val turnRows = page.expandedTurnRows
            if (page.expandedTurnOpId != null && turnRows != null) {
                heading("Turn details")
                if (turnRows.isEmpty()) {
                    note("No turn rows", MUTED)
                } else {
                    turnRows.take(12).forEach { r ->
                        val label = listOfNotNull(
                            r.toolName ?: r.kind.replace('-', ' ').replaceFirstChar(Char::uppercase),
                            r.role,
                        ).joinToString(" · ")
                        infoRow(label.shorten(SHORT_TITLE), r.text?.plain()?.shorten(SHORT_GIST))
                    }
                    if (turnRows.size > 12) note("+${turnRows.size - 12} more rows", MUTED)
                }
                quiet("Close details") {
                    page.expandedTurnOpId = null
                    page.expandedTurnRows = null
                    actions.redraw()
                }
            }
        }
        page.draft?.let { words ->
            text("“$words”", 15f)
            if (page.sending) {
                note("Sending…", accent)
            } else if (link.problem == null) {
                strong("Send") { actions.sendGroupMessage(page, words) }
            }
        }
        if (link.problem == null && !page.sending) {
            say(if (page.draft == null) "Speak" else "Say again") {
                page.draft = it
                page.problem = null
            }
            if (transcript.anyWorking) {
                if (page.stopping) note("Stopping…", accent)
                else quiet("Stop", WARN) { actions.stopGroup(page) }
            }
            quiet("Refresh") { actions.refreshGroup(page) }
            if (group.threads.isNotEmpty() || page.threadId != null) {
                heading("Threads")
                row("Main room", null, picked = page.threadId == null) {
                    actions.selectGroupThread(page, null)
                }
                group.threads.take(MAX_GROUP_THREADS).forEach { thread ->
                    row(thread.title?.shorten(SHORT_TITLE) ?: "New thread", null, picked = page.threadId == thread.id) {
                        actions.selectGroupThread(page, thread.id)
                    }
                }
            }
            if (page.threadId != null) {
                if (page.renamingThread) {
                    note("Renaming thread…", accent)
                } else {
                    quiet("Rename thread") {
                        actions.write(THREAD_NAME_WORDS) { actions.renameGroupThread(page, it) }
                    }
                }
            }
            if (page.creatingThread) {
                note("Starting thread…", accent)
            } else {
                quiet("New thread") { actions.newGroupThread(page) }
            }
            heading("Room")
            if (page.updatingRoom) {
                note("Saving…", accent)
            } else {
                val allReply = group.replyMode == "all"
                row(
                    "Who replies",
                    group.replyModeLabel,
                    picked = allReply,
                ) {
                    actions.setGroupReplyMode(page, mentionsOnly = allReply)
                }
            }
            when {
                page.deletingRoom -> note("Deleting…", accent)
                page.confirmingDelete -> {
                    note("Delete “${group.name.shorten(SHORT_TITLE)}”?", WARN)
                    strong("Confirm delete") { actions.deleteGroup(page) }
                    quiet("Keep it") {
                        page.confirmingDelete = false
                        actions.redraw()
                    }
                }
                else -> quiet("Delete group", WARN) {
                    page.confirmingDelete = true
                    page.problem = null
                    actions.redraw()
                }
            }
        }
    }

    private fun vaultPage(page: Page.VaultPage) {
        title("Past sessions")
        connection()
        page.problem?.let { note(it, WARN) }
        val searchStatus = page.searchStatus
        if (searchStatus != null) {
            note("Index: ${searchStatus.summaryLabel}", if (searchStatus.phase == "degraded") WARN else MUTED)
        } else {
            page.searchStatusError?.let { note("Index: $it", WARN) }
        }
        if (link.problem == null) {
            say(if (page.query == null) "Search" else "Search again", presets = VAULT_SEARCH_WORDS) {
                actions.searchVault(page, it)
            }
        }
        val q = page.query
        if (q != null) {
            note("Searching “${q.shorten(SHORT_TITLE)}”", accent)
            quiet("Clear search") { actions.searchVault(page, null) }
            if (page.searching) return note("Searching…", accent)
            page.searchNotice?.let { return note(it, WARN) }
            val hits = page.results ?: return
            if (hits.isEmpty()) return note("No matching sessions")
            note(if (hits.size == 1) "1 match" else "${hits.size} matches")
            hits.forEach { session -> vaultRow(session, page.resolvedTitles) }
            return
        }
        val all = page.sessions ?: return note(if (link.problem == null) "Loading sessions…" else "")
        if (all.isEmpty()) {
            note("No past sessions yet")
        } else {
            all.forEach { session -> vaultRow(session, page.resolvedTitles) }
        }
        if (link.problem == null) {
            quiet("Refresh") { actions.refreshVault(page) }
            quiet("Index status") { actions.refreshVaultSearchStatus(page) }
        }
    }

    private fun skillsPage(page: Page.SkillsPage) {
        note(page.bot.name)
        title("Skills")
        connection()
        page.problem?.let { note(it, WARN) }
        val skills = page.skills
        val scan = page.scannedSkillProjects
        if (skills == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading skills…", accent)
        } else if (skills.isEmpty()) {
            if (scan == null || (scan.ownSkills.isEmpty() && scan.projects.isEmpty())) note("No skills installed")
        } else {
            skills.forEach { s ->
                val sub = s.subtitle.ifEmpty { s.description?.shorten(SHORT_GIST) }?.shorten(SHORT_GIST)
                infoRow(s.name.shorten(SHORT_TITLE), sub)
            }
        }
        if (scan != null) {
            if (scan.ownSkills.isNotEmpty()) {
                heading("Own skills (${scan.ownSkills.size})")
                val summary = scan.ownSkills.take(12).joinToString(", ") { it.shorten(28) } +
                    (if (scan.ownSkills.size > 12) " (+${scan.ownSkills.size - 12})" else "")
                infoCard(summary)
            }
            if (scan.projects.isNotEmpty()) {
                heading("Project skills")
                scan.projects.take(10).forEach { proj ->
                    val statusLabel = proj.status.replace('-', ' ').replace('_', ' ').replaceFirstChar(Char::uppercase)
                    val listText = if (proj.skills.isEmpty()) {
                        "0 skills"
                    } else {
                        proj.skills.take(4).joinToString(", ") +
                            (if (proj.skills.size > 4) " (+${proj.skills.size - 4})" else "")
                    }
                    val dot = when (proj.status.lowercase(Locale.ROOT)) {
                        "ok", "found", "linked", "ready", "local" -> GOOD
                        "missing", "error", "unavailable" -> WARN
                        else -> MUTED
                    }
                    infoRow(proj.name.shorten(SHORT_TITLE), "$statusLabel · $listText".shorten(SHORT_GIST), dot = dot)
                }
                if (scan.projects.size > 10) note("+${scan.projects.size - 10} more projects", MUTED)
            }
        }
        if (link.problem == null && !page.loading) {
            quiet("Refresh") { actions.refreshSkills(page) }
        }
    }

    private fun vaultRow(session: dev.orcawatch.orca.VaultSession, resolvedTitles: Map<String, String>) {
        val meta = listOfNotNull(
            session.agentName,
            session.folder?.shorten(SHORT_TITLE),
            session.branch?.shorten(SHORT_TITLE),
            "${session.messageCount} msgs".takeIf { session.messageCount > 0 },
        ).joinToString(" · ")
        val sub = session.snippet?.plain()?.shorten(SHORT_TITLE)?.let { "$meta · $it" } ?: meta
        val key = "${session.agent.trim().lowercase(Locale.ROOT)}:${session.id.trim()}"
        val resolved = resolvedTitles[key]
        val displayTitle = resolved ?: session.title
        row(displayTitle.plain().shorten(SHORT_TITLE), sub) {
            actions.open(Page.VaultSessionPage(session).apply { this.resolvedTitle = resolved })
        }
    }

    private fun artifactsPage(page: Page.ArtifactsPage) {
        note("This computer")
        title("Shared artifacts")
        connection()
        page.problem?.let { note(it, WARN) }
        when (page.result) {
            null -> if (page.loading || (page.problem == null && link.problem == null)) note("Loading artifacts…")
            dev.orcawatch.orca.ArtifactListPage.Disabled -> note("Shared artifacts are disabled in Orca")
            dev.orcawatch.orca.ArtifactListPage.ReconnectRequired -> note("Sign in again in Orca to view artifacts", WARN)
            dev.orcawatch.orca.ArtifactListPage.Unconfigured -> note("Artifacts aren't configured in Orca")
            is dev.orcawatch.orca.ArtifactListPage.Ok -> {
                if (page.items.isEmpty()) {
                    note("No shared artifacts")
                } else {
                    page.items.forEach { a ->
                        infoRow(a.displayName.shorten(SHORT_TITLE), a.subtitle)
                    }
                    if (page.loadingMore) {
                        note("Loading more…", accent)
                    } else if (page.nextCursor != null && link.problem == null) {
                        quiet("Load more") { actions.refreshArtifacts(page, cursor = page.nextCursor) }
                    }
                }
            }
        }
        if (link.problem == null && !page.loading && !page.loadingMore) {
            quiet("Refresh") { actions.refreshArtifacts(page, cursor = null) }
        }
    }

    private fun vaultSessionPage(page: Page.VaultSessionPage) {
        val s = page.session
        val displayTitle = page.resolvedTitle ?: s.title
        note(s.agentName)
        title(displayTitle.plain().shorten(SHORT_TITLE))
        connection()
        val details = listOfNotNull(
            s.folder?.let { "Folder: $it" },
            s.branch?.let { "Branch: ${it.shorten(SHORT_TITLE)}" },
            s.model?.let { "Model: $it" },
            if (s.messageCount > 0) "${s.messageCount} messages" else null,
        )
        if (details.isNotEmpty()) {
            card(details.joinToString("\n"), CARD, Gravity.START, MUTED)
        }
        val sid = s.structuredSessionId
        if (sid != null && link.problem == null) {
            strong("Open chat") {
                actions.open(Page.ChatPage(Coder.asBot(s.host, sid, s.agent), displayTitle.plain().shorten(SHORT_TITLE), sid))
            }
        }
        if (s.filePath != null && link.problem == null) {
            if (page.loadingHandoff) {
                note("Preparing handoff…", accent)
            } else {
                quiet(if (page.handoffPrompts != null) "Regenerate handoff" else "Handoff prompt") { actions.prepareVaultHandoff(page) }
            }
            if (page.preparingResume) {
                note("Preparing resume…", accent)
            } else {
                quiet("Prepare resume") { actions.prepareVaultResume(page, fork = false) }
                quiet("Prepare fork") { actions.prepareVaultResume(page, fork = true) }
            }
        }
        if (link.problem == null && page.transcriptMessages.isEmpty()) {
            if (page.loadingTranscript) {
                note("Loading transcript…", accent)
            } else {
                quiet("Read transcript") { actions.loadVaultTranscript(page, older = false) }
            }
        }
        if (page.transcriptMessages.isNotEmpty()) {
            heading("Transcript")
            page.transcriptMessages.takeLast(6).forEach { msg ->
                val mine = msg.role == "user"
                val body = msg.text.plain().ifEmpty {
                    msg.toolNames.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "Tools: $it" }.orEmpty()
                }
                if (body.isNotEmpty()) {
                    val label = if (mine) body.shorten(MAX_LINE) else "${s.agentName}: ${body.shorten(MAX_LINE)}"
                    card(label, if (mine) tint(0.36f) else CARD, if (mine) Gravity.END else Gravity.START, Color.WHITE)
                }
            }
            if (link.problem == null) {
                if (page.loadingTranscript) {
                    note("Loading older…", accent)
                } else if (page.transcriptHasMore) {
                    quiet("Load older") { actions.loadVaultTranscript(page, older = true) }
                }
            }
        }
        page.resumeResult?.let { rr ->
            val lines = listOfNotNull(
                if (rr.forkedSessionId != null) "Fork ready" else "Resume ready",
                rr.forkedAgent?.let { "Agent: ${agentDisplayName(it)}" },
                rr.forkedSessionId?.let { "Session: ${it.take(16)}" },
                if (rr.useRealCodexHome) "Uses real Codex home" else rr.substituteCodexHome?.let { "Uses substitute home" },
            )
            infoCard(lines.joinToString("\n"), ink = GOOD)
        }
        page.handoffError?.let { note(it, WARN) }
        page.handoffPrompts?.let { hp ->
            heading("Handoff prompt")
            val focused = hp.focused
            val full = hp.full
            if (focused != null) {
                infoCard(focused.shorten(500))
                if (focused.length > 500) {
                    note("More in Orca")
                }
            }
            if (full != null) {
                note("Full prompt available on desktop")
            } else if (focused == null) {
                note("Not available for this session")
            }
        }
        s.snippet?.plain()?.ifEmpty { null }?.let { snip ->
            heading("Match")
            card(snip.shorten(MAX_LINE), CARD, Gravity.START, Color.WHITE)
        }
        if (s.preview.isNotEmpty()) {
            heading("Preview")
            s.preview.forEach { msg ->
                val mine = msg.role == "user"
                val text = if (mine) msg.text.plain().shorten(MAX_LINE) else "${s.agentName}: ${msg.text.plain().shorten(MAX_LINE)}"
                card(text, if (mine) tint(0.36f) else CARD, if (mine) Gravity.END else Gravity.START, Color.WHITE)
            }
        } else if (s.snippet == null) {
            note("No preview messages")
        }
    }

    private fun webhooksPage(page: Page.WebhooksPage) {
        note(page.bot.name)
        title("Webhooks")
        connection()
        val all = page.hooks
        page.problem?.let {
            if (all != null) note(it, WARN) else return note(it, WARN)
        }
        if (all == null) return note(if (link.problem == null) "Loading webhooks…" else "")
        if (all.isEmpty()) {
            note("No webhooks on this bot")
        } else {
            all.forEach { hook ->
                val dot = when (hook.state) {
                    "live" -> GOOD
                    "paused" -> AMBER
                    "pending" -> accent
                    else -> BAD
                }
                val pending = when (hook.pendingCalls) {
                    0 -> null
                    1 -> "1 queued"
                    else -> "${hook.pendingCalls} queued"
                }
                val last = hook.lastCallState?.replace('_', ' ')?.let { "Last: $it" }
                val sub = listOfNotNull(
                    hook.stateLabel,
                    hook.adapterLabel,
                    "Offline".takeIf { !hook.hostOnline },
                    pending,
                    last,
                ).joinToString(" · ")
                row(hook.automationName.shorten(SHORT_TITLE), sub, dot = dot) {
                    actions.open(Page.WebhookPage(page.bot, hook))
                }
            }
        }
        if (link.problem == null) {
            quiet("Refresh") { actions.refreshWebhooks(page) }
        }
    }

    private fun webhookPage(page: Page.WebhookPage) {
        val hook = page.hook
        note(page.bot.name)
        title(hook.automationName.shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        val details = listOfNotNull(
            "Status: ${hook.stateLabel}",
            "Auth: ${hook.adapterLabel}",
            if (hook.hostOnline) null else "Host: Offline",
            if (hook.pendingCalls > 0) "Queued calls: ${hook.pendingCalls}" else null,
            hook.lastCallState?.let { st ->
                val sig = if (!hook.lastCallSigValid) " (bad signature)" else ""
                "Last call: ${st.replace('_', ' ')}$sig"
            },
        )
        card(details.joinToString("\n"), CARD, Gravity.START, MUTED)
        page.cardProblem?.let { note(it, WARN) }
        if (link.problem == null) {
            if (page.refreshingCard) note("Refreshing…", accent)
            else quiet("Refresh card") { actions.refreshWebhookCard(page) }
        }
        if (link.problem == null && (hook.state == "live" || hook.state == "paused")) {
            if (page.toggling) {
                note("Saving…", accent)
            } else {
                row(
                    if (hook.isPaused) "Paused" else "Live",
                    if (hook.isPaused) "Tap to resume webhook" else "Tap to pause webhook",
                    picked = !hook.isPaused,
                ) {
                    actions.setWebhookPaused(page, !hook.isPaused)
                }
            }
        }
        page.sampleCallId?.let { callId ->
            note("Test call queued: ${callId.shorten(28)}", GOOD)
        }
        if (link.problem == null) {
            when {
                page.sendingSample -> note("Sending test call…", accent)
                page.confirmingSample -> {
                    note("Trigger a sample webhook call?", WARN)
                    strong("Confirm test call") { actions.sendWebhookSample(page) }
                    quiet("Cancel") {
                        page.confirmingSample = false
                        actions.redraw()
                    }
                }
                else -> quiet("Send test call") {
                    page.confirmingSample = true
                    page.problem = null
                    actions.redraw()
                }
            }
        }
        heading("Recent calls")
        val calls = page.calls
        if (calls == null) {
            if (page.problem == null && link.problem == null) note("Loading calls…")
        } else if (calls.isEmpty()) {
            note("No calls yet")
        } else {
            val now = System.currentTimeMillis()
            calls.forEach { call ->
                val dot = when {
                    call.kind != "call" -> if (call.kind == "duplicate") AMBER else BAD
                    call.state in setOf("completed", "done", "succeeded", "started", "running", "admitted", "queued", "matched") -> GOOD
                    call.state in setOf("failed", "refused", "unavailable") -> BAD
                    else -> AMBER
                }
                val whenText = if (call.at > 0L) {
                    DateUtils.getRelativeTimeSpanString(call.at, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
                } else {
                    null
                }
                val sub = listOfNotNull(
                    call.reason?.plain()?.shorten(SHORT_TITLE),
                    whenText,
                ).joinToString(" · ").ifEmpty { null }
                infoRow(call.headline.shorten(SHORT_TITLE), sub, dot = dot)
            }
        }
        if (link.problem == null) {
            quiet("Refresh") { actions.refreshWebhookCalls(page) }
        }
    }

    private fun accessRequestsPage(page: Page.AccessRequestsPage) {
        note(page.bot.name)
        title("Access requests")
        connection()
        val paired = page.pairedAsks
        page.problem?.let { note(it, WARN) }
        val all = page.requests
        if (all == null && paired == null) {
            if (page.problem == null && link.problem == null) note("Loading requests…")
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshAccessRequests(page) }
            return
        }
        val botNames = link.bots.filter { it.bot.host.id == page.bot.host.id }.associate { it.bot.id to it.bot.name }
        val requests = all.orEmpty()
        val pairedList = paired.orEmpty()
        if (all == null && page.loading) {
            note("Loading people requests…")
        } else if (requests.isEmpty() && pairedList.isEmpty()) {
            if (page.problem == null && !page.loading) note("No waiting requests")
        } else {
            if (requests.isNotEmpty()) {
                val (forBot, others) = requests.partition { it.botId == page.bot.id }
                fun requestRow(req: dev.orcawatch.orca.AccessRequest, showBot: Boolean) {
                    val targetName = botNames[req.botId] ?: page.bot.name
                    val sub = listOfNotNull(
                        targetName.takeIf { showBot },
                        req.sourceLabel,
                        req.workspaceName.ifEmpty { null }?.shorten(SHORT_TITLE),
                        req.requesterDetail?.takeIf { it != req.requesterName }?.shorten(SHORT_TITLE),
                    ).joinToString(" · ")
                    row(req.requesterName.shorten(SHORT_TITLE), sub, dot = AMBER) {
                        actions.open(Page.AccessRequestPage(page.bot.host, targetName, req))
                    }
                }
                forBot.forEach { requestRow(it, showBot = false) }
                if (others.isNotEmpty()) {
                    heading("Other bots")
                    others.forEach { requestRow(it, showBot = true) }
                }
            }
            if (pairedList.isNotEmpty()) {
                heading("Paired servers")
                pairedList.forEach { ask ->
                    val targetName = botNames[ask.botId] ?: ask.botName ?: page.bot.name
                    val sub = listOfNotNull(
                        targetName,
                        ask.waitingCount.takeIf { it > 1 }?.let { "$it waiting" },
                        ask.subject?.plain()?.ifEmpty { null }?.shorten(SHORT_TITLE),
                    ).joinToString(" · ")
                    row(ask.serverName.shorten(SHORT_TITLE), sub, dot = AMBER) {
                        actions.open(Page.PairedServerAskPage(page.bot.host, targetName, ask))
                    }
                }
            }
        }
        if (link.problem == null) {
            if (page.loading) note("Refreshing…", accent)
            else quiet("Refresh") { actions.refreshAccessRequests(page) }
        }
    }

    private fun pairedServerAskPage(page: Page.PairedServerAskPage) {
        val ask = page.ask
        note("Paired server · ${page.botName}")
        title(ask.serverName.shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        ask.createdAt?.let { raw ->
            val ms = try {
                Instant.parse(raw).toEpochMilli()
            } catch (_: Exception) {
                raw.toLongOrNull() ?: 0L
            }
            if (ms > 0L) {
                val age = DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
                note("Asked $age")
            }
        }
        if (ask.isServerAccess) note("Permanent server access", WARN)
        if (ask.waitingCount > 1) note("${ask.waitingCount} waiting messages", AMBER)
        ask.subject?.plain()?.ifEmpty { null }?.let { text(it.shorten(SHORT_GIST), 14f, bold = true) }
        val done = page.decided
        if (done != null) {
            note(done, if (done == "Already answered" || done == "Request expired") WARN else GOOD)
        } else if (link.problem == null) {
            when {
                page.deciding -> note("Saving…", accent)
                page.confirmingAlways -> {
                    note(
                        if (ask.isServerAccess) "Allow ${ask.serverName} to message ${page.botName} going forward? Undo in Orca."
                        else "${ask.serverName} will always be able to ask ${page.botName}. Undo in Orca.",
                        WARN,
                    )
                    strong(if (ask.isServerAccess) "Confirm allow server" else "Confirm always") {
                        actions.decidePairedServerAsk(page, if (ask.isServerAccess) "allow" else "always")
                    }
                    quiet("Cancel") {
                        page.confirmingAlways = false
                        actions.redraw()
                    }
                }
                else -> {
                    strong("Allow once") { actions.decidePairedServerAsk(page, "once") }
                    quiet("Not now") { actions.decidePairedServerAsk(page, "not_now") }
                    quiet(if (ask.isServerAccess) "Allow server" else "Always allow", WARN) {
                        page.confirmingAlways = true
                        page.problem = null
                        scrollTo(0, 0)
                        actions.redraw()
                    }
                }
            }
        }
        val body = ask.body?.plain()?.ifEmpty { null }
        if (body != null) {
            heading("Message")
            val long = body.length > SHORT_LINE
            val key = "paired:${ask.messageId}:${body.length}:${body.hashCode()}"
            val shown = when {
                long && key !in unfolded -> body.shorten(SHORT_LINE)
                body.length > MAX_LINE -> body.shorten(MAX_LINE) + " (the rest is in Orca)"
                else -> body
            }
            card(
                shown,
                CARD,
                Gravity.START,
                SOFT,
                onTap = if (long) {
                    {
                        if (unfolded.remove(key) == null) unfolded[key] = true
                        actions.redraw()
                    }
                } else {
                    null
                },
            )
            if (long) {
                note(if (key in unfolded) "Tap message to fold" else "Tap message to read more")
            }
        }
    }

    private fun accessRequestPage(page: Page.AccessRequestPage) {
        val req = page.request
        note("${req.sourceLabel} · ${page.botName}")
        title(req.requesterName.shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        val now = System.currentTimeMillis()
        val age = if (req.createdAt > 0L) {
            DateUtils.getRelativeTimeSpanString(req.createdAt, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        } else {
            null
        }
        val details = listOfNotNull(
            req.requesterHandle?.takeIf { it.isNotEmpty() }?.let { "Handle: $it" },
            req.requesterDetail?.takeIf { it.isNotEmpty() && it != req.requesterName },
            req.workspaceName.ifEmpty { null }?.let { "Workspace: $it" },
            "Asking for: ${page.botName}",
            age?.let { "Requested $it" },
        )
        if (details.isNotEmpty()) {
            card(details.joinToString("\n"), CARD, Gravity.START, MUTED)
        }
        val done = page.decided
        if (done != null) {
            note(done, GOOD)
            return
        }
        if (link.problem != null) return
        when {
            page.deciding -> note("Saving…", accent)
            page.confirmingAllow -> {
                note("${req.requesterName} will be able to ask ${page.botName}", WARN)
                strong("Confirm allow") { actions.decideAccessRequest(page, allow = true) }
                quiet("Cancel") {
                    page.confirmingAllow = false
                    actions.redraw()
                }
            }
            else -> {
                strong("Allow access") {
                    page.confirmingAllow = true
                    page.problem = null
                    actions.redraw()
                }
                quiet("Decline", WARN) { actions.decideAccessRequest(page, allow = false) }
            }
        }
    }

    private fun jiraIssuesPage(page: Page.JiraIssuesPage) {
        title("Jira issues")
        connection()
        page.status?.let { st ->
            st.bannerLabel?.let { note(it, WARN) } ?: st.scopeLabel?.let { note(it) }
        }
        if (page.savingFilters) {
            note("Saving filter…", accent)
        }
        val quickStatuses = page.quickFilters?.statuses.orEmpty()
        if (quickStatuses.isNotEmpty()) {
            heading("Quick filters")
            quickStatuses.forEach { status ->
                row(
                    status.shorten(SHORT_TITLE),
                    if (page.savingFilters) "Saving…" else "Tap to remove",
                    picked = true,
                    dimmed = page.savingFilters,
                ) {
                    if (link.problem == null && !page.savingFilters) {
                        actions.toggleJiraQuickFilter(page, status)
                    }
                }
            }
        }
        page.savedFilters?.takeIf { it.filters.isNotEmpty() }?.let { sf ->
            heading("Saved filters")
            sf.filters.forEach { f ->
                val isActive = f.id == sf.activeFilterId
                row(
                    f.name.shorten(SHORT_TITLE),
                    when {
                        page.savingFilters -> "Saving…"
                        isActive -> "Active"
                        else -> "Tap to apply"
                    },
                    picked = isActive,
                    dimmed = page.savingFilters,
                ) {
                    if (link.problem == null && !page.savingFilters && !isActive) {
                        actions.selectJiraSavedFilter(page, f.id)
                    }
                }
            }
            if (sf.activeFilterId != null && link.problem == null && !page.savingFilters) {
                quiet("Clear filter") { actions.selectJiraSavedFilter(page, null) }
            }
        }
        page.problem?.let { note(it, WARN) }
        if (link.problem == null) {
            say(if (page.query == null) "Search" else "Search again", presets = JIRA_SEARCH_WORDS) {
                actions.searchJiraIssues(page, it)
            }
            if (page.query != null) {
                note("Searching “${page.query!!.shorten(SHORT_TITLE)}”", accent)
                quiet("Clear search") { actions.searchJiraIssues(page, null) }
            } else {
                val showingAll = page.filter == "all"
                row(
                    if (showingAll) "All issues" else "Assigned to me",
                    if (showingAll) "Tap for assigned to me" else "Tap for all issues",
                ) {
                    actions.setJiraFilter(page, if (showingAll) "assigned" else "all")
                }
            }
        }
        if (page.loading) return note("Loading issues…", accent)
        val all = page.issues ?: return
        if (all.isEmpty()) return note(if (page.query != null) "No matching Jira issues" else "No Jira issues")
        if (page.query != null) {
            note(if (all.size == 1) "1 match" else "${all.size} matches")
        }
        all.forEach { issue ->
            val dot = when (issue.statusCategory) {
                "done" -> GOOD
                "indeterminate" -> accent
                else -> AMBER
            }
            val sub = listOfNotNull(
                issue.key,
                issue.status,
                issue.priority,
                issue.assignee?.shorten(SHORT_TITLE),
            ).joinToString(" · ")
            row(issue.title.plain().shorten(SHORT_TITLE), sub, dot = dot) {
                actions.open(Page.JiraIssuePage(issue.key, issue.siteId, issue))
            }
        }
    }

    private fun gitlabTodosPage(page: Page.GitLabTodosPage) {
        title("GitLab todos")
        connection()
        page.problem?.let { note(it, WARN) }
        val todos = page.todos
        if (todos == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading todos…", accent)
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshGitLabTodos(page, wakeWsl = true) }
            return
        }
        if (todos.isEmpty()) {
            note("No pending GitLab todos")
        } else {
            todos.forEach { todo ->
                val dot = when (todo.actionName) {
                    "build_failed", "approval_required" -> BAD
                    "review_requested", "directly_addressed" -> AMBER
                    else -> accent
                }
                val sub = listOfNotNull(
                    todo.targetLabel.ifBlank { null },
                    todo.actionLabel.ifBlank { null },
                    todo.authorUsername.ifBlank { null },
                ).joinToString(" · ")
                val canOpen = todo.targetIid != null &&
                    (todo.targetType.equals("MergeRequest", ignoreCase = true) || todo.targetType.equals("Issue", ignoreCase = true))
                when {
                    page.openingTodoId == todo.id -> note("Opening ${todo.targetLabel.ifBlank { "item" }}…", accent)
                    canOpen -> row(todo.targetTitle.plain().shorten(SHORT_TITLE), sub, dot = dot) {
                        if (page.openingTodoId == null) actions.openGitLabTodo(page, todo)
                    }
                    else -> infoRow(todo.targetTitle.plain().shorten(SHORT_TITLE), sub, dot = dot)
                }
            }
        }
        if (link.problem == null) {
            if (page.loading) note("Refreshing…", accent)
            else quiet("Refresh") { actions.refreshGitLabTodos(page, wakeWsl = true) }
        }
    }

    private fun gitlabWorkItemsPage(page: Page.GitLabWorkItemsPage) {
        title("GitLab MRs & issues")
        connection()
        page.createdNote?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        val activeProject = page.resolvedProject ?: page.project
        if (link.problem == null && activeProject?.repoId != null) {
            page.draft?.let { draft ->
                text("“$draft”", 15f)
                if (page.creating) {
                    note("Creating issue…", accent)
                } else {
                    strong("Create issue") { actions.createGitLabIssue(page, draft) }
                }
            }
            if (!page.creating) {
                say(if (page.draft == null) "New issue" else "Say again", presets = NEW_ISSUE_WORDS) {
                    page.draft = it
                    page.createdNote = null
                    page.problem = null
                }
            }
        }
        if (link.problem == null) {
            say(if (page.query == null) "Search" else "Search again", presets = JIRA_SEARCH_WORDS) {
                page.query = it.trim().ifEmpty { null }
                page.items = null
                actions.refreshGitLabWorkItems(page, wakeWsl = true, force = true)
            }
            if (page.query != null) {
                note("Searching “${page.query!!.shorten(SHORT_TITLE)}”", accent)
                quiet("Clear search") {
                    page.query = null
                    page.items = null
                    actions.refreshGitLabWorkItems(page, wakeWsl = false, force = true)
                }
            } else {
                val showingAll = page.state == "all"
                row(
                    if (showingAll) "All states" else "Open items",
                    if (showingAll) "Tap for open only" else "Tap for all states",
                ) {
                    page.state = if (showingAll) "opened" else "all"
                    page.items = null
                    actions.refreshGitLabWorkItems(page, wakeWsl = false, force = true)
                }
            }
        }
        val items = page.items
        if (items == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading items…", accent)
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshGitLabWorkItems(page, wakeWsl = true) }
            return
        }
        if (items.isEmpty()) {
            note(if (page.query != null) "No matching GitLab items" else "No GitLab items")
        } else {
            val proj = page.resolvedProject ?: page.project
            items.forEach { item ->
                val dot = when {
                    item.checksSummary == "failure" || item.mergeable == "CONFLICTING" -> BAD
                    item.checksSummary == "pending" || item.reviewDecision == "CHANGES_REQUESTED" -> AMBER
                    item.state == "merged" || item.checksSummary == "success" -> GOOD
                    else -> accent
                }
                val sub = listOfNotNull(
                    item.badgeLabel,
                    item.stateLabel,
                    item.author?.takeIf(String::isNotBlank),
                ).joinToString(" · ")
                if (proj != null) {
                    row(item.title.plain().shorten(SHORT_TITLE), sub, dot = dot) {
                        actions.open(Page.GitLabWorkItemPage(proj, item.type, item.number, item))
                    }
                } else {
                    infoRow(item.title.plain().shorten(SHORT_TITLE), sub, dot = dot)
                }
            }
        }
        if (link.problem == null) {
            if (page.loading) note("Refreshing…", accent)
            else quiet("Refresh") { actions.refreshGitLabWorkItems(page, wakeWsl = true) }
        }
    }

    private fun gitlabWorkItemPage(page: Page.GitLabWorkItemPage) {
        val current = page.details?.item ?: page.item
        note(current?.badgeLabel ?: if (page.itemType == "mr") "MR !${page.iid}" else "Issue #${page.iid}")
        title((current?.title ?: if (page.itemType == "mr") "MR !${page.iid}" else "Issue #${page.iid}").plain().shorten(SHORT_TITLE))
        connection()
        page.retryNote?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        val details = page.details
        if (details?.hasUnparsedReviewer == true) {
            note("Some reviewers can't be edited from watch", WARN)
        }
        if (details == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading details…", accent)
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshGitLabWorkItem(page, wakeWsl = true) }
            return
        }
        val mutating = page.mrActionBusy || page.retryingJobId != null || page.resolvingDiscussionId != null || page.postingComment
        if (page.loading) {
            note("Refreshing…", accent)
        }
        if (mutating) {
            note("Wait for current action…", MUTED)
        }
        val meta = listOfNotNull(
            details.item.stateLabel,
            details.item.author?.takeIf(String::isNotBlank)?.let { "by $it" },
            details.approvalsLeft?.takeIf { it > 0 && details.item.state != "merged" && details.item.state != "closed" }?.let { "$it approval${if (it == 1) "" else "s"} left" },
            details.assignees.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "Assigned: $it" },
        ).joinToString(" · ")
        if (meta.isNotEmpty()) note(meta)
        details.body.plain().takeIf(String::isNotBlank)?.let {
            card(it.shorten(360), CARD, Gravity.START, SOFT)
        }
        if (details.item.isMr) {
            if (link.problem == null) {
                if (page.resolvingMrBase) {
                    note("Resolving checkout base…", accent)
                } else {
                    quiet("Checkout base") { actions.resolveMrCheckoutBase(page) }
                }
            }
            page.resolvedMrBase?.let { rb ->
                val baseLines = listOfNotNull(
                    rb.baseBranch?.let { "Base: $it" },
                    rb.compareBaseRef?.let { "Compare: $it" },
                    rb.pushTarget?.let { "Push: $it" },
                    "Read-only fork (maintainers can't push)".takeIf { rb.maintainerCanModify == false },
                    rb.error?.let { "Error: ${it.shorten(SHORT_GIST)}" },
                )
                if (baseLines.isNotEmpty()) {
                    infoCard(baseLines.joinToString("\n"), ink = if (rb.error != null || rb.maintainerCanModify == false) WARN else SOFT)
                }
            }
        }
        if (details.pipelineJobs.isNotEmpty()) {
            heading("Pipeline jobs")
            details.pipeline?.let { pipe ->
                note("Pipeline #${pipe.id} · ${pipe.status.replaceFirstChar(Char::uppercase)}")
            }
            val visibleJobs = details.pipelineJobs.take(8)
            visibleJobs.forEach { job ->
                val dot = when (job.status) {
                    "failed" -> BAD
                    "running", "pending", "preparing", "created" -> AMBER
                    "success" -> GOOD
                    else -> null
                }
                val sub = listOfNotNull(
                    job.stage.ifBlank { null },
                    job.status.replaceFirstChar(Char::uppercase),
                    job.durationLabel,
                ).joinToString(" · ")
                row(job.name.shorten(SHORT_TITLE), sub, dot = dot) {
                    val jobWithRef = if (job.projectRef != null) job else job.copy(projectRef = details.item.projectRef)
                    actions.open(Page.GitLabJobTracePage(page.project, jobWithRef))
                }
                if (link.problem == null && job.canRetry) {
                    when {
                        page.retryingJobId == job.id -> note("Retrying ${job.name}…", accent)
                        page.confirmingRetryJobId == job.id -> {
                            strong("Yes, retry ${job.name.shorten(20)}", enabled = !mutating) { actions.retryGitLabJob(page, job) }
                            quiet("Cancel") {
                                page.confirmingRetryJobId = null
                                actions.redraw()
                            }
                        }
                        page.retryingJobId == null -> quiet("Retry ${job.name.shorten(20)}", enabled = !mutating) {
                            page.confirmingRetryJobId = job.id
                            page.confirmingMrAction = null
                            page.retryNote = null
                            actions.redraw()
                        }
                    }
                }
            }
            if (details.pipelineJobs.size > visibleJobs.size) {
                note("+${details.pipelineJobs.size - visibleJobs.size} more jobs in GitLab")
            }
        }
        val showMrActions = link.problem == null && details.item.isMr && (
            page.mrActionBusy ||
                page.confirmingMrAction != null ||
                page.autoMergeEnabled ||
                details.item.state == "opened" ||
                details.item.state == "draft" ||
                details.item.state == "closed"
            )
        if (showMrActions) {
            heading("MR actions")
            if (page.autoMergeEnabled && details.item.state == "opened") {
                note("Auto-merge enabled", GOOD)
            }
            when {
                page.mrActionBusy -> note("Updating MR…", accent)
                page.confirmingMrAction == "ready" && dev.orcawatch.orca.GITLAB_READY_FOR_REVIEW in liveCapabilities(page.project.host) -> {
                    note("One-way — can't re-mark draft on watch", WARN)
                    strong("Yes, mark ready", enabled = !mutating) { actions.markGitLabMRReady(page) }
                    quiet("Keep draft") {
                        page.confirmingMrAction = null
                        actions.redraw()
                    }
                }
                page.confirmingMrAction == "merge" -> {
                    if (details.item.mergeable == "CONFLICTING") {
                        note("Has merge conflicts", WARN)
                    } else if (details.item.checksSummary == "failure") {
                        note("Pipeline checks failed", WARN)
                    }
                    strong("Yes, merge MR", enabled = !mutating) { actions.mergeGitLabMR(page) }
                    quiet("Cancel") {
                        page.confirmingMrAction = null
                        actions.redraw()
                    }
                }
                page.confirmingMrAction == "closed" -> {
                    strong("Yes, close MR", enabled = !mutating) { actions.updateGitLabMRState(page, "closed") }
                    quiet("Cancel") {
                        page.confirmingMrAction = null
                        actions.redraw()
                    }
                }
                page.confirmingMrAction == "opened" -> {
                    strong("Yes, reopen MR", enabled = !mutating) { actions.updateGitLabMRState(page, "opened") }
                    quiet("Cancel") {
                        page.confirmingMrAction = null
                        actions.redraw()
                    }
                }
                details.item.state == "draft" -> {
                    if (dev.orcawatch.orca.GITLAB_READY_FOR_REVIEW in liveCapabilities(page.project.host)) {
                        strong("Mark ready", enabled = !mutating) {
                            page.confirmingMrAction = "ready"
                            page.confirmingRetryJobId = null
                            page.retryNote = null
                            actions.redraw()
                        }
                    }
                    quiet("Close MR", WARN, enabled = !mutating) {
                        page.confirmingMrAction = "closed"
                        page.confirmingRetryJobId = null
                        page.retryNote = null
                        actions.redraw()
                    }
                }
                details.item.state == "opened" -> {
                    if (!page.autoMergeEnabled) {
                        strong("Merge MR", enabled = !mutating) {
                            page.confirmingMrAction = "merge"
                            page.confirmingRetryJobId = null
                            page.retryNote = null
                            actions.redraw()
                        }
                    }
                    quiet("Close MR", WARN, enabled = !mutating) {
                        page.confirmingMrAction = "closed"
                        page.confirmingRetryJobId = null
                        page.retryNote = null
                        actions.redraw()
                    }
                }
                details.item.state == "closed" -> {
                    quiet("Reopen MR", enabled = !mutating) {
                        page.confirmingMrAction = "opened"
                        page.confirmingRetryJobId = null
                        page.retryNote = null
                        actions.redraw()
                    }
                }
            }
            if (!page.mrActionBusy && page.confirmingMrAction == null && (details.item.state == "opened" || details.item.state == "draft")) {
                val revSub = details.reviewerNames.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "None assigned"
                row("Reviewers", revSub.shorten(SHORT_GIST)) {
                    actions.open(Page.GitLabMRReviewersPage(page.project, page.iid, details.item, details))
                }
            }
        }
        val showIssueActions = link.problem == null && !details.item.isMr && (
            page.mrActionBusy ||
                page.confirmingMrAction != null ||
                details.item.state == "opened" ||
                details.item.state == "closed"
            )
        if (showIssueActions) {
            heading("Issue actions")
            when {
                page.mrActionBusy -> note("Updating issue…", accent)
                page.confirmingMrAction == "closed" -> {
                    strong("Yes, close issue", enabled = !mutating) { actions.updateGitLabIssueState(page, "closed") }
                    quiet("Cancel") {
                        page.confirmingMrAction = null
                        actions.redraw()
                    }
                }
                page.confirmingMrAction == "opened" -> {
                    strong("Yes, reopen issue", enabled = !mutating) { actions.updateGitLabIssueState(page, "opened") }
                    quiet("Cancel") {
                        page.confirmingMrAction = null
                        actions.redraw()
                    }
                }
                details.item.state == "opened" -> quiet("Close issue", WARN, enabled = !mutating) {
                    page.confirmingMrAction = "closed"
                    page.retryNote = null
                    actions.redraw()
                }
                details.item.state == "closed" -> quiet("Reopen issue", enabled = !mutating) {
                    page.confirmingMrAction = "opened"
                    page.retryNote = null
                    actions.redraw()
                }
            }
        }
        if (details.comments.isNotEmpty()) {
            heading("Comments")
            val shownComments = details.comments.takeLast(6)
            val lastIndexByThread = HashMap<String, Int>()
            shownComments.forEachIndexed { idx, c ->
                c.threadId?.let { lastIndexByThread[it] = idx }
            }
            shownComments.forEachIndexed { idx, c ->
                val stateTag = when (c.isResolved) {
                    true -> "Resolved"
                    false -> "Open"
                    null -> null
                }
                val head = listOfNotNull(c.author.ifBlank { null }, c.path?.ifBlank { null }, stateTag).joinToString(" · ")
                card(listOfNotNull(head.ifEmpty { null }, c.body.plain().shorten(200)).joinToString("\n"), CARD, Gravity.START, SOFT)
                val threadId = c.threadId
                val resolved = c.isResolved
                if (link.problem == null && details.item.isMr && threadId != null && resolved != null && lastIndexByThread[threadId] == idx) {
                    if (page.resolvingDiscussionId == threadId) {
                        note("Updating thread…", accent)
                    } else if (page.resolvingDiscussionId == null) {
                        quiet(if (resolved) "Unresolve thread" else "Resolve thread", enabled = !mutating) {
                            actions.resolveGitLabDiscussion(page, threadId, !resolved)
                        }
                    }
                }
            }
        }
        if (link.problem == null) {
            heading("Comment")
            page.commentProblem?.let { note(it, WARN) }
            page.commentNote?.let { note(it, GOOD) }
            if (mutating) {
                if (page.postingComment) {
                    note("Posting comment…", accent)
                } else {
                    note("Wait for current action…", MUTED)
                }
            } else {
                say("Comment", presets = if (details.item.isMr) PR_WORDS else ISSUE_WORDS) { body ->
                    actions.commentOnGitLabWorkItem(page, body)
                }
            }
        }
        if (link.problem == null && !mutating) {
            if (page.loading) note("Refreshing…", accent)
            else quiet("Refresh") { actions.refreshGitLabWorkItem(page, wakeWsl = true) }
        }
    }

    private fun gitlabMRReviewersPage(page: Page.GitLabMRReviewersPage) {
        note("MR !${page.iid}")
        title("Reviewers")
        connection()
        page.notice?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        val users = page.users
        if (users == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading members…", accent)
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshGitLabAssignableUsers(page) }
            return
        }
        val details = page.details
        if (details?.hasUnparsedReviewer == true) {
            note("Some reviewers can't be edited from watch", WARN)
        }
        val currentIds = details?.reviewers?.mapNotNull { it.id }?.toSet().orEmpty()
        val currentUsernames = details?.reviewers?.map { it.username.lowercase(java.util.Locale.ROOT) }?.toSet().orEmpty() +
            details?.legacyReviewerNames?.map { it.lowercase(java.util.Locale.ROOT) }?.toSet().orEmpty()
        val author = (details?.item ?: page.item)?.author
        val candidates = users.filter { user ->
            val id = user.id
            if (id == null || id < 0 || !user.isActive) return@filter false
            val isReviewer = id in currentIds || user.username.lowercase(java.util.Locale.ROOT) in currentUsernames
            isReviewer || author == null || !user.username.equals(author, ignoreCase = true)
        }.sortedByDescending { user ->
            val id = user.id ?: -1
            id in currentIds || user.username.lowercase(java.util.Locale.ROOT) in currentUsernames
        }
        if (candidates.isEmpty()) {
            note("No assignable members found")
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshGitLabAssignableUsers(page) }
            return
        }
        candidates.take(MAX_REVIEWERS).forEach { user ->
            val id = user.id ?: return@forEach
            val isReviewer = id in currentIds || user.username.lowercase(java.util.Locale.ROOT) in currentUsernames
            val saving = page.updatingUserId == id
            val sub = when {
                saving -> "Saving…"
                isReviewer -> "Reviewer · tap to remove"
                user.displayName != user.username -> "@${user.username}"
                else -> "Tap to assign"
            }
            row(user.displayName.shorten(SHORT_TITLE), sub.shorten(SHORT_TITLE), picked = isReviewer) {
                if (link.problem == null && page.updatingUserId == null) {
                    actions.toggleGitLabMRReviewer(page, user, add = !isReviewer)
                }
            }
        }
        if (candidates.size > MAX_REVIEWERS) {
            note("+${candidates.size - MAX_REVIEWERS} more members in GitLab")
        }
        if (link.problem == null && !page.loading && page.updatingUserId == null) {
            quiet("Refresh") { actions.refreshGitLabAssignableUsers(page) }
        }
    }

    private fun gitlabJobTracePage(page: Page.GitLabJobTracePage) {
        note(listOfNotNull(page.job.stage.ifBlank { null }, page.job.status.replaceFirstChar(Char::uppercase)).joinToString(" · "))
        title(page.job.name.shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        val res = page.result
        if (res == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading trace…", accent)
            if (link.problem == null && !page.loading) quiet("Refresh") { actions.refreshGitLabJobTrace(page) }
            return
        }
        val trace = res.trace?.trimEnd().orEmpty()
        if (trace.isNotEmpty()) {
            val tail = if (trace.length > 2000) "…\n" + trace.takeLast(2000) else trace
            card(tail, CARD, Gravity.START, SOFT)
        } else if (res.ok) {
            note("No trace output")
        }
        if (link.problem == null) {
            if (page.loading) note("Refreshing…", accent)
            else quiet("Refresh") { actions.refreshGitLabJobTrace(page) }
        }
    }

    private fun jiraIssuePage(page: Page.JiraIssuePage) {
        val issue = page.issue
        note(page.key)
        title((issue?.title ?: page.key).plain().shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        if (issue == null) {
            if (page.problem == null && link.problem == null) note("Loading issue…")
            return
        }
        val details = listOfNotNull(
            issue.status?.let { "Status: $it" },
            issue.priority?.let { "Priority: $it" },
            issue.issueType?.let { "Type: $it" },
            issue.assignee?.let { "Assignee: $it" },
            issue.sprint?.let { "Sprint: $it" },
            issue.labels.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "Labels: $it" },
        )
        if (details.isNotEmpty()) {
            card(details.joinToString("\n"), CARD, Gravity.START, MUTED)
        }
        issue.description?.plain()?.ifEmpty { null }?.let { desc ->
            heading("Details")
            card(desc.shorten(MAX_LINE), CARD, Gravity.START, Color.WHITE)
        }
        heading("Comments")
        val comments = page.comments
        if (comments == null) {
            if (link.problem == null && page.problem == null) note("Loading comments…")
        } else if (comments.isEmpty()) {
            note("No comments yet")
        } else {
            comments.forEach { c ->
                val text = if (c.author != null) "${c.author}: ${c.body.plain().shorten(MAX_LINE)}" else c.body.plain().shorten(MAX_LINE)
                card(text, CARD, Gravity.START, Color.WHITE)
            }
        }
        if (link.problem == null) {
            quiet("Refresh") { actions.refreshJiraIssue(page) }
        }
    }

    private fun activityPage(page: Page.ActivityPage) {
        val state = link.bots.find { it.bot.key == page.bot.key }
        note(page.bot.name)
        title("Recent activity")
        connection()
        if (state == null) return note("This bot is gone")
        val now = System.currentTimeMillis()
        fun activityDot(row: dev.orcawatch.orca.ActivityRow): Int? = when (row.dot) {
            "working", "monitoring" -> accent
            "blocked", "waiting", "permission" -> AMBER
            "failed", "interrupted" -> BAD
            "done" -> GOOD
            else -> if (row.detail == "Failed to start") BAD else null
        }
        fun renderRow(row: dev.orcawatch.orca.ActivityRow) {
            val whenText = if (row.at > 0L) {
                DateUtils.getRelativeTimeSpanString(row.at, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
            } else {
                null
            }
            val sub = listOfNotNull(row.detail?.plain()?.shorten(SHORT_TITLE), whenText).joinToString(" · ").ifEmpty { null }
            infoRow(row.title.plain().shorten(SHORT_TITLE), sub, dot = activityDot(row))
        }
        if (state.inProgress.isNotEmpty()) {
            heading("In progress")
            state.inProgress.take(8).forEach(::renderRow)
        }
        if (state.completed.isNotEmpty()) {
            heading("Completed lately")
            state.completed.take(12).forEach(::renderRow)
        }
        if (state.inProgress.isEmpty() && state.completed.isEmpty()) {
            note(if (link.directory?.loading == true) "Loading activity…" else "No recent activity yet")
        }
        if (link.problem == null) {
            quiet("Refresh") { actions.refreshActivity(page) }
        }
    }

    private fun lookAroundPage(page: Page.LookAroundPage) {
        val bot = link.bots.find { it.bot.key == page.bot.key }?.bot ?: page.bot
        val setting = bot.lookAround
        note(bot.name)
        title("Look around")
        connection()
        page.problem?.let { note(it, WARN) }
        if (page.saving) note("Saving…", accent)
        if (link.problem != null) {
            note(setting.summary)
            return
        }
        row(
            if (setting.on) "Enabled" else "Off",
            if (setting.on) "Tap to pause automatic checks" else "Tap to enable automatic checks",
            picked = setting.on,
        ) {
            if (!page.saving) actions.setLookAround(page, on = !setting.on)
        }
        if (setting.on) {
            heading("Schedule")
            dev.orcawatch.orca.LookAround.CHOICES.forEach { (id, label) ->
                row(label, null, picked = setting.every == id) {
                    if (!page.saving && setting.every != id) actions.setLookAround(page, every = id)
                }
            }
            row(
                "Weekdays only",
                if (setting.weekdaysOnly) "Monday to Friday" else "Every day",
                picked = setting.weekdaysOnly,
            ) {
                if (!page.saving) actions.setLookAround(page, weekdaysOnly = !setting.weekdaysOnly)
            }
            heading("Focus")
            if (setting.focus.isNotEmpty()) {
                card(setting.focus.plain().shorten(MAX_LINE), CARD, Gravity.START, Color.WHITE)
            } else {
                note("Anything waiting on you")
            }
            if (!page.saving) {
                say(if (setting.focus.isEmpty()) "Set focus" else "Change focus", presets = LOOK_AROUND_FOCUS_WORDS) {
                    actions.setLookAround(page, focus = it)
                }
                if (setting.focus.isNotEmpty()) {
                    quiet("Clear focus") { actions.setLookAround(page, focus = "") }
                }
            }
        }
    }

    private fun sharedBotsPage(page: Page.SharedBotsPage) {
        title("Shared agents")
        connection()
        page.notice?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        val confirming = page.confirming
        if (confirming != null) {
            val (req, accept) = confirming
            note("${if (accept) "Accept" else "Decline"} ${req.botName.shorten(SHORT_TITLE)} from ${req.ownerName.shorten(SHORT_TITLE)}?", WARN)
            if (page.answeringId == req.shareId) {
                note(if (accept) "Accepting…" else "Declining…", accent)
            } else {
                strong(if (accept) "Yes, accept" else "Yes, decline") {
                    actions.answerSharedBot(page, req.shareId, accept)
                }
                quiet("Cancel") {
                    page.confirming = null
                    actions.redraw()
                }
            }
            return
        }
        val data = page.list
        if (data == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading shared agents…")
            if (link.problem == null) {
                quiet("Review share") {
                    actions.write(showPresets = false, hintText = "Share ID") { id ->
                        if (id.isNotBlank()) actions.reviewSharedBotLink(page, id.trim())
                    }
                }
                if (!page.loading) quiet("Refresh") { actions.refreshSharedBots(page) }
            }
            return
        }
        if (data.requests.isEmpty() && data.shares.isEmpty()) {
            note("No shared agents")
        } else {
            if (data.requests.isNotEmpty()) {
                heading("Pending requests")
                data.requests.forEach { req ->
                    val sub = listOfNotNull(
                        "From ${req.ownerName.shorten(SHORT_TITLE)}",
                        req.botPurpose?.shorten(SHORT_GIST),
                    ).joinToString(" · ")
                    infoRow(req.botName.shorten(SHORT_TITLE), sub, dot = AMBER)
                    if (page.answeringId == req.shareId) {
                        note("Sending reply…", accent)
                    } else if (link.problem == null && page.answeringId == null) {
                        quiet("Review") { actions.reviewSharedBotLink(page, req.shareId) }
                        pillPair(
                            firstLabel = "Accept",
                            firstActive = false,
                            onFirst = {
                                page.confirming = req to true
                                page.notice = null
                                scrollTo(0, 0)
                                actions.redraw()
                            },
                            secondLabel = "Decline",
                            secondActive = false,
                            onSecond = {
                                page.confirming = req to false
                                page.notice = null
                                scrollTo(0, 0)
                                actions.redraw()
                            },
                        )
                    }
                }
            }
            if (data.shares.isNotEmpty()) {
                heading("Active shares")
                data.shares.forEach { share ->
                    val sub = listOfNotNull(
                        "Owner: ${share.ownerName.shorten(SHORT_TITLE)}",
                        share.environmentId.shorten(SHORT_TITLE),
                    ).joinToString(" · ")
                    infoRow(share.botName.shorten(SHORT_TITLE), sub, dot = GOOD)
                    if (link.problem == null) {
                        quiet("Review") { actions.reviewSharedBotLink(page, share.shareId) }
                    }
                }
            }
        }
        if (page.loadingShareReview) {
            note("Reviewing share…", accent)
        }
        page.shareReview?.let { rev ->
            heading("Share review")
            val publishedShort = rev.publishedAt?.trim()?.ifEmpty { null }?.let { raw ->
                if (raw.length >= 16 && raw[4] == '-' && raw[10] == 'T') raw.take(16).replace('T', ' ') else raw.shorten(24)
            }
            val lines = listOfNotNull(
                rev.botName?.let { "Bot: $it" },
                rev.publisher?.let { "From: $it" },
                "ID: ${rev.shareId.shorten(28)}",
                rev.reviewId?.let { "Review: ${it.shorten(28)}" },
                rev.versionId?.let { "Version: ${it.shorten(28)}" },
                publishedShort?.let { "Published: $it" },
                "${rev.fileCount} files · ${rev.flagCount} flags · ${rev.leftOutCount} left out",
            )
            infoCard(lines.joinToString("\n"), ink = if (rev.flagCount > 0) WARN else SOFT)
            if (rev.files.isNotEmpty()) {
                heading("Reviewed files")
                rev.files.take(4).forEach { file ->
                    val sub = listOfNotNull(
                        file.homePath?.shorten(28),
                        file.flagCount.takeIf { it > 0 }?.let { if (it == 1) "1 flag" else "$it flags" },
                    ).joinToString(" · ").ifEmpty { null }
                    infoRow(file.path.shorten(SHORT_TITLE), sub, dot = WARN.takeIf { file.flagCount > 0 })
                    file.text?.takeIf { it.isNotBlank() }?.let { body ->
                        infoCard(body.shorten(120))
                    }
                }
                if (rev.files.size > 4) note("+${rev.files.size - 4} more files", MUTED)
            }
            if (rev.leftOut.isNotEmpty()) {
                heading("Left out")
                val leftOutText = rev.leftOut.take(8).joinToString("\n") { "• ${it.shorten(SHORT_TITLE)}" } +
                    if (rev.leftOut.size > 8) "\n+${rev.leftOut.size - 8} more" else ""
                infoCard(leftOutText, ink = MUTED)
            }
        }
        if (page.sharePartFiles.isNotEmpty()) {
            heading("Part files")
            page.sharePartFiles.take(8).forEach { file ->
                val sub = listOfNotNull(
                    file.homePath?.shorten(28),
                    file.flagCount.takeIf { it > 0 }?.let { "$it flags" },
                ).joinToString(" · ").ifEmpty { null }
                infoRow(file.path.shorten(SHORT_TITLE), sub, dot = WARN.takeIf { file.flagCount > 0 })
                file.text?.takeIf { it.isNotBlank() }?.let { body ->
                    infoCard(body.shorten(240))
                }
            }
            if (page.sharePartFiles.size > 8) note("+${page.sharePartFiles.size - 8} more files", MUTED)
        }
        if (link.problem == null) {
            quiet("Review share") {
                actions.write(showPresets = false, hintText = "Share ID") { id ->
                    if (id.isNotBlank()) actions.reviewSharedBotLink(page, id.trim())
                }
            }
            if (page.loading) note("Refreshing…", accent)
            else quiet("Refresh") { actions.refreshSharedBots(page) }
        }
    }

    private fun relayedWorktreesPage(page: Page.RelayedWorktreesPage) {
        note(page.label.shorten(SHORT_TITLE))
        title("Workspaces")
        connection()
        page.problem?.let { note(it, WARN) }
        val res = page.result
        if (res == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading workspaces…")
        } else if (res.tooLarge) {
            note("Too many workspaces to display", WARN)
        } else {
            val worktrees = res.worktrees.orEmpty()
            if (worktrees.isEmpty()) {
                note("No workspaces on this host")
            } else {
                worktrees.forEach { w ->
                    val sub = listOfNotNull(
                        w.repo,
                        w.branch,
                        w.agentCount.takeIf { it > 0 }?.let { "$it agent${if (it == 1) "" else "s"}" },
                    ).joinToString(" · ")
                    infoRow(
                        w.displayName.shorten(SHORT_TITLE),
                        sub.ifEmpty { null },
                        dot = if (w.waitingCount > 0) AMBER else null,
                    )
                }
            }
        }
        if (link.problem == null) {
            if (page.loading && res != null) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshRelayedWorktrees(page) }
        }
    }

    private fun agentsPage(page: Page.AgentsPage) {
        page.worktreeId?.let { note("This workspace") }
        title("Active agents")
        connection()
        page.problem?.let { note(it, WARN) }
        val res = page.result
        if (link.problem == null) {
            if (page.loading && res != null) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshAgents(page) }
        }
        if (res == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading agents…")
            return
        }
        res.hostScope?.trim()?.takeIf { it.isNotEmpty() && !it.equals("local", ignoreCase = true) }?.let { raw ->
            val display = raw.replace(LOCAL_WORD_REGEX, "This computer")
            val color = if (raw.contains("omitted", ignoreCase = true)) WARN else MUTED
            note(display.shorten(SHORT_TITLE), color)
        }
        if (res.agents.isEmpty()) {
            note("No active agents")
            return
        }
        res.agents.forEach { a ->
            val headline = (a.displayName ?: a.title ?: a.agent?.let(Coder::agentName) ?: a.kind.replaceFirstChar(Char::uppercase))
                .plain()
                .shorten(SHORT_TITLE)
            val sub = listOfNotNull(
                a.worktreeName?.shorten(24),
                a.repoName?.shorten(24),
                a.state.replace('_', ' ').replaceFirstChar(Char::uppercase),
            ).joinToString(" · ")
            val dot = agentStateColor(a.state)
            val sid = a.orcaSessionId
            if (sid != null) {
                row(headline, sub, dot = dot) {
                    actions.open(Page.AgentConversationPage(page.host, sid, headline))
                }
            } else {
                infoRow(headline, sub, dot = dot)
            }
        }
        if (res.truncated) note("More agents in Orca", MUTED)
    }

    private fun agentConversationPage(page: Page.AgentConversationPage) {
        val liveState = page.show?.places?.firstOrNull()?.state ?: page.transcript?.state
        liveState?.let { st ->
            note(st.replace('_', ' ').replaceFirstChar(Char::uppercase), agentStateColor(st))
        }
        title(page.title.plain().shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        if (link.problem == null) {
            if (page.loading && (page.show != null || page.transcript != null)) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshAgentConversation(page) }
        }
        page.show?.places?.firstOrNull()?.let { place ->
            val placeMeta = listOfNotNull(
                place.worktreeName?.shorten(24),
                place.branch?.shorten(24),
                place.toolName?.let { "Tool: ${it.shorten(24)}" },
            ).joinToString(" · ").ifEmpty { null }
            placeMeta?.let { note(it, MUTED) }
        }
        val transcript = page.transcript
        if (transcript == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading conversation…")
            return
        }
        if (transcript.entries.isEmpty()) {
            note("No entries yet")
        } else {
            transcript.entries.forEach { entry ->
                val roleLabel = (entry.role ?: entry.kind).replace('_', ' ').replaceFirstChar(Char::uppercase)
                val head = listOfNotNull(roleLabel, entry.toolName?.shorten(28)).joinToString(" · ")
                note(head, if (entry.error != null) WARN else MUTED)
                val body = when {
                    !entry.error.isNullOrBlank() -> entry.error.plain()
                    !entry.text.isNullOrBlank() -> entry.text.plain()
                    !entry.toolSummary.isNullOrBlank() -> entry.toolSummary.plain()
                    else -> null
                }
                if (body != null) {
                    infoCard(body.shorten(SHORT_LINE), ink = if (entry.error != null) WARN else SOFT)
                }
                if (entry.shortened) note("Shortened — open in Orca")
            }
        }
        if (transcript.limited) note("Limited preview — open in Orca")
    }

    private fun worktreeListPage(page: Page.WorktreeListPage) {
        page.repoName?.let { note("Repository") }
        title((page.repoName ?: "Worktrees").shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        val res = page.result
        if (link.problem == null) {
            if (page.loading && res != null) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshWorktrees(page) }
        }
        if (res == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading worktrees…")
            return
        }
        val countLabel = if (res.truncated || res.totalCount > res.worktrees.size) {
            "Showing ${res.worktrees.size} of ${res.totalCount}"
        } else {
            if (res.totalCount == 1) "1 worktree" else "${res.totalCount} worktrees"
        }
        note(countLabel, MUTED)
        if (res.worktrees.isEmpty()) {
            note("No worktrees")
            return
        }
        val openProjects = link.directory?.projects.orEmpty()
        res.worktrees.forEach { wt ->
            val sub = listOfNotNull(
                wt.branch?.shorten(26),
                wt.workspaceStatus?.replace('_', ' '),
                wt.linkedLinearIdentifier,
                "Main".takeIf { wt.isMainWorktree },
                "Archived".takeIf { wt.isArchived },
            ).joinToString(" · ").ifEmpty { null }
            val dot = when {
                wt.isArchived -> MUTED
                wt.isMainWorktree -> GOOD
                else -> accent
            }
            val match = openProjects.firstOrNull { it.id == wt.id && it.host.id == page.host.id }
            if (match != null) {
                row(wt.name.shorten(SHORT_TITLE), sub, dot = dot, dimmed = wt.isArchived) {
                    actions.open(Page.WorktreeInfoPage(match))
                }
            } else {
                infoRow(wt.name.shorten(SHORT_TITLE), sub, dot = dot)
            }
        }
        if (res.truncated) note("More worktrees in Orca", MUTED)
    }

    private fun worktreeInfoPage(page: Page.WorktreeInfoPage) {
        page.project.detail?.let { note(it) }
        title(page.project.name.shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        if (link.problem == null) {
            if (page.loading && page.detail != null) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshWorktreeInfo(page) }
        }
        val wt = page.detail?.worktree
        val branch = wt?.branch ?: page.project.branch.ifEmpty { null }
        val baseRef = wt?.baseRef
        val parentId = wt?.parentWorktreeId
        val childCount = wt?.childWorktreeIds?.size ?: 0
        val repoId = wt?.repoId ?: page.project.repoId
        val retiredCount = repoId?.let { page.retired?.byRepo?.get(it)?.size } ?: 0
        val retiredTier = repoId?.let { page.retired?.tiersByRepo?.get(it) }
        if (page.detail?.botOwned == true) {
            note("Bot-owned", accent)
        }
        val infoLines = listOfNotNull(
            branch?.let { "Branch: ${it.shorten(SHORT_TITLE)}" },
            baseRef?.let { "Base: ${it.shorten(SHORT_TITLE)}" },
            page.baseRefDefault?.takeIf { it.refusedWslDistro == null }?.defaultBaseRef?.let { "Default base ref: ${it.shorten(SHORT_TITLE)}" },
            wt?.workspaceStatus?.let { "Status: ${it.replace('_', ' ')}" },
            "Has parent workspace".takeIf { parentId != null },
            if (childCount > 0) "Children: $childCount" else null,
            if (retiredCount > 0) "Retired names: $retiredCount" else null,
            retiredTier?.takeIf { it > 0 }?.let { "Retired tier: $it" },
            page.repoSlug?.let { "Repo: ${it.slugLabel}" },
            page.issueSource?.takeIf { it.slugLabel != page.repoSlug?.slugLabel }?.let { "Issues: ${it.slugLabel}" },
        )
        if (infoLines.isNotEmpty()) {
            infoCard(infoLines.joinToString("\n"))
        } else if (page.loading || (page.problem == null && link.problem == null)) {
            note("Loading workspace info…")
        } else {
            note("No extra details reported")
        }
        page.baseRefDefault?.refusedWslDistro?.let { distro ->
            note("Default base ref unavailable — WSL ($distro) sleeping", WARN)
        }
        page.sparsePresets?.takeIf { it.isNotEmpty() }?.let { presets ->
            heading("Sparse presets")
            infoCard(
                presets.joinToString("\n") { p ->
                    if (p.directories.isEmpty()) p.name else "${p.name} (${p.directories.size} dirs)"
                },
            )
        }
        if (link.problem == null && repoId != null) {
            if (page.savingSparsePreset) note("Saving sparse preset…", accent)
            else quiet("Save sparse preset") { actions.saveRepoSparsePresetAction(page) }
            heading("Repo prefs")
            if (page.updatingRepoPrefs) {
                note("Updating repo prefs…", accent)
            } else {
                val cachedRepo = link.directory?.repos?.find { it.host.id == page.project.host.id && it.id == repoId }
                val curFork = page.forkSyncMode ?: page.project.forkSyncMode ?: cachedRepo?.forkSyncMode
                val curIssue = page.issueSourcePreference ?: page.project.issueSourcePreference ?: cachedRepo?.issueSourcePreference ?: "auto"
                note("Fork sync", MUTED)
                pillPair(
                    firstLabel = "Ask",
                    firstActive = curFork == "ask",
                    onFirst = { actions.updateRepoSafePref(page, forkSyncMode = "ask") },
                    secondLabel = "Safe auto",
                    secondActive = curFork == "safe-auto",
                    onSecond = { actions.updateRepoSafePref(page, forkSyncMode = "safe-auto") },
                )
                if (curFork == "off") {
                    strong("Off") { actions.updateRepoSafePref(page, forkSyncMode = "off") }
                } else {
                    quiet("Off") { actions.updateRepoSafePref(page, forkSyncMode = "off") }
                }
                note("Issue source", MUTED)
                pillPair(
                    firstLabel = "Auto",
                    firstActive = curIssue == "auto",
                    onFirst = { actions.updateRepoSafePref(page, issueSourcePreference = "auto") },
                    secondLabel = "Upstream",
                    secondActive = curIssue == "upstream",
                    onSecond = { actions.updateRepoSafePref(page, issueSourcePreference = "upstream") },
                )
                if (curIssue == "origin") {
                    strong("Origin") { actions.updateRepoSafePref(page, issueSourcePreference = "origin") }
                } else {
                    quiet("Origin") { actions.updateRepoSafePref(page, issueSourcePreference = "origin") }
                }
            }
        }
        if (page.loadingRepoHooks) {
            heading("Workspace hooks")
            note("Loading hooks…", accent)
        } else page.repoHooks?.let { hooks ->
            heading("Workspace hooks")
            val hasTrust = hooks.setupTrustHash != null || hooks.archiveTrustHash != null
            val trustLabel = when {
                hooks.setupTrustHash != null && hooks.archiveTrustHash != null -> "Setup & archive trusted"
                hooks.setupTrustHash != null -> "Setup trusted"
                hooks.archiveTrustHash != null -> "Archive trusted"
                else -> "Not trusted"
            }
            val hookLines = listOfNotNull(
                if (hooks.hasHooksFile) "Hooks file present" else "No hooks file",
                hooks.source?.let { "Source: $it" },
                "Policy: ${hooks.setupRunPolicy}",
                "Trust: $trustLabel",
            )
            infoCard(hookLines.joinToString("\n"))
            if (hasTrust && link.problem == null) {
                when {
                    page.revokingHookTrust -> note("Revoking hook trust…", accent)
                    page.confirmRevokeHookTrust -> {
                        note("Clear saved hook trust?", WARN)
                        strong("Yes, revoke") { actions.revokeRepoHookTrust(page) }
                        quiet("Cancel") {
                            page.confirmRevokeHookTrust = false
                            actions.redraw()
                        }
                    }
                    else -> quiet("Revoke hook trust", WARN) {
                        page.confirmRevokeHookTrust = true
                        actions.redraw()
                    }
                }
            }
        }
        wt?.comment?.plain()?.ifEmpty { null }?.let { note("Note: ${it.shorten(SHORT_GIST)}", SOFT) }
        val linkedGh = page.linkedWorkItem
        val targetSlug = if (linkedGh != null && linkedGh.type.equals("issue", ignoreCase = true)) {
            page.issueSource ?: page.repoSlug
        } else {
            page.repoSlug
        }
        if (linkedGh != null && targetSlug != null && repoId != null) {
            val kindLabel = if (linkedGh.type.equals("pr", ignoreCase = true) || linkedGh.type.equals("pull_request", ignoreCase = true)) "PR" else "Issue"
            val sub = listOfNotNull(
                "$kindLabel #${linkedGh.number}",
                linkedGh.state,
                linkedGh.title.plain().shorten(SHORT_TITLE),
            ).joinToString(" · ")
            row("Linked GitHub", sub) {
                actions.openGitHubWorkItemPreview(
                    host = page.project.host,
                    repoId = repoId,
                    owner = targetSlug.owner,
                    ownerRepo = targetSlug.repo,
                    number = linkedGh.number,
                    type = linkedGh.type,
                    hostName = targetSlug.host,
                )
            }
        }
        page.linkedLinear?.let { lin ->
            row("Linked Linear", lin.identifier) {
                actions.open(
                    Page.LinearIssuePage(page.project, lin.identifier).apply {
                        this.workspaceId = lin.workspaceId
                    },
                )
            }
        }
    }

    private fun linearViewsPage(page: Page.LinearViewsPage) {
        title("Views")
        connection()
        page.problem?.let { note(it, WARN) }
        val isIssues = page.model != "project"
        row("Issues", "Custom issue views".takeIf { isIssues }, picked = isIssues) {
            if (!isIssues) actions.refreshLinearViews(page, model = "issue")
        }
        row("Projects", "Custom project views".takeIf { !isIssues }, picked = !isIssues) {
            if (isIssues) actions.refreshLinearViews(page, model = "project")
        }
        val res = page.result
        if (res == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading views…")
        } else if (res.items.isEmpty()) {
            note("No custom ${if (isIssues) "issue" else "project"} views")
        } else {
            res.items.forEach { view ->
                val sub = listOfNotNull(
                    view.teamName,
                    view.ownerName,
                    "Shared".takeIf { view.shared },
                ).joinToString(" · ").ifEmpty { view.description?.plain()?.shorten(SHORT_TITLE) }
                row(view.name.plain().shorten(SHORT_TITLE), sub) {
                    actions.open(Page.LinearCustomViewPage(page.host, view, fallbackWorkspaceId = page.workspaceId))
                }
            }
            if (res.hasMore) note("More views in Orca", MUTED)
        }
        if (link.problem == null) {
            if (page.loading && res != null) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshLinearViews(page, model = page.model, force = true) }
        }
    }

    private fun linearCustomViewPage(page: Page.LinearCustomViewPage) {
        val view = page.detail ?: page.view
        val meta = listOfNotNull(view.teamName, view.ownerName, "Shared".takeIf { view.shared }).joinToString(" · ").ifEmpty { null }
        meta?.let { note(it) }
        title(view.name.plain().shorten(SHORT_TITLE))
        connection()
        view.description?.plain()?.ifEmpty { null }?.let { note(it.shorten(SHORT_GIST), SOFT) }
        page.problem?.let { note(it, WARN) }
        val isProjectView = view.model == "project"
        if (link.problem == null) {
            val hasData = if (isProjectView) page.projects != null else page.issues != null
            if (page.loading && hasData) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshLinearCustomView(page, force = true) }
        }
        if (isProjectView) {
            val projects = page.projects
            if (projects == null) {
                if (page.loading || (page.problem == null && link.problem == null)) note("Loading projects…")
                return
            }
            if (projects.isEmpty()) {
                note("No projects in this view")
                return
            }
            projects.forEach { proj ->
                val dot = when (proj.health) {
                    "onTrack" -> GOOD
                    "atRisk" -> AMBER
                    "offTrack" -> BAD
                    else -> null
                }
                row(proj.name.plain().shorten(SHORT_TITLE), proj.subtitle.shorten(SHORT_GIST), dot = dot) {
                    actions.open(Page.LinearProjectIssuesPage(proj))
                }
            }
        } else {
            val issues = page.issues
            if (issues == null) {
                if (page.loading || (page.problem == null && link.problem == null)) note("Loading issues…")
                return
            }
            if (issues.isEmpty()) {
                note("No issues in this view")
                return
            }
            issues.forEach { issue ->
                val sub = listOfNotNull(issue.identifier, issue.stateName, issue.priorityLabel).joinToString(" · ")
                val dot = when (issue.stateType) {
                    "completed" -> GOOD
                    "started" -> accent
                    "canceled" -> BAD
                    else -> null
                }
                row(issue.title.plain().shorten(SHORT_TITLE), sub, dot = dot) {
                    actions.open(
                        Page.LinearIssuePage(project = null, identifier = issue.identifier).apply {
                            this.issue = issue
                            this.workspaceId = issue.workspaceId ?: page.fallbackWorkspaceId
                        },
                    )
                }
            }
        }
        if (page.hasMore) note("More items in Orca", MUTED)
    }

    private fun gitHubWorkItemPreviewPage(page: Page.GitHubWorkItemPreviewPage) {
        val kind = if (page.type.equals("pr", ignoreCase = true) || page.type.equals("pull_request", ignoreCase = true)) "Pull request" else "Issue"
        note(kind)
        title("${page.owner}/${page.ownerRepo}#${page.number}".shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        val item = page.item
        if (link.problem == null) {
            if (page.loading && item != null) note("Refreshing…", accent)
            else if (!page.loading && (item != null || page.problem != null)) {
                quiet(if (item == null) "Retry" else "Refresh") { actions.refreshGitHubWorkItemPreview(page) }
            }
        }
        if (item == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading…")
            return
        }
        val stateLine = listOfNotNull(
            item.state?.replaceFirstChar(Char::uppercase),
            "Draft".takeIf { item.draft && !item.state.equals("draft", ignoreCase = true) },
            item.author?.let { "by $it" },
        ).joinToString(" · ")
        val lines = listOfNotNull(
            item.title.plain().shorten(SHORT_GIST),
            stateLine.ifEmpty { null },
            item.labels.takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let { "Labels: $it" },
        )
        infoCard(lines.joinToString("\n\n"))
        val url = item.url
        if (url != null) {
            note("Open in Orca\n${redactUrlForDisplay(url).shorten(SHORT_GIST)}", MUTED)
        }
    }

    private fun agentStateColor(state: String): Int = when (state.lowercase(Locale.ROOT)) {
        "working", "running", "streaming" -> accent
        "waiting", "needs_you", "needs-input", "awaiting_input", "permission" -> AMBER
        "blocked", "error", "failed" -> BAD
        "done", "completed" -> GOOD
        else -> MUTED
    }

    private fun sessionTabsPage(page: Page.SessionTabsPage) {
        note(page.project.name.shorten(SHORT_TITLE))
        title("Open tabs")
        connection()
        page.problem?.let { note(it, WARN) }
        val caps = liveCapabilities(page.project.host)
        val tabs = page.tabs
        if (tabs == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading tabs…")
        } else if (tabs.isEmpty()) {
            note("No open tabs")
        } else {
            tabs.forEach { t ->
                val isActivating = page.activatingTabId == t.id
                val meta = listOfNotNull(
                    t.type,
                    "pinned".takeIf { t.pinned },
                    "exited".takeIf { t.exited },
                    "scrollback".takeIf { t.scrollbackRef != null },
                    if (t.type == "markdown") "tap to read" else "tap to focus",
                ).joinToString(" · ")
                val sub = if (isActivating) "Activating…" else meta
                if (t.type == "markdown") {
                    row(t.title.shorten(SHORT_TITLE), sub, dot = accent, dimmed = isActivating) {
                        actions.open(Page.MarkdownTabPage(page.project, t.id, t.title))
                    }
                    if (link.problem == null && !isActivating) {
                        quiet("Focus tab") { actions.activateSessionTab(page, t.id) }
                    }
                } else {
                    row(t.title.shorten(SHORT_TITLE), sub, dimmed = isActivating) {
                        if (link.problem == null && page.activatingTabId == null) {
                            actions.activateSessionTab(page, t.id)
                        }
                    }
                }
                val isTerminalTab = t.type == "terminal" || t.terminal != null || t.scrollbackRef != null
                if (isTerminalTab && link.problem == null && !isActivating) {
                    quiet("Open") { actions.openTerminalTab(page, t) }
                }
                val group = page.snapshot?.tabGroups?.firstOrNull { g -> t.id in g.tabOrder && g.tabOrder.size >= 2 }
                val orderIndex = group?.tabOrder?.indexOf(t.id) ?: -1
                if (link.problem == null && group != null && orderIndex >= 0) {
                    if (page.movingTabId == t.id) {
                        note("Moving tab…", accent)
                    } else if (page.movingTabId == null && page.activatingTabId == null && page.closingTabId == null) {
                        pillPair(
                            firstLabel = "Up",
                            firstActive = false,
                            firstEnabled = orderIndex > 0,
                            onFirst = { actions.moveSessionTab(page, t.id, -1) },
                            secondLabel = "Down",
                            secondActive = false,
                            secondEnabled = orderIndex < group.tabOrder.lastIndex,
                            onSecond = { actions.moveSessionTab(page, t.id, 1) },
                        )
                    }
                }
                if (link.problem == null) {
                    val termHandle = t.terminal
                    when {
                        page.closingTabId == t.id -> note("Closing tab…", accent)
                        page.confirmCloseTabId == t.id -> {
                            val forceClose = t.pinned && SESSION_TAB_CLOSE_FORCE_CAP in caps
                            note(if (forceClose) "Force close pinned tab?" else "Close this tab?", WARN)
                            pillPair(
                                firstLabel = "Yes, close",
                                firstActive = false,
                                onFirst = { actions.closeSessionTab(page, t.id, force = forceClose, terminal = termHandle) },
                                secondLabel = "Cancel",
                                secondActive = false,
                                onSecond = {
                                    page.confirmCloseTabId = null
                                    actions.redraw()
                                },
                            )
                        }
                        page.closingTabId == null -> {
                            if (t.exited && termHandle != null) {
                                quiet("Clean up exited") { actions.cleanupExitedSessionTab(page, t.id, termHandle) }
                            }
                            if (!t.pinned || SESSION_TAB_CLOSE_FORCE_CAP in caps) {
                                quiet("Close", WARN) {
                                    page.confirmCloseTabId = t.id
                                    actions.redraw()
                                }
                            }
                        }
                    }
                }
            }
        }
        if (link.problem == null) {
            if (page.creatingTerminal) {
                note("Opening terminal…", accent)
            } else {
                quiet("+ New terminal") { actions.createSessionTerminalTab(page, null) }
                if (page.shellChoices.isNotEmpty()) {
                    page.shellChoices.take(6).chunked(2).forEach { pair ->
                        val first = pair[0]
                        val second = pair.getOrNull(1)
                        pillPair(
                            firstLabel = first.shorten(18),
                            firstActive = false,
                            onFirst = { actions.createSessionTerminalTab(page, first) },
                            secondLabel = second?.shorten(18),
                            secondActive = false,
                            onSecond = second?.let { sh -> { actions.createSessionTerminalTab(page, sh) } },
                        )
                    }
                }
            }
            if (page.reopeningClosed) {
                note("Reopening closed tab…", accent)
            } else {
                quiet("Reopen closed tab") { actions.reopenClosedSessionTab(page) }
            }
            if (page.loading && tabs != null) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshSessionTabs(page) }
        }
    }

    private fun markdownTabPage(page: Page.MarkdownTabPage) {
        note(page.project.name.shorten(SHORT_TITLE))
        title(page.title.shorten(SHORT_TITLE))
        connection()
        page.saveError?.let { note(it, WARN) }
        page.problem?.let { note(it, WARN) }
        val doc = page.doc
        if (doc == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading document…")
        } else {
            if (doc.isDirty) note("Unsaved changes in Orca", AMBER)
            if (doc.truncated) note("Document truncated", WARN)
            val plain = doc.content.plain()
            val body = plain.shorten(2000)
            if (body.isEmpty()) {
                note("Empty document")
            } else {
                infoCard(body)
                if (plain.length > 2000) note("Preview shortened — open in Orca")
            }
            if (doc.editable && link.problem == null) {
                if (page.saving) {
                    note("Saving…", accent)
                } else {
                    quiet("Append note") { actions.saveMarkdownTabAppend(page) }
                }
            }
            val images = extractMarkdownHttpsImages(doc.content)
            if (images.isNotEmpty()) {
                heading(if (images.size == 1) "Image" else "Images")
                images.forEach { img ->
                    val imgTitle = img.alt.ifBlank { "Image" }
                    val isLoading = page.loadingImageUrl == img.url
                    val hostHint = redactUrlForDisplay(img.url).replace(HTTP_SCHEME_PREFIX_REGEX, "").substringBefore('/').shorten(28)
                    row(imgTitle.shorten(SHORT_TITLE), if (isLoading) "Loading…" else hostHint, dimmed = isLoading) {
                        if (link.problem == null && page.loadingImageUrl == null) {
                            actions.openMarkdownImage(page, img.url, imgTitle)
                        }
                    }
                }
            }
        }
        if (link.problem == null) {
            if (page.loading && doc != null) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshMarkdownTab(page) }
        }
    }

    private fun prFileDiffPage(page: Page.PrFileDiffPage) {
        note("PR #${page.prNumber} · +${page.file.additions} -${page.file.deletions}")
        title(page.file.path.substringAfterLast('/').shorten(SHORT_TITLE))
        if (page.file.path.contains('/')) note(page.file.path.shorten(SHORT_GIST), MUTED)
        connection()
        page.commentNote?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        if (link.problem == null) {
            if (!page.pullRequestId.isNullOrBlank()) {
                if (page.togglingViewed) {
                    note("Saving viewed…", accent)
                } else {
                    row(
                        if (page.viewed) "Viewed ✓" else "Mark viewed",
                        if (page.viewed) "Tap to mark unviewed" else "Tap to mark as viewed",
                        picked = page.viewed,
                    ) {
                        actions.togglePrFileDiffViewed(page)
                    }
                }
            }
            val loadedContents = page.contents
            if (page.commentingLine) {
                note("Posting line comment…", accent)
            } else if (
                loadedContents != null &&
                !loadedContents.originalIsBinary &&
                !loadedContents.modifiedIsBinary &&
                !loadedContents.originalTooLarge &&
                !loadedContents.modifiedTooLarge
            ) {
                val origLines = loadedContents.original.split('\n')
                val modLines = loadedContents.modified.split('\n')
                val firstChangedIdx = modLines.indices.firstOrNull { i -> i >= origLines.size || origLines[i] != modLines[i] }
                if (origLines != modLines && firstChangedIdx != null) {
                    val firstChangedLine = firstChangedIdx + 1
                    quiet("Comment line $firstChangedLine") {
                        actions.commentOnPrDiffLine(page, firstChangedLine)
                    }
                }
            }
            if (page.loading && page.contents != null) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshPrFileDiff(page) }
        }
        val contents = page.contents
        if (contents == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading diff…")
            return
        }
        if (contents.originalIsBinary || contents.modifiedIsBinary) {
            note("Binary file — open in Orca", WARN)
            return
        }
        if (contents.originalTooLarge || contents.modifiedTooLarge) {
            note("File too large for watch diff", WARN)
            return
        }
        val diffLines = buildCompactFileDiffLines(contents.original, contents.modified)
        if (diffLines.isEmpty()) {
            note("No text changes")
            return
        }
        val styled = SpannableStringBuilder()
        diffLines.forEachIndexed { idx, line ->
            if (idx > 0) styled.append('\n')
            val start = styled.length
            styled.append(line)
            val color = when {
                line.startsWith("+") -> GOOD
                line.startsWith("-") -> BAD
                line.startsWith("…") -> MUTED
                else -> SOFT
            }
            styled.setSpan(ForegroundColorSpan(color), start, styled.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val diffView = TextView(context).apply {
            text = styled
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.15f)
            background = GradientDrawable().apply {
                cornerRadius = 14 * density
                setColor(CARD)
            }
            val inset = (10 * density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        add(diffView, 6)
    }

    private fun gitHubProjectsPage(page: Page.GitHubProjectsPage) {
        title("GitHub Projects")
        connection()
        page.problem?.let { note(it, WARN) }
        val res = page.result
        if (link.problem == null) {
            if (page.resolvingRef) {
                note("Resolving project…", accent)
            } else {
                quiet("Open by ref") { actions.openGitHubProjectByRef(page) }
            }
            if (page.loading && res != null) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshGitHubProjects(page) }
        }
        if (res == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading projects…")
            return
        }
        res.error?.let { note(it.shorten(SHORT_GIST), WARN) }
        res.partialFailures.forEach { note(it.shorten(SHORT_GIST), WARN) }
        if (res.projects.isEmpty()) {
            note("No GitHub Projects found")
            return
        }
        res.projects.forEach { proj ->
            val sub = listOfNotNull(
                "${proj.owner} #${proj.number}",
                proj.itemCount?.let { if (it == 1) "1 item" else "$it items" },
                "Closed".takeIf { proj.closed },
            ).joinToString(" · ")
            row(
                proj.title.plain().shorten(SHORT_TITLE),
                sub,
                dot = if (proj.closed) MUTED else accent,
                dimmed = proj.closed,
            ) {
                actions.open(Page.GitHubProjectPage(proj))
            }
        }
    }

    private fun gitHubProjectPage(page: Page.GitHubProjectPage) {
        note("${page.project.owner} #${page.project.number}")
        title(page.project.title.plain().shorten(SHORT_TITLE))
        connection()
        page.mutationNote?.let { note(it, GOOD) }
        page.problem?.let { note(it, WARN) }
        if (link.problem == null) {
            if (page.loading && page.table != null) note("Refreshing…", accent)
            else if (!page.loading) quiet("Refresh") { actions.refreshGitHubProject(page, page.selectedViewId) }
        }
        val views = page.views.orEmpty()
        if (views.isNotEmpty()) {
            heading("Views")
            views.chunked(2).forEach { pair ->
                val first = pair[0]
                val second = pair.getOrNull(1)
                val firstActive = (page.selectedViewId ?: views.first().id) == first.id
                val secondActive = second != null && (page.selectedViewId ?: views.first().id) == second.id
                pillPair(
                    firstLabel = first.name.plain().shorten(18),
                    firstActive = firstActive,
                    firstEnabled = link.problem == null && !page.loading,
                    onFirst = {
                        actions.refreshGitHubProject(page, first.id)
                    },
                    secondLabel = second?.name?.plain()?.shorten(18),
                    secondActive = secondActive,
                    secondEnabled = link.problem == null && !page.loading,
                    onSecond = second?.let { v ->
                        {
                            actions.refreshGitHubProject(page, v.id)
                        }
                    },
                )
            }
        }
        if (page.loadingDetail) {
            infoCard("Loading item details…", ink = accent)
        }
        page.detailItem?.let { d ->
            heading(page.detailTitle?.plain()?.shorten(SHORT_TITLE) ?: "#${d.number}")
            val stateLine = listOfNotNull(
                if (d.draft) "Draft" else d.state?.replaceFirstChar(Char::uppercase),
                d.author?.let { "by $it" },
                d.commentCount?.takeIf { it > 0 }?.let { if (it == 1) "1 comment" else "$it comments" },
            ).joinToString(" · ").ifEmpty { null }
            val lines = listOfNotNull(
                d.title.plain().shorten(SHORT_GIST),
                stateLine,
                d.labels.takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let { "Labels: $it" },
                d.assignees.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "Assigned: $it" },
                d.body?.plain()?.ifBlank { null }?.shorten(SHORT_LINE),
            )
            infoCard(lines.joinToString("\n\n"))
            val rowItem = page.selectedItemRow
            val hasSlug = rowItem != null && !rowItem.owner.isNullOrBlank() && !rowItem.repo.isNullOrBlank() && rowItem.number != null
            val isPr = d.type.equals("PULL_REQUEST", ignoreCase = true) || d.type.equals("pr", ignoreCase = true) || rowItem?.type.equals("PULL_REQUEST", ignoreCase = true)
            val isClosed = d.state.equals("closed", ignoreCase = true)
            val isMerged = d.state.equals("merged", ignoreCase = true)
            if (link.problem == null) {
                if (page.mutatingItem) {
                    note("Updating…", accent)
                } else {
                    val editableFields = page.table?.editableFields.orEmpty()
                    if (rowItem != null && editableFields.isNotEmpty()) {
                        heading("Fields")
                        editableFields.forEach { field ->
                            val currentVal = rowItem.fieldValues[field.id]
                            val currentLabel = field.options.find { it.id == currentVal }?.name ?: currentVal
                            val picking = page.pickingFieldId == field.id
                            row(field.name.shorten(SHORT_TITLE), currentLabel?.shorten(28) ?: "Not set") {
                                page.pickingFieldId = if (picking) null else field.id
                                page.pickingLabels = false
                                page.pickingAssignees = false
                                page.pickingIssueType = false
                                actions.redraw()
                            }
                            if (picking) {
                                field.options.take(12).forEach { opt ->
                                    val isPicked = currentVal == opt.id || currentVal == opt.name
                                    row(opt.name.shorten(SHORT_TITLE), null, picked = isPicked) {
                                        actions.updateGitHubProjectItemField(page, field.id, field.kind, opt.id)
                                    }
                                }
                                if (currentVal != null) {
                                    quiet("Clear") { actions.clearGitHubProjectItemField(page, field.id) }
                                }
                            }
                        }
                    }
                    if (hasSlug) {
                        if (!isMerged) {
                            val nextState = if (isClosed) "open" else "closed"
                            val stateBtn = when {
                                isPr && isClosed -> "Reopen PR"
                                isPr -> "Close PR"
                                isClosed -> "Reopen issue"
                                else -> "Close issue"
                            }
                            quiet(stateBtn, if (isClosed) Color.WHITE else WARN) {
                                if (isPr) actions.updateGitHubProjectPrState(page, nextState)
                                else actions.updateGitHubProjectIssue(page, state = nextState)
                            }
                        }
                        if (!isPr) {
                            row("Issue type", if (page.pickingIssueType) "Tap to close" else "Set issue type") {
                                if (page.pickingIssueType) {
                                    page.pickingIssueType = false
                                    actions.redraw()
                                } else {
                                    page.pickingLabels = false
                                    page.pickingAssignees = false
                                    page.pickingFieldId = null
                                    actions.loadGitHubProjectIssueTypes(page)
                                }
                            }
                            if (page.pickingIssueType) {
                                val types = page.slugIssueTypes
                                when {
                                    types == null -> note("Loading issue types…", accent)
                                    types.isEmpty() -> note("No issue types", MUTED)
                                    else -> {
                                        types.take(12).forEach { itOpt ->
                                            row(itOpt.name.shorten(SHORT_TITLE), itOpt.description?.shorten(28)) {
                                                actions.updateGitHubProjectIssueType(page, itOpt.id)
                                            }
                                        }
                                        quiet("Clear type") { actions.updateGitHubProjectIssueType(page, null) }
                                    }
                                }
                            }
                            row("Labels", d.labels.takeIf { it.isNotEmpty() }?.joinToString(", ")?.shorten(SHORT_TITLE) ?: "Edit labels") {
                                if (page.pickingLabels) {
                                    page.pickingLabels = false
                                    actions.redraw()
                                } else {
                                    page.pickingAssignees = false
                                    page.pickingFieldId = null
                                    page.pickingIssueType = false
                                    actions.loadGitHubProjectItemPickers(page, labels = true, assignees = false)
                                }
                            }
                            if (page.pickingLabels) {
                                val allLabels = page.slugLabels
                                when {
                                    allLabels == null -> note("Loading labels…", accent)
                                    allLabels.isEmpty() -> note("No labels", MUTED)
                                    else -> {
                                        val current = d.labels.map { it.lowercase(Locale.ROOT) }.toSet()
                                        allLabels.take(MAX_REVIEWERS).forEach { lbl ->
                                            val on = lbl.lowercase(Locale.ROOT) in current
                                            row(lbl.shorten(SHORT_TITLE), if (on) "Tap to remove" else "Tap to add", picked = on) {
                                                if (on) actions.updateGitHubProjectIssue(page, removeLabels = listOf(lbl))
                                                else actions.updateGitHubProjectIssue(page, addLabels = listOf(lbl))
                                            }
                                        }
                                    }
                                }
                            }
                            row("Assignees", d.assignees.takeIf { it.isNotEmpty() }?.joinToString(", ")?.shorten(SHORT_TITLE) ?: "Edit assignees") {
                                if (page.pickingAssignees) {
                                    page.pickingAssignees = false
                                    actions.redraw()
                                } else {
                                    page.pickingLabels = false
                                    page.pickingFieldId = null
                                    page.pickingIssueType = false
                                    actions.loadGitHubProjectItemPickers(page, labels = false, assignees = true)
                                }
                            }
                            if (page.pickingAssignees) {
                                val allUsers = page.slugAssignees
                                when {
                                    allUsers == null -> note("Loading assignees…", accent)
                                    allUsers.isEmpty() -> note("No assignable users", MUTED)
                                    else -> {
                                        val current = d.assignees.map { it.lowercase(Locale.ROOT) }.toSet()
                                        allUsers.take(MAX_REVIEWERS).forEach { u ->
                                            val on = u.login.lowercase(Locale.ROOT) in current
                                            row(u.login.shorten(SHORT_TITLE), u.name?.shorten(28), picked = on) {
                                                if (on) actions.updateGitHubProjectIssue(page, removeAssignees = listOf(u.login))
                                                else actions.updateGitHubProjectIssue(page, addAssignees = listOf(u.login))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        quiet("Comment") { actions.commentGitHubProjectItem(page) }
                    }
                }
            }
            if (d.comments.isNotEmpty()) {
                heading(if (d.comments.size == 1) "Comment" else "Comments (${d.comments.size})")
                d.comments.takeLast(6).forEach { comment ->
                    val header = listOfNotNull(
                        comment.author.takeIf { it.isNotBlank() },
                        "bot".takeIf { comment.isBot },
                    ).joinToString(" · ").ifEmpty { "Comment" }
                    infoCard("$header\n${comment.body.plain().shorten(SHORT_LINE)}")
                    if (link.problem == null && hasSlug && !page.mutatingItem) {
                        quiet("Edit") { actions.editGitHubProjectComment(page, comment.id, comment.body) }
                    }
                }
            }
            quiet("Close details") {
                page.detailItem = null
                page.detailTitle = null
                page.selectedItemRow = null
                page.pickingFieldId = null
                page.pickingLabels = false
                page.pickingAssignees = false
                page.pickingIssueType = false
                actions.redraw()
            }
        }
        val table = page.table
        if (table == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading items…")
            return
        }
        table.error?.let { note(it.shorten(SHORT_GIST), WARN) }
        table.totalCount?.takeIf { it > 0 }?.let {
            note(if (it == 1) "1 item" else "$it items", MUTED)
        }
        if (table.items.isEmpty()) {
            note("No items in this view")
            return
        }
        table.items.take(40).forEach { item ->
            val sub = listOfNotNull(
                item.statusLabel,
                item.number?.let { "#$it" },
                if (item.draft || item.type.equals("DRAFT_ISSUE", ignoreCase = true)) "Draft" else item.state?.replaceFirstChar(Char::uppercase),
            ).joinToString(" · ").ifEmpty { null }
            val dot = when {
                item.draft || item.type.equals("DRAFT_ISSUE", ignoreCase = true) -> MUTED
                item.state.equals("closed", ignoreCase = true) || item.state.equals("merged", ignoreCase = true) -> GOOD
                else -> accent
            }
            val canOpenDetail = !item.owner.isNullOrBlank() && !item.repo.isNullOrBlank() && item.number != null
            if (canOpenDetail) {
                row(item.title.plain().shorten(SHORT_TITLE), sub, dot = dot) {
                    if (link.problem == null && !page.loadingDetail) {
                        actions.openGitHubProjectItemDetail(page, item)
                    }
                }
            } else {
                infoRow(item.title.plain().shorten(SHORT_TITLE), sub, dot = dot)
            }
        }
        if (table.items.size > 40) note("+${table.items.size - 40} more items in Orca", MUTED)
    }

    private fun mcpServersPage(page: Page.McpServersPage) {
        note(page.host.name.ifEmpty { "This computer" })
        title("MCP servers")
        connection()
        page.problem?.let { note(it, WARN) }
        page.restartNote?.let { note(it, GOOD) }
        if (link.problem == null) {
            val refreshing = page.loading && page.list != null
            if (page.checkingProblems) {
                note("Checking health…", accent)
                pillPair(
                    firstLabel = if (refreshing) "Refreshing…" else "Refresh",
                    firstActive = false,
                    firstEnabled = !page.loading,
                    onFirst = { actions.refreshMcpServers(page) },
                    secondLabel = "Cancel",
                    secondActive = false,
                    onSecond = { actions.cancelMcpProblems(page) },
                )
            } else {
                if (refreshing) note("Refreshing…", accent)
                pillPair(
                    firstLabel = "Refresh",
                    firstActive = false,
                    firstEnabled = !page.loading,
                    onFirst = { actions.refreshMcpServers(page) },
                    secondLabel = "Check",
                    secondActive = false,
                    onSecond = { actions.checkMcpProblems(page) },
                )
            }
            if (page.previewingPaste) note("Previewing paste…", accent)
            else quiet("Preview paste") { actions.previewMcpPasteConfig(page) }
        }
        if (page.pastePreview.isNotEmpty()) {
            heading("Paste preview")
            page.pastePreview.take(10).forEach { prev ->
                val sub = listOfNotNull(prev.transport, prev.detail.ifEmpty { null }?.let { redactEmbeddedUrls(it) }?.shorten(28)).joinToString(" · ")
                infoRow(prev.name.shorten(SHORT_TITLE), sub)
            }
            if (page.pastePreview.size > 10) note("+${page.pastePreview.size - 10} more", MUTED)
        }
        page.stale?.takeIf { it.count > 0 }?.let { st ->
            val parts = listOfNotNull(
                "${st.count} stale session${if (st.count == 1) "" else "s"}",
                "${st.restartable} restartable".takeIf { st.restartable > 0 },
                "${st.busy} busy".takeIf { st.busy > 0 },
            )
            infoCard(parts.joinToString(" · "), ink = WARN)
            if (link.problem == null && st.restartable > 0) {
                when {
                    page.restartingStale -> note("Restarting stale sessions…", accent)
                    page.confirmingRestartStale -> {
                        strong("Confirm restart (${st.restartable})") { actions.restartStaleMcpSessions(page) }
                        quiet("Cancel") {
                            page.confirmingRestartStale = false
                            actions.redraw()
                        }
                    }
                    else -> quiet("Restart stale (${st.restartable})") {
                        page.confirmingRestartStale = true
                        page.restartNote = null
                        actions.redraw()
                    }
                }
            }
        }
        val list = page.list
        if (list == null) {
            if (page.loading || (page.problem == null && link.problem == null)) note("Loading MCP servers…")
            return
        }
        if (list.agentProblemCount > 0) {
            note("${list.agentProblemCount} agent problem${if (list.agentProblemCount == 1) "" else "s"}", WARN)
        }
        if (list.servers.isEmpty()) {
            note("No MCP servers configured")
        } else {
            val availAgents = link.directory?.agentAvailability(page.host.id).orEmpty().map { it.agent }
            list.servers.forEach { server ->
                val problem = page.problems[server.id]
                val badges = listOfNotNull(
                    problem?.summary?.let { redactEmbeddedUrls(it) }?.shorten(28),
                    server.transport,
                    "Remote".takeIf { server.remote },
                    "Key missing".takeIf { server.keyMissing },
                    "Sign in".takeIf { server.needsSignIn },
                    "${server.agentsOffCount} agents off".takeIf { server.agentsOffCount > 0 },
                    server.scope,
                ).joinToString(" · ")
                val dot = when {
                    problem != null || server.keyMissing || server.needsSignIn -> BAD
                    server.agentsOffCount > 0 -> AMBER
                    else -> GOOD
                }
                val isSelected = page.selectedId == server.id
                row(server.name.shorten(SHORT_TITLE), badges.shorten(SHORT_GIST), dot = dot) {
                    if (link.problem == null) actions.selectMcpServer(page, server.id)
                }
                if (isSelected) {
                    problem?.let { note("Problem: ${redactEmbeddedUrls(it.summary).shorten(SHORT_GIST)}", WARN) }
                    if (page.loadingDetails) {
                        note("Loading details…", accent)
                    } else {
                        page.details?.takeIf { it.id == server.id }?.let { d ->
                            val detailLines = listOfNotNull(
                                displayVersion(d.version)?.let { "Version: $it" },
                                d.url?.let { "URL: ${redactUrlForDisplay(it).shorten(SHORT_GIST)}" },
                                d.command?.let { cmd ->
                                    val args = redactArgsForDisplay(d.args)
                                    "Cmd: ${redactInlineSecrets(cmd)}${if (args.isNotEmpty()) " $args" else ""}".shorten(SHORT_GIST)
                                },
                                d.headers.takeIf { it.isNotEmpty() }?.let { hdrs ->
                                    "Headers:\n" + hdrs.joinToString("\n") { "  ${if (it.configured) "✓" else "○"} ${it.key}" }
                                },
                                d.env.takeIf { it.isNotEmpty() }?.let { envs ->
                                    "Env:\n" + envs.joinToString("\n") { "  ${if (it.configured) "✓" else "○"} ${it.key}" }
                                },
                            )
                            if (detailLines.isNotEmpty()) {
                                infoCard(detailLines.joinToString("\n"))
                            } else {
                                note("No extra details", MUTED)
                            }
                        }
                    }
                    if (link.problem == null) {
                        val busy = page.updatingServerId == server.id
                        if (busy) note("Saving…", accent)
                        if (server.transport == "command") {
                            row(
                                "Shared process",
                                if (server.sharedProcess) "Reuses one process" else "Per-session process",
                                picked = server.sharedProcess,
                                dimmed = busy,
                            ) {
                                if (!busy) actions.toggleMcpServerSharedProcess(page, server.id, !server.sharedProcess)
                            }
                        }
                        val allOn = server.workspaces?.let { it.later && it.off.isEmpty() } ?: false
                        row(
                            "All workspaces",
                            server.scope ?: if (allOn) "Enabled everywhere" else "Limited scope",
                            picked = allOn,
                            dimmed = busy,
                        ) {
                            if (!busy) actions.setMcpServerAllWorkspaces(page, server.id, !allOn)
                        }
                        val agents = (listOf("claude", "codex") + availAgents + list.agentFiles.keys + server.agentsOff).distinct()
                        if (agents.isNotEmpty()) {
                            heading("Agents")
                            agents.forEach { agentId ->
                                val enabled = agentId !in server.agentsOff
                                row(
                                    agentDisplayName(agentId),
                                    if (enabled) "On · tap to disable" else "Off · tap to enable",
                                    picked = enabled,
                                    dimmed = busy,
                                ) {
                                    if (!busy) actions.toggleMcpServerAgent(page, server.id, agentId, !enabled)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (link.problem == null && list.agentFiles.isNotEmpty()) {
            heading("Agent file sync")
            list.agentFiles.forEach { (agentId, allowed) ->
                val syncingFile = page.updatingServerId == "agentFile:$agentId"
                row(
                    agentDisplayName(agentId),
                    when {
                        syncingFile -> "Saving…"
                        allowed -> "Syncs MCP config"
                        else -> "Config sync off"
                    },
                    picked = allowed,
                    dimmed = syncingFile,
                ) {
                    if (!syncingFile) actions.toggleMcpAgentFileAllowed(page, agentId, !allowed)
                }
            }
        }
        page.discovered?.takeIf { it.isNotEmpty() }?.let { rows ->
            heading("In your agents")
            rows.take(12).forEach { disc ->
                val sub = listOfNotNull(
                    disc.transport,
                    disc.agents.takeIf { it.isNotEmpty() }?.joinToString(", ") { agentDisplayName(it) },
                    disc.projectNames.takeIf { it.isNotEmpty() }?.joinToString(", "),
                    disc.detail?.let { redactEmbeddedUrls(it) }?.shorten(28),
                ).joinToString(" · ")
                infoRow(disc.name.shorten(SHORT_TITLE), sub.shorten(SHORT_GIST))
                if (link.problem == null) {
                    if (page.copyingMcpKey == disc.key) note("Copying…", accent)
                    else if (page.copyingMcpKey == null) quiet("Copy") { actions.copyDiscoveredMcpServer(page, disc.key) }
                }
            }
            if (rows.size > 12) note("+${rows.size - 12} more discovered", MUTED)
        }
    }

    private fun agentDisplayName(id: String): String =
        if (id == "blank") "Plain terminal" else Coder.agentName(id)

    private fun formatAutoRestoreFit(ms: Long?, loaded: Boolean = true): String = when {
        !loaded -> "Loading…"
        ms == null -> "Indefinite"
        ms == 0L -> "Off"
        ms == 30_000L -> "30s"
        ms == 120_000L -> "2m"
        ms == 300_000L -> "5m"
        else -> if (ms % 60_000L == 0L) "${ms / 60_000L}m" else "${ms / 1000L}s"
    }

    private fun displayVersion(version: String?): String? =
        version?.trim()?.takeIf { it.isNotEmpty() && !SHA256_VERSION_PATTERN.matches(it) }

    private fun humanizePlatform(raw: String?): String? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        null, "" -> null
        "darwin", "macos" -> "macOS"
        "win32", "windows" -> "Windows"
        "linux" -> "Linux"
        else -> raw.trim()
    }

    private fun humanizeForkSyncReason(reason: String?): String? {
        val raw = reason?.trim()?.ifEmpty { null } ?: return null
        return when (raw.lowercase(Locale.ROOT)) {
            "no_upstream", "no-upstream" -> "No upstream remote"
            "dirty", "dirty_worktree", "dirty-worktree" -> "Uncommitted changes"
            "conflict", "conflicts", "merge_conflict", "merge-conflict" -> "Merge conflicts"
            "diverged" -> "Branches diverged"
            "detached", "detached_head", "detached-head" -> "Detached HEAD"
            "not_fork", "not-fork" -> "Not a fork"
            "auth", "auth_failed", "auth-failed", "unauthorized" -> "Auth failed"
            "offline", "network_error", "network-error" -> "Network unavailable"
            "up_to_date", "up-to-date" -> "Already up to date"
            else -> if (raw.contains('_') && !raw.contains(' ')) raw.replace('_', ' ').replaceFirstChar(Char::uppercase) else raw
        }
    }

    private fun humanizeMirrorBlocked(code: String?): String? {
        val raw = code?.trim()?.ifEmpty { null } ?: return null
        return when (raw.lowercase(Locale.ROOT)) {
            "thread_unavailable" -> "Thread unavailable"
            "not_in_channel" -> "Not in channel"
            else -> if (raw.contains('_') && !raw.contains(' ')) raw.replace('_', ' ').replaceFirstChar(Char::uppercase) else raw
        }
    }

    private fun shortenRemoteUrl(raw: String): String {
        val clean = raw.trim()
        val uri = runCatching { java.net.URI(clean) }.getOrNull()
        val host = uri?.host?.removePrefix("www.")?.ifEmpty { null }
        val segments = uri?.path?.split('/')?.filter { it.isNotBlank() }.orEmpty()
        if (host != null && segments.size >= 2) {
            val repo = segments[1].removeSuffix(".git")
            return "$host · ${segments[0]}/$repo"
        }
        return redactUrlForDisplay(clean).shorten(SHORT_GIST)
    }

    private fun extractRelativeMarkdownLinks(markdown: String, entryPath: String): List<Pair<String, String>> {
        val baseDir = entryPath.trim('/').substringBeforeLast('/', "")
        val seen = LinkedHashSet<String>()
        val out = ArrayList<Pair<String, String>>()
        for (match in MD_LINK_PATTERN.findAll(markdown)) {
            if (out.size >= 8) break
            val label = match.groupValues[1].trim()
            val rawTarget = match.groupValues[2].trim().substringBefore('#').substringBefore('?').trim()
            if (rawTarget.isEmpty() || rawTarget.startsWith("/") || rawTarget.contains("://") || rawTarget.startsWith("mailto:")) continue
            if (rawTarget.length > 2 && rawTarget[1] == ':' && rawTarget[0].isLetter()) continue
            val combined = if (baseDir.isEmpty()) rawTarget else "$baseDir/$rawTarget"
            val parts = ArrayList<String>()
            var escaped = false
            for (seg in combined.replace('\\', '/').split('/')) {
                when {
                    seg.isEmpty() || seg == "." -> Unit
                    seg == ".." -> if (parts.isEmpty()) {
                        escaped = true
                        break
                    } else {
                        parts.removeAt(parts.lastIndex)
                    }
                    else -> parts.add(seg)
                }
            }
            if (escaped || parts.isEmpty()) continue
            val resolved = parts.joinToString("/")
            if (seen.add(resolved)) {
                out += (label.ifEmpty { parts.last() } to resolved)
            }
        }
        return out
    }

    private fun importSourcesSection(result: dev.orcawatch.orca.BotImportSourcesResult?) {
        val groups = result?.sources?.filter { it.bots.isNotEmpty() }.orEmpty()
        if (groups.isEmpty()) return
        heading("Importable bots")
        groups.take(6).forEach { grp ->
            val names = grp.bots.take(4).joinToString(", ") { b ->
                val imported = b.importedAsName?.let { " → $it" }.orEmpty()
                "${b.name.shorten(22)}$imported"
            }
            val extra = if (grp.bots.size > 4) " (+${grp.bots.size - 4})" else ""
            infoRow(grp.app.replaceFirstChar(Char::uppercase).shorten(SHORT_TITLE), "$names$extra")
        }
    }

    private fun visualPreviewCard(page: Page.ChatPage) {
        val vp = page.visualPreview ?: return
        heading(page.visualFileName?.shorten(SHORT_TITLE) ?: "Visual preview")
        if (!vp.ok) {
            note(vp.error?.shorten(SHORT_GIST) ?: "Could not load visual", WARN)
        } else {
            val html = vp.html.orEmpty()
            val summary = stripHtmlScriptAndStyle(html)
                .replace(HTML_STRIP_TAGS, " ")
                .replace(MULTI_SPACE, " ")
                .trim()
                .shorten(SHORT_LINE)
            if (summary.isNotEmpty()) {
                infoCard(summary)
            } else {
                note("Visual loaded (${vp.sizeBytes ?: 0} bytes)", MUTED)
            }
            val imgSrcs = extractVisualImageSrcs(html)
            if (imgSrcs.isNotEmpty() && link.problem == null) {
                imgSrcs.forEach { src ->
                    val loadingImg = page.loadingVisualImageSrc == src
                    val imgName = src.substringAfterLast('/').shorten(SHORT_TITLE)
                    row(imgName, if (loadingImg) "Loading image…" else "Tap to view image", dot = accent, dimmed = loadingImg) {
                        if (page.loadingVisualImageSrc == null) actions.openChatVisualImage(page, src)
                    }
                }
            }
        }
        quiet("Close visual") {
            page.visualPreview = null
            page.visualFileName = null
            actions.redraw()
        }
    }

    private fun textAttachmentCard(page: Page.ChatPage) {
        if (TEXT_ATTACHMENT_READ_CAP !in liveCapabilities(page.bot.host)) return
        val attText = page.extraAttachmentText
        val activePath = page.activeAttachmentPath
        val loadingPath = page.loadingAttachmentPath
        if (attText == null && activePath == null && loadingPath == null) return
        heading("Attachment")
        if (!attText.isNullOrEmpty()) {
            infoCard(attText.shorten(MAX_LINE))
        }
        if (loadingPath != null && attText == null) {
            note("Loading attachment…", accent)
        } else if (activePath != null && !page.attachmentEof && link.problem == null) {
            if (loadingPath == activePath) {
                note("Loading more…", accent)
            } else {
                quiet("Load more") { actions.loadMoreTextAttachment(page, activePath) }
            }
        }
        if (page.attachmentEof && (activePath != null || !attText.isNullOrEmpty())) {
            note("End of attachment", MUTED)
        }
    }

    private fun verifiedPathsSection(page: Page.ChatPage) {
        val existing = page.verifiedPaths.entries.filter { it.value }.map { it.key }
        if (existing.isEmpty()) return
        heading("Verified files")
        existing.take(6).forEach { path ->
            val shortName = path.trimEnd('/').substringAfterLast('/').shorten(SHORT_TITLE)
            infoRow(shortName, path.takeIf { it != shortName }?.shorten(SHORT_GIST), dot = GOOD)
        }
        if (existing.size > 6) note("+${existing.size - 6} more files", MUTED)
    }

    private fun failedRunBanner(page: Page.ChatPage, chat: BotChat) {
        (chat.progress as? Progress.Failed)?.let { failed ->
            note(failed.why, WARN)
        }
        val stalled = chat.stalledRuns.filter { !it.sentAgain }
        if (stalled.isEmpty()) return
        stalled.forEach { run ->
            val summary = listOfNotNull(
                run.automationName?.takeIf { it.isNotBlank() } ?: "Automation run",
                run.error?.takeIf { it.isNotBlank() } ?: run.text?.takeIf { it.isNotBlank() },
            ).joinToString(" · ").shorten(SHORT_GIST)
            note(summary, WARN)
            if (link.problem == null) {
                if (page.sendingRunId == run.runId) note("Sending again…", accent)
                else quiet("Send again") { actions.sendBotRunAgain(page, run.runId) }
            }
        }
    }

    private fun botOfferControls(page: Page.ChatPage, chat: BotChat) {
        if (BOTS_OFFER_ANSWER_CAP !in liveCapabilities(page.bot.host) || link.problem != null) return
        val cards = chat.offerCards
        if (cards.isEmpty()) return
        heading(if (cards.size == 1) "Offer" else "Offers")
        cards.forEach { card ->
            val detail = listOfNotNull(
                card.title.plain().takeIf { it.isNotBlank() }?.shorten(SHORT_TITLE),
                card.summary?.plain()?.takeIf { it.isNotBlank() }?.shorten(SHORT_GIST),
            ).joinToString("\n")
            if (detail.isNotEmpty()) infoCard(detail)
            if (page.answeringOffer) {
                note("Sending response…", accent)
            } else if (card.canImportAccept) {
                pillPair(
                    firstLabel = "Import all",
                    firstActive = false,
                    onFirst = { actions.answerBotOffer(page, BOT_IMPORT_ACCEPT_ANSWER) },
                    secondLabel = "Dismiss",
                    secondActive = false,
                    onSecond = { actions.answerBotOffer(page, BOT_OFFER_DISMISS_ANSWER) },
                )
            } else {
                note("Open in Orca", MUTED)
                quiet("Dismiss") { actions.answerBotOffer(page, BOT_OFFER_DISMISS_ANSWER) }
            }
        }
    }

    private fun botRequestCardsSection(page: Page.ChatPage, chat: BotChat) {
        val cards = chat.requestCards
        if (cards.isEmpty()) return
        heading(if (cards.size == 1) "Bot request" else "Bot requests")
        cards.forEach { card ->
            val titleLine = listOfNotNull(
                card.toBotName?.takeIf { it.isNotBlank() }?.let { "To $it" },
                card.subject?.plain()?.takeIf { it.isNotBlank() }?.shorten(SHORT_TITLE),
            ).joinToString(" · ").ifEmpty { "Bot request" }
            val bodyLine = listOfNotNull(
                card.purpose?.plain()?.takeIf { it.isNotBlank() }?.shorten(SHORT_GIST),
                card.text?.plain()?.takeIf { it.isNotBlank() }?.shorten(SHORT_GIST),
            ).joinToString("\n").ifEmpty { null }
            infoCard(if (bodyLine != null) "$titleLine\n$bodyLine" else titleLine)
            card.refusal?.plain()?.takeIf { it.isNotBlank() }?.let { refusal ->
                note(refusal.shorten(SHORT_GIST), WARN)
            }
            val msgId = card.messageId?.trim()?.ifEmpty { null } ?: return@forEach
            page.requestOutcomes[msgId]?.let { out ->
                val parts = listOfNotNull(
                    out.outcome?.replace('_', ' ')?.replaceFirstChar(Char::uppercase),
                    out.botName,
                    "Delivered".takeIf { out.delivered },
                    out.answer?.plain()?.shorten(SHORT_GIST),
                )
                if (parts.isNotEmpty()) infoCard(parts.joinToString(" · "), ink = if (out.delivered) GOOD else SOFT)
            }
            if (link.problem == null) {
                if (page.checkingRequestId == msgId) note("Checking outcome…", accent)
                else quiet("Check outcome") { actions.checkBotRequestOutcome(page, msgId) }
            }
        }
    }

    private fun humanizeStorageKind(kind: String): String = when (kind) {
        "host-key" -> "Host key storage"
        "refused" -> "Keychain unavailable"
        "os-keychain" -> "OS keychain"
        else -> kind.replace('-', ' ').replaceFirstChar(Char::uppercase)
    }

    /** Two compact side-by-side pill buttons fitting symmetrically inside the round bezel. */
    private fun pillPair(
        firstLabel: String,
        firstActive: Boolean,
        firstEnabled: Boolean = true,
        onFirst: () -> Unit,
        secondLabel: String? = null,
        secondActive: Boolean = false,
        secondEnabled: Boolean = true,
        onSecond: (() -> Unit)? = null,
    ) {
        val rowView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun makePill(words: String, active: Boolean, enabled: Boolean, onTap: () -> Unit): TextView {
            labels += words
            val ink = pillTextInk(active = active, enabled = enabled)
            return label(words, 13f, ink, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                minHeight = (48 * density).toInt()
                val padH = (8 * density).toInt()
                setPadding(padH, 0, padH, 0)
                alpha = disabledViewAlpha(isCard = !active, enabled = enabled)
                isEnabled = enabled
                isClickable = enabled
                asButtonRole()
                background = pressable(
                    when {
                        !enabled -> CARD_DIM
                        active -> accent
                        else -> CARD
                    },
                    24 * density,
                )
                if (enabled) setOnClickListener { settled(onTap) }
            }
        }
        val gapPx = (6 * density).toInt()
        rowView.addView(
            makePill(firstLabel, firstActive, firstEnabled, onFirst),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = if (secondLabel != null && onSecond != null) gapPx / 2 else 0
            },
        )
        if (secondLabel != null && onSecond != null) {
            rowView.addView(
                makePill(secondLabel, secondActive, secondEnabled, onSecond),
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginStart = gapPx / 2
                },
            )
        }
        add(rowView, 6, roundPillMarginPx(screen, isRound))
    }

    private fun needRow(bot: Bot, need: Need) {
        val open = need.open ?: return note(need.words, WARN)
        row(need.words.plain().shorten(SHORT_GIST), null, dot = AMBER) {
            actions.openNeed(bot, open().apply { if (this is Page.ItemPage) tell = true else if (this is Page.ChatPage) tell = true })
        }
    }

    private fun write(page: Page.Write) {
        title("Write")
        page.hintText?.let { note(it) }
        val errorVisible = nextWriteErrorState(null, page.errorNote).first
        val errorView = label(if (errorVisible) page.errorNote.orEmpty() else "", 12f, WARN).apply {
            visibility = if (errorVisible) View.VISIBLE else View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        writeErrorView = errorView
        val onTextChanged: (String) -> Unit = { updated ->
            if (page.errorNote != null || errorView.visibility == View.VISIBLE) {
                page.errorNote = null
                errorView.text = ""
                errorView.visibility = View.GONE
            }
            page.onTextChanged?.invoke(updated)
        }
        val input = field(
            page.initial,
            commandMode = page.initial.startsWith("/"),
            codeMode = page.codeMode,
            trim = page.trim,
            allowEmpty = page.allowEmpty,
            onTextChanged = onTextChanged,
        ) {
            if (page.submitted) return@field
            actions.written(page, it)
        }
        val submit: () -> Unit = {
            if (!page.submitted) {
                val raw = input.text.toString()
                val words = if (page.trim) raw.trim() else raw
                if (page.allowEmpty || words.isNotEmpty()) {
                    context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
                    actions.written(page, words)
                }
            }
        }
        val actionLabel = if (page.trim) "Send" else "Save"
        if (page.codeMode && !page.showPresets) {
            quiet(actionLabel, onTap = submit)
        }
        add(errorView, 8)
        add(input, 8)
        strong(actionLabel, onTap = submit)
        if (page.showPresets) {
            heading("Or pick one")
            page.presets.ifEmpty { READY_WORDS }.forEach { words ->
                row(words, null) {
                    if (page.submitted) return@row
                    actions.written(page, words)
                }
            }
        }
    }

    private fun more(page: Page.More, isAssistant: Boolean) {
        val state = link.bots.find { it.bot.key == page.key } ?: return note("This bot is gone")
        val bot = state.bot
        val now = System.currentTimeMillis()
        title(bot.name)
        connection()
        link.directory?.problems?.forEach { note(it, WARN) }
        val items = state.items
        if (items == null) {
            state.needsYou.forEach { itemRow(bot, it, now) }
            if (link.directory?.loading == true) note("Loading items…")
        } else {
            val (waiting, rest) = items.partition { it.needsYou(now) }
            section("Needs you", waiting) { itemRow(bot, it, now) }
            section("In progress", rest.filter { it.status == "working" }) { itemRow(bot, it, now) }
            section("Waiting", rest.filter { it.status == "waiting" }) { itemRow(bot, it, now) }
            section("Planned", rest.filter { it.status == "planned" }) { itemRow(bot, it, now) }
            section("Snoozed", rest.filter { it.status == "needs_you" }) { itemRow(bot, it, now) }
            section("Closed lately", rest.filterNot { it.isOpen }) { itemRow(bot, it, now) }
            if (items.isEmpty()) note("No items")
        }
        section("Active workers", state.workers) { workerRow(bot, it) }
        section("Up next", state.suggestions) { suggestionRow(bot, it) }
        if (state.upNextUnseen > 0 && state.suggestions.isEmpty()) {
            note("${state.upNextUnseen} new Up next suggestion${if (state.upNextUnseen == 1) "" else "s"}", accent)
        }
        section("Waiting on", state.waits) { automationRow(bot, it, now) }
        section("Works by itself", state.automations) { automationRow(bot, it, now) }
        section("Chats", state.chats.filterNot { it.closed || it.isHome }.sortedByDescending { it.needsYou }.take(MAX_CHATS)) { chatRow(bot, it) }
        page.ownWork?.let { own ->
            val myChats = own.chatsByBot[bot.id].orEmpty()
            if (myChats.isNotEmpty()) {
                heading("Your side chats")
                myChats.take(MAX_CHATS).forEach { sc ->
                    val scTitle = sc.title.ifBlank { "Side chat" }
                    row(scTitle.plain().shorten(SHORT_TITLE), null) {
                        actions.open(Page.ChatPage(bot, scTitle, null, paneKey = sc.paneKey))
                    }
                }
            }
            own.othersWorkByBot[bot.id]?.let { ow ->
                val parts = listOfNotNull(
                    ow.chatCount.takeIf { it > 0 }?.let { "$it ${if (it == 1) "chat" else "chats"}" },
                    ow.paneCount.takeIf { it > 0 }?.let { "$it ${if (it == 1) "pane" else "panes"}" },
                    ow.dispatchCount.takeIf { it > 0 }?.let { "$it ${if (it == 1) "dispatch" else "dispatches"}" },
                    ow.workspaceCount.takeIf { it > 0 }?.let { "$it ${if (it == 1) "workspace" else "workspaces"}" },
                    ow.automationCount.takeIf { it > 0 }?.let { "$it ${if (it == 1) "automation" else "automations"}" },
                )
                if (parts.isNotEmpty()) infoRow("Others' work", parts.joinToString(" · "))
            }
        }
        if (link.problem == null) {
            row(
                "All chats",
                if (page.showingAllChats) "Showing full list" else "Include closed & older",
                picked = page.showingAllChats,
            ) {
                actions.toggleShowAllBotChats(page)
            }
            if (page.showingAllChats) {
                val allList = page.allChats?.chats
                when {
                    allList == null -> note("Loading chats…", accent)
                    allList.isEmpty() -> note("No chats found")
                    else -> allList.take(MAX_CHATS).forEach { entry ->
                        val displayTitle = if (entry.home && !entry.closed) {
                            "Home chat"
                        } else {
                            entry.title?.ifBlank { null } ?: "Chat"
                        }
                        val sub = listOfNotNull(
                            "Home".takeIf { entry.home && entry.closed },
                            "Closed".takeIf { entry.closed },
                            entry.reason?.shorten(24),
                            (entry.lastSaid ?: entry.lastAsked)?.plain()?.shorten(SHORT_TITLE),
                        ).joinToString(" · ").ifEmpty { null }
                        val targetSid = if (entry.home && !entry.closed) null else entry.id
                        row(displayTitle.plain().shorten(SHORT_TITLE), sub) {
                            actions.open(Page.ChatPage(bot, displayTitle, targetSid))
                        }
                    }
                }
            }
            quiet("Search chats") { actions.open(Page.SearchChatsPage(bot)) }
            row("Group chats", "Rooms with multiple bots") { actions.open(Page.GroupsPage(bot.host)) }
            row("Tools & MCP", "Connected servers & health") { actions.open(Page.ToolsPage(bot)) }
        }
        row("Connection", connectionSummary()) { actions.open(Page.Connection()) }
        heading("Bot")
        if (link.problem == null) {
            if (page.loadingAvatar) note("Loading avatar…", accent)
            else quiet("View avatar") { actions.viewBotAvatar(page) }
        }
        page.shareStatus?.let { ss ->
            heading("Share link")
            when {
                ss.error != null -> infoCard(ss.error.shorten(SHORT_GIST), ink = WARN)
                ss.shares.isEmpty() -> infoCard(ss.status.replace('-', ' ').replaceFirstChar(Char::uppercase))
                else -> ss.shares.take(4).forEach { sh ->
                    val meta = listOfNotNull(
                        "Canonical".takeIf { sh.canonical },
                        redactUrlForDisplay(sh.url).replace(HTTP_SCHEME_PREFIX_REGEX, "").shorten(SHORT_GIST),
                    ).joinToString(" · ")
                    infoRow(sh.name.shorten(SHORT_TITLE), meta, dot = GOOD)
                }
            }
        }
        importSourcesSection(page.importSources)
        page.roster?.bots?.find { it.id == bot.id || it.name.equals(bot.name, ignoreCase = true) }?.let { entry ->
            val lines = listOfNotNull(
                entry.specialty?.shorten(SHORT_GIST),
                entry.linked.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "Connectors: $it" },
                entry.agent?.let { "Agent: ${agentDisplayName(it)}" },
                entry.chatCount?.let { if (it == 1) "1 chat" else "$it chats" },
            )
            if (lines.isNotEmpty()) infoCard(lines.joinToString("\n"))
        }
        page.agentChoices?.let { choices ->
            val lines = listOfNotNull(
                choices.defaultAgent?.let { "Default agent: ${agentDisplayName(it)}" },
                choices.agents.takeIf { it.isNotEmpty() }?.let { "Agents: ${it.joinToString(", ") { a -> agentDisplayName(a) }}" },
                choices.unavailable.takeIf { it.isNotEmpty() }?.let { "Unavailable: ${it.keys.joinToString(", ") { a -> agentDisplayName(a) }}" },
                "Bots disabled".takeIf { choices.botsEnabled == false },
            )
            if (lines.isNotEmpty()) infoCard(lines.joinToString("\n"), ink = if (choices.botsEnabled == false) WARN else SOFT)
        }
        page.problem?.let { note(it, WARN) }
        if (page.pausing) {
            note("Saving…")
        } else {
            row("Paused", if (bot.paused) "Tap to wake ${bot.name}" else "Tap to pause ${bot.name}", picked = bot.paused) {
                actions.pauseBot(page, bot, !bot.paused)
            }
        }
        when {
            page.savingPermission -> note("Saving permissions…", accent)
            page.confirmingFullAccess -> {
                note("${bot.name} will run tools without asking", WARN)
                strong("Allow full access") { actions.setAsksBeforeActing(page, bot, asks = false) }
                quiet("Keep asking") {
                    page.confirmingFullAccess = false
                    actions.redraw()
                }
            }
            else -> row(
                "Ask before acting",
                if (bot.asksBeforeActing) "Confirms before running tools" else "Full access: acts without asking",
                picked = bot.asksBeforeActing,
            ) {
                if (bot.asksBeforeActing) {
                    page.confirmingFullAccess = true
                    actions.redraw()
                } else {
                    actions.setAsksBeforeActing(page, bot, asks = true)
                }
            }
        }
        if (page.checking || state.lookingAround) {
            note(if (state.lookingAround) "Looking around…" else "Checking for work…", accent)
        } else {
            if (page.checked) note("Check started", GOOD)
            quiet("Check for work now") { actions.lookNow(page, bot) }
        }
        if (link.problem == null && !isAssistant && (page.retryingKickoff || (!bot.paused && bot.firstRun))) {
            if (page.retryingKickoff) {
                note("Retrying kickoff…", accent)
            } else {
                if (bot.remoteOfferKickoff) note("Remote offer kickoff pending", accent)
                quiet("Retry kickoff") { actions.retryBotKickoff(page, bot) }
            }
        }
        if (link.problem == null) {
            row("Look around", bot.lookAround.summary, dot = if (bot.lookAround.on) GOOD else null) {
                actions.open(Page.LookAroundPage(bot))
            }
            val actSub = when {
                state.inProgress.isNotEmpty() && state.completed.isNotEmpty() ->
                    "${state.inProgress.size} in progress · ${state.completed.size} recent"
                state.inProgress.isNotEmpty() -> "${state.inProgress.size} in progress"
                state.completed.isNotEmpty() -> "${state.completed.size} recent"
                else -> "Runs, workers & threads"
            }
            row("Recent activity", actSub, dot = if (state.inProgress.isNotEmpty()) accent else null) {
                actions.open(Page.ActivityPage(bot))
            }
            row("Memory", "Add notes & view changes") { actions.open(Page.MemoryPage(bot)) }
            row("Skills", "Installed agent skills") { actions.open(Page.SkillsPage(bot)) }
            if (!isAssistant) {
                row("New automation", "Schedule a recurring run") { actions.open(Page.NewAutomationPage(bot)) }
            }
            row("Webhooks", "Incoming hooks & pause") { actions.open(Page.WebhooksPage(bot)) }
            val hostPairedAsks = link.directory?.pairedAsks(bot.host.id).orEmpty()
            val botPairedCount = state.pairedAsks.size
            val hostPairedCount = maxOf(botPairedCount, hostPairedAsks.size)
            val accessSub = when {
                botPairedCount > 0 && hostPairedCount > botPairedCount ->
                    "$botPairedCount for ${bot.name} · $hostPairedCount waiting"
                hostPairedCount == 1 -> "1 paired server waiting"
                hostPairedCount > 1 -> "$hostPairedCount paired servers waiting"
                else -> "People and paired servers"
            }
            row("Access requests", accessSub, dot = AMBER.takeIf { hostPairedCount > 0 }) {
                actions.open(
                    Page.AccessRequestsPage(bot).apply {
                        if (hostPairedAsks.isNotEmpty()) pairedAsks = hostPairedAsks
                    },
                )
            }
        }
        when {
            page.resetting -> note("Starting fresh…")
            page.confirmingReset -> {
                strong("Yes, start fresh") { actions.resetHomeChat(page, bot) }
                quiet("Keep current") {
                    page.confirmingReset = false
                    actions.redraw()
                }
            }
            else -> {
                if (page.resetDone) note("Fresh Home chat ready", GOOD)
                quiet("New Home chat") {
                    page.confirmingReset = true
                    page.resetDone = false
                    actions.redraw()
                }
            }
        }
        heading("Talking")
        row("Read replies aloud", if (link.speakReplies) "Speaks replies and questions" else "Quiet: tap character to hear", picked = link.speakReplies) {
            actions.speakReplies(!link.speakReplies)
        }
        row("Hands-free", "Sends by itself, then listens again", picked = link.handsFree) { actions.handsFree(!link.handsFree) }
        row("Alerts right away", if (link.instant) "Stays connected, uses more battery" else "Off: up to 20 minutes late", picked = link.instant) { actions.instant(!link.instant) }
        row("Away from home", if (link.reachesFromAway) "On" else "Off") { actions.open(Page.Away()) }
        if (!isAssistant) row("Open with the button", "Make this the watch's assistant") { actions.assistantSettings() }
    }

    private fun item(page: Page.ItemPage) {
        val detail = page.detail
        note("#${page.number}" + (detail?.let { " · ${statusName(it.item.status)}" } ?: ""))
        if (detail == null) {
            connection()
            page.problem?.let { note(it, WARN) } ?: if (link.problem == null) note("Loading…") else Unit
            return
        }
        title(detail.item.title)
        val question = detail.question
        if (question != null) {
            page.answers.startFor(question.eventId)
            if (page.sent) note("Sent. This is still open.", GOOD)
            background(page, question.context, whole = question.asks.isEmpty())
            pictures(page, question.pictures)
            if (question.partlyAnswered) note("Part of this is already answered.", WARN)
            asks(question.asks, page.answers)
            if (question.asks.isEmpty()) say("Speak answer") { page.draft = it }
            val answer = question.answerText(page.answers.given)
            if (question.asks.isNotEmpty()) send(page, answer, "Send answer") { actions.answerItem(page, it, asAnswer = true) }
        } else {
            if (detail.questionInOrca) note("It waits on an older question. Answer it in Orca.", WARN)
            if (page.sent) note("Sent", GOOD)
            if (page.sent) next(page)
            if (detail.item.isOpen && !detail.questionInOrca) say("Add a comment") { page.draft = it }
        }
        page.draft?.let { words ->
            heading("You said")
            text(words, 15f)
            send(page, words, "Send") { actions.answerItem(page, it, asAnswer = question != null) }
        }
        page.problem?.let { note(it, WARN) }
        if (detail.comments.isNotEmpty()) heading("Latest")
        detail.comments.reversed().forEach {
            lines(listOf(it))
            pictures(page, it.pictures)
        }
        change(page, detail.item)
        detail.about.forEach { (name, words) ->
            heading(name)
            text(words.plain().shorten(MAX_LINE), 13f)
        }
    }

    private fun pictures(page: Page.ItemPage, all: List<Picture>) = all.forEach { picture ->
        when (val shot = page.pictures[picture.path]) {
            null -> quiet("Show picture") { actions.loadPicture(page, picture) }
            is Shot.Coming -> note("Loading picture…")
            is Shot.Lost -> note(shot.why, WARN)
            is Shot.Here -> if (!shot.bitmap.isRecycled) {
                labels += picture.path
                val view = ImageView(context).apply {
                    setImageBitmap(shot.bitmap)
                    contentDescription = "Picture: ${picture.name}"
                    adjustViewBounds = true
                    maxHeight = screen * 6 / 10
                    minimumWidth = (TAP_HEIGHT * density).toInt()
                    minimumHeight = (TAP_HEIGHT * density).toInt()
                    background = GradientDrawable().apply { cornerRadius = 14 * density }
                    clipToOutline = true
                    asButtonRole()
                    setOnClickListener { settled { actions.open(Page.PicturePage(picture.name, shot.bitmap)) } }
                }
                add(view, 8)
                (view.layoutParams as LinearLayout.LayoutParams).apply {
                    width = WRAP_CONTENT
                    gravity = Gravity.CENTER_HORIZONTAL
                }
            }
        }
    }

    private fun picture(page: Page.PicturePage) {
        // The bottom padding is only for words to scroll clear of the edge.
        val photo = Photo(context, page.bitmap).apply { contentDescription = "${page.name}. Tap to look closer." }
        column.addView(photo, LinearLayout.LayoutParams(MATCH_PARENT, (screen * 0.565f).toInt()))
    }

    /** Moving an item along by hand. */
    private fun change(page: Page.ItemPage, item: Item) {
        if (page.sending) return
        heading("Change it")
        if (!item.isOpen) return quiet("Reopen") { actions.moveItem(page, "working") }
        val now = System.currentTimeMillis()
        // The choices replace the button just tapped, so bring them into view once below the character.
        if ((page.snoozing || page.sure != null) && !page.changeScrolled) {
            page.changeScrolled = true
            val heading = column.getChildAt(column.childCount - 1)
            post { if (isAttachedToWindow && shown === page) scrollTo(0, heading.top - (screen * 0.27f).toInt()) }
        }
        when {
            page.snoozing -> {
                snoozeTimes(now).forEach { (name, at) -> quiet(name) { actions.snoozeItem(page, at) } }
                quiet("Keep it") {
                    page.snoozing = false
                    page.changeScrolled = false
                    actions.redraw()
                }
                return
            }
            page.sure != null -> {
                val done = page.sure == "done"
                strong(if (done) "Yes, it's done" else "Yes, cancel it") { actions.moveItem(page, page.sure ?: return@strong) }
                return quiet("No, keep it") {
                    page.changeScrolled = false
                    ask(page, null)
                }
            }
        }
        quiet("Mark done") { ask(page, "done") }
        if (item.snoozedUntil > now) {
            quiet("Wake it now") { actions.snoozeItem(page, null) }
        } else if (item.status == "needs_you") {
            if (item.othersLastEventNumber != null) {
                quiet("Clear alert") { actions.clearItemAlert(page) }
            }
            quiet("Snooze") {
                page.snoozing = true
                actions.redraw()
            }
        }
        // bots.items.owner.reassign is desktop-only (not in MOBILE_RPC_METHOD_ALLOWLIST); omitted on watch.
        quiet("Cancel item", BAD) { ask(page, "canceled") }
    }

    private fun ask(page: Page.ItemPage, sure: String?) {
        page.sure = sure
        actions.redraw()
    }

    /** After one answer, the way to the next question. */
    private fun next(page: Page.ItemPage) {
        val state = link.bots.find { it.bot.key == page.bot.key } ?: return
        val item = state.needsYou.firstOrNull { it.uid != page.uid } ?: return
        row((item.gist ?: item.title).plain().shorten(SHORT_GIST), "Next question", dot = AMBER) { actions.open(Page.ItemPage(page.bot, item.uid, item.number).apply { tell = true }) }
    }

    /** The bot's report around its question. It can run to pages, so the questions come right after its start. */
    private fun background(page: Page.ItemPage, words: String, whole: Boolean) {
        val plain = words.plain()
        if (plain.isBlank()) return
        if (whole || page.showAll || plain.length <= SHORT_BACKGROUND) return text(plain, 14f, SOFT)
        text(plain.shorten(SHORT_BACKGROUND), 14f, SOFT)
        quiet("Show all") {
            page.showAll = true
            actions.redraw()
        }
    }

    private fun send(page: Page.ItemPage, words: String?, label: String, onSend: (String) -> Unit) {
        if (page.sending) note("Sending…") else if (words != null) strong(label) { onSend(words) }
    }

    /** Any chat but the Home one, or the Home one opened to answer it. */
    private fun chat(page: Page.ChatPage) {
        val chat = page.chat
        val connected = chat != null && link.problem == null && !link.connecting
        val prompt = chat?.prompt?.takeIf { connected && it != page.answered }
        title(if (page.title == "Home chat") page.bot.name else page.title.plain().shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        chat?.problem?.let { note(it, WARN) }
        page.commandNote?.let { note(it, GOOD) }
        if (page.renamingChat) note("Renaming chat…", accent)
        if (connected && page.showingGoal) {
            chatGoal(page, chat)
            return
        }
        if (connected && page.showingQueue) {
            chatQueue(page, chat)
            return
        }
        if (connected && page.showingWorkers) {
            chatWorkers(page, chat)
            return
        }
        if (connected && page.showingMcp) {
            chatMcp(page, chat)
            return
        }
        if (connected && page.showingCommands) {
            chatCommands(page, chat)
            return
        }
        if (connected && page.pickingOptions) {
            chatOptions(page, chat)
            return
        }
        if (!connected && (page.showingWorkers || page.showingMcp || page.showingCommands || page.showingQueue || page.showingGoal || page.pickingOptions)) {
            quiet("Back") {
                page.showingWorkers = false
                page.showingMcp = false
                page.expandedMcpServer = null
                page.showingCommands = false
                page.showingQueue = false
                page.queueNotice = null
                page.showingGoal = false
                page.goalDraft = null
                page.confirmingClearGoal = false
                page.pickingOptions = false
                page.confirmingCommand = null
                scrollTo(0, 0)
                actions.redraw()
            }
            return
        }
        if (chat != null && (chat.slackMirror != null || page.slackMirrorOn != null || page.slackMirrorBlocked != null || page.failedSlackPosts.isNotEmpty())) {
            chat.slackMirror?.let { mirror ->
                note("Slack: ${mirror.badgeLabel}", if (mirror.isWarning) WARN else MUTED)
            }
            if (connected) {
                val isOn = page.slackMirrorOn == true
                val blocked = humanizeMirrorBlocked(page.slackMirrorBlocked)
                val rowLabel = if (isOn) "Mirror to Slack: On" else "Mirror to Slack: Off"
                if (blocked != null && !isOn) {
                    infoRow(rowLabel, blocked.shorten(SHORT_GIST))
                } else {
                    if (blocked != null) note(blocked.shorten(SHORT_GIST), MUTED)
                    val sub = when {
                        page.togglingSlackMirror -> "Updating…"
                        isOn -> "Tap to pause mirroring"
                        else -> "Tap to mirror replies"
                    }
                    row(rowLabel, sub, picked = page.slackMirrorOn, dimmed = page.togglingSlackMirror) {
                        if (!page.togglingSlackMirror) {
                            val nextOn = !isOn
                            if (!nextOn || blocked == null) actions.toggleSlackMirror(page, nextOn)
                        }
                    }
                }
                val failedPosts = page.failedSlackPosts.filter { it.isNotBlank() }
                val actingId = page.actingSlackPostId
                if (actingId != null) {
                    note("Updating Slack post…", accent)
                } else if (failedPosts.isNotEmpty()) {
                    failedPosts.forEach { postId ->
                        note("Failed post · ${postId.shorten(18)}", WARN)
                        if (blocked == null) {
                            pillPair(
                                firstLabel = "Retry",
                                firstActive = false,
                                onFirst = { actions.actSlackMirrorPost(page, postId, "retry") },
                                secondLabel = "Dismiss",
                                secondActive = false,
                                onSecond = { actions.actSlackMirrorPost(page, postId, "dismiss") },
                            )
                        } else {
                            quiet("Dismiss") { actions.actSlackMirrorPost(page, postId, "dismiss") }
                        }
                    }
                }
            }
        }
        if (prompt != null) {
            prompt(page, prompt)
        } else if (connected) {
            if (chat.rewinding || chat.awaitingRewindReset) note("Rewinding…", accent)
            else if (page.fresh && page.sessionId == null && chat.unsent == null) note("Say what it should do")
            else if (!chat.loaded && chat.problem == null) note("Opening…") else if (chat.working) note(doing(chat) ?: "On it…", accent)
        }
        page.draft?.let { draft ->
            text("“$draft”", 15f)
            if (connected && !chat.rewinding && !chat.awaitingRewindReset) strong(if (chat.working && chat.canQueue) "Queue" else "Send") { actions.sendChat(page, draft) }
        }
        if (connected && !chat.rewinding && !chat.awaitingRewindReset && (chat.loaded || page.fresh && page.sessionId == null)) say(if (page.draft == null) "Speak" else "Say again", onSpeak = { actions.talk(page) }) { page.draft = it }
        if (connected && chat.continuing) note("Continuing…", accent)
        if (connected && !chat.rewinding && !chat.awaitingRewindReset && chat.canContinue) strong("Continue") { actions.continueChat(page) }
        if (connected && chat.canStop) quiet("Stop", BAD) { actions.halt(page) }
        if (connected) {
            liveStatusCards(page, chat)
            goalStrip(page, chat)
            workersStrip(page, chat)
            queueStrip(page, chat)
            botOfferControls(page, chat)
            botRequestCardsSection(page, chat)
        }
        if (chat != null) {
            visualPreviewCard(page)
            textAttachmentCard(page)
            verifiedPathsSection(page)
            failedRunBanner(page, chat)
            chatLines(page, chat.lines, chat)
            if (connected && !chat.rewinding && !chat.awaitingRewindReset) chatOptionsRow(page, chat)
            val meta = listOfNotNull(
                chat.asksBeforeActing?.let(::permission),
                chat.contextPercent?.takeIf { !(connected && chat.loaded) }?.let { "$it% context" },
                chat.accountUsage?.takeIf { !(connected && chat.loaded) }?.summary,
            ).joinToString(" · ")
            if (meta.isNotEmpty()) note(meta, if (chat.asksBeforeActing == false || chat.accountUsage?.high == true) WARN else MUTED)
        }
    }

    private fun liveStatusCards(page: Page.ChatPage, chat: BotChat) {
        val status = (chat.sessionId ?: page.sessionId)?.let { link.directory?.sessionStatus(page.bot.host.id, it) } ?: return
        if (status.rewindBlockedReason != null) {
            note("Finish checking rewind in Orca", AMBER)
        }
        status.awaitsQuestion?.let { aq ->
            note(aq.text.plain().shorten(SHORT_GIST), AMBER)
            if (chat.canSkipAsyncQuestions) {
                if (page.statusActionKey == "aq:${aq.itemId}") note("Updating…", accent)
                else quiet("Skip question") { actions.skipAsyncQuestion(page, aq.itemId) }
            }
        }
        status.usageLimitContinue?.let { ul ->
            if (ul.state == "scheduled" || ul.state == "cancelled") {
                val resetAt = DateUtils.getRelativeTimeSpanString(ul.effectiveResetAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
                val label = when {
                    ul.isScheduled -> "Limit hit · Resumes $resetAt"
                    else -> "Limit hit · Auto-continue off ($resetAt)"
                }
                note(label, AMBER)
                val canAct = (ul.isScheduled && chat.canCancelUsageLimitContinue) ||
                    (ul.isCancelled && chat.canResumeUsageLimitContinue)
                if (canAct) {
                    if (page.statusActionKey == "ul:${ul.turnItemId}") {
                        note("Updating…", accent)
                    } else if (ul.isScheduled) {
                        quiet("Don't continue") { actions.setUsageLimitContinue(page, ul.turnItemId, ul.resetsAt, resume = false) }
                    } else {
                        quiet("Auto-continue") { actions.setUsageLimitContinue(page, ul.turnItemId, ul.resetsAt, resume = true) }
                    }
                }
            }
        }
    }

    private fun goalStrip(page: Page.ChatPage, chat: BotChat) {
        if (chat.rewinding || chat.awaitingRewindReset) return
        val goal = chat.openThreadGoal ?: return
        val label = goal.statusLabel(chat.working) ?: return
        val elapsed = chat.threadGoalElapsedSeconds?.takeIf { it > 0L }?.let(dev.orcawatch.orca.ThreadGoal::formatElapsed)
        val checks = goal.checks.takeIf { it > 0 }?.let { if (it == 1) "1 check" else "$it checks" }
        val heading = listOfNotNull(label, elapsed, checks).joinToString(" · ")
        val dot = when {
            goal.needsAttention -> AMBER
            goal.status == "active" -> accent
            else -> null
        }
        row(heading, goal.objective.plain().shorten(SHORT_GIST), dot = dot) {
            page.showingGoal = true
            page.confirmingClearGoal = false
            page.clearRewindConfirm()
            if (page.commandNote != "Finishing rewind…") page.commandNote = null
            scrollTo(0, 0)
            actions.redraw()
        }
    }

    private fun chatGoal(page: Page.ChatPage, chat: BotChat) {
        heading("Goal")
        if (chat.updatingGoal) {
            note("Updating goal…", accent)
            return
        }
        if (!chat.loaded || !chat.optionsLoaded) {
            note("Loading…")
            quiet("Back") {
                page.showingGoal = false
                page.goalDraft = null
                page.confirmingClearGoal = false
                scrollTo(0, 0)
                actions.redraw()
            }
            return
        }
        val goal = chat.openThreadGoal
        val canEdit = chat.canChangeThreadGoal
        if (goal != null) {
            val elapsed = chat.threadGoalElapsedSeconds?.takeIf { it > 0L }?.let(dev.orcawatch.orca.ThreadGoal::formatElapsed)
            val checks = goal.checks.takeIf { it > 0 }?.let { if (it == 1) "1 check" else "$it checks" }
            val budget = goal.tokenBudget?.let { "${goal.tokensUsed}/$it tokens" }
            val meta = listOfNotNull(goal.statusLabel(chat.working), elapsed, checks, budget).joinToString(" · ")
            if (meta.isNotEmpty()) note(meta, if (goal.needsAttention) WARN else MUTED)
            card(goal.objective.plain().shorten(SHORT_LINE), CARD, Gravity.START, SOFT)
            goal.lastCheck?.takeIf { it.isNotBlank() }?.let { last ->
                heading("Last check")
                card(last.plain().shorten(SHORT_LINE), CARD, Gravity.START, MUTED)
            }
        }
        val draft = page.goalDraft
        when {
            canEdit && draft != null -> {
                text("“$draft”", 15f)
                strong(if (goal == null) "Set goal" else "Replace goal") { actions.setThreadGoal(page, draft) }
                say("Say again", presets = GOAL_WORDS) { words ->
                    val clean = words.trim()
                    if (clean.isNotEmpty()) {
                        page.goalDraft = clean
                        page.showingGoal = true
                        page.pickingOptions = false
                        page.confirmingClearGoal = false
                        page.problem = null
                    }
                }
                quiet("Cancel") {
                    page.goalDraft = null
                    actions.redraw()
                }
            }
            canEdit && page.confirmingClearGoal && goal != null -> {
                note("Clears this chat's goal.", WARN)
                strong("Yes, clear goal") { actions.clearThreadGoal(page) }
                quiet("Cancel") {
                    page.confirmingClearGoal = false
                    actions.redraw()
                }
            }
            canEdit && goal != null -> {
                when (goal.nextStatusChange) {
                    "paused" -> quiet("Pause goal") { actions.setThreadGoalStatus(page, "paused") }
                    "active" -> strong("Resume goal") { actions.setThreadGoalStatus(page, "active") }
                }
                say("Replace goal", presets = GOAL_WORDS) { words ->
                    val clean = words.trim()
                    if (clean.isNotEmpty()) {
                        page.goalDraft = clean
                        page.showingGoal = true
                        page.pickingOptions = false
                        page.confirmingClearGoal = false
                        page.problem = null
                    }
                }
                quiet("Clear goal", WARN) {
                    page.confirmingClearGoal = true
                    page.problem = null
                    actions.redraw()
                }
            }
            canEdit -> {
                note("No active goal")
                say("Speak goal", presets = GOAL_WORDS) { words ->
                    val clean = words.trim()
                    if (clean.isNotEmpty()) {
                        page.goalDraft = clean
                        page.showingGoal = true
                        page.pickingOptions = false
                        page.confirmingClearGoal = false
                        page.problem = null
                    }
                }
            }
            chat.hasHostThreadGoalSupport -> note("Update Orca to edit goals from the watch")
            goal != null -> note("Managed by the agent (/goal)")
        }
        quiet("Back") {
            page.showingGoal = false
            page.goalDraft = null
            page.confirmingClearGoal = false
            scrollTo(0, 0)
            actions.redraw()
        }
    }

    private fun workersStrip(page: Page.ChatPage, chat: BotChat) {
        if (chat.workers.isEmpty()) return
        val workerTitle = if (chat.workers.size == 1) chat.workers.single().displayTitle.shorten(SHORT_TITLE) else "Workers (${chat.workers.size})"
        val workerDot = when {
            chat.workers.any { it.needsAttention } -> AMBER
            chat.workers.any { it.isActive } -> accent
            else -> null
        }
        row(workerTitle, dev.orcawatch.orca.WorkerDockEntry.summary(chat.workers).shorten(SHORT_GIST), dot = workerDot) {
            page.showingWorkers = true
            page.openingWorkerId = null
            page.clearRewindConfirm()
            scrollTo(0, 0)
            actions.redraw()
        }
    }

    private fun queueStrip(page: Page.ChatPage, chat: BotChat) {
        if (chat.rewinding || chat.awaitingRewindReset) return
        val queued = chat.queuedMessages
        if (queued.isEmpty()) return
        val paused = chat.queuePauseReason != null || queued.any { it.paused || it.isReturned }
        val label = if (paused) "Queue paused (${queued.size})" else "Queued (${queued.size})"
        val sub = queued.first().text.plain().shorten(SHORT_GIST)
        row(label, sub, dot = if (paused) AMBER else accent) {
            page.showingQueue = true
            page.clearRewindConfirm()
            scrollTo(0, 0)
            actions.redraw()
        }
    }

    private fun chatOptionsRow(page: Page.ChatPage, chat: BotChat) {
        if (!chat.loaded) return
        val sub = listOfNotNull(
            chat.currentEffort?.replaceFirstChar(Char::uppercase),
            chat.contextPercent?.let { "$it% context" },
            chat.accountUsage?.summary,
        ).joinToString(" · ").ifEmpty { "Tap for options" }
        row(chat.modelLabel ?: if (chat.models.isNotEmpty()) "Model" else "Chat options", sub, dot = AMBER.takeIf { chat.accountUsage?.high == true }) {
            page.pickingOptions = true
            page.confirmingCommand = null
            page.clearRewindConfirm()
            if (page.commandNote != "Finishing rewind…") page.commandNote = null
            scrollTo(0, 0)
            actions.redraw()
        }
    }

    private fun chatQueue(page: Page.ChatPage, chat: BotChat) {
        heading("Queued")
        page.queueNotice?.let { note(it, WARN) }
        if (page.savingQueueEdit) {
            note("Saving edit…", accent)
            return
        }
        if (chat.queueBusy) {
            note("Updating queue…", accent)
            return
        }
        val queued = chat.queuedMessages
        if (queued.isEmpty()) {
            note("No queued messages")
        } else {
            if (chat.hasResumeEligibleQueue) {
                strong("Resume queue") { actions.resumeQueuedMessages(page) }
            }
            if (chat.canSendAllQueued) {
                strong("Send all (${queued.size})") { actions.sendAllQueuedMessages(page) }
            }
            queued.forEachIndexed { idx, msg ->
                val tone = if (msg.isReturned || msg.paused) WARN else MUTED
                note(msg.statusLabel, tone)
                card(msg.text.plain().shorten(SHORT_LINE), CARD, Gravity.START, SOFT)
                if (!(msg.isCommand && chat.working)) {
                    quiet("Send now") { actions.sendQueuedMessage(page, msg.messageId) }
                }
                if (chat.canEditQueued(msg)) {
                    quiet("Edit") { actions.beginEditQueuedMessage(page, msg) }
                }
                if (chat.canReorderQueued) {
                    if (idx > 1) quiet("Move to top") { actions.moveQueuedMessageBefore(page, msg.messageId, queued[0].messageId) }
                    if (idx > 0) quiet("Move up") { actions.moveQueuedMessageBefore(page, msg.messageId, queued[idx - 1].messageId) }
                    if (idx < queued.lastIndex) quiet("Move down") { actions.moveQueuedMessageAfter(page, msg.messageId, queued[idx + 1].messageId) }
                }
                quiet("Discard", WARN) { actions.deleteQueuedMessage(page, msg.messageId) }
            }
        }
        quiet("Back") {
            page.showingQueue = false
            page.queueNotice = null
            scrollTo(0, 0)
            actions.redraw()
        }
    }

    private fun chatOptions(page: Page.ChatPage, chat: BotChat) {
        if (page.savingOption) return note("Saving…")
        if (chat.runningCommand) return note("Running command…", accent)
        chat.accountUsage?.let { usage ->
            heading("Usage")
            infoRow(usage.summary, usage.detail, dot = if (usage.high) AMBER else GOOD)
        }
        chat.handoffStatus?.let { hs ->
            if (hs.phase != "idle") {
                note(hs.summaryLabel, if (hs.phase == "failed") WARN else MUTED)
            }
        }
        val efforts = chat.availableEfforts
        if (efforts.isNotEmpty()) {
            heading("Effort")
            efforts.forEach { level ->
                row(level.replaceFirstChar(Char::uppercase), null, picked = level == chat.currentEffort) {
                    actions.setChatOption(page, "effort", level)
                }
            }
        }
        if (chat.models.isNotEmpty()) {
            heading("Model")
            chat.models.forEach { model ->
                row(model.label.shorten(SHORT_TITLE), null, picked = model.id == chat.currentModel) {
                    actions.setChatOption(page, "model", model.id)
                }
            }
        }
        if (STAGED_TARGET_SELECTION_CAP in liveCapabilities(page.bot.host) && link.problem == null) {
            val hostAgents = link.directory?.agentAvailability(page.bot.host.id).orEmpty()
                .filter { it.state == "available" }
                .map { it.agent }
            val candidates = (hostAgents.ifEmpty { listOf("claude", "codex") } + listOfNotNull(page.stagedTargetAgent)).distinct()
            heading("Next-turn agent")
            if (page.settingTargetAgent) {
                note("Updating agent…", accent)
            } else {
                row("Default agent", null, picked = page.stagedTargetAgent == null) {
                    actions.setChatTargetAgent(page, null)
                }
                candidates.take(8).forEach { agentId ->
                    row(agentDisplayName(agentId), null, picked = page.stagedTargetAgent == agentId) {
                        actions.setChatTargetAgent(page, agentId)
                    }
                }
            }
        }
        if (chat.canChangeThreadGoal && chat.openThreadGoal == null) {
            heading("Goal")
            quiet("Set goal") {
                page.pickingOptions = false
                page.showingGoal = true
                page.goalDraft = null
                page.confirmingClearGoal = false
                scrollTo(0, 0)
                actions.redraw()
            }
        }
        val sid = chat.sessionId ?: page.sessionId
        val isBotHome = page.isHome ||
            (sid != null && link.bots.find { it.bot.key == page.bot.key }?.home?.sessionId == sid)
        val canRenameHere = !isBotHome && sid != null && chat.canRename
        val canRunCommands = !chat.working && chat.sessionId != null
        val canCloseSession = !isBotHome && sid != null && link.problem == null
        if (canRenameHere || canRunCommands || canCloseSession) {
            heading("Conversation")
            if (canRenameHere) {
                if (page.renamingChat) {
                    note("Renaming chat…", accent)
                } else {
                    quiet("Rename chat") {
                        actions.write(CHAT_NAME_WORDS) { name -> actions.renameChat(page, sid, name) }
                    }
                }
            }
            if (canRunCommands) {
                if (page.confirmingCommand == "clear") {
                    note("Starts a fresh chat session.", WARN)
                    strong("Yes, clear chat") { actions.runConversationCommand(page, "clear") }
                    quiet("Cancel") {
                        page.confirmingCommand = null
                        actions.redraw()
                    }
                } else {
                    quiet("Compact context") { actions.runConversationCommand(page, "compact") }
                    quiet("Clear chat", WARN) {
                        page.confirmingCommand = "clear"
                        page.confirmCloseSession = false
                        page.problem = null
                        actions.redraw()
                    }
                }
            }
            if (canCloseSession) {
                when {
                    page.closingSession -> note("Closing session…", accent)
                    page.confirmCloseSession -> {
                        note("Close this agent session?", WARN)
                        strong("Yes, close session") { actions.closeAgentSession(page) }
                        quiet("Cancel") {
                            page.confirmCloseSession = false
                            actions.redraw()
                        }
                    }
                    else -> quiet("Close session", WARN) {
                        page.confirmCloseSession = true
                        page.confirmingCommand = null
                        actions.redraw()
                    }
                }
            }
        }
        if (chat.canLoadCommands) {
            val cmdSub = chat.sessionCommands?.let { res ->
                val avail = res.commands.count { it.isAvailable }
                when {
                    res.commandsPending -> "Discovering…"
                    res.commands.isEmpty() -> "None"
                    avail == 0 -> "None available"
                    else -> "$avail available"
                }
            } ?: "Slash commands & skills"
            row("Commands", cmdSub) {
                page.pickingOptions = false
                page.confirmingCommand = null
                page.showingCommands = true
                page.problem = null
                scrollTo(0, 0)
                actions.loadSessionCommands(page)
            }
        }
        if (chat.canManageMcp) {
            val mcpSub = chat.sessionMcp?.let { res ->
                when (res.status) {
                    "ok" -> if (res.servers.isEmpty()) "None" else "${res.servers.count { it.status == "connected" }}/${res.servers.size} connected"
                    "not-running" -> "Starts with chat"
                    "unsupported" -> "Not supported"
                    else -> null
                }
            } ?: "Status and controls"
            row("MCP servers", mcpSub) {
                page.pickingOptions = false
                page.confirmingCommand = null
                page.showingMcp = true
                page.problem = null
                scrollTo(0, 0)
                actions.loadSessionMcp(page)
            }
        }
        page.workerAutoClose?.let { st ->
            if (link.problem == null) {
                if (page.updatingKeepOpen) {
                    note("Updating keep-open…", accent)
                } else {
                    row("Keep tab open", st.labelAt(System.currentTimeMillis()), picked = st.keepOpen) {
                        actions.toggleWorkerKeepOpen(page, !st.keepOpen)
                    }
                }
            }
        }
        quiet("Back") {
            page.pickingOptions = false
            page.confirmingCommand = null
            page.confirmCloseSession = false
            scrollTo(0, 0)
            actions.redraw()
        }
    }

    private fun chatWorkers(page: Page.ChatPage, chat: BotChat) {
        heading("Workers")
        if (chat.workers.isEmpty()) {
            note("No active workers")
        } else {
            chat.workers.forEach { entry ->
                if (page.openingWorkerId == entry.id) {
                    note("Opening ${entry.displayTitle.shorten(SHORT_TITLE)}…", accent)
                } else {
                    val dot = when {
                        entry.needsAttention -> AMBER
                        entry.isActive -> accent
                        else -> null
                    }
                    row(entry.displayTitle.shorten(SHORT_TITLE), entry.detailLine.shorten(SHORT_GIST), dot = dot) {
                        actions.openWorker(page, entry)
                    }
                    val isClosed = !entry.isActive && (entry.settlement != null || entry.state in CLOSED_WORKER_STATES)
                    val workerAddress = entry.dispatchId.takeIf { it.isNotBlank() }?.let { "dispatch:$it" }
                    if (isClosed && workerAddress != null && link.problem == null) {
                        val workerPaneKey = entry.id
                        if (page.reopeningWorkerPaneKey == workerPaneKey) {
                            note("Reopening worker…", accent)
                        } else {
                            quiet("Reopen worker") { actions.reopenWorkerInOrca(page, workerAddress, workerPaneKey) }
                        }
                    }
                }
            }
        }
        if (link.problem == null) {
            quiet("Refresh") { actions.refreshWorkers(page) }
        }
        quiet("Back") {
            page.showingWorkers = false
            page.openingWorkerId = null
            scrollTo(0, 0)
            actions.redraw()
        }
    }

    private fun chatCommands(page: Page.ChatPage, chat: BotChat) {
        heading("Commands")
        val res = chat.sessionCommands
        when {
            chat.sessionCommandsLoading && res == null -> note("Loading commands…", accent)
            res != null -> {
                if (res.commandsPending) note("Still discovering commands…", accent)
                if (res.commands.isEmpty()) {
                    if (!res.commandsPending) note("No commands available")
                } else {
                    val (skills, commands) = res.commands.partition { it.isSkill }
                    fun renderEntry(cmd: dev.orcawatch.orca.SessionSlashCommand) {
                        val sub = listOfNotNull(
                            cmd.unavailableReason,
                            cmd.argumentHint,
                            "MCP".takeIf { cmd.mcp },
                            cmd.description,
                        ).joinToString(" · ").shorten(SHORT_GIST).ifEmpty { null }
                        val label = cmd.slashText.shorten(SHORT_TITLE)
                        if (!cmd.isAvailable) {
                            infoRow(label, sub, dot = AMBER)
                        } else {
                            row(label, sub) {
                                page.showingCommands = false
                                page.problem = null
                                page.commandNote = null
                                scrollTo(0, 0)
                                if (cmd.argumentHint != null) {
                                    actions.write(initial = "${cmd.slashText} ", showPresets = false) { words ->
                                        page.draft = words
                                    }
                                } else {
                                    page.draft = cmd.slashText
                                    actions.redraw()
                                }
                            }
                        }
                    }
                    commands.forEach(::renderEntry)
                    if (skills.isNotEmpty()) {
                        heading("Skills")
                        skills.forEach(::renderEntry)
                    }
                }
            }
        }
        if (link.problem == null && !chat.sessionCommandsLoading && chat.canLoadCommands) {
            quiet("Refresh") { actions.loadSessionCommands(page) }
        }
        quiet("Back") {
            page.showingCommands = false
            scrollTo(0, 0)
            actions.redraw()
        }
    }

    private fun chatMcp(page: Page.ChatPage, chat: BotChat) {
        heading("MCP servers")
        val res = chat.sessionMcp
        when {
            chat.sessionMcpLoading && res == null -> note("Loading servers…", accent)
            res?.status == "unsupported" -> note("Not supported by this agent")
            res?.status == "not-running" && res.servers.isEmpty() -> note("Agent isn't running yet")
            res != null -> {
                if (res.status == "not-running") note("Agent isn't running yet")
                if (res.servers.isEmpty()) {
                    page.expandedMcpServer = null
                    note("No MCP servers configured")
                } else {
                    if (page.expandedMcpServer != null && res.servers.none { it.name == page.expandedMcpServer }) {
                        page.expandedMcpServer = null
                    }
                    res.servers.forEach { server ->
                        val expanded = page.expandedMcpServer == server.name
                        val dot = when (server.status) {
                            "connected" -> GOOD
                            "pending" -> accent
                            "needs-auth" -> AMBER
                            "failed" -> BAD
                            else -> null
                        }
                        val statusText = when (server.status) {
                            "connected" -> server.toolCount?.let { "Connected · $it tool${if (it == 1) "" else "s"}" } ?: "Connected"
                            "pending" -> "Connecting…"
                            "needs-auth" -> "Needs sign-in in Orca"
                            "failed" -> server.error?.let { "Failed: ${it.shorten(36)}" } ?: "Failed"
                            "disabled" -> "Disabled"
                            "not-started" -> "Starts with chat"
                            else -> "Status unreported"
                        }
                        val changeSuffix = when (server.orcaChange) {
                            "removed" -> " · removed"
                            "changed" -> " · changed"
                            else -> ""
                        }
                        row(server.name.shorten(SHORT_TITLE), statusText + changeSuffix, dot = dot) {
                            page.expandedMcpServer = if (expanded) null else server.name
                            actions.redraw()
                        }
                        if (expanded) {
                            server.error?.takeIf { it.isNotBlank() && (it.length > 36 || server.status != "failed") }?.let { note(it.shorten(SHORT_GIST), WARN) }
                            if (chat.sessionMcpBusyServer == server.name) {
                                note("Updating…", accent)
                            } else if (chat.sessionMcpBusyServer == null && link.problem == null) {
                                if (server.canReconnect && server.orcaChange != "removed" && server.status in setOf("failed", "connected", "needs-auth")) {
                                    quiet("Reconnect") { actions.reconnectSessionMcp(page, server.name) }
                                }
                                if (server.canToggle) {
                                    val enabling = server.status == "disabled"
                                    quiet(if (enabling) "Enable" else "Disable") {
                                        actions.toggleSessionMcp(page, server.name, enabling)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (link.problem == null && !chat.sessionMcpLoading && chat.sessionMcpBusyServer == null && chat.canManageMcp) {
            quiet("Refresh") { actions.loadSessionMcp(page) }
        }
        quiet("Back") {
            page.showingMcp = false
            page.expandedMcpServer = null
            scrollTo(0, 0)
            actions.redraw()
        }
    }

    private fun prompt(page: Page.ChatPage, prompt: Prompt) {
        when (prompt) {
            is Prompt.Approve -> approval(page, prompt, prompt.approval)
            is Prompt.WorkerApprove -> workerApproval(page, prompt, prompt.approval)
            is Prompt.Question -> {
                page.answers.startFor(prompt.itemId to prompt.revision)
                asks(prompt.asks, page.answers)
                val given = page.answers.given
                if (given.size == prompt.asks.size) strong("Send answer") { actions.answerChat(page, prompt, given) }
            }
            is Prompt.InOrca -> note(prompt.why, WARN)
        }
    }

    private fun approval(page: Page.ChatPage, prompt: Prompt.Approve, approval: Approval) {
        heading("Approve?")
        text(approval.title, 16f)
        if (approval.detail.isNotBlank()) card(approval.detail, CARD, Gravity.START, SOFT)
        strong("Approve once") { actions.approve(page, prompt, allow = true) }
        quiet("Deny", BAD) { actions.approve(page, prompt, allow = false) }
    }

    private fun workerApproval(page: Page.ChatPage, prompt: Prompt.WorkerApprove, approval: WorkerApproval) {
        heading("Worker asks")
        note(approval.workerName)
        text(approval.title, 16f)
        if (approval.detail.isNotBlank()) card(approval.detail, CARD, Gravity.START, SOFT)
        if (approval.canAllow) strong("Approve once") { actions.approveWorker(page, prompt, allow = true) }
        if (approval.canDeny) quiet("Deny", BAD) { actions.approveWorker(page, prompt, allow = false) }
    }

    // Parts

    private fun asks(asks: List<Ask>, answers: Answers) = asks.forEachIndexed { index, ask ->
        text(ask.prompt.plain(), 16f, bold = true, above = 12)
        if (ask.multi) note("Pick any")
        val answer = answers[index]
        ask.options.forEach { option ->
            val detail = listOfNotNull("Recommended".takeIf { option.recommended }, option.detail).joinToString(" · ").ifEmpty { null }
            row(option.label, detail, picked = option in answer.picks) {
                answers.pick(index, ask, option)
                actions.redraw()
            }
        }
        answer.words?.let { card("“$it”", tint(0.30f), Gravity.START) }
        if (ask.canSpeak && (ask.multi || answer.picks.isEmpty())) say("Speak answer") { answers.say(index, ask, it) }
    }

    /** Two ways to give words: by voice, or written. */
    private fun say(label: String, onSpeak: (() -> Unit)? = null, presets: List<String> = emptyList(), onWords: (String) -> Unit) {
        quiet(label) { onSpeak?.invoke() ?: actions.dictate(onWords) }
        quiet("Write") { actions.write(presets, onWords = onWords) }
    }

    private fun connection() {
        val problem = link.problem
        if (problem != null) {
            note(problem, WARN)
            quiet("Try again") { actions.refresh() }
        } else if (link.connecting) {
            note(if (link.searching) SEARCHING else "Connecting…")
        }
    }

    private fun <T> section(name: String, rows: List<T>, draw: (T) -> Unit) {
        if (rows.isEmpty()) return
        heading(name)
        rows.forEach(draw)
    }

    /** Shows the newest [Page.ChatPage.shownLines] messages, with a button to unfold older ones. */
    private fun chatLines(page: Page.ChatPage, all: List<Line>, chat: BotChat? = null) {
        lines(all.takeLast(page.shownLines).reversed(), page, chat)
        val hidden = all.size - page.shownLines
        if (hidden > 0) {
            quiet("Show older ($hidden)") {
                page.shownLines += MORE_LINES
                actions.redraw()
            }
        } else if (chat != null && chat.hasOlderHistory && !chat.rewinding && !chat.awaitingRewindReset && link.problem == null) {
            if (chat.loadingOlderHistory) {
                note("Loading older…", accent)
            } else {
                chat.olderHistoryError?.let { note(it, WARN) }
                quiet("Load earlier") { actions.loadOlderHistory(page) }
            }
        }
    }

    private fun terminalPage(page: Page.TerminalPage) {
        val coder = page.coder
        val out = page.output
        val status = out?.statusLabel ?: "Terminal"
        note("${coder.workspace} · $status")
        title(coder.title.plain().shorten(SHORT_TITLE))
        connection()
        page.problem?.let { note(it, WARN) }
        page.terminalNotice?.let { note(it, if (page.terminalNoticeIsError) WARN else GOOD) }
        val agentSt = page.agentStatus
        if (agentSt != null) {
            val (labelText, badgeColor) = when {
                !agentSt.isRunningAgent -> "Idle" to MUTED
                agentSt.status in setOf("waiting", "needs_you", "needs-input", "permission", "blocked", "approval") -> "Needs OK" to AMBER
                agentSt.status in setOf("idle", "done", "completed", "quiet") -> "Idle" to GOOD
                else -> "Working" to accent
            }
            val directSuffix = when (page.runningAgentDirect) {
                true -> " · Direct"
                false -> " · Shell"
                null -> ""
            }
            note("Agent: $labelText$directSuffix", badgeColor)
        } else if (page.runningAgentDirect != null) {
            note(
                if (page.runningAgentDirect == true) "Direct agent running" else "Shell idle",
                if (page.runningAgentDirect == true) accent else MUTED,
            )
        }
        page.linkedLinear?.let { lin ->
            row("Linear: ${lin.identifier}", "Open linked issue") {
                actions.open(
                    Page.LinearIssuePage(project = null, identifier = lin.identifier).apply {
                        this.workspaceId = lin.workspaceId
                    },
                )
            }
        }
        val globalQuickCmds = page.quickCommands?.filter { it.scope == null || it.scope == "global" }.orEmpty()
        if (globalQuickCmds.isNotEmpty() || link.problem == null) {
            heading("Quick commands")
            if (globalQuickCmds.isNotEmpty()) {
                val preview = globalQuickCmds.take(4).joinToString(" · ") { it.label.shorten(18) }
                val extra = if (globalQuickCmds.size > 4) " (+${globalQuickCmds.size - 4})" else ""
                note("Quick: $preview$extra", MUTED)
            }
            if (link.problem == null) {
                if (page.savingQuickCmd) note("Saving quick cmd…", accent)
                else quiet("+ Quick cmd") { actions.addTerminalQuickCommand(page) }
            }
        }
        if (link.problem == null) {
            row(
                "Live transcript",
                if (page.liveTranscriptOpen) "Tap to hide" else "Show messages",
                picked = page.liveTranscriptOpen,
            ) {
                actions.toggleTerminalTranscript(page)
            }
        }
        if (page.liveTranscriptOpen) {
            heading("Transcript")
            when {
                page.loadingTranscript && page.transcriptMessages.isEmpty() -> note("Loading transcript…", accent)
                page.transcriptMessages.isEmpty() -> note("No transcript messages")
                else -> page.transcriptMessages.takeLast(page.transcriptShownCount).forEach { msg ->
                    val mine = msg.role == "user"
                    val body = msg.text.plain().ifEmpty {
                        msg.toolNames.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "Tools: $it" }.orEmpty()
                    }
                    if (body.isNotEmpty()) {
                        card(body.shorten(MAX_LINE), if (mine) tint(0.36f) else CARD, if (mine) Gravity.END else Gravity.START, Color.WHITE)
                    }
                }
            }
            val hasHiddenBuffered = page.transcriptMessages.size > page.transcriptShownCount
            if (hasHiddenBuffered || (page.transcriptHasMore && link.problem == null)) {
                if (page.loadingTranscript && !hasHiddenBuffered) note("Loading older…", accent)
                else quiet("Load older") { actions.loadOlderTerminalTranscript(page) }
            }
        }
        val scrollbackRef = page.scrollbackRef
        if (SESSION_TERMINAL_SCROLLBACK_CAP in liveCapabilities(page.coder.host) &&
            (page.loadingScrollback || page.scrollbackText != null || (scrollbackRef != null && link.problem == null))
        ) {
            heading("Saved scrollback")
            val sbText = page.scrollbackText
            when {
                page.loadingScrollback -> note("Loading scrollback…", accent)
                sbText != null -> infoCard(sbText.ifEmpty { "No saved scrollback" }.shorten(MAX_LINE))
                scrollbackRef != null && link.problem == null -> quiet("Load scrollback") {
                    actions.loadTerminalScrollback(page, scrollbackRef)
                }
            }
        }
        if (link.problem == null) {
            if (page.loading) note("Refreshing…", accent)
            else quiet("Refresh") { actions.refreshTerminal(page) }
            if (page.waitingTerminal) {
                note("Waiting for terminal…", accent)
                quiet("Cancel wait") { actions.cancelWaitTerminalAction(page) }
            } else {
                pillPair(
                    firstLabel = "Wait idle",
                    firstActive = false,
                    onFirst = { actions.waitTerminalAction(page, "tui-idle") },
                    secondLabel = "Wait exit",
                    secondActive = false,
                    onSecond = { actions.waitTerminalAction(page, "exit") },
                )
            }
        }
        page.waitResult?.let { wr ->
            val waitSummary = listOfNotNull(
                if (wr.satisfied) "Satisfied" else "Not satisfied",
                wr.status,
                wr.exitCode?.let { "exit $it" },
                wr.blockedReason?.shorten(SHORT_GIST),
            ).joinToString(" · ")
            note(
                waitSummary,
                when {
                    wr.blockedReason != null -> WARN
                    wr.satisfied && (wr.exitCode == null || wr.exitCode == 0) -> GOOD
                    else -> AMBER
                },
            )
        }
        if (out == null) {
            if (page.problem == null && link.problem == null && !page.loading) note("Loading terminal…")
            return
        }
        if (out.lines.isEmpty()) {
            note("No terminal output yet")
        } else {
            val termView = TextView(context).apply {
                text = out.lines.joinToString("\n")
                textSize = 10.5f
                typeface = Typeface.MONOSPACE
                setTextColor(SOFT)
                setLineSpacing(0f, 1.15f)
                background = GradientDrawable().apply {
                    cornerRadius = 14 * density
                    setColor(CARD)
                }
                val inset = (10 * density).toInt()
                setPadding(inset, inset, inset, inset)
            }
            add(termView, 6)
        }
        out.draft?.let { note("Draft: ${it.shorten(SHORT_TITLE)}", accent) }
        if (out.truncated) note("Showing latest lines")
        page.processInfo?.let { info ->
            note(info.summaryLabel, accent)
            info.children.take(3).forEach { cmd -> note("  ${cmd.shorten(SHORT_TITLE)}", MUTED) }
        }
        if (link.problem == null) {
            if (page.loadingProcess) note("Inspecting process…", accent)
            else quiet("Inspect process") { actions.inspectTerminalProcess(page) }
            if (page.renamingTerminal) {
                note("Renaming terminal…", accent)
            } else {
                quiet("Rename") { actions.renameTerminal(page) }
            }
            if (page.updatingAutoRestoreFit) {
                note("Saving auto-fit…", accent)
            } else {
                row("Auto-fit", formatAutoRestoreFit(page.autoRestoreFitMs, page.autoRestoreFitLoaded)) {
                    actions.cycleTerminalAutoRestoreFit(page)
                }
            }
            val curMode = page.displayMode ?: "auto"
            val nextMode = if (curMode == "desktop") "auto" else "desktop"
            if (page.updatingTerminalView) {
                note("Updating terminal view…", accent)
            } else {
                pillPair(
                    firstLabel = "Focus",
                    firstActive = false,
                    onFirst = { actions.focusTerminalPane(page) },
                    secondLabel = "Fit: ${curMode.replaceFirstChar(Char::uppercase)}",
                    secondActive = curMode == "desktop",
                    onSecond = { actions.toggleTerminalDisplayMode(page, nextMode) },
                )
                pillPair(
                    firstLabel = "Sync view",
                    firstActive = false,
                    onFirst = { actions.syncTerminalViewport(page) },
                    secondLabel = "Open path",
                    secondActive = false,
                    onSecond = {
                        actions.write(
                            showPresets = false,
                            hintText = "Relative path",
                        ) { pathText ->
                            if (pathText.isNotBlank()) actions.resolveAndPreviewTerminalPath(page, pathText.trim())
                        }
                    },
                )
            }
            if (page.resolvingPath) {
                note("Resolving path…", accent)
            } else {
                page.resolvedTerminalPath?.let { res ->
                    val label = res.relativePath ?: res.absolutePath ?: "Path"
                    val statusText = when {
                        !res.exists -> "Not found"
                        res.isDirectory -> "Folder"
                        else -> "File"
                    }
                    infoRow(label.shorten(SHORT_TITLE), statusText, dot = if (res.exists) GOOD else WARN)
                }
            }
        }
        note("Read-only preview")
        if (link.problem == null && !page.loading) {
            quiet("Refresh") { actions.refreshTerminal(page) }
        }
    }

    private fun createPrPanel(page: Page.StartCoder) {
        heading("New pull request")
        page.problem?.let { note(it, WARN) }
        val eligibility = page.prEligibility
        if (page.loadingPrEligibility || (eligibility == null && page.problem == null && link.problem == null)) {
            note("Checking branch…", accent)
            quiet("Back") {
                page.creatingPr = false
                page.confirmingCreatePr = false
                scrollTo(0, 0)
                actions.cancelDraftPr(page)
            }
            return
        }
        if (eligibility != null && !eligibility.canCreate) {
            eligibility.blockerLabel?.let { note(it, WARN) }
            if (eligibility.blockedReason == "dirty") {
                quiet("Open changes") {
                    page.creatingPr = false
                    page.confirmingCreatePr = false
                    page.showingChanges = true
                    page.problem = null
                    scrollTo(0, 0)
                    actions.cancelDraftPr(page)
                }
            } else if (eligibility.blockedReason == "no_upstream" && link.problem == null) {
                if (page.syncingGit) note("Publishing branch…", accent)
                else quiet("Publish branch") { actions.publishBranch(page) }
            }
            if (link.problem == null && !page.syncingGit) {
                quiet("Refresh") { actions.openCreatePr(page) }
            }
            quiet("Back") {
                page.creatingPr = false
                page.confirmingCreatePr = false
                scrollTo(0, 0)
                actions.cancelDraftPr(page)
            }
            return
        }
        if (eligibility == null) {
            if (page.problem != null && link.problem == null) {
                quiet("Try again") { actions.openCreatePr(page) }
            }
            quiet("Back") {
                page.creatingPr = false
                page.confirmingCreatePr = false
                scrollTo(0, 0)
                actions.cancelDraftPr(page)
            }
            return
        }
        val baseLabel = (eligibility.defaultBaseRef ?: "main").removePrefix("origin/")
        note("${page.project.branch} → $baseLabel", accent)
        if (page.creatingPrNow) {
            note("Creating PR…", accent)
            return
        }
        val draftTitle = page.prTitleDraft?.trim()?.ifEmpty { null }
        if (draftTitle != null) text(draftTitle.shorten(SHORT_GIST), 14f, bold = true)
        page.prBodyDraft?.trim()?.ifEmpty { null }?.let { body ->
            val lineCount = body.lines().count { it.isNotBlank() }
            note("Description ready ($lineCount ${if (lineCount == 1) "line" else "lines"})")
        }
        if (page.draftingPr) {
            note("Drafting with AI…", accent)
            quiet("Cancel") { actions.cancelDraftPr(page) }
        } else {
            if (link.problem == null) {
                quiet("Draft with AI") { actions.draftPrFields(page) }
                say(if (draftTitle == null) "Speak title" else "Edit title", presets = PR_TITLE_WORDS) {
                    actions.cancelDraftPr(page)
                    page.prTitleDraft = it
                    page.problem = null
                    page.confirmingCreatePr = false
                }
            }
            if (eligibility.supportsDraft) {
                row("Draft PR", if (page.prDraft) "Open as draft" else "Ready for review", picked = page.prDraft) {
                    page.prDraft = !page.prDraft
                    page.confirmingCreatePr = false
                    actions.redraw()
                }
            }
            if (eligibility.stackedCreationSupported && !page.confirmingCreatePr) {
                row("Stacked PR", if (page.stackedPr) "On — builds on current PR" else "Off — normal PR", picked = page.stackedPr) {
                    page.stackedPr = !page.stackedPr
                    page.confirmingCreatePr = false
                    actions.redraw()
                }
            }
            if (draftTitle != null && link.problem == null) {
                val createLabel = when {
                    page.stackedPr && eligibility.stackedCreationSupported -> "Create stacked PR"
                    page.prDraft && eligibility.supportsDraft -> "Create draft PR"
                    else -> "Create PR"
                }
                val confirmLabel = when {
                    page.stackedPr && eligibility.stackedCreationSupported -> "Yes, create stacked PR"
                    page.prDraft && eligibility.supportsDraft -> "Yes, create draft PR"
                    else -> "Yes, create PR"
                }
                when {
                    page.confirmingCreatePr -> {
                        strong(confirmLabel) {
                            actions.createPr(page)
                        }
                        quiet("Cancel") {
                            page.confirmingCreatePr = false
                            actions.redraw()
                        }
                    }
                    else -> strong(createLabel) {
                        page.confirmingCreatePr = true
                        actions.redraw()
                    }
                }
            }
        }
        quiet("Back") {
            page.creatingPr = false
            page.confirmingCreatePr = false
            scrollTo(0, 0)
            actions.cancelDraftPr(page)
        }
    }

    /** What was said, yours to the right, as in any chat. */
    /** Long messages start short, so the next one is never far; a tap shows the rest. */
    private fun lines(lines: List<Line>, page: Page.ChatPage? = null, chat: BotChat? = null) = lines.forEach { line ->
        val itemId = line.itemId
        val expanded = if (itemId != null) page?.expandedItems?.get(itemId) else null
        val rawText = expanded ?: line.text
        val mine = line.who == "You"
        val visualRefs = if (page != null && link.problem == null && !mine) extractVisualFileRefs(rawText) else emptyList()
        val plain = rawText.plain()
        if (plain.isEmpty() && visualRefs.isEmpty() && line.pictures.isEmpty() && line.textAttachments.isEmpty()) return@forEach
        val long = plain.length > SHORT_LINE
        val key = "line:${line.who}:${plain.length}:${plain.hashCode()}"
        val words = when {
            expanded == null && long && key !in unfolded -> plain.shorten(SHORT_LINE)
            plain.length > MAX_LINE -> plain.shorten(MAX_LINE) + " (the rest is in Orca)"
            else -> plain
        }
        if (line.who.startsWith("From ")) note(line.who)
        val unfold = {
            if (unfolded.remove(key) == null) unfolded[key] = true
            actions.redraw()
        }
        if (plain.isNotEmpty()) {
            card(words, if (mine) tint(0.36f) else CARD, if (mine) Gravity.END else Gravity.START, onTap = if (long && expanded == null) unfold else null)
        }
        if (page != null && visualRefs.isNotEmpty()) {
            visualRefs.forEach { ref ->
                val isLoading = page.loadingVisual && page.visualFileName == ref.file
                val visLabel = ref.title?.shorten(SHORT_TITLE) ?: ref.file.shorten(SHORT_TITLE)
                row(visLabel, if (isLoading) "Loading visual…" else ref.file.shorten(SHORT_TITLE), dot = accent, dimmed = isLoading) {
                    if (!page.loadingVisual) actions.readChatVisual(page, ref.file)
                }
            }
        }
        if (page != null && link.problem == null && line.pictures.isNotEmpty()) {
            line.pictures.forEach { pic ->
                val loadingPic = page.loadingChatImagePath == pic.path
                row(pic.name.shorten(SHORT_TITLE), if (loadingPic) "Loading image…" else "Tap to view", dot = accent, dimmed = loadingPic) {
                    if (page.loadingChatImagePath == null) actions.openChatImage(page, pic.path)
                }
            }
        }
        if (page != null && link.problem == null && TEXT_ATTACHMENT_READ_CAP in liveCapabilities(page.bot.host) && line.textAttachments.isNotEmpty()) {
            line.textAttachments.forEach { att ->
                val loadingAtt = page.loadingAttachmentPath == att.path
                row(att.name.shorten(SHORT_TITLE), if (loadingAtt) "Loading attachment…" else "Tap to read", dot = accent, dimmed = loadingAtt) {
                    if (page.loadingAttachmentPath == null) actions.loadMoreTextAttachment(page, att.path)
                }
            }
        }
        if (expanded == null && line.shortened && itemId != null && page != null && chat != null && chat.canLoadFullItem && link.problem == null) {
            if (page.loadingItemId == itemId) note("Loading full…", accent)
            else quiet("Show full") { actions.loadFullLine(page, itemId) }
        }
        val rewindBlocked = page != null && chat != null &&
            (chat.sessionId ?: page.sessionId)?.let { link.directory?.sessionStatus(page.bot.host.id, it)?.rewindBlockedReason } != null
        if (mine && line.canRewind && itemId != null && page != null && chat != null && chat.canRewind && !rewindBlocked && link.problem == null) {
            if (page.confirmingRewindItemId == itemId) {
                val cp = page.rewindCheckpointResult
                when {
                    chat.canRewindFiles && cp?.canRestoreFiles == true -> {
                        note("Discard this & later? Choose files:", WARN)
                        strong("Rewind chat only") {
                            val epoch = page.confirmingRewindEpoch ?: return@strong
                            actions.rewindChat(page, itemId, epoch, restoreFiles = false)
                        }
                        quiet("Rewind chat + files", WARN) {
                            val epoch = page.confirmingRewindEpoch ?: return@quiet
                            actions.rewindChat(page, itemId, epoch, restoreFiles = true)
                        }
                    }
                    else -> {
                        note("Discard this & later? Files kept.", WARN)
                        when {
                            page.rewindCheckpointLoading -> note("Checking file checkpoint…")
                            cp?.shortReason != null -> note(cp.shortReason!!)
                            page.rewindCheckpointError != null -> note(page.rewindCheckpointError!!)
                        }
                        strong("Yes, rewind") {
                            val epoch = page.confirmingRewindEpoch ?: return@strong
                            actions.rewindChat(page, itemId, epoch, restoreFiles = false)
                        }
                    }
                }
                quiet("Cancel") {
                    page.clearRewindConfirm()
                    actions.redraw()
                }
            } else if (page.confirmingRewindItemId == null) {
                quiet("Rewind") {
                    val epoch = chat.stateEpoch ?: return@quiet
                    val seq = chat.stateSequence
                    page.clearRewindConfirm()
                    page.confirmingRewindItemId = itemId
                    page.confirmingRewindEpoch = epoch
                    page.confirmingRewindSeq = seq
                    val safeExpanded = expanded?.takeUnless { it.endsWith("\n… (more in Orca)") }
                    page.confirmingRewindText = if (safeExpanded != null) safeExpanded else if (line.shortened) null else line.text
                    page.problem = null
                    page.commandNote = null
                    if (chat.canRewindFiles) {
                        actions.checkRewindCheckpoint(page, itemId, epoch, seq)
                    } else {
                        actions.redraw()
                    }
                }
            }
        }
    }

    private fun itemRow(bot: Bot, item: Item, now: Long) {
        val age = DateUtils.getRelativeTimeSpanString(item.lastActivityAt, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
        row(item.title.shorten(SHORT_TITLE), "#${item.number} · $age", dot = AMBER.takeIf { item.needsYou(now) }) { actions.open(Page.ItemPage(bot, item.uid, item.number)) }
    }

    private fun chatRow(bot: Bot, chat: Chat) {
        val line = when {
            chat.needsYou -> "Asks you something"
            chat.working -> "Working"
            chat.origin == "automation" -> "Automation"
            else -> null
        }
        row(chat.title.shorten(SHORT_TITLE), line, dot = if (chat.needsYou) AMBER else accent.takeIf { chat.working }) { actions.open(Page.ChatPage(bot, chat.title, chat.sessionId)) }
    }

    private fun permission(asks: Boolean) = if (asks) "Asks before acting" else "Can act without asking"

    private fun statusName(status: String) = when (status) {
        "needs_you" -> "Needs you"
        "working" -> "In progress"
        else -> status.replaceFirstChar(Char::uppercase)
    }

    // Views

    /** A screenful of its own: the character stands above the name, the words and the buttons. */
    private fun hero(name: String, words: String?, onStatus: (() -> Unit)?, buttons: LinearLayout.() -> Unit) {
        val frame = FrameLayout(context)
        val middle = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        val bigSize = (screen * 0.165f).toInt()
        val smallSize = (screen * 0.135f).toInt()
        val gap = bigSize / 9 + smallSize / 9
        val rowBottomMargin = heroButtonBottomMargin(screen, smallSize, bigSize, gap)
        val textStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val title = label(name, 16f, Color.WHITE, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            // A long name gets smaller before it gets cut.
            val fits = screen * 0.72f / paint.measureText(name)
            if (fits < 1) textSize = maxOf(11f, 16f * fits)
        }
        textStack.addView(title, LinearLayout.LayoutParams((screen * 0.74f).toInt(), WRAP_CONTENT))
        val hasStatus = !words.isNullOrEmpty()
        val status = label(words.orEmpty(), 13f, SOFT).apply {
            visibility = if (hasStatus) View.VISIBLE else View.GONE
            maxLines = if (screen <= 396) 1 else 2
            ellipsize = TextUtils.TruncateAt.END
            if (onStatus != null && hasStatus) {
                asButtonRole()
                setOnClickListener { settled(onStatus) }
            }
        }
        textStack.addView(status, LinearLayout.LayoutParams((screen * 0.72f).toInt(), WRAP_CONTENT))
        if (onStatus != null && hasStatus) {
            // Keep textStack compact below the mascot while giving status a generous tap area.
            textStack.post {
                if (textStack.isAttachedToWindow && textStack.width > 0 && textStack.height > 0) {
                    textStack.touchDelegate = TouchDelegate(Rect(0, 0, textStack.width, textStack.height), status)
                }
            }
        }
        val minTap = (TAP_HEIGHT * density).toInt()
        val rowHeight = maxOf(bigSize, minTap)
        val extraBottom = (rowHeight - bigSize) / 2
        frame.addView(
            textStack,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = rowBottomMargin + bigSize + heroRowClearsText(bigSize, minTap, (6 * density).toInt())
            },
        )
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            buttons()
        }
        frame.addView(
            row,
            FrameLayout.LayoutParams(MATCH_PARENT, rowHeight, Gravity.BOTTOM).apply {
                bottomMargin = (rowBottomMargin - extraBottom).coerceAtLeast(0)
            },
        )
        row.post {
            if (!row.isAttachedToWindow || row.width <= 0 || row.height <= 0) {
                row.touchDelegate = null
                return@post
            }
            val clickable = ArrayList<Pair<View, Rect>>()
            for (i in 0 until row.childCount) {
                val child = row.getChildAt(i)
                if (child.isClickable && child.visibility == View.VISIBLE) {
                    val rect = Rect()
                    child.getHitRect(rect)
                    clickable += child to rect
                }
            }
            if (clickable.isEmpty()) {
                row.touchDelegate = null
                return@post
            }
            val hits = computeRowTouchRects(row.width, row.height, minTap, clickable.map { it.second })
            val delegates = ArrayList<RowTouchDelegate.DelegateEntry>(hits.size)
            for (i in hits.indices) {
                val hit = hits[i]
                if (!hit.isEmpty) {
                    val child = clickable[i].first
                    delegates += RowTouchDelegate.DelegateEntry(hit, child, TouchDelegate(hit, child))
                }
            }
            row.touchDelegate = if (delegates.isEmpty()) null else RowTouchDelegate(row, delegates)
        }
        val page = shown
        if (page is Page.ChatPage) {
            // The character itself, which is drawn behind.
            val touch = View(context).apply {
                contentDescription = "Talk to ${page.bot.name}"
                asButtonRole()
                setOnClickListener { settled { if (link.problem == null) actions.talk(page) else actions.refresh() } }
            }
            frame.addView(touch, 0, FrameLayout.LayoutParams((screen * 0.56f).toInt(), (screen * 0.48f).toInt(), middle).apply { topMargin = (screen * 0.12f).toInt() })
        }
        hero = frame
        column.addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, screen))
    }

    private fun LinearLayout.round(icon: Int, name: String, big: Boolean, onTap: () -> Unit) {
        labels += name
        val size = (screen * if (big) 0.165f else 0.135f).toInt()
        val view = ImageView(context).apply {
            setImageResource(icon)
            contentDescription = name
            val inset = size / 4
            setPadding(inset, inset, inset, inset)
            setColorFilter(if (big) DARK else Color.WHITE)
            background = pressable(if (big) accent else CARD, size / 2f)
            asButtonRole()
            setOnClickListener { settled(onTap) }
        }
        addView(view, LinearLayout.LayoutParams(size, size).apply { setMargins(size / 9, 0, size / 9, 0) })
    }

    /** As wide as a small button, so the big one stays in the middle. */
    private fun LinearLayout.gap() {
        val size = (screen * 0.135f).toInt()
        addView(View(context), LinearLayout.LayoutParams(size + size / 9 * 2, 0))
    }

    /** Runs [onTap] unless the buttons have only just moved under the finger. */
    private fun settled(onTap: () -> Unit) {
        if (SystemClock.uptimeMillis() - movedAt > SETTLE_MS) onTap()
    }

    private fun pressable(color: Int, corner: Float, line: Int = 0): RippleDrawable {
        val shape = GradientDrawable().apply {
            cornerRadius = corner
            setColor(color)
            if (line != 0) setStroke((1.5f * density).toInt(), line)
        }
        return RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null)
    }

    /** The bot's colour, dark enough for white words. */
    private fun tint(by: Float): Int =
        Color.rgb((Color.red(accent) * by).toInt(), (Color.green(accent) * by).toInt(), (Color.blue(accent) * by).toInt())

    private fun label(words: CharSequence, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = words
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(color)
        includeFontPadding = false
        setLineSpacing(0f, 1.08f)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun title(words: String) = text(words, 17f, bold = true, above = 2)

    private fun heading(words: String) = text(words, 13f, accent, bold = true, above = 16)

    private fun note(words: String, color: Int = MUTED) = text(words, 12f, color, above = 8)

    private fun text(words: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false, above: Int = 6) =
        add(label(words, size, color, bold), above)

    private fun card(words: String, color: Int, side: Int, ink: Int = Color.WHITE, onTap: (() -> Unit)? = null) {
        val view = label(words, 14f, ink).apply {
            if (onTap != null) {
                asButtonRole()
                setOnClickListener { onTap() }
            }
            gravity = Gravity.START
            background = GradientDrawable().apply {
                cornerRadius = 16 * density
                setColor(color)
            }
            val inset = (11 * density).toInt()
            setPadding(inset, inset * 3 / 4, inset, inset * 3 / 4)
        }
        val size = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        size.topMargin = (6 * density).toInt()
        size.gravity = side
        val outerMargin = if (isRound) screen / 10 else screen / 11
        size.marginStart = if (side == Gravity.END) screen / 5 else outerMargin
        size.marginEnd = if (side == Gravity.END) outerMargin else screen / 7
        column.addView(view, size)
    }

    /** A full-width read-only info card cleared symmetrically from the round bezel edges. */
    private fun infoCard(words: String, ink: Int = SOFT) {
        val view = label(words, 13f, ink).apply {
            gravity = Gravity.START
            background = GradientDrawable().apply {
                cornerRadius = 16 * density
                setColor(CARD)
            }
            val padH = (12 * density).toInt()
            val padV = (10 * density).toInt()
            setPadding(padH, padV, padH, padV)
        }
        add(view, 6)
    }

    /** A non-interactive status card styled like [row], with crisp white headline and muted metadata. */
    private fun infoRow(label: String, line: String?, dot: Int? = null) {
        val words = SpannableStringBuilder(label)
        if (!line.isNullOrEmpty()) {
            words.append("\n").append(line)
            words.setSpan(RelativeSizeSpan(0.84f), label.length, words.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            words.setSpan(ForegroundColorSpan(MUTED), label.length, words.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val view = label(words, 14f, Color.WHITE).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            val inset = (13 * density).toInt()
            setPadding(inset, inset * 2 / 3, inset, inset * 2 / 3)
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(CARD)
            }
            if (dot != null) {
                setCompoundDrawablesRelative(Mark(dot, true, density, small = true), null, null, null)
                compoundDrawablePadding = (10 * density).toInt()
            }
        }
        add(view, 6)
    }

    /** A tappable card. [picked] makes it a choice, with a mark that fills once taken. */
    private fun row(label: String, line: String?, dot: Int? = null, picked: Boolean? = null, dimmed: Boolean = false, icon: Bitmap? = null, onTap: () -> Unit) {
        labels += label
        val words = SpannableStringBuilder(label)
        val titleInk = if (dimmed) MUTED else Color.WHITE
        val subtitleInk = if (picked == true && !dimmed) Color.WHITE else MUTED
        val rowFill = when {
            dimmed -> CARD_DIM
            picked == true -> tint(0.42f)
            else -> CARD
        }
        if (line != null) {
            words.append("\n").append(line)
            words.setSpan(RelativeSizeSpan(0.84f), label.length, words.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            words.setSpan(ForegroundColorSpan(subtitleInk), label.length, words.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val mark = when {
            picked != null -> Mark(accent, picked, density)
            dot != null -> Mark(dot, true, density, small = true)
            else -> null
        }
        if (icon != null && !icon.isRecycled) {
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (TAP_HEIGHT * density).toInt()
                val inset = (13 * density).toInt()
                setPadding(inset, inset * 2 / 3, inset, inset * 2 / 3)
                background = pressable(rowFill, 20 * density, if (picked == true) accent else 0)
                isSelected = picked == true
                if (picked != null) asCheckable(picked) else asButtonRole()
                setOnClickListener { settled(onTap) }
            }
            val iconSize = (18 * density).toInt()
            val iconView = ImageView(context).apply {
                setImageBitmap(icon)
                scaleType = ImageView.ScaleType.CENTER_CROP
                if (dimmed) alpha = 0.62f
                background = GradientDrawable().apply {
                    cornerRadius = 4 * density
                    setColor(0xFF2B2F36.toInt())
                }
                clipToOutline = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            container.addView(
                iconView,
                LinearLayout.LayoutParams(iconSize, iconSize).apply {
                    marginEnd = (10 * density).toInt()
                },
            )
            val textView = label(words, 14f, titleInk).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                if (mark != null) {
                    if (picked != null) {
                        setCompoundDrawablesRelative(mark, null, null, null)
                    } else {
                        setCompoundDrawablesRelative(null, null, mark, null)
                    }
                    compoundDrawablePadding = (8 * density).toInt()
                }
            }
            container.addView(textView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            add(container, 6)
            return
        }
        val view = label(words, 14f, titleInk).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minHeight = (TAP_HEIGHT * density).toInt()
            val inset = (13 * density).toInt()
            setPadding(inset, inset * 2 / 3, inset, inset * 2 / 3)
            background = pressable(rowFill, 20 * density, if (picked == true) accent else 0)
            if (mark != null) {
                setCompoundDrawablesRelative(mark, null, null, null)
                compoundDrawablePadding = (10 * density).toInt()
            }
            isSelected = picked == true
            if (picked != null) asCheckable(picked) else asButtonRole()
            setOnClickListener { settled(onTap) }
        }
        add(view, 6)
    }

    /** The one thing to do next. */
    private fun strong(words: String, enabled: Boolean = true, onTap: () -> Unit) =
        button(words, accent, DARK, enabled, onTap)

    private fun liveCapabilities(host: dev.orcawatch.orca.Host): Set<String> =
        link.directory?.host(host.id)?.capabilities ?: host.capabilities

    private fun quiet(words: String, ink: Int = Color.WHITE, enabled: Boolean = true, onTap: () -> Unit) =
        button(words, CARD, ink, enabled, onTap)

    private fun button(words: String, color: Int, ink: Int, enabled: Boolean = true, onTap: () -> Unit) {
        labels += words
        val isCard = color == CARD
        val view = label(words, 14f, buttonTextInk(isCard = isCard, ink = ink, enabled = enabled), bold = true).apply {
            minHeight = (TAP_HEIGHT * density).toInt()
            background = pressable(if (!enabled) CARD_DIM else color, TAP_HEIGHT * density / 2)
            alpha = disabledViewAlpha(isCard = isCard, enabled = enabled)
            isEnabled = enabled
            isClickable = enabled
            asButtonRole()
            if (enabled) setOnClickListener { settled(onTap) }
        }
        add(view, 8, roundPillMarginPx(screen, isRound))
    }

    private fun View.asButtonRole() {
        accessibilityDelegate = BUTTON_ROLE_DELEGATE
    }

    private fun View.asCheckable(checked: Boolean) {
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isCheckable = true
                @Suppress("DEPRECATION")
                info.isChecked = checked
            }
        }
    }

    private fun space(size: Int) = column.addView(View(context), LinearLayout.LayoutParams(MATCH_PARENT, size))

    private fun add(view: View, above: Int, sideMargin: Int = screen / 10) {
        val size = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        size.topMargin = (above * density).toInt()
        // Clear of the round edges.
        size.marginStart = sideMargin
        size.marginEnd = sideMargin
        column.addView(view, size)
    }

    private companion object {
        val READY_WORDS = listOf("Yes, go ahead", "No, don't", "What's the status?", "Give me a short summary", "Continue", "Try again", "Wait until I'm at my desk")
        val PR_WORDS = listOf("Looks good to me", "Please fix the failing checks", "Can you add tests?", "Ship it once checks pass", "I'll review at my desk")
        val PR_REPLY_WORDS = listOf("Fixed, thanks!", "Good catch, updating now", "Done in latest commit", "Let's handle in a follow-up")
        val PR_TITLE_WORDS = listOf("Fix failing test", "WIP: draft changes", "Clean up refactor")
        val ISSUE_WORDS = listOf("I'll take a look", "Fixed in the latest PR", "Can you share repro steps?", "Sounds good, moving forward")
        val NEW_ISSUE_WORDS = listOf("Investigate failing CI test", "Follow up on PR review", "Clean up unused code", "Add missing test coverage")
        val GITHUB_SEARCH_WORDS = listOf("bug", "regression", "perf", "docs", "API")
        val SEARCH_WORDS = listOf("Closed", "colour", "deploy", "PR", "bug")
        val FILE_SEARCH_WORDS = listOf("README", "package.json", "config", "test")
        val CODE_SEARCH_WORDS = listOf("TODO", "FIXME", "error", "retry")
        val LINEAR_SEARCH_WORDS = listOf("mobile", "bug", "perf", "auth")
        val JIRA_SEARCH_WORDS = listOf("latency", "timeout", "webhook", "regression")
        val VAULT_SEARCH_WORDS = listOf("notes", "design", "PR", "deploy")
        val GROUP_NAME_WORDS = listOf("Bug triage", "Release team", "Daily standup", "Watch crew")
        val THREAD_NAME_WORDS = listOf("Q4 go-live", "Hotfix plan", "Postmortem", "Rollout check")
        val LOOK_AROUND_FOCUS_WORDS = listOf("Failing CI and open PRs", "Urgent customer bugs", "Release blockers only", "Unread Slack mentions")
        val AUTOMATION_PROMPT_WORDS = listOf("Check CI and report failures", "Summarize open PRs", "Review stalled issues", "Daily status digest")
        val MEMORY_WORDS = listOf("Always run tests before opening a PR", "Keep replies short on mobile", "Never deploy on Fridays")
        val NOTE_WORDS = listOf("Ready for review", "Waiting on CI", "Blocked — needs desk", "Done, safe to archive")
        val COMMIT_WORDS = listOf("WIP: save progress", "Address review feedback", "Fix tests", "Clean up formatting")
        val AGENT_WORDS = listOf("Fix the failing tests", "Review my uncommitted changes", "Summarize what changed here", "Check for bugs in this branch")
        val GOAL_WORDS = listOf("Keep all tests green", "Fix the failing CI checks", "Finish the refactor cleanly", "Review and address PR comments")
        val CHAT_NAME_WORDS = listOf("Bug fix", "PR review", "Release prep", "Refactor")
        val SHA256_VERSION_PATTERN = Regex("""^[0-9a-fA-F]{64}$""")
        val MD_LINK_PATTERN = Regex("""(?<!!)\[([^\[\]]+)]\(([^)\s]+)(?:\s+"[^"]*")?\)""")
        val HTML_STRIP_TAGS = Regex("""<[^<>]+>""")
        val MULTI_SPACE = Regex("""\s+""")
        val LOCAL_WORD_REGEX = Regex("""\blocal\b""", RegexOption.IGNORE_CASE)
        val CLOSED_WORKER_STATES = setOf("failed", "unexpected", "idle", "unavailable")
        const val SEARCHING = "Looking for your computer…"
        const val MAX_LINE = 1500
        const val MAX_NOTE = 4000
        const val SHORT_LINE = 220
        const val MAX_GROUP_THREADS = 8
        const val SHORT_BACKGROUND = 220
        const val SHORT_TITLE = 60
        const val SHORT_DRAFT = 50
        const val SHORT_GIST = 110
        const val TAP_HEIGHT = 48
        val BUTTON_ROLE_DELEGATE = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        const val SETTLE_MS = 400L
        const val MAX_CHATS = 12
        const val MAX_CODERS = 30
        const val MAX_PROJECTS = 30
        const val MAX_CHECKS = 20
        const val MAX_PR_COMMENTS = 12
        const val MAX_REVIEWERS = 16
        const val MAX_UNFOLDED = 64
        const val MORE_LINES = 10
        const val YEAR_MS = 366 * 24 * 3_600_000L
        val CARD = Color.rgb(32, 33, 41)
        val CARD_DIM = WATCH_CARD_DIM
        val DARK = WATCH_INK_DARK
        val SOFT = Color.rgb(214, 217, 228)
        val MUTED = WATCH_INK_MUTED
        val GOOD = Color.rgb(126, 226, 150)
        val WARN = Color.rgb(255, 196, 104)
        val BAD = Color.rgb(255, 140, 130)
        val AMBER = Color.rgb(255, 184, 77)
    }
}

/** A round mark before a row's words: empty, or filled. */
private class Mark(private val tint: Int, private val filled: Boolean, private val density: Float, small: Boolean = false) : android.graphics.drawable.Drawable() {
    private val size = ((if (small) 9 else 18) * density).toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (filled) tint else Color.rgb(120, 124, 140)
        style = if (filled) Paint.Style.FILL else Paint.Style.STROKE
        strokeWidth = 1.6f * density
    }
    private val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(14, 15, 22)
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tick = Path()
    private val ticked = filled && !small

    init {
        setBounds(0, 0, size, size)
    }

    override fun draw(canvas: Canvas) {
        val r = size / 2f
        val x = bounds.left + r
        val y = bounds.top + r
        canvas.drawCircle(x, y, r - paint.strokeWidth / 2, paint)
        if (!ticked) return
        tick.rewind()
        tick.moveTo(x - r * 0.42f, y + r * 0.02f)
        tick.lineTo(x - r * 0.10f, y + r * 0.34f)
        tick.lineTo(x + r * 0.44f, y - r * 0.30f)
        canvas.drawPath(tick, check)
    }

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: android.graphics.ColorFilter?) = Unit

    @Deprecated("Still abstract in the platform class")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** An amber speech bubble whose tail points at the character. */
private class Bubble(context: Context) : View(context) {
    var words = "?"
        set(value) {
            field = value
            invalidate()
        }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(58, 34, 4)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-rounded", Typeface.BOLD)
    }
    private val shape = Path()
    private val box = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        fill.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.rgb(255, 209, 112), Color.rgb(255, 167, 61), Shader.TileMode.CLAMP)
        ink.textSize = h * 0.5f
        val inset = h * 0.12f
        box.set(inset, inset, w - inset, h - inset * 1.4f)
        shape.rewind()
        shape.addRoundRect(box, h * 0.30f, h * 0.30f, Path.Direction.CW)
        val tail = Path().apply {
            moveTo(w * 0.20f, h * 0.55f)
            quadTo(w * 0.16f, h * 0.80f, w * 0.02f, h * 0.93f)
            quadTo(w * 0.30f, h * 0.93f, w * 0.48f, h * 0.78f)
            close()
        }
        shape.op(tail, Path.Op.UNION)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(shape, fill)
        canvas.drawText(words, box.centerX(), box.centerY() - (ink.ascent() + ink.descent()) / 2, ink)
    }
}

internal fun heroButtonBottomMargin(screen: Int, smallSize: Int, bigSize: Int, gap: Int): Int {
    val cx = (bigSize + smallSize) / 2f + gap
    val r = smallSize / 2f
    val screenR = screen / 2f
    val insetR = (screenR - r - screen * 0.02f).coerceAtLeast(0f)
    val maxCySq = insetR * insetR - cx * cx
    val maxCy = if (maxCySq > 0f) kotlin.math.sqrt(maxCySq) else 0f
    return (screenR - maxCy - r).toInt().coerceAtLeast((screen * 0.04f).toInt())
}

internal fun heroButtonFitsRoundScreen(screen: Int, size: Int, offsetX: Float, bottomMargin: Int): Boolean {
    val r = size / 2f
    val screenR = screen / 2f
    val cy = screenR - bottomMargin - r
    return kotlin.math.hypot(offsetX, cy) + r <= screenR
}

internal fun roundPillMarginPx(screen: Int, isRound: Boolean): Int =
    if (isRound) (screen * 0.15f).toInt() else screen / 10

internal fun pillButtonFitsRoundScreen(
    screen: Int,
    margin: Int,
    cornerRadiusPx: Float,
    bottomDistPx: Float,
): Boolean {
    if (screen <= 0 || margin < 0 || margin * 2 >= screen || bottomDistPx < 0f) return false
    val screenR = screen / 2f
    val r = cornerRadiusPx.coerceAtLeast(0f)
    val cx = (screenR - margin - r).coerceAtLeast(0f)
    val cy = screenR - bottomDistPx - r
    return kotlin.math.hypot(cx, cy) + r <= screenR
}

internal fun heroRowClearsText(bigSize: Int, minTap: Int, baseGapPx: Int): Int =
    maxOf(baseGapPx, ((maxOf(bigSize, minTap) - bigSize) + 1) / 2)

internal fun heroTextFitsAboveButtons(screen: Int, density: Float, fontScale: Float, statusLines: Int): Boolean {
    val bigSize = (screen * 0.165f).toInt()
    val smallSize = (screen * 0.135f).toInt()
    val gap = bigSize / 9 + smallSize / 9
    val rowBottomMargin = heroButtonBottomMargin(screen, smallSize, bigSize, gap)
    val rowTop = screen - rowBottomMargin - bigSize
    val textBottomMargin = rowBottomMargin + bigSize + (6 * density).toInt()
    val textBottom = screen - textBottomMargin
    val lineHeight = 1.15f
    val textHeight = (16f + 13f * statusLines.coerceAtLeast(0)) * density * fontScale * lineHeight
    val textTop = textBottom - textHeight
    return textBottom == rowTop - (6 * density).toInt() && textTop >= screen * 0.45f
}

internal fun stripHtmlScriptAndStyle(html: String): String {
    if ('<' !in html) return html
    val len = html.length
    val out = StringBuilder(len)
    var i = 0
    while (i < len) {
        val lt = html.indexOf('<', i)
        if (lt < 0) {
            out.append(html, i, len)
            break
        }
        val tag = when {
            lt + 7 <= len && html.regionMatches(lt + 1, "script", 0, 6, ignoreCase = true) &&
                (lt + 7 == len || html[lt + 7] == '>' || html[lt + 7] == '/' || html[lt + 7].isWhitespace()) -> "script"
            lt + 6 <= len && html.regionMatches(lt + 1, "style", 0, 5, ignoreCase = true) &&
                (lt + 6 == len || html[lt + 6] == '>' || html[lt + 6] == '/' || html[lt + 6].isWhitespace()) -> "style"
            else -> null
        }
        if (tag == null) {
            out.append(html, i, lt + 1)
            i = lt + 1
            continue
        }
        out.append(html, i, lt)
        val openEnd = html.indexOf('>', lt + 1 + tag.length)
        if (openEnd < 0) {
            out.append(' ')
            break
        }
        var search = openEnd + 1
        var closedAt = -1
        while (search < len) {
            val closeLt = html.indexOf('<', search)
            if (closeLt < 0) break
            if (closeLt + 1 < len && html[closeLt + 1] == '/' &&
                closeLt + 2 + tag.length <= len &&
                html.regionMatches(closeLt + 2, tag, 0, tag.length, ignoreCase = true)
            ) {
                val afterClose = closeLt + 2 + tag.length
                if (afterClose == len) {
                    closedAt = len
                    break
                } else if (html[afterClose] == '>' || html[afterClose] == '/' || html[afterClose].isWhitespace()) {
                    val closeEnd = html.indexOf('>', afterClose)
                    closedAt = if (closeEnd < 0) len else closeEnd + 1
                    break
                }
            }
            search = closeLt + 1
        }
        out.append(' ')
        i = if (closedAt >= 0) closedAt else len
    }
    return out.toString()
}

private val WINDOWS_DRIVE_ROOT_REGEX = Regex("""^[A-Za-z]:$""")
private val URL_USERINFO_REGEX = Regex("""(://|^//)[^/?#]+@""")
private val SCHEMELESS_USERINFO_REGEX = Regex("""^[^/?#]+:[^/?#]*@""")
private val LEADING_USERINFO_REGEX = Regex("""^[^/?#]+@""")
private val URL_QUERY_OR_FRAGMENT_REGEX = Regex("""[?#].*$""", RegexOption.DOT_MATCHES_ALL)
private val EMBEDDED_URL_REGEX = Regex("""(?i)\b(https?|wss?|postgres(?:ql)?|mysql|rediss?|mongodb(?:\+srv)?|amqps?|ssh|ftp)://[^\s"']+""")
private val HTTP_SCHEME_PREFIX_REGEX = Regex("""(?i)^https?://""")
private val SENSITIVE_ENV_KEY_REGEX = Regex("""(?i)(?:^|_)(?:TOKEN|API_KEY|APIKEY|SECRET|PASSWORD|PASS|KEY|COOKIE|AUTH|AUTHORIZATION|CREDENTIALS|JWT)$""")
private val VALUE_SEGMENT_REGEX = Regex("""([^;,\s]+)([;,\s]*)""")

private fun isSensitiveKey(raw: String): Boolean {
    val norm = raw.trim().trim('"', '\'').lowercase(Locale.ROOT).replace('-', '_')
    return norm.isNotEmpty() && SENSITIVE_ENV_KEY_REGEX.containsMatchIn(norm)
}

/** Redacts sensitive `k=v` segments inside a flag value while preserving delimiters; returns `(scrubbed, redactNext)`. */
private fun redactValuePart(valuePart: String): Pair<String, Boolean> {
    val inlineScrubbed = redactInlineSecrets(valuePart)
    val firstNonDelim = inlineScrubbed.indexOfFirst { it != ';' && it != ',' && !it.isWhitespace() }
    if (firstNonDelim < 0) return inlineScrubbed to false
    val sb = StringBuilder(inlineScrubbed.length)
    sb.append(inlineScrubbed, 0, firstNonDelim)
    var redactNextToken = false
    for (m in VALUE_SEGMENT_REGEX.findAll(inlineScrubbed, firstNonDelim)) {
        val seg = m.groupValues[1]
        val delim = m.groupValues[2]
        if (redactNextToken) {
            sb.append("•••").append(delim)
            redactNextToken = false
            continue
        }
        val leadLen = seg.indexOfFirst { it != '"' && it != '\'' }.let { if (it < 0) seg.length else it }
        val leadingQuotes = seg.substring(0, leadLen)
        val afterLead = seg.substring(leadLen)
        val trailStart = afterLead.indexOfLast { it != '"' && it != '\'' }.let { if (it < 0) 0 else it + 1 }
        val core = afterLead.substring(0, trailStart)
        val trailingQuotes = afterLead.substring(trailStart)
        val innerEq = core.indexOf('=')
        if (innerEq > 0) {
            val innerKey = core.substring(0, innerEq)
            val innerVal = core.substring(innerEq + 1)
            if ("://" !in innerKey && '?' !in innerKey && '#' !in innerKey && isSensitiveKey(innerKey)) {
                val trimmedVal = innerVal.trim('"', '\'')
                if (TRAILING_BEARER_REGEX.containsMatchIn(trimmedVal)) {
                    sb.append(seg).append(delim)
                    redactNextToken = ';' !in delim && ',' !in delim
                } else {
                    val valQuote = innerVal.firstOrNull()?.takeIf { it == '"' || it == '\'' }?.toString().orEmpty()
                    sb.append(leadingQuotes).append(innerKey).append('=').append(valQuote).append("•••").append(trailingQuotes).append(delim)
                }
                continue
            }
            if (TRAILING_BEARER_REGEX.containsMatchIn(innerVal.trim('"', '\''))) {
                redactNextToken = ';' !in delim && ',' !in delim
            }
        } else if (TRAILING_BEARER_REGEX.containsMatchIn(core)) {
            redactNextToken = ';' !in delim && ',' !in delim
        }
        sb.append(seg).append(delim)
    }
    return sb.toString() to redactNextToken
}
private val SENSITIVE_ARG_FLAG_NAMES = setOf(
    "--token",
    "--access-token",
    "--refresh-token",
    "--auth-token",
    "--api-key",
    "--apikey",
    "--x-api-key",
    "--key",
    "--secret",
    "--client-secret",
    "--private-key",
    "--password",
    "--auth",
    "--auth-header",
    "--basic-auth",
    "--bearer",
    "--cookie",
    "--set-cookie",
    "--header",
    "--authorization",
)
private val BEARER_TOKEN_REGEX = Regex("""(?i)\b(Bearer)\s+\S+""")
private val TRAILING_BEARER_REGEX = Regex("""(?i)(?:^|[\s:=])bearer$""")

private fun redactEmbeddedUrls(s: String): String =
    EMBEDDED_URL_REGEX.replace(s) { redactUrlForDisplay(it.value) }

private fun redactInlineSecrets(s: String): String =
    redactEmbeddedUrls(s.replace(BEARER_TOKEN_REGEX) { "${it.groupValues[1]} •••" })

/** Resolves a terminal's incarnation ID from the primary host's live terminal list only. */
internal fun resolveTerminalIncarnationId(
    directory: dev.orcawatch.orca.BotDirectory?,
    hostId: String?,
    liveTerminals: dev.orcawatch.orca.TerminalListResult?,
    handle: String,
): String? {
    if (directory == null) return null
    val primaryHostId = directory.host(null)?.id
    if (hostId != primaryHostId) return null
    return liveTerminals?.terminals?.find { it.handle == handle }?.incarnationId
}

internal const val WATCH_CARD_DIM = 0xFF131419.toInt()
internal const val WATCH_INK_DARK = 0xFF0E0F16.toInt()
internal const val WATCH_INK_MUTED = 0xFF9EA4B8.toInt()
internal const val MAX_WATCH_EDIT_UTF8_BYTES = 32_768

internal fun editableByteLength(rawReadByteLength: Int?, statSize: Long?): Long? = when {
    rawReadByteLength == null -> statSize
    rawReadByteLength < 0 -> rawReadByteLength.toLong()
    statSize != null && statSize >= 0L -> maxOf(rawReadByteLength.toLong(), statSize)
    else -> rawReadByteLength.toLong()
}

private fun utf8ByteCount(seq: CharSequence, from: Int = 0, to: Int = seq.length): Int {
    var bytes = 0
    var i = from
    while (i < to) {
        val c = seq[i]
        when {
            c.code < 0x80 -> {
                bytes += 1
                i += 1
            }
            c.code < 0x800 -> {
                bytes += 2
                i += 1
            }
            Character.isHighSurrogate(c) && i + 1 < to && Character.isLowSurrogate(seq[i + 1]) -> {
                bytes += 4
                i += 2
            }
            else -> {
                bytes += 3
                i += 1
            }
        }
    }
    return bytes
}

internal fun filterUtf8Bytes(
    source: CharSequence,
    start: Int,
    end: Int,
    dest: CharSequence,
    dstart: Int,
    dend: Int,
    maxBytes: Int,
): CharSequence? {
    val safeStart = start.coerceIn(0, source.length)
    val safeEnd = end.coerceIn(safeStart, source.length)
    val safeDstart = dstart.coerceIn(0, dest.length)
    val safeDend = dend.coerceIn(safeDstart, dest.length)
    if (safeStart == safeEnd) return null

    val prefixEndsHigh = safeDstart > 0 && Character.isHighSurrogate(dest[safeDstart - 1])
    val suffixStartsLow = safeDend < dest.length && Character.isLowSurrogate(dest[safeDend])
    val destKeptBytes = utf8ByteCount(dest, 0, safeDstart) + utf8ByteCount(dest, safeDend, dest.length)
    val sourceBytes = utf8ByteCount(source, safeStart, safeEnd)
    var boundaryDiscount = 0
    if (prefixEndsHigh && Character.isLowSurrogate(source[safeStart])) {
        boundaryDiscount += 2
    }
    if (suffixStartsLow && Character.isHighSurrogate(source[safeEnd - 1])) {
        boundaryDiscount += 2
    }
    if (destKeptBytes + sourceBytes - boundaryDiscount <= maxBytes) return null
    if (maxBytes <= 0) return ""

    var used = destKeptBytes
    var i = safeStart
    var keepEnd = safeStart
    while (i < safeEnd) {
        val c = source[i]
        val stepChars: Int
        val charBytes: Int
        when {
            c.code < 0x80 -> {
                stepChars = 1
                charBytes = 1
            }
            c.code < 0x800 -> {
                stepChars = 1
                charBytes = 2
            }
            Character.isHighSurrogate(c) && i + 1 < safeEnd && Character.isLowSurrogate(source[i + 1]) -> {
                stepChars = 2
                charBytes = 4
            }
            i == safeStart && prefixEndsHigh && Character.isLowSurrogate(c) -> {
                stepChars = 1
                charBytes = 1
            }
            else -> {
                stepChars = 1
                charBytes = 3
            }
        }
        val suffixDiscount = if (stepChars == 1 && suffixStartsLow && Character.isHighSurrogate(c)) 2 else 0
        if (used + charBytes - suffixDiscount > maxBytes) break
        used += charBytes
        i += stepChars
        keepEnd = i
    }
    return when {
        keepEnd == safeStart -> ""
        keepEnd == safeEnd -> null
        else -> source.subSequence(safeStart, keepEnd)
    }
}

internal class Utf8ByteLengthFilter(private val maxBytes: Int) : InputFilter {
    override fun filter(
        source: CharSequence,
        start: Int,
        end: Int,
        dest: Spanned,
        dstart: Int,
        dend: Int,
    ): CharSequence? = filterUtf8Bytes(source, start, end, dest, dstart, dend, maxBytes)
}

internal fun canEditFileInWatch(
    hasCap: Boolean,
    isBinary: Boolean,
    truncated: Boolean,
    artifactGrantId: String?,
    byteLength: Long?,
    content: String?,
): Boolean =
    hasCap &&
        !isBinary &&
        !truncated &&
        artifactGrantId == null &&
        (byteLength == null || byteLength in 0L..MAX_WATCH_EDIT_UTF8_BYTES.toLong()) &&
        content != null &&
        content.toByteArray(Charsets.UTF_8).size <= MAX_WATCH_EDIT_UTF8_BYTES

internal fun pillTextInk(active: Boolean, enabled: Boolean): Int =
    if (!enabled) WATCH_INK_MUTED else if (active) WATCH_INK_DARK else Color.WHITE

internal fun buttonTextInk(isCard: Boolean, ink: Int, enabled: Boolean): Int =
    if (enabled) ink else WATCH_INK_MUTED

/** All buttons and pills stay opaque when disabled, using solid [WATCH_CARD_DIM] + [WATCH_INK_MUTED] for WCAG AA contrast. */
internal fun disabledViewAlpha(isCard: Boolean, enabled: Boolean): Float = 1f

internal data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val isEmpty: Boolean get() = left >= right || top >= bottom
}

internal fun computeRowTouchBounds(
    rowWidth: Int,
    rowHeight: Int,
    minTap: Int,
    childBounds: List<Bounds>,
): List<Bounds> {
    if (rowWidth <= 0 || rowHeight <= 0 || childBounds.isEmpty()) return emptyList()
    val sorted = childBounds.withIndex().sortedBy { it.value.centerX }
    val out = arrayOfNulls<Bounds>(childBounds.size)
    val safeMinTap = minTap.coerceAtLeast(0)
    sorted.forEachIndexed { idx, (origIndex, rect) ->
        val rawWidth = (rect.right - rect.left).coerceAtLeast(0)
        val rawHeight = (rect.bottom - rect.top).coerceAtLeast(0)
        val padX = ((safeMinTap - rawWidth).coerceAtLeast(0) + 1) / 2
        val padY = ((safeMinTap - rawHeight).coerceAtLeast(0) + 1) / 2
        val leftBound = if (idx > 0) (sorted[idx - 1].value.centerX + rect.centerX) / 2 else 0
        val rightBound = if (idx < sorted.lastIndex) (rect.centerX + sorted[idx + 1].value.centerX) / 2 else rowWidth
        val clampedLeftBound = leftBound.coerceIn(0, rowWidth)
        val clampedRightBound = rightBound.coerceIn(clampedLeftBound, rowWidth)
        val left = (rect.left - padX).coerceIn(clampedLeftBound, clampedRightBound)
        val right = (rect.right + padX).coerceIn(left, clampedRightBound)
        val top = (rect.top - padY).coerceIn(0, rowHeight)
        val bottom = (rect.bottom + padY).coerceIn(top, rowHeight)
        out[origIndex] = Bounds(left, top, right, bottom)
    }
    return out.filterNotNull()
}

internal fun computeRowTouchRects(
    rowWidth: Int,
    rowHeight: Int,
    minTap: Int,
    childRects: List<Rect>,
): List<Rect> =
    computeRowTouchBounds(
        rowWidth,
        rowHeight,
        minTap,
        childRects.map { Bounds(it.left, it.top, it.right, it.bottom) },
    ).map { Rect(it.left, it.top, it.right, it.bottom) }

private class RowTouchDelegate(
    parent: View,
    private val delegates: List<DelegateEntry>,
) : TouchDelegate(Rect(), parent) {
    data class DelegateEntry(val rect: Rect, val view: View, val delegate: TouchDelegate)

    private var active: TouchDelegate? = null
    private var activeHover: TouchDelegate? = null
    private val delegateInfo: AccessibilityNodeInfo.TouchDelegateInfo by lazy(LazyThreadSafetyMode.NONE) {
        val map = LinkedHashMap<Region, View>(delegates.size)
        for (entry in delegates) {
            map[Region(entry.rect)] = entry.view
        }
        AccessibilityNodeInfo.TouchDelegateInfo(map)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                active?.let { prior ->
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    try {
                        prior.onTouchEvent(cancel)
                    } finally {
                        cancel.recycle()
                    }
                    active = null
                }
                val x = event.x.toInt()
                val y = event.y.toInt()
                val target = delegates.firstOrNull { it.rect.contains(x, y) }?.delegate
                val handled = target?.onTouchEvent(event) == true
                active = if (handled) target else null
                handled
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val handled = active?.onTouchEvent(event) == true
                active = null
                handled
            }
            else -> active?.onTouchEvent(event) == true
        }
    }

    override fun onTouchExplorationHoverEvent(event: MotionEvent): Boolean {
        return when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER -> {
                exitActiveHover(event)
                val target = targetDelegate(event)
                val handled = target?.onTouchExplorationHoverEvent(event) == true
                activeHover = if (handled) target else null
                handled
            }
            MotionEvent.ACTION_HOVER_MOVE -> {
                val target = targetDelegate(event)
                if (target === activeHover) {
                    activeHover?.onTouchExplorationHoverEvent(event) == true
                } else {
                    exitActiveHover(event)
                    if (target == null) {
                        false
                    } else {
                        val enter = MotionEvent.obtain(event)
                        enter.action = MotionEvent.ACTION_HOVER_ENTER
                        val handled = try {
                            target.onTouchExplorationHoverEvent(enter)
                        } finally {
                            enter.recycle()
                        }
                        activeHover = if (handled) target else null
                        handled
                    }
                }
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                val handled = activeHover?.onTouchExplorationHoverEvent(event) == true
                activeHover = null
                handled
            }
            else -> activeHover?.onTouchExplorationHoverEvent(event) == true
        }
    }

    private fun targetDelegate(event: MotionEvent): TouchDelegate? {
        val x = event.x.toInt()
        val y = event.y.toInt()
        return delegates.firstOrNull { it.rect.contains(x, y) }?.delegate
    }

    private fun exitActiveHover(event: MotionEvent) {
        activeHover?.let { prior ->
            val exit = MotionEvent.obtain(event)
            exit.action = MotionEvent.ACTION_HOVER_EXIT
            try {
                prior.onTouchExplorationHoverEvent(exit)
            } finally {
                exit.recycle()
            }
            activeHover = null
        }
    }

    override fun getTouchDelegateInfo(): AccessibilityNodeInfo.TouchDelegateInfo = delegateInfo
}

private val SCHEME_PREFIX_REGEX = Regex("""^([A-Za-z][A-Za-z0-9+.-]*):""")
private val SCHEMELESS_HOST_PORT_REGEX = Regex("""^(?:localhost|[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)+):\d+$""", RegexOption.IGNORE_CASE)
private val SAFE_DISPLAY_URL_SCHEMES = setOf("http", "https", "ws", "wss")
private val REDACTED_AUTHORITY_URL_SCHEMES = setOf(
    "postgres",
    "postgresql",
    "mysql",
    "redis",
    "rediss",
    "mongodb",
    "mongodb+srv",
    "amqp",
    "amqps",
    "ssh",
    "ftp",
)

private val UNSAFE_OPAQUE_SCHEMES = setOf(
    "javascript",
    "vbscript",
    "data",
    "file",
    "blob",
    "about",
    "mailto",
    "tel",
    "sms",
    "content",
    "intent",
    "chrome",
    "edge",
    "view-source",
    "filesystem",
    "jar",
    "sip",
    "sips",
    "xmpp",
    "acct",
    "urn",
)

/** Strips userinfo (`user:pass@`), `?query`, and `#fragment` from a URL before showing it on screen. */
internal fun redactUrlForDisplay(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
    val schemeProbe = trimmed.filterNot { it <= ' ' }
    val rawScheme = (uri?.scheme?.takeIf { it.isNotBlank() }
        ?: SCHEME_PREFIX_REGEX.find(schemeProbe)?.groupValues?.get(1))
        ?.lowercase(Locale.ROOT)
    val host = uri?.host?.takeIf { it.isNotBlank() }
    if (rawScheme != null) {
        val isAllowed = rawScheme in SAFE_DISPLAY_URL_SCHEMES || rawScheme in REDACTED_AUTHORITY_URL_SCHEMES
        val hasAuthorityPrefix = trimmed.startsWith("$rawScheme://", ignoreCase = true)
        if (!hasAuthorityPrefix) {
            val authorityCandidate = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
            val isSchemelessUserInfo = !isAllowed &&
                rawScheme !in UNSAFE_OPAQUE_SCHEMES &&
                SCHEMELESS_USERINFO_REGEX.containsMatchIn(authorityCandidate)
            if (isSchemelessUserInfo) {
                val stripped = trimmed
                    .replace(SCHEMELESS_USERINFO_REGEX, "")
                    .replace(URL_QUERY_OR_FRAGMENT_REGEX, "")
                val strippedHost = stripped.substringBefore('/').substringBefore('?').substringBefore('#')
                return if (strippedHost.isBlank()) "[unsafe url]" else stripped
            }
            val isSchemelessHostPort = !isAllowed &&
                rawScheme !in UNSAFE_OPAQUE_SCHEMES &&
                SCHEMELESS_HOST_PORT_REGEX.matches(authorityCandidate)
            if (isSchemelessHostPort) {
                return trimmed.replace(URL_QUERY_OR_FRAGMENT_REGEX, "")
            }
            return "[unsafe url]"
        }
        if (!isAllowed) return "[unsafe url]"
        if (uri != null) {
            if (host != null) {
                val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
                val portPart = if (uri.port != -1) ":${uri.port}" else ""
                val path = uri.rawPath.orEmpty()
                return "$rawScheme://$formattedHost$portPart$path"
            }
            val rawAuthority = uri.rawAuthority
            if (rawAuthority.isNullOrEmpty() || '_' !in rawAuthority) return "[unsafe url]"
            val stripped = trimmed
                .replace(URL_USERINFO_REGEX, "$1")
                .replace(URL_QUERY_OR_FRAGMENT_REGEX, "")
            val afterScheme = stripped.substring(rawScheme.length + 3)
            val strippedAuthority = afterScheme.substringBefore('/')
            val strippedHost = if (strippedAuthority.startsWith('[')) {
                strippedAuthority.substringBefore(']', "")
            } else {
                strippedAuthority.substringBefore(':')
            }
            if (strippedHost.isBlank() || '_' !in strippedHost) return "[unsafe url]"
            return "$rawScheme://$afterScheme"
        }
        val redacted = trimmed
            .replace(URL_USERINFO_REGEX, "$1")
            .replace(URL_QUERY_OR_FRAGMENT_REGEX, "")
        return "$rawScheme://" + redacted.substring(rawScheme.length + 3)
    }
    val stripped = trimmed
        .replace(URL_USERINFO_REGEX, "$1")
        .replace(URL_QUERY_OR_FRAGMENT_REGEX, "")
    return if (trimmed.startsWith("//")) stripped else stripped.replace(LEADING_USERINFO_REGEX, "")
}

/** Redacts secret values in CLI arguments (`--flag=val`, `--flag val`, and inline `Bearer <val>`). */
internal fun redactArgsForDisplay(args: List<String>): String {
    if (args.isEmpty()) return ""
    val out = ArrayList<String>(args.size)
    var redactNext = false
    for (arg in args) {
        if (redactNext) {
            out += "•••"
            redactNext = false
            continue
        }
        val eqIdx = arg.indexOf('=')
        if (eqIdx > 0 && "://" !in arg.substring(0, eqIdx) && '?' !in arg.substring(0, eqIdx) && '#' !in arg.substring(0, eqIdx)) {
            val flagPart = arg.substring(0, eqIdx)
            val normFlag = flagPart.lowercase(Locale.ROOT).replace('_', '-')
            val matchedSensitive = flagPart == "-H" || flagPart == "-u" ||
                normFlag in SENSITIVE_ARG_FLAG_NAMES ||
                isSensitiveKey(flagPart)
            if (matchedSensitive) {
                out += "$flagPart=•••"
                continue
            }
            val valuePart = arg.substring(eqIdx + 1)
            val (scrubbed, trailBearer) = redactValuePart(valuePart)
            out += "$flagPart=$scrubbed"
            if (trailBearer) {
                redactNext = true
            }
            continue
        }
        val normArg = arg.lowercase(Locale.ROOT).replace('_', '-')
        if (arg == "-H" || arg == "-u" || normArg in SENSITIVE_ARG_FLAG_NAMES) {
            out += arg
            redactNext = true
            continue
        }
        if (TRAILING_BEARER_REGEX.containsMatchIn(arg.trimEnd())) {
            out += arg
            redactNext = true
            continue
        }
        out += redactInlineSecrets(arg)
    }
    return out.joinToString(" ")
}

/** Returns `(visible, shouldScrollTop)` for an in-place [Page.Write] error update. */
internal fun nextWriteErrorState(prevText: String?, nextError: String?): Pair<Boolean, Boolean> {
    if (nextError.isNullOrEmpty()) return false to false
    return true to (prevText != nextError)
}
