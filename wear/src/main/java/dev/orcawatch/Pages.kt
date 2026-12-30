package dev.orcawatch

import android.graphics.Bitmap
import java.util.LinkedHashMap
import dev.orcawatch.orca.AccessRequest
import dev.orcawatch.orca.AccountsOverview
import dev.orcawatch.orca.AgentCreateSupport
import dev.orcawatch.orca.AgentLaunchSettingsSummary
import dev.orcawatch.orca.AgentListResult
import dev.orcawatch.orca.AgentReadResult
import dev.orcawatch.orca.AgentSessionVisualResult
import dev.orcawatch.orca.AgentShowResult
import dev.orcawatch.orca.AiVaultHandoffPrompts
import dev.orcawatch.orca.AiVaultPrepareResumeResult
import dev.orcawatch.orca.Answer
import dev.orcawatch.orca.AntigravityAccountState
import dev.orcawatch.orca.ArtifactListPage
import dev.orcawatch.orca.ArtifactSummary
import dev.orcawatch.orca.Ask
import dev.orcawatch.orca.AtRiskLocalFiles
import dev.orcawatch.orca.AutomationDetail
import dev.orcawatch.orca.AutomationRun
import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.BotAgentChoicesResult
import dev.orcawatch.orca.BotChat
import dev.orcawatch.orca.BotChatsListResult
import dev.orcawatch.orca.BotComposioApp
import dev.orcawatch.orca.BotComposioConnection
import dev.orcawatch.orca.BotComposioKeyInfo
import dev.orcawatch.orca.BotComposioStatus
import dev.orcawatch.orca.BotGitHubState
import dev.orcawatch.orca.BotGoogleSetupState
import dev.orcawatch.orca.BotGroup
import dev.orcawatch.orca.BotGroupTurnRow
import dev.orcawatch.orca.BotImportSourcesResult
import dev.orcawatch.orca.BotLinearState
import dev.orcawatch.orca.BotOwnWorkResult
import dev.orcawatch.orca.BotRequestOutcomeResult
import dev.orcawatch.orca.BotRosterResult
import dev.orcawatch.orca.BotSharePartFile
import dev.orcawatch.orca.BotShareReviewResult
import dev.orcawatch.orca.BotShareStatusResult
import dev.orcawatch.orca.BotSkillProjectsScanResult
import dev.orcawatch.orca.BotSlackState
import dev.orcawatch.orca.BotToolDetails
import dev.orcawatch.orca.BotToolProblem
import dev.orcawatch.orca.BotToolSignInStatus
import dev.orcawatch.orca.BotToolsContext
import dev.orcawatch.orca.BotToolsView
import dev.orcawatch.orca.BotWebhook
import dev.orcawatch.orca.BranchCompare
import dev.orcawatch.orca.BrowserProfileListResult
import dev.orcawatch.orca.BrowserProfileRow
import dev.orcawatch.orca.ChangedFile
import dev.orcawatch.orca.Chat
import dev.orcawatch.orca.CliUpdateResult
import dev.orcawatch.orca.CloneTargetCheckResult
import dev.orcawatch.orca.CodeMatch
import dev.orcawatch.orca.Coder
import dev.orcawatch.orca.CommitCompare
import dev.orcawatch.orca.DiffLine
import dev.orcawatch.orca.DirItem
import dev.orcawatch.orca.FileMatch
import dev.orcawatch.orca.FilePreview
import dev.orcawatch.orca.FileStatInfo
import dev.orcawatch.orca.FolderWorkspaceSummary
import dev.orcawatch.orca.GitCommit
import dev.orcawatch.orca.GitCommitMessageModelsResult
import dev.orcawatch.orca.GitForkSyncResult
import dev.orcawatch.orca.GitHubAssignableUser
import dev.orcawatch.orca.GitHubIssue
import dev.orcawatch.orca.GitHubIssueTypeOption
import dev.orcawatch.orca.GitHubOwnerRepo
import dev.orcawatch.orca.GitHubProjectItemRow
import dev.orcawatch.orca.GitHubProjectSummary
import dev.orcawatch.orca.GitHubProjectTableResult
import dev.orcawatch.orca.GitHubProjectViewSummary
import dev.orcawatch.orca.GitHubProjectWorkItemDetail
import dev.orcawatch.orca.GitHubProjectsResult
import dev.orcawatch.orca.GitHubUser
import dev.orcawatch.orca.GitHubWorkItemBrief
import dev.orcawatch.orca.GitLabJobTraceResult
import dev.orcawatch.orca.GitLabPipelineJob
import dev.orcawatch.orca.GitLabTodo
import dev.orcawatch.orca.GitLabUser
import dev.orcawatch.orca.GitLabWorkItem
import dev.orcawatch.orca.GitLabWorkItemDetails
import dev.orcawatch.orca.GitSummary
import dev.orcawatch.orca.GitUpstreamInfo
import dev.orcawatch.orca.GlobalSettingsSummary
import dev.orcawatch.orca.GoogleStatusView
import dev.orcawatch.orca.GroupTranscript
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.HostMemorySnapshot
import dev.orcawatch.orca.HostPlatformInfo
import dev.orcawatch.orca.HostShellAvailability
import dev.orcawatch.orca.HostStatsSummary
import dev.orcawatch.orca.HostUpdateStatus
import dev.orcawatch.orca.HostedReviewSummary
import dev.orcawatch.orca.ItemDetail
import dev.orcawatch.orca.JiraComment
import dev.orcawatch.orca.JiraIssue
import dev.orcawatch.orca.JiraQuickFilters
import dev.orcawatch.orca.JiraSavedFiltersResult
import dev.orcawatch.orca.JiraStatus
import dev.orcawatch.orca.LinearComment
import dev.orcawatch.orca.LinearCurrentIssueLink
import dev.orcawatch.orca.LinearCustomViewSummary
import dev.orcawatch.orca.LinearCustomViewsResult
import dev.orcawatch.orca.LinearIssue
import dev.orcawatch.orca.LinearIssueContext
import dev.orcawatch.orca.LinearLabel
import dev.orcawatch.orca.LinearMember
import dev.orcawatch.orca.LinearProjectDetail
import dev.orcawatch.orca.LinearProjectSummary
import dev.orcawatch.orca.LinearStatus
import dev.orcawatch.orca.LinearTeam
import dev.orcawatch.orca.LinearWorkflowState
import dev.orcawatch.orca.LocalBranches
import dev.orcawatch.orca.ManagedServerDeferralConfirm
import dev.orcawatch.orca.ManagedServerStatus
import dev.orcawatch.orca.ManagedServerUpdateOutcome
import dev.orcawatch.orca.MarkdownTabDocument
import dev.orcawatch.orca.McpDiscoveredServerRow
import dev.orcawatch.orca.McpPastePreviewServer
import dev.orcawatch.orca.McpServerDetails
import dev.orcawatch.orca.McpServerProblemEntry
import dev.orcawatch.orca.McpServersListResult
import dev.orcawatch.orca.McpStaleSessionsSummary
import dev.orcawatch.orca.MemoryChange
import dev.orcawatch.orca.MemoryFact
import dev.orcawatch.orca.MobileProjectSectionsCatalog
import dev.orcawatch.orca.ModelCatalogResult
import dev.orcawatch.orca.NativeChatTranscriptMessage
import dev.orcawatch.orca.OrcaAccountStatus
import dev.orcawatch.orca.OrcaProjectGroup
import dev.orcawatch.orca.OrcaProjectSummary
import dev.orcawatch.orca.PairedServerAsk
import dev.orcawatch.orca.PairedServerSummary
import dev.orcawatch.orca.PrChangedFile
import dev.orcawatch.orca.PrCheck
import dev.orcawatch.orca.PrCheckDetails
import dev.orcawatch.orca.PrComment
import dev.orcawatch.orca.PrCreationEligibility
import dev.orcawatch.orca.PrFileContentsResult
import dev.orcawatch.orca.PreflightCheckStatus
import dev.orcawatch.orca.Project
import dev.orcawatch.orca.ProjectHostSetupSummary
import dev.orcawatch.orca.Prompt
import dev.orcawatch.orca.PullRequest
import dev.orcawatch.orca.RegisteredAgentInfo
import dev.orcawatch.orca.RelayedWorktreesResult
import dev.orcawatch.orca.RepoBaseRefDefault
import dev.orcawatch.orca.RepoHooksInfo
import dev.orcawatch.orca.RepoRefSearchResult
import dev.orcawatch.orca.RepoSparsePreset
import dev.orcawatch.orca.RetiredWorktreeNames
import dev.orcawatch.orca.ServerDirBrowseResult
import dev.orcawatch.orca.SessionTabSnapshot
import dev.orcawatch.orca.SessionTabSummary
import dev.orcawatch.orca.SessionTabsAllResult
import dev.orcawatch.orca.SharedBotPhoneRequest
import dev.orcawatch.orca.SharedBotsPhoneList
import dev.orcawatch.orca.SkillSummary
import dev.orcawatch.orca.SpeechModelsListResult
import dev.orcawatch.orca.SshTargetSummary
import dev.orcawatch.orca.Suggestion
import dev.orcawatch.orca.TaskFolderStatus
import dev.orcawatch.orca.TerminalAgentStatus
import dev.orcawatch.orca.TerminalArtifactStat
import dev.orcawatch.orca.TerminalListResult
import dev.orcawatch.orca.TerminalOutput
import dev.orcawatch.orca.TerminalPathResolution
import dev.orcawatch.orca.TerminalProcessInfo
import dev.orcawatch.orca.TerminalQuickCommandSummary
import dev.orcawatch.orca.TerminalWaitResult
import dev.orcawatch.orca.TidyUpStatus
import dev.orcawatch.orca.UpdateRestartImpact
import dev.orcawatch.orca.VaultSearchStatus
import dev.orcawatch.orca.VaultSession
import dev.orcawatch.orca.WebhookCall
import dev.orcawatch.orca.WorkerAutoCloseState
import dev.orcawatch.orca.WorkspaceFileListResult
import dev.orcawatch.orca.WorkspaceFileReadResult
import dev.orcawatch.orca.WorktreeDetail
import dev.orcawatch.orca.WorktreeListResult
import dev.orcawatch.orca.WorktreeResolvedBase

/** Pending confirmation for a managed server update or deferred terminal override. */
data class ManagedServerConfirmState(
    val environmentId: String,
    val label: String,
    val deferred: ManagedServerUpdateOutcome.Deferred?,
    val incumbentVersion: String?,
    val confirmation: ManagedServerDeferralConfirm?,
)

/** What is on screen, and what the person has entered there but not sent. */
sealed class Page {
    /** Words heard for this page and not sent yet. */
    var draft: String? = null
    var problem: String? = null

    /** Opened from a bot's own page (or a Home subpanel), with the character small above it. */
    val isDetail: Boolean get() = !(this is Empty || this is ChatPage && isHome && !pickingOptions && !showingWorkers && !showingQueue && !showingGoal && !showingMcp && !showingCommands)

    /** Where it was scrolled to, kept while the listening screen covers it. */
    var scroll = 0

    /** No bot is known yet. */
    class Empty : Page()

    /** Everything one bot waits on you for, when it is more than one thing. */
    class Asks(val key: String, val home: ChatPage) : Page()

    /** One bot's other chats and items. */
    class More(val key: String) : Page() {
        var pausing = false
        var savingPermission = false
        var confirmingFullAccess = false
        var checking = false
        var checked = false
        var confirmingReset = false
        var resetting = false
        var resetDone = false
        var retryingKickoff = false
        var roster: BotRosterResult? = null
        var allChats: BotChatsListResult? = null
        var showingAllChats: Boolean = false
        var agentChoices: BotAgentChoicesResult? = null
        var chatsSeq: Int = 0
        var ownWork: BotOwnWorkResult? = null
        var shareStatus: BotShareStatusResult? = null
        var importSources: BotImportSourcesResult? = null
        var loadingAvatar: Boolean = false
    }

    class ItemPage(val bot: Bot, val uid: String, val number: Int) : Page() {
        val answers = Answers()
        var detail: ItemDetail? = null

        /** Opened to hear it, so read its question out once it is here. */
        var tell = false
        var sending = false
        var sent = false

        /** What was tapped and waits for a second tap: closing an item is not easily noticed or undone. */
        var sure: String? = null
        var snoozing = false
        var changeScrolled = false

        /** Whether the whole background to the question is shown, or just its start. */
        var showAll = false

        /** Pictures by where they lie: one being fetched, the picture, or why there is none. */
        val pictures = HashMap<String, Shot>()

        /** Kept until the words change, so trying again after a lost reply can't post twice. */
        var request: Pair<String, String>? = null
    }

    /** One picture, as large as the watch can show it. */
    class PicturePage(val name: String, val bitmap: Bitmap) : Page()

    /** Agents at work in projects, which belong to no bot. */
    class Coders : Page() {
        var confirmingClearActivity = false
        var clearingActivity = false
        var activityNote: String? = null
        var liveTerminals: TerminalListResult? = null
    }

    /** Interrupted sessions offered for resume or dismissal after an Orca restart. */
    class RestartResumablePage : Page() {
        var busy = false
        var busySessionId: String? = null
        var selectedKey: String? = null
        var confirmingDismissAll = false
        var note: String? = null
        var loadSeq: Int = 0
    }

    /** Read-only live terminal tail for a terminal-backed coding agent, from `terminal.read`. */
    class TerminalPage(
        val coder: Coder,
        val handle: String,
        val scrollbackRef: String? = null,
        val worktreeId: String? = null,
        val incarnationId: String? = null,
    ) : Page() {
        var output: TerminalOutput? = null
        var loading = false
        var loadSeq: Int = 0
        var processInfo: TerminalProcessInfo? = null
        var loadingProcess = false
        var agentStatus: TerminalAgentStatus? = null
        var linkedLinear: LinearCurrentIssueLink? = null
        var quickCommands: List<TerminalQuickCommandSummary>? = null
        var runningAgentDirect: Boolean? = null
        var autoRestoreFitMs: Long? = null
        var updatingAutoRestoreFit: Boolean = false
        var autoRestoreFitLoaded: Boolean = false
        var autoRestoreFitSeq: Int = 0
        var renamingTerminal: Boolean = false
        var liveTranscriptOpen: Boolean = false
        var transcriptMessages: List<NativeChatTranscriptMessage> = emptyList()
        var transcriptHasMore: Boolean = false
        var transcriptBeforeOffset: Int = 0
        var loadingTranscript: Boolean = false
        var transcriptStreamId: String? = null
        var scrollbackText: String? = null
        var loadingScrollback: Boolean = false
        var savingQuickCmd: Boolean = false
        var transcriptSeq: Int = 0
        var resolvedTerminalPath: TerminalPathResolution? = null
        var resolvingPath: Boolean = false
        var displayMode: String? = null
        var updatingTerminalView: Boolean = false
        var waitingTerminal: Boolean = false
        var waitCallId: String? = null
        var waitResult: TerminalWaitResult? = null
        var transcriptShownCount: Int = 6
        var terminalNotice: String? = null
        var terminalNoticeIsError: Boolean = false
        var resolvePathSeq: Int = 0
        var terminalViewSeq: Int = 0
        var waitSeq: Int = 0
    }

    /** Open workspaces where a new coding agent can be started. */
    class Projects : Page() {
        var orcaProjects: List<OrcaProjectSummary> = emptyList()
        var projectGroups: List<OrcaProjectGroup> = emptyList()
        var hostSetups: List<ProjectHostSetupSummary> = emptyList()
        var folderWorkspaces: List<FolderWorkspaceSummary> = emptyList()
        var projectSections: MobileProjectSectionsCatalog? = null
        var repoIcons: Map<String, String> = emptyMap()
        val requestedIconIds: MutableSet<String> = LinkedHashSet()
        val repoIconBitmaps: MutableMap<String, Bitmap> = LinkedHashMap()
        var allTabs: SessionTabsAllResult? = null
        var updatingUiFilter: Boolean = false
        var allTabsStreamId: String? = null
        var liveTabCountsByWorktree: Map<String, Int> = emptyMap()
        var showActiveOnly: Boolean = false
        var hideSleepingWorkspaces: Boolean = false
        var hideWorkspacesFromOtherDevices: Boolean = false
        var otherDevicesFilterSupported: Boolean = false
        var uiFiltersLoaded: Boolean = false
        var filtersExpanded: Boolean = false
        var unseenByBotId: Map<String, Int> = emptyMap()
        var creatingFolderWorkspace: Boolean = false
    }

    /** Picking the agent and prompt to start in one [project]. */
    class StartCoder(var project: Project) : Page() {
        var agents: List<String>? = null
        var agent: String? = null
        var createSupport: AgentCreateSupport? = null
        var modelCatalog: ModelCatalogResult? = null
        var pickingAgent = false
        var starting = false
        var started: String? = null
        var warning: String? = null
        var git: GitSummary? = null
        var gitLoaded = false
        var upstreamInfo: GitUpstreamInfo? = null
        var upstreamLoaded = false
        var upstreamSeq = 0
        var taskFolder: TaskFolderStatus? = null
        var taskFolderError: String? = null
        var loadingTaskFolder = false
        var selectedRepoRootPath: String? = null
        var repoReturnScroll = 0
        var showingChanges = false
        var confirmingGit: String? = null
        var confirmingPublish = false
        var syncingGit = false
        var fetching = false
        var confirmingRebase = false
        var rebasing = false
        var confirmingMergeComplete = false
        var completingMerge = false
        var confirmingAbort = false
        var abortingConflict = false
        var confirmingResolve: Pair<String, String>? = null
        var resolvingPath: String? = null
        var gitNote: String? = null
        var commitDraft: String? = null
        var stagingAll = false
        var unstagingAll = false
        var draftingCommit = false
        var commitDraftSeq = 0
        var commitDraftCall: String? = null
        var committing = false
        var commitNote: String? = null
        var pr: PullRequest? = project.linkedPr
        var prLoaded = false
        var hostedReview: HostedReviewSummary? = null
        var hostedReviewLoaded = false
        var creatingPr = false
        var prEligibility: PrCreationEligibility? = null
        var prEligibilitySeq = 0
        var loadingPrEligibility = false
        var prTitleDraft: String? = null
        var prBodyDraft: String? = null
        var prDraft = false
        var stackedPr = false
        var detectedProvider: String? = null
        var draftingPr = false
        var prDraftSeq = 0
        var prDraftCall: String? = null
        var confirmingCreatePr = false
        var creatingPrNow = false
        var prCreateNote: String? = null
        var pinning = false
        var savingNote = false
        var muted: Boolean? = null
        var muteSupported = false
        var muteLoaded = false
        var savingMute = false
        var activating = false
        var confirmingSleep = false
        var sleeping = false
        var atRiskFiles: AtRiskLocalFiles? = null
        var checkingAtRisk = false
        var confirmingArchive = false
        var archiving = false
        var commitModels: GitCommitMessageModelsResult? = null
        var loadingCommitModels: Boolean = false
        var confirmingForkSync: Boolean = false
        var syncingFork: Boolean = false
        var forkSyncResult: GitForkSyncResult? = null
        var openingDiffPath: String? = null
        var creatingDraftChat: Boolean = false

        /** Kept until agent or words change, so trying again after a lost reply replays instead of starting twice. */
        var request: Pair<Pair<String, String>, String>? = null
    }

    /** Open GitHub issues for one repository or workspace. */
    class IssuesPage(val project: Project) : Page() {
        var query: String? = null
        var issues: List<GitHubIssue>? = null
        var totalCount: Int? = null
        var countSeq = 0
        var creating = false
        var createdNote: String? = null
    }

    /** Linked GitHub issue details for one workspace. */
    class IssuePage(val project: Project, val number: Int) : Page() {
        var issue: GitHubIssue? = null
        var posting = false
        var postedNote: String? = null
        var confirmingState: String? = null
        var updatingState = false
        var renamingTitle = false
    }

    /** Toggle labels on one GitHub issue. */
    class IssueLabelsPage(val project: Project, var issue: GitHubIssue) : Page() {
        var labels: List<String>? = null
        var updatingLabel: String? = null
    }

    /** Toggle assignees on one GitHub issue. */
    class IssueAssigneesPage(val project: Project, var issue: GitHubIssue) : Page() {
        var users: List<GitHubUser>? = null
        var updatingLogin: String? = null
    }

    /** Linked Linear issue details and comments (from a workspace or Linear tasks list). */
    class LinearIssuePage(val project: Project?, val identifier: String) : Page() {
        var issue: LinearIssue? = null
        var comments: List<LinearComment>? = null
        var commentsError: String? = null
        var states: List<LinearWorkflowState>? = null
        var pickingState = false
        var updatingState = false
        var labels: List<LinearLabel>? = null
        var labelsLoading = false
        var labelsError: String? = null
        var pickingLabels = false
        var updatingLabels = false
        var members: List<LinearMember>? = null
        var membersLoading = false
        var membersError: String? = null
        var pickingAssignee = false
        var updatingAssignee = false
        var pickingPriority = false
        var updatingPriority = false
        var posting = false
        var postedNote: String? = null
        var mutationSeq = 0
        var context: LinearIssueContext? = null
        var needsFullIssue: Boolean = false
        var workspaceId: String? = null
    }

    /** Linear projects browser routed via Orca's default tracker host or an optional workspace. */
    class LinearProjectsPage(val workspaceId: String? = null) : Page() {
        var projects: List<LinearProjectSummary>? = null
        var loading = false
        var hasMore = false
        var partialErrors: List<String> = emptyList()
        var creatingProject: Boolean = false
        var pendingProjectName: String? = null
        var pendingProjectTeamId: String? = null
        var confirmingCreateProject: Boolean = false
        var createdProjectNote: String? = null
        var status: LinearStatus? = null
        var pendingProjectWorkspaceId: String? = null
        var loadSeq: Int = 0
    }

    /** Details and issues belonging to one Linear [project]. */
    class LinearProjectIssuesPage(val project: LinearProjectSummary) : Page() {
        var detail: LinearProjectDetail? = null
        var issues: List<LinearIssue>? = null
        var loading = false
        var hasMore = false
        var partialErrors: List<String> = emptyList()
    }

    /** Open Linear issues list, search, and creation routed via Orca's default tracker host. */
    class LinearIssuesPage : Page() {
        var filter = "assigned"
        var query: String? = null
        var issues: List<LinearIssue>? = null
        var status: LinearStatus? = null
        var statusLoaded = false
        var loading = false
        var teams: List<LinearTeam>? = null
        var teamIndex = 0
        var creating = false
        var createdNote: String? = null
        var agentSearchPartial: Boolean = false
        var agentSearchErrors: List<String> = emptyList()
        var mcpPriority: Int? = null
        var mcpOrderBy: String = "updatedAt"
        var mcpNextCursor: String? = null
        var loadingMoreMcp: Boolean = false
        var switchingWorkspace: Boolean = false
        var loadSeq: Int = 0
        var teamsSeq: Int = 0
        var workspaceSeq: Int = 0
    }

    /** Open GitHub pull requests for one repository or workspace. */
    class PrsPage(val project: Project) : Page() {
        var query: String? = null
        var prs: List<PullRequest>? = null
        var totalCount: Int? = null
        var countSeq = 0
    }

    /** Pull request details and CI checks for one workspace or repository PR. */
    class PrPage(val project: Project, var pr: PullRequest, var needsDetails: Boolean = false) : Page() {
        var checks: List<PrCheck>? = null
        var rerunning = false
        var rerunNote: String? = null
        var comments: List<PrComment>? = null
        var commentsError: String? = null
        var posting = false
        var postedNote: String? = null
        var resolvingThread: String? = null
        var replyingCommentId: Long? = null
        var confirmingReady = false
        var markingReady = false
        var confirmingDraft = false
        var markingDraft = false
        var confirmingPrState: String? = null
        var updatingPrState = false
        var renamingTitle = false
        var confirmingMerge = false
        var merging = false
        var togglingAutoMerge = false
        var resolvedBase: WorktreeResolvedBase? = null
        var resolvingBase: Boolean = false
        var togglingFilePath: String? = null
        var showAllFiles: Boolean = false
        var updatingPrBody: Boolean = false
    }

    /** Request or remove reviewers on one pull request. */
    class PrReviewersPage(val project: Project, var pr: PullRequest) : Page() {
        var users: List<GitHubUser>? = null
        var updatingLogin: String? = null
        var loadedDetails = false
    }

    /** Failure annotations, steps, and log tail for one CI check. */
    class PrCheckPage(val project: Project, val check: PrCheck) : Page() {
        var details: PrCheckDetails? = null
    }

    /** A compact diff preview for one changed file in a workspace, past commit, or branch compare. */
    class DiffPage(
        val project: Project,
        var file: ChangedFile,
        val commitOid: String? = null,
        val parentOid: String? = null,
        val oldPath: String? = null,
        val branchCompare: BranchCompare? = null,
        val memberRootPath: String? = null,
        val memberUntracked: Boolean = false,
    ) : Page() {
        val isReadOnly: Boolean get() = commitOid != null || branchCompare != null || memberRootPath != null
        var lines: List<DiffLine>? = null
        var note: String? = null
        var staging = false
        var stagedNote: String? = null
        var confirmingDiscard = false
        var discarding = false
    }

    /** Files changed on a branch relative to [baseRef], from `git.branchCompare`. */
    class BranchComparePage(val project: Project, val baseRef: String) : Page() {
        var compare: BranchCompare? = null
    }

    /** Folder listing inside a workspace, from `files.readDir`. */
    class FilesPage(val project: Project, val relativePath: String = "") : Page() {
        var entries: List<DirItem>? = null
        var hasMore = false
        var ignoredPaths: Set<String> = emptySet()
        var flatMode: Boolean = false
        var flatFiles: WorkspaceFileListResult? = null
        var loadingFlat: Boolean = false
        var serverDirListing: ServerDirBrowseResult? = null
        var loadingServerDir: Boolean = false
        var mutatingFile: Boolean = false
        var selectedActionPath: String? = null
        var serverDirSeq: Int = 0
        var mutateSeq: Int = 0
    }

    /** Bounded read-only preview of one workspace file, from `files.readPreview`. */
    class FilePreviewPage(val project: Project, val relativePath: String, val focusLine: Int? = null) : Page() {
        var preview: FilePreview? = null
        var cachedShot: Shot? = null
        var stat: FileStatInfo? = null
        var rawRead: WorkspaceFileReadResult? = null
        var extraChunkText: String = ""
        var chunkOffset: Int = 0
        var chunkEof: Boolean = false
        var loadingChunk: Boolean = false
        var openingOnHost: Boolean = false
        var hostOpenNote: String? = null
        var chunkBytes: ByteArray = ByteArray(0)
        var chunkingAllowed: Boolean = true
        var docLinkSeq: Int = 0
        var loadingDocLink: Boolean = false
        var artifactGrantId: String? = null
        var artifactStat: TerminalArtifactStat? = null
        var loadingArtifact: Boolean = false
        var savingEdit: Boolean = false
        var writeNotice: String? = null
        var artifactSeq: Int = 0
        var loadSeq: Int = 0
        var editSeq: Int = 0
    }

    /** Voice/text filename search inside a workspace, from `files.searchPaths`. */
    class SearchFilesPage(val project: Project) : Page() {
        var query: String? = null
        var searching = false
        var matches: List<FileMatch>? = null
        var truncated = false
    }

    /** Voice/text code content search inside a workspace, from `files.search`. */
    class SearchCodePage(val project: Project) : Page() {
        var query: String? = null
        var searching = false
        var matches: List<CodeMatch>? = null
        var truncated = false
    }

    /** Recent commits on HEAD for one Git workspace. */
    class CommitsPage(val project: Project) : Page() {
        var commits: List<GitCommit>? = null
    }

    /** Changed files inside one past commit. */
    class CommitPage(val project: Project, val commit: GitCommit) : Page() {
        var compare: CommitCompare? = null
        var remoteUrl: String? = null
    }

    /** Local branches for one Git workspace, to switch branches. */
    class BranchesPage(val project: Project) : Page() {
        var branches: LocalBranches? = null
        var switchingTo: String? = null
        var refSearchResults: RepoRefSearchResult? = null
        var searchingRefs: Boolean = false
    }

    /** Whether the watch may reach Orca from outside the home. */
    class Away : Page() {
        var sending = false
    }

    /** Current link to Orca: direct or relay, address, last sync, and reconnect. */
    class Connection : Page() {
        var artifactsAvailable: Boolean? = null
        var directEndpoints: List<String> = emptyList()
        var loadingDirectEndpoints: Boolean = false
        var directEndpointsChecked: Boolean = false
    }

    /** Read-only RAM/CPU load and lifetime agent stats for the paired Mac. */
    class HostHealthPage : Page() {
        var memory: HostMemorySnapshot? = null
        var stats: HostStatsSummary? = null
        var memoryError: String? = null
        var statsError: String? = null
        var loading = false
        var loadSeq = 0
        var platform: HostPlatformInfo? = null
        var shells: HostShellAvailability? = null
        var preflight: PreflightCheckStatus? = null
        var detectedAgents: List<String>? = null
        var registeredAgents: List<RegisteredAgentInfo> = emptyList()
        var refreshingAgents = false
        var agentRefreshNote: String? = null
        var orcaAccount: OrcaAccountStatus? = null
        var agentLaunch: AgentLaunchSettingsSummary? = null
        var quickCommands: List<TerminalQuickCommandSummary>? = null
        var allTabs: SessionTabsAllResult? = null
        var agentRefreshSeq: Int = 0
        var globalSettings: GlobalSettingsSummary? = null
        var gitAvailable: Boolean? = null
        var defaultCreateParent: String? = null
        var staleMcp: McpStaleSessionsSummary? = null
        var browserProfiles: BrowserProfileListResult? = null
        var speechModels: SpeechModelsListResult? = null
        var roster: BotRosterResult? = null
        var botAgentChoices: BotAgentChoicesResult? = null
        var autoRestoreFitMs: Long? = null
        var autoRestoreFitLoaded: Boolean = false
        var importSources: BotImportSourcesResult? = null
        var updatingSetting: String? = null
        var repoAdmissionBusy: Boolean = false
        var repoAdmissionNote: String? = null
        var cloneCheckResult: CloneTargetCheckResult? = null
        var updatingSpeechSetup: Boolean = false
        var repoAdmissionSeq: Int = 0
        var speechSetupSeq: Int = 0
    }

    /** Orca update status, check/download controls, and restart impact across connected hosts. */
    class UpdatesPage : Page() {
        var statuses: List<Pair<Host, HostUpdateStatus>>? = null
        var impacts: Map<String?, UpdateRestartImpact> = emptyMap()
        var cliUpdates: Map<String?, CliUpdateResult> = emptyMap()
        var cliError: String? = null
        var loading = false
        var busy = false
        var checkingHostId: String? = null
        var downloadingHostId: String? = null
        var confirmingInstallHostId: String? = null
        var installingHostId: String? = null
        var restartingHostIds: Set<String> = emptySet()
        var confirmingCliUpdate: Pair<String?, String>? = null
        var updatingCliKey: String? = null
        var note: String? = null
        var noteIsError = false
        var loadSeq = 0
    }

    /** Read-only overview of paired remote servers allowed to ask this host's bots. */
    class PairedServersPage(val host: Host) : Page() {
        var servers: List<PairedServerSummary>? = null
        var loading = false
    }

    /** List of configured SSH targets with status refresh and reconnect (`ssh.listTargetSummaries`, `ssh.getState`, `ssh.connect`). */
    class SshTargetsPage(val host: Host) : Page() {
        var targets: List<SshTargetSummary>? = null
        var removedLabels: Map<String, String> = emptyMap()
        var loading = false
        var confirmingConnectId: String? = null
        var connectingId: String? = null
        var checkingStateId: String? = null
        var managedStatuses: Map<String, ManagedServerStatus> = emptyMap()
        var managedErrors: Map<String, String> = emptyMap()
        var updatingManagedId: String? = null
        var confirmingManagedUpdate: ManagedServerConfirmState? = null
        var notice: String? = null
        var noticeIsOk = true
        var remoteAgents: Map<String, List<String>> = emptyMap()
        var checkingRemoteAgentsId: String? = null
    }

    /** Active AI accounts, quota summary, and safe Claude/Codex switching on the paired Mac. */
    class AccountsPage : Page() {
        var overview: AccountsOverview? = null
        var loading = false
        var loadSeq = 0
        var switching = false
        var pickingProvider: String? = null
        var confirming: Pair<String, dev.orcawatch.orca.ManagedAccountOption>? = null
        var renamingAccountId: String? = null
        var notice: String? = null
        var antigravity: AntigravityAccountState? = null
        var orcaAccount: OrcaAccountStatus? = null
        var selectingDataProvider: String? = null
        var accountsStreamId: String? = null
        var orcaAccountStreamId: String? = null
        var confirmSelectOrgId: String? = null
        var selectingOrg: Boolean = false
        var googleStatus: GoogleStatusView? = null
        var loadingGoogle: Boolean = false
        var confirmGoogleDefault: String? = null
        var updatingGoogleDefault: Boolean = false
    }

    /** One thing a bot does by itself. */
    class AutomationPage(val bot: Bot, val id: String) : Page() {
        var detail: AutomationDetail? = null
        var loadingDetail = false
        var detailProblem: String? = null
        var sending = false
        var confirmingDelete = false
        var said: String? = null
        var runs: List<AutomationRun>? = null
        var runsProblem: String? = null
    }

    /** Output or error preview of one automation run. */
    class AutomationRunPage(val bot: Bot, val automationName: String, val run: AutomationRun) : Page()

    /** Create a new automation for one bot. */
    class NewAutomationPage(val bot: Bot) : Page() {
        var prompt: String? = null
        var name: String? = null
        var rrule: String = "FREQ=DAILY;BYHOUR=9;BYMINUTE=0"
        var confirming = false
        var creating = false
        var createdNote: String? = null
    }

    /** One Up next suggestion from a bot's Look around. */
    class SuggestionPage(val bot: Bot, val suggestion: Suggestion) : Page() {
        var sending = false
    }

    /** Voice/text search across one bot's chats (open and archived). */
    class SearchChatsPage(val bot: Bot) : Page() {
        var query: String? = null
        var searching = false
        var results: List<Chat>? = null
        var more = 0
        var revealingSessionId: String? = null
    }

    /** Quick-remember notes, current remembered facts, and recent memory history with undo for one bot. */
    class MemoryPage(val bot: Bot) : Page() {
        var facts: List<MemoryFact>? = null
        var topics: List<String>? = null
        var confirmingForget: String? = null
        var forgetting: String? = null
        var rewording: String? = null
        var rows: List<MemoryChange>? = null
        var tidyUp: TidyUpStatus? = null
        var tidying = false
        var confirmingUndoTidy = false
        var saving = false
        var savedNote: String? = null
        var confirmingUndo: String? = null
        var undoing: String? = null
    }

    /** Read-only viewer for one markdown file in a bot's home folder (`SOUL.md` or `memory/<topic>.md`). */
    class BotNotePage(val bot: Bot, val relativePath: String, val heading: String) : Page() {
        var content: String? = null
        var missing = false
    }

    /** Connected MCP tools, health check results, and host MCP toggle for one bot. */
    class ToolsPage(val bot: Bot) : Page() {
        var tools: BotToolsView? = null
        var problems: Map<String, BotToolProblem>? = null
        var checking = false
        var togglingHostMcp = false
        var toolsContext: BotToolsContext? = null
        var selectedToolName: String? = null
        var selectedToolDetails: BotToolDetails? = null
        var selectedToolSignIn: BotToolSignInStatus? = null
        var loadingToolDetails: Boolean = false
        var toolDetailSeq: Int = 0
        var checkSeq: Int = 0
        var googleStatus: GoogleStatusView? = null
        var updatingGoogleBot: Boolean = false
        var githubState: BotGitHubState? = null
        var linearState: BotLinearState? = null
        var slackState: BotSlackState? = null
        var composioStatus: BotComposioStatus? = null
        var composioApps: List<BotComposioApp> = emptyList()
        var composioConnections: List<BotComposioConnection> = emptyList()
        var googleSetup: BotGoogleSetupState? = null
        var loadingIntegrations: Boolean = false
        var updatingIntegration: Boolean = false
        var composioLimitNote: String? = null
        var integrationsSeq: Int = 0
        var integrationErrors: Map<String, String> = emptyMap()
        var composioKeyInfo: BotComposioKeyInfo? = null
    }

    /** Installed skills available to one bot. */
    class SkillsPage(val bot: Bot) : Page() {
        var skills: List<SkillSummary>? = null
        var loading = false
        var scannedSkillProjects: BotSkillProjectsScanResult? = null
    }

    /** Multi-bot group chat rooms on one host, from `bots.groups.list`. */
    class GroupsPage(val host: Host) : Page() {
        var groups: List<BotGroup>? = null
        var reorderingGroupId: String? = null
    }

    /** Create a new multi-bot group chat room on [host]. */
    class NewGroupPage(val host: Host) : Page() {
        val pickedIds = LinkedHashSet<String>()
        var creating = false
    }

    /** One multi-bot group chat room transcript and reply composer. */
    class GroupChatPage(val host: Host, var group: BotGroup, var threadId: String? = null) : Page() {
        var transcript: GroupTranscript? = null
        var sending = false
        var stopping = false
        var creatingThread = false
        var renamingThread = false
        var updatingRoom = false
        var confirmingDelete = false
        var deletingRoom = false
        var expandedTurnOpId: String? = null
        var expandedTurnRows: List<BotGroupTurnRow>? = null
        var loadingTurnRows: Boolean = false
    }

    /** Past coding-agent sessions from AI Vault, with full-text search. */
    class VaultPage : Page() {
        var sessions: List<VaultSession>? = null
        var query: String? = null
        var searching = false
        var results: List<VaultSession>? = null
        var searchNotice: String? = null
        var searchStatus: VaultSearchStatus? = null
        var searchStatusError: String? = null
        var resolvedTitles: Map<String, String> = emptyMap()
    }

    /** Preview of one past coding-agent session from AI Vault. */
    class VaultSessionPage(val session: VaultSession) : Page() {
        var resolvedTitle: String? = null
        var handoffPrompts: AiVaultHandoffPrompts? = null
        var loadingHandoff = false
        var handoffError: String? = null
        var preparingResume: Boolean = false
        var resumeResult: AiVaultPrepareResumeResult? = null
        var transcriptMessages: List<NativeChatTranscriptMessage> = emptyList()
        var transcriptHasMore: Boolean = false
        var transcriptBeforeOffset: Int = 0
        var loadingTranscript: Boolean = false
    }

    /** Read-only list of shared HTML & Markdown artifacts from `artifacts.mobileList`. */
    class ArtifactsPage : Page() {
        var result: ArtifactListPage? = null
        var items: List<ArtifactSummary> = emptyList()
        var nextCursor: String? = null
        var loading = false
        var loadingMore = false
        var loadSeq: Int = 0
    }

    /** Incoming webhooks attached to a bot, from `webhooks.list`. */
    class WebhooksPage(val bot: Bot) : Page() {
        var hooks: List<BotWebhook>? = null
    }

    /** One incoming webhook's status, pause toggle, and recent calls. */
    class WebhookPage(val bot: Bot, var hook: BotWebhook) : Page() {
        var calls: List<WebhookCall>? = null
        var toggling = false
        var refreshingCard: Boolean = false
        var cardProblem: String? = null
        var cardSeq: Int = 0
        var confirmingSample: Boolean = false
        var sendingSample: Boolean = false
        var sampleCallId: String? = null
    }

    /** Waiting connector access requests and paired-server asks on [bot]'s host. */
    class AccessRequestsPage(val bot: Bot) : Page() {
        var requests: List<AccessRequest>? = null
        var pairedAsks: List<PairedServerAsk>? = null
        var loading = false
    }

    /** Review and decide one paired server's request to message a bot. */
    class PairedServerAskPage(val host: Host, val botName: String, val ask: PairedServerAsk) : Page() {
        var confirmingAlways = false
        var deciding = false
        var decided: String? = null
    }

    /** Review and approve/decline one person's request to message a bot. */
    class AccessRequestPage(val host: Host, val botName: String, val request: AccessRequest) : Page() {
        var confirmingAllow = false
        var deciding = false
        var decided: String? = null
    }

    /** Jira issues browser & search via Orca's default tracker host. */
    class JiraIssuesPage : Page() {
        var filter: String = "assigned"
        var query: String? = null
        var loading = false
        var issues: List<JiraIssue>? = null
        var status: JiraStatus? = null
        var statusLoaded = false
        var quickFilters: JiraQuickFilters? = null
        var savedFilters: JiraSavedFiltersResult? = null
        var savingFilters: Boolean = false
        var loadSeq: Int = 0
        var filterSeq: Int = 0
    }

    /** One Jira issue's details and recent comments. */
    class JiraIssuePage(val key: String, val siteId: String? = null, var issue: JiraIssue? = null) : Page() {
        var comments: List<JiraComment>? = null
    }

    /** Pending GitLab to-do items for an open Git repository (`gitlab.todos`). */
    class GitLabTodosPage : Page() {
        var resolvedProject: Project? = null
        var todos: List<GitLabTodo>? = null
        var loading = false
        var bootstrapSeq = 0
        var openingTodoId: Long? = null
        var loadSeq: Int = 0
    }

    /** GitLab merge requests and issues for an open Git repository (`gitlab.listWorkItems`). */
    class GitLabWorkItemsPage(val project: Project? = null) : Page() {
        var resolvedProject: Project? = project
        var state: String = "opened"
        var query: String? = null
        var items: List<GitLabWorkItem>? = null
        var loading = false
        var requestSeq = 0
        var bootstrapSeq = 0
        var creating = false
        var createdNote: String? = null
    }

    /** One GitLab merge request or issue with comments and pipeline jobs (`gitlab.workItemDetails`). */
    class GitLabWorkItemPage(
        val project: Project,
        val itemType: String,
        val iid: Int,
        var item: GitLabWorkItem? = null,
    ) : Page() {
        var details: GitLabWorkItemDetails? = null
        var loading = false
        var loadSeq = 0
        var autoMergeEnabled = false
        var confirmingRetryJobId: Long? = null
        var retryingJobId: Long? = null
        var confirmingMrAction: String? = null
        var mrActionBusy = false
        var resolvingDiscussionId: String? = null
        var postingComment = false
        var commentNote: String? = null
        var commentProblem: String? = null
        var retryNote: String? = null
        var resolvedMrBase: WorktreeResolvedBase? = null
        var resolvingMrBase: Boolean = false
        var resolveMrBaseSeq: Int = 0
    }

    /** Picking reviewers for one GitLab merge request (`gitlab.listAssignableUsers`, `gitlab.updateMRReviewers`). */
    class GitLabMRReviewersPage(
        val project: Project,
        val iid: Int,
        var item: GitLabWorkItem? = null,
        var details: GitLabWorkItemDetails? = null,
    ) : Page() {
        var users: List<GitLabUser>? = null
        var loading = false
        var updatingUserId: Int? = null
        var loadedDetails = false
        var detailsSeq = 0
        var notice: String? = null
    }

    /** Bounded log excerpt for one GitLab pipeline job (`gitlab.jobTrace`). */
    class GitLabJobTracePage(val project: Project, val job: GitLabPipelineJob) : Page() {
        var result: GitLabJobTraceResult? = null
        var loading = false
    }

    /** Recent in-progress and completed activity for one bot, from `bots.activity`. */
    class ActivityPage(val bot: Bot) : Page()

    /** Proactive Look around schedule & focus settings for one bot, via `bots.lookAround.set`. */
    class LookAroundPage(var bot: Bot) : Page() {
        var saving = false
    }

    /** Shared bots and pending share requests from `sharedBots.phone.list`. */
    class SharedBotsPage : Page() {
        var list: SharedBotsPhoneList? = null
        var loading = false
        var loadSeq: Int = 0
        var answeringId: String? = null
        var confirming: Pair<SharedBotPhoneRequest, Boolean>? = null
        var notice: String? = null
        var shareReview: BotShareReviewResult? = null
        var sharePartFiles: List<BotSharePartFile> = emptyList()
        var loadingShareReview: Boolean = false
    }

    /** Relayed worktrees on one remote host, from `mobileRelay.hosts.worktrees`. */
    class RelayedWorktreesPage(val hostId: String, val label: String) : Page() {
        var result: RelayedWorktreesResult? = null
        var loading = false
        var loadSeq: Int = 0
        var watchReleased: Boolean = false
    }

    /** Open agent conversations from `agent.list`, optionally scoped to [worktreeId]. */
    class AgentsPage(
        val host: Host,
        val worktreeId: String? = null,
        var result: AgentListResult? = null,
        var loading: Boolean = false,
    ) : Page() {
        var loadSeq: Int = 0
    }

    /** Details and transcript for one agent conversation from `agent.show` and `agent.read`. */
    class AgentConversationPage(
        val host: Host,
        val id: String,
        val title: String,
        var show: AgentShowResult? = null,
        var transcript: AgentReadResult? = null,
        var loading: Boolean = false,
    ) : Page() {
        var loadSeq: Int = 0
    }

    /** Managed worktrees from `worktree.list`, optionally scoped to one repository. */
    class WorktreeListPage(
        val host: Host,
        val repoId: String? = null,
        val repoName: String? = null,
        var result: WorktreeListResult? = null,
        var loading: Boolean = false,
    ) : Page() {
        var loadSeq: Int = 0
    }

    /** Detailed worktree metadata, retired names, and linked GitHub/Linear info for [project]. */
    class WorktreeInfoPage(
        val project: Project,
        var detail: WorktreeDetail? = null,
        var retired: RetiredWorktreeNames? = null,
        var repoSlug: GitHubOwnerRepo? = null,
        var issueSource: GitHubOwnerRepo? = null,
        var linkedWorkItem: GitHubWorkItemBrief? = null,
        var linkedLinear: LinearCurrentIssueLink? = null,
        var loading: Boolean = false,
    ) : Page() {
        var loadSeq: Int = 0
        var baseRefDefault: RepoBaseRefDefault? = null
        var sparsePresets: List<RepoSparsePreset>? = null
        var repoHooks: RepoHooksInfo? = null
        var loadingRepoHooks: Boolean = false
        var confirmRevokeHookTrust: Boolean = false
        var revokingHookTrust: Boolean = false
        var savingSparsePreset: Boolean = false
        var updatingRepoPrefs: Boolean = false
        var forkSyncMode: String? = null
        var issueSourcePreference: String? = null
    }

    /** Linear custom views browser from `linear.listCustomViews`. */
    class LinearViewsPage(
        val host: Host,
        val workspaceId: String? = null,
        var model: String = "issue",
        var result: LinearCustomViewsResult? = null,
        var loading: Boolean = false,
    ) : Page() {
        var loadSeq: Int = 0
    }

    /** Details and issues or projects belonging to one Linear custom [view]. */
    class LinearCustomViewPage(
        val host: Host,
        val view: LinearCustomViewSummary,
        var detail: LinearCustomViewSummary? = null,
        var issues: List<LinearIssue>? = null,
        var projects: List<LinearProjectSummary>? = null,
        var hasMore: Boolean = false,
        var loading: Boolean = false,
        val fallbackWorkspaceId: String? = null,
    ) : Page() {
        var loadSeq: Int = 0
    }

    /** Cross-repo preview of one GitHub issue or pull request from `github.workItemByOwnerRepo`. */
    class GitHubWorkItemPreviewPage(
        val host: Host,
        val repoId: String,
        val owner: String,
        val ownerRepo: String,
        val number: Int,
        val type: String,
        val hostName: String? = null,
        var item: GitHubWorkItemBrief? = null,
        var loading: Boolean = false,
    ) : Page() {
        var loadSeq: Int = 0
    }

    /** Open session tabs for one workspace, from `sessionTabs.list`. */
    class SessionTabsPage(val project: Project) : Page() {
        var tabs: List<SessionTabSummary>? = null
        var loading = false
        var activatingTabId: String? = null
        var reopeningClosed: Boolean = false
        var movingTabId: String? = null
        var snapshot: SessionTabSnapshot? = null
        var shellChoices: List<String> = emptyList()
        var creatingTerminal: Boolean = false
        var confirmCloseTabId: String? = null
        var closingTabId: String? = null
        var tabsStreamId: String? = null
    }

    /** Read-only viewer for one open markdown tab, from `markdown.readTab`. */
    class MarkdownTabPage(val project: Project, val tabId: String, val title: String) : Page() {
        var doc: MarkdownTabDocument? = null
        var loading = false
        var loadingImageUrl: String? = null
        var saving: Boolean = false
        var saveError: String? = null
    }

    /** Patch and viewed toggle for one changed file inside a pull request. */
    class PrFileDiffPage(
        val host: Host,
        val repoId: String,
        val prNumber: Int,
        val file: PrChangedFile,
        val headSha: String,
        val baseSha: String,
        val pullRequestId: String? = null,
        val prRepo: GitHubOwnerRepo? = null,
        var contents: PrFileContentsResult? = null,
        var viewed: Boolean = file.viewed,
        var togglingViewed: Boolean = false,
        var loading: Boolean = false,
        var loadSeq: Int = 0,
    ) : Page() {
        var commentingLine: Boolean = false
        var commentNote: String? = null
    }

    /** GitHub Projects v2 list browser. */
    class GitHubProjectsPage(
        var result: GitHubProjectsResult? = null,
        var loading: Boolean = false,
        var loadSeq: Int = 0,
    ) : Page() {
        var resolvingRef: Boolean = false
    }

    /** Views, table items, and item details for one GitHub Project. */
    class GitHubProjectPage(
        val project: GitHubProjectSummary,
        var views: List<GitHubProjectViewSummary>? = null,
        var selectedViewId: String? = null,
        var table: GitHubProjectTableResult? = null,
        var detailItem: GitHubProjectWorkItemDetail? = null,
        var detailTitle: String? = null,
        var loadingDetail: Boolean = false,
        var loading: Boolean = false,
        var loadSeq: Int = 0,
    ) : Page() {
        var detailSeq: Int = 0
        var selectedItemRow: GitHubProjectItemRow? = null
        var slugLabels: List<String>? = null
        var slugAssignees: List<GitHubAssignableUser>? = null
        var pickingFieldId: String? = null
        var pickingLabels: Boolean = false
        var pickingAssignees: Boolean = false
        var mutatingItem: Boolean = false
        var mutationNote: String? = null
        var initialViewNumber: Int? = null
        var slugIssueTypes: List<GitHubIssueTypeOption>? = null
        var pickingIssueType: Boolean = false
    }

    /** MCP server list, stale session summary, and server details for one [host]. */
    class McpServersPage(
        val host: Host,
        var list: McpServersListResult? = null,
        var stale: McpStaleSessionsSummary? = null,
        var selectedId: String? = null,
        var details: McpServerDetails? = null,
        var loadingDetails: Boolean = false,
        var loading: Boolean = false,
        var loadSeq: Int = 0,
    ) : Page() {
        var detailSeq: Int = 0
        var problems: Map<String, McpServerProblemEntry> = emptyMap()
        var checkingProblems: Boolean = false
        var problemRequestId: String? = null
        var discovered: List<McpDiscoveredServerRow>? = null
        var confirmingRestartStale: Boolean = false
        var restartingStale: Boolean = false
        var restartNote: String? = null
        var updatingServerId: String? = null
        var pastePreview: List<McpPastePreviewServer> = emptyList()
        var previewingPaste: Boolean = false
        var copyingMcpKey: String? = null
    }

    /** Embedded Orca browser tab inspection and navigation controls for one [host]. */
    class BrowserPage(
        val host: Host,
        val worktreeId: String? = null,
        initialPageId: String? = null,
        initialUrl: String? = null,
        initialTitle: String? = null,
    ) : Page() {
        var browserPageId: String? = initialPageId
        var currentUrl: String? = initialUrl
        var currentTitle: String? = initialTitle
        var profileId: String? = null
        var profiles: List<BrowserProfileRow> = emptyList()
        var viewportLabel: String? = null
        var lastNotice: String? = null
        var busy: Boolean = false
        var loadSeq: Int = 0
    }

    /** Ready answers and the keyboard, for when speaking won't do. [onWords] gets what was chosen. */
    class Write(
        val onWords: (String) -> Unit,
        val presets: List<String> = emptyList(),
        val initial: String = "",
        val showPresets: Boolean = true,
        val trim: Boolean = true,
        val allowEmpty: Boolean = false,
        val onTextChanged: ((String) -> Unit)? = null,
        val hintText: String? = null,
        val codeMode: Boolean = false,
        var errorNote: String? = null,
        var rejectSubmit: Boolean = false,
    ) : Page() {
        var submitted = false
    }

    /**
     * One chat. [sessionId] is null for the bot's Home chat, which is the bot's own page, and for a
     * [fresh] one until its first message has started it.
     */
    class ChatPage(
        var bot: Bot,
        var title: String,
        var sessionId: String?,
        val fresh: Boolean = false,
        /** A message already sent (for instance by a launch) to follow for its reply. */
        var trackMessage: String? = null,
        val paneKey: String? = null,
        val sortAt: Long = 0L,
    ) : Page() {
        val isHome: Boolean get() = sessionId == null && !fresh
        val answers = Answers()
        var chat: BotChat? = null
        var spoken: String? = null

        /** Opened to hear it: say what the bot asks, or said last. */
        var tell = false

        /** The prompt just answered, hidden until Orca confirms it. */
        var answered: Prompt? = null

        /** Picking a model or effort level for the next turn of this chat. */
        var pickingOptions = false
        var savingOption = false
        var confirmingCommand: String? = null
        var commandNote: String? = null
        var confirmingRewindItemId: String? = null
        var confirmingRewindEpoch: String? = null
        var confirmingRewindSeq: Long? = null
        var confirmingRewindText: String? = null
        var rewindCheckpointLoading = false
        var rewindCheckpointResult: dev.orcawatch.orca.RewindCheckpointResult? = null
        var rewindCheckpointError: String? = null
        var pendingRewindNote: String? = null

        fun clearRewindConfirm() {
            chat?.cancelRewindCheckpointCall()
            confirmingRewindItemId = null
            confirmingRewindEpoch = null
            confirmingRewindSeq = null
            confirmingRewindText = null
            rewindCheckpointLoading = false
            rewindCheckpointResult = null
            rewindCheckpointError = null
        }
        var lastSeenSessionId: String? = null
        var showingWorkers = false
        var openingWorkerId: String? = null
        var showingMcp = false
        var expandedMcpServer: String? = null
        var showingCommands = false
        var showingQueue = false
        var queueNotice: String? = null
        var editingQueueMessageId: String? = null
        var editingQueueExpectedFingerprint: String? = null
        var editingQueueEditId: String? = null
        var editingQueueDraft: String? = null
        var editingQueueHasImages = false
        var savingQueueEdit = false
        var editHoldOpenedWrite = false

        fun clearQueueEdit() {
            editingQueueMessageId = null
            editingQueueExpectedFingerprint = null
            editingQueueEditId = null
            editingQueueDraft = null
            editingQueueHasImages = false
            savingQueueEdit = false
            editHoldOpenedWrite = false
        }
        var workerAutoClose: WorkerAutoCloseState? = null
        var loadingKeepOpen = false
        var updatingKeepOpen = false
        var showingGoal = false
        var goalDraft: String? = null
        var confirmingClearGoal = false
        var renamingChat = false
        val expandedItems = object : LinkedHashMap<String, String>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 16
        }
        var loadingItemId: String? = null
        var statusActionKey: String? = null
        var slackMirrorOn: Boolean? = null
        var togglingSlackMirror: Boolean = false
        var actingSlackPostId: String? = null
        var slackMirrorBlocked: String? = null
        var failedSlackPosts: List<String> = emptyList()
        var visualPreview: AgentSessionVisualResult? = null
        var loadingVisual: Boolean = false
        var visualFileName: String? = null
        var requestOutcomes: MutableMap<String, BotRequestOutcomeResult> =
            object : LinkedHashMap<String, BotRequestOutcomeResult>(64, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BotRequestOutcomeResult>?): Boolean =
                    size > 64
            }
        var checkingRequestId: String? = null
        var sendingRunId: String? = null
        var answeringOffer: Boolean = false
        var stagedTargetAgent: String? = null
        var settingTargetAgent: Boolean = false
        var loadingVisualImageSrc: String? = null
        var loadingAttachmentPath: String? = null
        var extraAttachmentText: String? = null
        var attachmentOffset: Int = 0
        var attachmentSnapshot: String? = null
        var attachmentEof: Boolean = false
        var reopeningWorkerPaneKey: String? = null
        var verifiedPaths: Map<String, Boolean> = emptyMap()
        var loadingChatImagePath: String? = null
        var activeAttachmentPath: String? = null
        var attachmentBytes: ByteArray = ByteArray(0)
        var confirmCloseSession: Boolean = false
        var closingSession: Boolean = false
        var attachingSession: Boolean = false

        /** How many newest messages are currently shown before offering "Show older". */
        var shownLines = 6
    }
}

/** How far a picture has come. */
sealed interface Shot {
    data object Coming : Shot
    data class Here(val bitmap: Bitmap) : Shot
    data class Lost(val why: String) : Shot
}

/** Choices made so far, by question. They belong to one question event and are dropped when it changes. */
class Answers {
    private var askedBy: Any? = UNSET
    private val chosen = HashMap<Int, Answer>()

    val given: Map<Int, Answer> get() = chosen.filterValues { !it.isEmpty }

    fun startFor(source: Any?) {
        if (source != askedBy) chosen.clear()
        askedBy = source
    }

    fun clear() = chosen.clear()

    operator fun get(index: Int): Answer = chosen[index] ?: Answer()

    /** Taps [option]: again to take it back, and in a pick-one question it replaces the last choice. */
    fun pick(index: Int, ask: Ask, option: Ask.Option) {
        val old = this[index]
        chosen[index] = when {
            option in old.picks -> old.copy(picks = old.picks - option)
            ask.multi -> old.copy(picks = ask.options.filter { it in old.picks || it == option })
            else -> Answer(listOf(option))
        }
    }

    fun say(index: Int, ask: Ask, words: String) {
        val clean = words.trim().ifEmpty { null }
        chosen[index] = if (ask.multi) this[index].copy(words = clean) else Answer(words = clean)
    }

    private companion object {
        val UNSET = Any()
    }
}
