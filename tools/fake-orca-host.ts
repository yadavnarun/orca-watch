// A stand-in Orca for OrcaInteropTest. It starts no agents and touches no Orca data, but it runs
// Orca's own encryption, request schemas and fingerprint checks.
// Usage: ORCA_SRC=<orca checkout> bun tools/fake-orca-host.ts   (prints a pairing link)
const src = process.env.ORCA_SRC
if (!src) throw new Error('Set ORCA_SRC to an Orca source checkout')
const nacl = (await import(`${src}/node_modules/tweetnacl`)).default
const { DesktopMobileE2EEV2Session } = await import(
  `${src}/src/main/runtime/rpc/mobile/e2ee/mobile-e2ee-v2-desktop-session.ts`
)
const { MOBILE_RPC_METHOD_ALLOWLIST } = await import(
  `${src}/src/main/runtime/rpc/server/runtime-rpc-mobile-method-allowlist.ts`
)
// bots.items.owner.reassign is currently desktop-only in Orca; every other RPC in fake-orca-host MUST be in MOBILE_RPC_METHOD_ALLOWLIST.
const KNOWN_DESKTOP_ONLY_METHODS = new Set(['bots.items.owner.reassign'])
const { deflateSync } = await import('node:zlib')
const { structuredAgentSessionPayloadFingerprint: fingerprint, structuredAgentSessionCreateFingerprint } = await import(
  `${src}/src/shared/agent-session/lifecycle/operations/structured-agent-session-mutation.ts`
)
const { CreateSupportParams, SendParams, RespondParams, CancelParams, SetOptionParams, SetTargetSelectionParams, OptionsParams, AttachParams, CreateParams, QueuedMessageActionParams, QueuedMessagesResumeParams, QueuedMessagesSendAllParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/structured-agent-session-core-params.ts`
)
const { QueuedMessageMoveParams, QueuedMessageUpdateParams, QueuedMessageEditHoldParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/structured-agent-session-queued-edit-params.ts`
)
const { agentSessionSendBodyFingerprint } = await import(
  `${src}/src/shared/agent-session/requests/structured-agent-session-send-mutation.ts`
)
const { ListAccountsParams, AccountsUnsubscribeParams, SelectClaudeAccountParams, SelectAccountParams, SelectCodexAccountForTargetParams, RenameAccountParams, SelectDataAccountParams } = await import(
  `${src}/src/shared/rpc-contract/accounts/accounts-params.ts`
)
const { ContinueInterruptedParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/structured-agent-session-continue-params.ts`
)
const { ModelCatalogParams, HandoffStatusParams, ConversationCommandParams, ThreadGoalParams, HoldParams, RestartResumableParams, RestartResumeParams, ItemParams, CommandsParams, RewindParams, RewindCheckpointParams, HistoryParams, AgentsParams, AvailabilityParams, RevealParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/structured-agent-session-params.ts`
)
const { ReadVisualParams, ReadVisualImageParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/agent-session-visual-params.ts`
)
const { TerminalGetAutoRestoreFitParams } = await import(
  `${src}/src/shared/rpc-contract/terminal/terminal-viewport-methods-params.ts`
)
const { TerminalSetAutoRestoreFit, TerminalSetDisplayMode, TerminalUpdateViewport } = await import(
  `${src}/src/shared/rpc-contract/terminal/terminal-viewport-schemas-params.ts`
)
const { CurrentRequestsParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/agent-session-current-requests-params.ts`
)
const { SendRecordedParams, EarlierOperationsParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/structured-agent-session-send-recorded-params.ts`
)
const { SkipAsyncQuestionsParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/skip-async-questions-params.ts`
)
const { CancelUsageLimitContinueParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/usage-limit-continue-params.ts`
)
const { AgentActivitySetReadParams, AgentActivityClearParams } = await import(
  `${src}/src/shared/rpc-contract/agent-activity/agent-activity-params.ts`
)
const { RenameParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/structured-agent-session-rename-params.ts`
)
const { AgentSessionMcpParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/structured-agent-session-mcp-params.ts`
)
const { StatusGetParams } = await import(
  `${src}/src/shared/rpc-contract/host-management/status-params.ts`
)
const { DiagnosticsMemoryParams } = await import(
  `${src}/src/shared/rpc-contract/host-management/diagnostics-memory-params.ts`
)
const { AgentCliUpdateCheckParams, AgentCliUpdateRunParams } = await import(
  `${src}/src/shared/rpc-contract/host-management/agent-cli-update-params.ts`
)
const { ClientCapabilitiesUpdate } = await import(
  `${src}/src/shared/rpc-contract/host-management/runtime-client-capabilities-params.ts`
)
const { UiSetWorkspaceNotificationMuted } = await import(
  `${src}/src/shared/rpc-contract/client-ui/client-ui-notification-mute-params.ts`
)
const {
  RepoReadWithWslWake,
  WorkItemsList: GitLabWorkItemsList,
  WorkItemDetails: GitLabWorkItemDetails,
  WorkItemByPath: GitLabWorkItemByPath,
  CreateIssue: GitLabCreateIssue,
  UpdateIssue: GitLabUpdateIssue,
  JobTrace: GitLabJobTrace,
  RetryJob: GitLabRetryJob,
  MergeMr,
  UpdateMr,
  UpdateMrState,
  UpdateMrReviewers,
  ResolveMRDiscussion,
  AddMRComment,
  AddIssueComment
} = await import(
  `${src}/src/shared/rpc-contract/source-control/gitlab-params.ts`
)
const { SshTarget, SshConnect } = await import(
  `${src}/src/shared/rpc-contract/ssh/ssh-params.ts`
)
const { UpdaterCheckParams, UpdaterInstallParams } = await import(
  `${src}/src/shared/rpc-contract/updater/updater-params.ts`
)
const { PairedServerAskListParams, PairedServerAskDecideParams, PairedServerServersParams } = await import(
  `${src}/src/shared/rpc-contract/paired-server-asks-params.ts`
)
const { RespondToQuestionParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/structured-agent-session-question-params.ts`
)
const { isValidAgentSessionQuestionAnswers, agentSessionPromptQuestions } = await import(
  `${src}/src/shared/agent-session/requests/prompts/agent-session-question-answer.ts`
)
const { UnsubscribeParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/structured-agent-session-params.ts`
)
const { BotItemsOwnerList, BotItemsOwnerShow, BotItemsOwnerComment, BotItemsOwnerStatus, BotItemsOwnerSnooze, BotItemsOwnerOpened, BotItemsOwnerReassign, BotItemsOwnerMark } = await import(
  `${src}/src/shared/rpc-contract/bots-items-params.ts`
)
const { BotSessionStart, BotUpdate, BotChatReset, BotChatsSeen, BotChatSearch, BotChat, BotChatTreeRead, BotMemoryEdit, BotMemoryForget, BotMemoryUndo, BotAccessDecide, BotActivityRead, BotRoster, BotChats, BotChatsOwn, BotAgentChoices, BotSkillProjectsScan, BotRunSendAgainParams } = await import(`${src}/src/shared/rpc-contract/bots-params.ts`)
const { BotToolsList, BotToolProblems, BotToolsSetHostMcpServers, BotToolTarget } = await import(`${src}/src/shared/rpc-contract/bots-tools-params.ts`)
const { BotGroupCreate, BotGroupRead, BotGroupSend, BotGroupStop, BotGroupNewThread, BotGroupRenameThread, BotGroupUpdate, BotGroupDelete, BotGroupTurnRows, BotGroupReorder } = await import(`${src}/src/shared/bots/bot-group-command-schemas.ts`)
let extraGroups: any[] = []
let launchReplyMode: any = { kind: 'all' }
let launchRevision = 2
let launchSidebarOrder = 0
const botToolSignInStatuses: Record<string, 'pending' | 'done' | 'failed' | 'none'> = {
  'busy-bot:github': 'done',
  'busy-bot:stripe': 'none'
}
const { AiVaultListSessionsParams, AiVaultSessionTitlesParams, AiVaultPrepareSessionHandoffPromptParams, AiVaultPrepareSessionResumeParams } = await import(`${src}/src/shared/rpc-contract/ai-vault/ai-vault-params.ts`)
const { MobileRelayHostWorktreesParamsSchema } = await import(`${src}/src/shared/remote-runtime/relay/mobile-relay-hosts-contract.ts`)
const { SessionTabListRead, SessionTabsUnsubscribe, ReadMarkdownTab, SaveMarkdownTab, BotLinkActivateTab, WorktreeTabSelector, MoveTab, CloseTab, CloseLifecycleTab, CreateTerminalTab } = await import(`${src}/src/shared/rpc-contract/session-tabs/session-tabs-schemas-params.ts`)
const { SessionTabsSubscribeAllParams, SessionTabsUnsubscribeAllParams } = await import(`${src}/src/shared/rpc-contract/session-tabs/session-tabs-params.ts`)
const { SessionReadTerminalScrollbackParams } = await import(`${src}/src/shared/rpc-contract/session-tabs/session-terminal-scrollback-params.ts`)
const { NativeChatSession, NativeChatUnsubscribe } = await import(`${src}/src/shared/rpc-contract/native-chat/native-chat-params.ts`)
const { UiMutateOrcaHookTrust } = await import(`${src}/src/shared/rpc-contract/client-ui/client-ui-hook-trust-params.ts`)
const { TerminalQuickCommandsUpdate } = await import(`${src}/src/shared/rpc-contract/terminal/terminal-quick-command-params.ts`)
const { OrcaAccountSelectOrgParams, OrcaAccountUnsubscribeParams } = await import(`${src}/src/shared/rpc-contract/orca-account-params.ts`)
const { GoogleStatusParams, GoogleDefaultSetParams, GoogleBotAccessSetParams } = await import(`${src}/src/shared/rpc-contract/google-params.ts`)
const { PairingGetDirectEndpointsParamsSchema } = await import(`${src}/src/shared/remote-runtime/pairing/pairing-direct-endpoints-contract.ts`)
const { isFeatureInteractionId } = await import(`${src}/src/shared/feature-education/interactions/feature-interactions.ts`)
const { hashMarkdownContent } = await import(`${src}/src/shared/editor/markdown/mobile-markdown-document.ts`)
const { SharedBotsPhoneAnswerParams } = await import(`${src}/src/shared/bots/bot-share-phone.ts`)
const { RepoIconDataUrlsParams } = await import(`${src}/src/shared/sidebar-list/catalog/repo-icon-data-urls-contract.ts`)
const { MobileArtifactListParams } = await import(`${src}/src/shared/rpc-contract/artifacts/artifacts-params.ts`)
const { ConnectorSlackMirrorStatus, ConnectorSlackMirrorSet, ConnectorSlackMirrorPost } = await import(`${src}/src/shared/rpc-contract/connectors/connector-params.ts`)
const { LinkPreviewGetParams } = await import(`${src}/src/shared/rpc-contract/link-preview/link-preview-params.ts`)
const { AiVaultSearchRequestSchema, AiVaultSearchStatusRequestSchema } = await import(`${src}/src/shared/ai-vault/search/ai-vault-search-contract.ts`)
const { WebhooksList, WebhookCard, WebhookCalls, WebhookPause, WebhookSample } = await import(`${src}/src/shared/rpc-contract/webhooks-params.ts`)
const { JiraQuickFilterStateParam } = await import(`${src}/src/shared/rpc-contract/jira/jira-quick-filter-params.ts`)
const { JiraSavedFilterMutationParam } = await import(`${src}/src/shared/rpc-contract/jira/jira-saved-filter-params.ts`)
const { normalizeJiraQuickFilterState } = await import(`${src}/src/shared/jira/jira-quick-filters.ts`)
const { normalizeJiraSavedFilterState, mutateJiraSavedFilterState } = await import(`${src}/src/shared/jira/jira-saved-filters.ts`)
const { McpServersList, McpServerTarget, McpServerSessions, McpServerProblems, McpServerProblemsCancel, McpServerSetAgentEnabled, McpServerSetSharedProcess, McpServerSetWorkspaces, McpServerDiscover, McpServerAgentFilesAllow, McpServerPreviewPaste, McpServerImport } = await import(`${src}/src/shared/rpc-contract/mcp-servers-params.ts`)
const { SpeechSetupRead, DictationSetup } = await import(`${src}/src/shared/rpc-contract/speech/speech-params.ts`)
const { WorktreePrefetchCreateBase } = await import(`${src}/src/shared/rpc-contract/workspaces/worktree-create-params.ts`)
const { ListIssues: JiraListIssues, SearchIssues: JiraSearchIssues, IssueKey: JiraIssueKey } = await import(`${src}/src/shared/rpc-contract/jira/jira-params.ts`)
const { AgentListParams, AgentShowParams, AgentReadParams } = await import(`${src}/src/shared/rpc-contract/agent-conversation-params.ts`)
const { LinearCurrentContext, AgentIssueContext, AgentSearchIssues } = await import(`${src}/src/shared/rpc-contract/linear/linear-agent-access-params.ts`)
const { AntigravityAccountListParams } = await import(`${src}/src/shared/rpc-contract/accounts/antigravity-accounts-params.ts`)
const { BotAvatarRead } = await import(`${src}/src/shared/rpc-contract/bot-avatar-params.ts`)
const { BotImportSources } = await import(`${src}/src/shared/rpc-contract/bots-import-params.ts`)
const { BotShareStatusParams, BotSharePartView, BotShareReviewParams } = await import(`${src}/src/shared/rpc-contract/bots-share-params.ts`)
const { BotGitHubUsers, BotGitHubDefaultBot, BotLinearMembers, BotLinearDefaultBot, BotSlackBot, BotSlackMembers } = await import(`${src}/src/shared/rpc-contract/bots-connector-setup-params.ts`)
const { ConnectorGitHubState, ConnectorGitHubUsersResponse } = await import(`${src}/src/shared/connector-bot-github-contract.ts`)
const { ConnectorLinearState, ConnectorLinearMembersResponse } = await import(`${src}/src/shared/connector-bot-linear-contract.ts`)
const { ConnectorBotSlackStateResponse, ConnectorBotSlackMembersResponse } = await import(`${src}/src/shared/connector-bot-slack-contract.ts`)
const { ComposioBot, ComposioApps, ComposioApp, ComposioEventsStatus } = await import(`${src}/src/shared/rpc-contract/bots-composio-params.ts`)
const { GoogleSetupRead } = await import(`${src}/src/shared/rpc-contract/google-setup-params.ts`)
const { GoogleSetupRunSchema } = await import(`${src}/src/shared/google/google-setup-run.ts`)
const { FileMutationOpen, FileRename, FileCopy, FileWriteIfUnchanged } = await import(`${src}/src/shared/rpc-contract/filesystem/files-mutation-params.ts`)
const { getDiskBaselineSignature } = await import(`${src}/src/shared/file-write/disk-baseline-signature.ts`)
const { Reload } = await import(`${src}/src/shared/rpc-contract/browser/browser-core-params.ts`)
const { BrowserTabCreateParams } = await import(`${src}/src/shared/rpc-contract/browser/browser-tab-create-params.ts`)
const { Viewport } = await import(`${src}/src/shared/rpc-contract/browser/browser-params.ts`)
const { Goto } = await import(`${src}/src/shared/rpc-contract/browser/browser-interaction-params.ts`)
const { normalizeBrowserNavigationUrl } = await import(`${src}/src/shared/browser/navigation/browser-url.ts`)
const { isSameBrowserUrl } = await import(`${src}/src/shared/browser/client-hosting/browser-expected-url.ts`)
const { BrowserTarget, ExpectUrlBrowserTarget, OptionalBoolean, OptionalString, requiredString } = await import(`${src}/src/shared/rpc-contract/rpc-param-primitives.ts`)
const { TerminalWait } = await import(`${src}/src/shared/rpc-contract/terminal/terminal-unary-params.ts`)
const { TerminalArtifactFile, TerminalArtifactFileChunk } = await import(`${src}/src/shared/rpc-contract/filesystem/files-terminal-artifact-params.ts`)
const { FolderWorkspaceCreate } = await import(`${src}/src/shared/rpc-contract/workspaces/folder-workspace-params.ts`)
const { BotOfferAnswerParams } = await import(`${src}/src/shared/bots/bot-offer-answers.ts`)
const { OpenFileTab } = await import(`${src}/src/shared/rpc-contract/session-tabs/session-tab-open-file-params.ts`)
const fakeJiraIssues = [
  {
    id: 'jira-204',
    key: 'OPS-204',
    siteId: 'site-acme',
    siteName: 'Acme Jira',
    title: 'Investigate checkout latency spike',
    description: 'P95 checkout duration jumped from 180ms to 620ms after the region failover test.',
    url: 'https://acme.atlassian.net/browse/OPS-204',
    project: { id: 'p-ops', key: 'OPS', name: 'Operations' },
    issueType: { id: 'it-bug', name: 'Bug' },
    status: { id: 'st-prog', name: 'In Progress', categoryKey: 'indeterminate', categoryName: 'In Progress' },
    labels: ['checkout', 'perf'],
    assignee: { accountId: 'u-me', displayName: 'Arun' },
    priority: { id: 'pr-high', name: 'High' },
    sprint: 'Sprint 42',
    updatedAt: new Date(Date.now() - 600_000).toISOString(),
    createdAt: new Date(Date.now() - 86_400_000).toISOString()
  },
  {
    id: 'jira-209',
    key: 'OPS-209',
    siteId: 'site-acme',
    siteName: 'Acme Jira',
    title: 'Rotate staging webhook signing key',
    description: 'Quarterly secret rotation for staging billing webhooks.',
    url: 'https://acme.atlassian.net/browse/OPS-209',
    project: { id: 'p-ops', key: 'OPS', name: 'Operations' },
    issueType: { id: 'it-task', name: 'Task' },
    status: { id: 'st-todo', name: 'To Do', categoryKey: 'new', categoryName: 'To Do' },
    labels: ['security'],
    assignee: { accountId: 'u-priya', displayName: 'Priya' },
    priority: { id: 'pr-med', name: 'Medium' },
    updatedAt: new Date(Date.now() - 3_600_000).toISOString(),
    createdAt: new Date(Date.now() - 172_800_000).toISOString()
  }
]
const fakeJiraComments: Record<string, any[]> = {
  'OPS-204': [
    { id: 'jc-1', body: 'Traced spike to cold connection pool in us-west-2.', createdAt: new Date(Date.now() - 300_000).toISOString(), user: { accountId: 'u-priya', displayName: 'Priya' } }
  ]
}
const fakeGitLabProjectRef = { host: 'gitlab.example', path: 'dev/shop' }
let fakeGitLabJob901Status: string = 'failed'
const resetGitLabJobs = () => {
  fakeGitLabJob901Status = 'failed'
}
const fakeGitLabAssignableUsers = [
  { id: 11, username: 'maya', name: 'Maya Chen', avatarUrl: '', state: 'active' },
  { id: 12, username: 'sam', name: 'Sam Patel', avatarUrl: '', state: 'active' },
  { id: 13, username: 'alex', name: 'Alex Rivera', avatarUrl: '', state: 'active' },
  { id: 14, username: 'oldbot', name: 'Old Bot', avatarUrl: '', state: 'blocked' },
  { username: 'noid', name: 'No Id User', avatarUrl: '', state: 'active' }
]
const resolveGitLabReviewers = (reviewerIds: number[]) =>
  reviewerIds
    .map((id) => fakeGitLabAssignableUsers.find((u) => u.id === id))
    .filter((u): u is NonNullable<typeof u> => Boolean(u))
const GITLAB_DRAFT_TITLE_PREFIX =
  /^(?:(?:draft|wip)\s*:\s*|(?:draft|wip)\s+-\s+|\[(?:draft|wip)\]\s*|\((?:draft|wip)\)\s*)/i
let fakeGitLabMr77State: 'opened' | 'closed' | 'merged' | 'draft' = 'opened'
let fakeGitLabMr77Title = 'Add timeout retries'
let fakeGitLabMr77ReviewerIds: number[] = [11]
let fakeGitLabMr78State: 'opened' | 'closed' | 'merged' | 'draft' = 'draft'
let fakeGitLabMr78Title = 'Draft: Stream watch diffs'
let fakeGitLabMr78ReviewerIds: number[] = []
let fakeGitLabIssue12State: 'opened' | 'closed' = 'opened'
let fakeGitLabExtraIssues: any[] = []
let fakeGitLabDisc1Resolved = false
let fakeGitLabNextCommentId = 9300
const seedGitLabMr77Comments = (): any[] => [
  { id: 9101, author: 'maya', authorAvatarUrl: '', body: 'Should we cap the backoff at 5 seconds?', createdAt: new Date(STARTED - 240_000).toISOString(), url: 'https://gitlab.example/dev/shop/-/merge_requests/77#note_9101', threadId: 'disc-1', path: 'retry.go', line: 42, isResolved: fakeGitLabDisc1Resolved },
  { id: 9102, author: 'sam', authorAvatarUrl: '', body: 'Good catch — updated the cap and awaiting unit-tests.', createdAt: new Date(STARTED - 120_000).toISOString(), url: 'https://gitlab.example/dev/shop/-/merge_requests/77#note_9102' }
]
let fakeGitLabMr77Comments: any[] | null = null
const getGitLabMr77Comments = () => (fakeGitLabMr77Comments ??= seedGitLabMr77Comments())
const resetGitLabIssues = () => {
  fakeGitLabIssue12State = 'opened'
  fakeGitLabExtraIssues = []
}
const resetGitLabMr = () => {
  fakeGitLabMr77State = 'opened'
  fakeGitLabMr77Title = 'Add timeout retries'
  fakeGitLabMr77ReviewerIds = [11]
  fakeGitLabMr78State = 'draft'
  fakeGitLabMr78Title = 'Draft: Stream watch diffs'
  fakeGitLabMr78ReviewerIds = []
  fakeGitLabDisc1Resolved = false
  fakeGitLabNextCommentId = 9300
  fakeGitLabMr77Comments = null
  resetGitLabIssues()
}
const seedSshTargetStates = (): Record<string, any> => ({
  'ssh-prod': {
    targetId: 'ssh-prod',
    status: 'connected',
    error: null,
    reconnectAttempt: 0,
    remotePlatform: 'linux',
    supportsFolderDownload: true
  },
  'ssh-lab': {
    targetId: 'ssh-lab',
    status: 'disconnected',
    error: null,
    reconnectAttempt: 0,
    remotePlatform: 'linux'
  },
  'ssh-auth': {
    targetId: 'ssh-auth',
    status: 'auth-failed',
    error: 'SSH authentication failed',
    reconnectAttempt: 1,
    remotePlatform: 'linux'
  }
})
let sshTargetStates: Record<string, any> = seedSshTargetStates()
let sshSummariesMissing = false
const sshTargetSummaryRows = () => {
  const prod = sshTargetStates['ssh-prod']
  const lab = sshTargetStates['ssh-lab']
  return [
    { id: 'ssh-prod', label: 'Build box', connected: prod.status === 'connected', connectionStatus: prod.status, remotePlatform: prod.remotePlatform, managedServer: true },
    { id: 'ssh-lab', label: 'Home lab', connected: lab.status === 'connected', connectionStatus: lab.status, remotePlatform: lab.remotePlatform }
  ]
}
const resetSsh = () => {
  sshTargetStates = seedSshTargetStates()
  sshSummariesMissing = false
}
let rewindCheckpointState: {
  canRestoreFiles: boolean
  reason?: string
  filesRollbackIncomplete?: boolean
} = { canRestoreFiles: true }
const resetRewindCheckpoint = () => {
  rewindCheckpointState = { canRestoreFiles: true }
}
let fakeUpdaterState: 'idle' | 'available' | 'downloaded' = 'downloaded'
let fakeUpdaterVersion = '0.9.5'
const updaterSnapshot = () => ({
  appVersion: '0.9.4',
  runtimeId: 'fake-runtime',
  pinnedVersionSupported: true,
  support: { installMode: 'interactive', automatic: true, reason: 'available', manualOnly: false },
  status: fakeUpdaterState === 'idle'
    ? { state: 'idle', externallyManaged: false }
    : fakeUpdaterState === 'available'
      ? { state: 'available', version: fakeUpdaterVersion, changelog: null, externallyManaged: false }
      : { state: 'downloaded', version: fakeUpdaterVersion, percent: 100, installOnQuit: false, externallyManaged: false }
})
let fakeCliUpdateResult: { ok: true } | { ok: false; output: string; command?: string } = { ok: true }
const resetCliUpdate = () => {
  fakeCliUpdateResult = { ok: true }
}
const clearedActivityByPaneKey = new Map<string, number>()
const resetActivity = () => {
  clearedActivityByPaneKey.clear()
}
const fakeGitLabChecksSummary = () => {
  const failed = fakeGitLabJob901Status === 'failed'
  return {
    state: failed ? 'failure' : 'pending',
    total: 2,
    passed: 1,
    failed: failed ? 1 : 0,
    pending: failed ? 0 : 1,
    neutral: 0
  }
}
const fakeGitLabPipelineJobs = () => [
  {
    id: 901,
    pipelineId: 500,
    name: 'unit-tests',
    stage: 'test',
    status: fakeGitLabJob901Status,
    allowFailure: false,
    webUrl: 'https://gitlab.example/dev/shop/-/jobs/901',
    duration: fakeGitLabJob901Status === 'failed' ? 42.5 : null,
    projectRef: fakeGitLabProjectRef
  },
  {
    id: 902,
    pipelineId: 500,
    name: 'build',
    stage: 'build',
    status: 'success',
    allowFailure: false,
    webUrl: 'https://gitlab.example/dev/shop/-/jobs/902',
    duration: 18.2,
    projectRef: fakeGitLabProjectRef
  }
]
const fakeGitLabMr78 = (repo: string) => ({
  id: 'mr-78',
  type: 'mr',
  number: 78,
  title: fakeGitLabMr78Title,
  state: fakeGitLabMr78State,
  url: 'https://gitlab.example/dev/shop/-/merge_requests/78',
  labels: ['watch'],
  updatedAt: new Date(STARTED - 60_000).toISOString(),
  author: 'maya',
  branchName: 'feat/watch-diffs',
  baseRefName: 'main',
  repoId: repo,
  projectRef: fakeGitLabProjectRef,
  mergeable: 'MERGEABLE',
  reviewDecision: 'REVIEW_REQUIRED',
  reviewerCount: fakeGitLabMr78ReviewerIds.length
})
const fakeGitLabWorkItems = (repo: string) => [
  {
    id: 'mr-77',
    type: 'mr',
    number: 77,
    title: fakeGitLabMr77Title,
    state: fakeGitLabMr77State,
    url: 'https://gitlab.example/dev/shop/-/merge_requests/77',
    labels: ['backend'],
    updatedAt: new Date(STARTED - 120_000).toISOString(),
    author: 'maya',
    branchName: 'feat/gitlab-mr',
    baseRefName: 'main',
    repoId: repo,
    projectRef: fakeGitLabProjectRef,
    checksSummary: fakeGitLabChecksSummary(),
    mergeable: 'MERGEABLE',
    reviewDecision: 'REVIEW_REQUIRED',
    reviewerCount: fakeGitLabMr77ReviewerIds.length
  },
  fakeGitLabMr78(repo),
  {
    id: 'issue-12',
    type: 'issue',
    number: 12,
    title: 'Fix retry backoff',
    state: fakeGitLabIssue12State,
    url: 'https://gitlab.example/dev/shop/-/issues/12',
    labels: ['bug'],
    updatedAt: new Date(STARTED - 300_000).toISOString(),
    author: 'sam',
    repoId: repo,
    projectRef: fakeGitLabProjectRef
  },
  ...fakeGitLabExtraIssues.map(({ body: _body, ...entry }) => ({ ...entry, repoId: repo }))
]
let fakeWebhooks = [
  {
    hookId: 'wh_1234567890abcdef',
    botId: 'busy-bot',
    automationId: 'auto-stripe',
    state: 'live',
    url: 'https://hooks.orca.dev/wh_1234567890abcdef',
    adapter: 'stripe',
    lastCall: { at: Date.now() - 240_000, state: 'completed', signatureValid: true },
    host: 'online',
    automationName: 'Stripe billing events',
    resultsTo: { kind: 'home' },
    filters: {},
    pendingCalls: 1,
    keyGeneration: 1,
    previousKeyExpiresAt: null
  },
  {
    hookId: 'wh_abcdef1234567890',
    botId: 'busy-bot',
    automationId: 'auto-gh',
    state: 'paused',
    url: 'https://hooks.orca.dev/wh_abcdef1234567890',
    adapter: 'github',
    lastCall: { at: Date.now() - 3_600_000, state: 'ignored', signatureValid: true },
    host: 'online',
    automationName: 'GitHub deploy hook',
    resultsTo: { kind: 'home' },
    filters: {},
    pendingCalls: 0,
    keyGeneration: 1,
    previousKeyExpiresAt: null
  }
]
const fakeWebhookSampleCallByOp = new Map<string, string>()
let fakeWebhookSampleSeq = 0
let slackMirrorOn = true
let slackMirrorBlocked: string | null = null
let slackMirrorPosts: Record<string, { state: 'posting' | 'posted' | 'failed'; at: number; error?: string }> = {
  'orca:msg-fail-1': { state: 'failed', at: Date.now() - 60_000, error: 'rate_limited' }
}
const slackMirrorPostActions = new Map<string, string>()
const PROJECT_STATUS_OPTIONS = [
  { id: 'OPT_todo', name: 'Todo', color: 'GRAY', description: '' },
  { id: 'OPT_prog', name: 'In Progress', color: 'YELLOW', description: '' },
  { id: 'OPT_done', name: 'Done', color: 'GREEN', description: '' }
]
let projectItem18FieldValues: Record<string, any> = {
  F_status: {
    kind: 'single-select',
    fieldId: 'F_status',
    optionId: 'OPT_prog',
    name: 'In Progress',
    color: 'YELLOW'
  }
}
const fakeRepoLabelColors: Record<string, string> = {
  bug: 'd73a4a',
  checkout: '0075ca',
  enhancement: 'a2eeef',
  'high-priority': 'b60205'
}
let fakeMcpServers: any[] = [
  {
    id: 'mcp-github-1',
    name: 'github',
    detail: 'https://mcp.github.example/v1',
    transport: 'http',
    remote: false,
    agentsOff: [],
    workspaces: { later: true, on: [], off: [] },
    sharedProcess: false
  },
  {
    id: 'mcp-fs-1',
    name: 'filesystem',
    detail: 'npx @modelcontextprotocol/server-filesystem',
    transport: 'command',
    remote: false,
    agentsOff: [],
    workspaces: { later: true, on: [], off: [] },
    sharedProcess: false
  }
]
const mergeMcpWorkspaces = (stored: any, base: any, next: any) => {
  const later = base.later === next.later ? stored.later : next.later
  const lookup = (w: any) => {
    const onSet = new Set<string>(w.on ?? [])
    const offSet = new Set<string>(w.off ?? [])
    return (key: string): boolean => onSet.has(key) || (Boolean(w.later) && !offSet.has(key))
  }
  const [inStored, inBase, inNext] = [lookup(stored), lookup(base), lookup(next)]
  const keys = new Set<string>([
    ...(stored.on ?? []), ...(stored.off ?? []),
    ...(base.on ?? []), ...(base.off ?? []),
    ...(next.on ?? []), ...(next.off ?? [])
  ])
  const isOn = (key: string) => (inBase(key) === inNext(key) ? inStored(key) : inNext(key))
  return later
    ? { later, on: [], off: [...keys].filter((key) => !isOn(key)) }
    : { later, on: [...keys].filter(isOn), off: [] }
}
let fakeMcpAgentFiles: Record<string, boolean> = {
  grok: false,
  cursor: true,
  droid: false,
  antigravity: true
}
let fakeMcpStaleCount = 1
let fakeMcpStaleRestartable = 1
const cancelledMcpProblemRequestIds = new Set<string>()
const INITIAL_MARKDOWN_CONTENT = '# Q4 Checkout Plan\n\n- Fix tax rounding\n- Ship watch app'
const INITIAL_MARKDOWN_VERSION = 'content:52:0123456789abcdef'
const TERMINAL_SCROLLBACK_REF = 'v1-0123456789abcdef0123456789abcdef'
let markdownTabContent = INITIAL_MARKDOWN_CONTENT
let markdownTabVersion = INITIAL_MARKDOWN_VERSION
let activeSessionTabId = 'tab-md-1'
let activeSessionLeafId: string | null = null
let sessionTabSnapshotVersion = 1
let nextTerminalTabSeq = 2
let closedSessionTabIds: string[] = ['tab-closed-1']
let sessionTabOrder: string[] = ['tab-md-1', 'tab-term-1']
const extraSessionTabs = new Map<string, any>()
const removedSessionTabIds = new Set<string>()
const terminalTitles = new Map<string, string | null>([['term_1', 'Terminal 1']])
const sentAgainRunIds = new Set<string>()
const botOfferAnswersLog: any[] = []
const stagedTargetSelectionBySession = new Map<string, any>()
const liveTextViewers = new Map<string, { shown: boolean; seq: number }>()
const FAKE_TEXT_ATTACHMENT_PATH = '/orca/agent-session-attachments/a/notes.txt'
const FAKE_TEXT_ATTACHMENT_CONTENT = 'Line 1: Checkout retry trace\nLine 2: Pool warmed in us-west-2\n'
const FAKE_TEXT_ATTACHMENT_SNAPSHOT = new Bun.CryptoHasher('sha256').update(FAKE_TEXT_ATTACHMENT_CONTENT).digest('hex')
const buildSessionTabsSnapshot = (expandedLeafId?: string | null) => {
  const byId = new Map<string, any>()
  if (!removedSessionTabIds.has('tab-md-1')) {
    byId.set('tab-md-1', {
      type: 'markdown',
      id: 'tab-md-1',
      title: 'PLAN.md',
      filePath: '/dev/shop/PLAN.md',
      relativePath: 'PLAN.md',
      language: 'markdown',
      mode: 'markdown-preview',
      isDirty: false,
      isActive: activeSessionTabId === 'tab-md-1',
      sourceFileId: 'file-plan-md',
      sourceFilePath: '/dev/shop/PLAN.md',
      sourceRelativePath: 'PLAN.md',
      documentVersion: markdownTabVersion
    })
  }
  if (!removedSessionTabIds.has('tab-term-1')) {
    byId.set('tab-term-1', {
      type: 'terminal',
      id: 'tab-term-1',
      title: terminalTitles.get('term_1') ?? 'Terminal 1',
      parentTabId: 'tab-term-1',
      leafId: 'leaf-term-1',
      ptyId: 'term_1',
      terminal: 'term_1',
      scrollbackRef: TERMINAL_SCROLLBACK_REF,
      exited: true,
      isActive: activeSessionTabId === 'tab-term-1',
      agentStatus: {
        state: 'working',
        prompt: 'Run checkout tests',
        updatedAt: STARTED,
        stateStartedAt: STARTED - 60_000,
        agentType: 'claude',
        paneKey: 'tab-term-1:leaf-term-1',
        terminalHandle: 'term_1',
        worktreeId: 'w1'
      }
    })
  }
  for (const [id, tab] of extraSessionTabs) {
    byId.set(id, { ...tab, isActive: activeSessionTabId === id })
  }
  const orderedIds = [...sessionTabOrder.filter((id) => byId.has(id)), ...[...byId.keys()].filter((id) => !sessionTabOrder.includes(id))]
  const tabs = orderedIds.map((id) => byId.get(id))
  const activeTab = byId.get(activeSessionTabId) ?? tabs[0]
  const resolvedActiveTabId = activeTab?.id ?? activeSessionTabId
  return {
    worktree: 'w1',
    publicationEpoch: 'epoch-1',
    snapshotVersion: sessionTabSnapshotVersion,
    activeGroupId: 'grp-main',
    activeTabId: resolvedActiveTabId,
    activeTabType: activeTab?.type ?? 'markdown',
    tabGroups: [{ id: 'grp-main', tabOrder: orderedIds, activeTabId: resolvedActiveTabId }],
    ...(expandedLeafId ? { expandedLeafId } : {}),
    tabs
  }
}
const DATA_ACCOUNT_OPENCODE_1 = '11111111-1111-4111-8111-111111111111'
const DATA_ACCOUNT_DEVIN_1 = '22222222-2222-4222-8222-222222222222'
const fakeDataAccounts: Record<'opencode' | 'devin', { accounts: any[]; activeAccountId: string | null }> = {
  opencode: {
    accounts: [
      { id: DATA_ACCOUNT_OPENCODE_1, label: 'Work OpenCode', integrations: ['github'], createdAt: Date.now() - 86_400_000 }
    ],
    activeAccountId: null
  },
  devin: {
    accounts: [
      { id: DATA_ACCOUNT_DEVIN_1, label: 'Personal Devin', integrations: [], createdAt: Date.now() - 86_400_000 }
    ],
    activeAccountId: DATA_ACCOUNT_DEVIN_1
  }
}
const MOBILE_AUTO_RESTORE_FIT_MIN_MS = 5_000
const MOBILE_AUTO_RESTORE_FIT_MAX_MS = 60 * 60_000
let mobileAutoRestoreFitMs: number | null = 30_000
let jiraQuickFilterStatuses: string[] = ['In Progress', 'To Do']
let jiraSavedFilterState: { filters: { id: string; name: string; jql: string }[]; activeFilterId: string | null } = {
  filters: [{ id: 'jf-open', name: 'Open checkout bugs', jql: 'project = OPS AND status != Done' }],
  activeFilterId: 'jf-open'
}
let pr42FileViewed = false
// Valid 4x4 24-bit RGB #38BDF8 PNG generated via zlib deflate + IEEE CRC32.
const BRIGHT_CYAN_PNG_DATA_URL = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGOw2PsDjojkAAAVgR7R3p125gAAAABJRU5ErkJggg=='
const fakeWebhookCalls: Record<string, any[]> = {
  wh_1234567890abcdef: [
    { kind: 'call', callId: 'whc_0000000000000001', receivedAt: Date.now() - 240_000, state: 'completed', runId: 'run-14', runNumber: 14 },
    { kind: 'call', callId: 'whc_0000000000000002', receivedAt: Date.now() - 900_000, state: 'failed', runId: 'run-13', runNumber: 13, reason: 'Invoice lookup timed out' },
    { kind: 'refused', minute: Date.now() - 1_800_000, count: 2 }
  ],
  wh_abcdef1234567890: [
    { kind: 'call', callId: 'whc_0000000000000003', receivedAt: Date.now() - 3_600_000, state: 'ignored', sample: true }
  ]
}
let fakeAccessRequests = [
  {
    requestId: 'ar-maya',
    botId: 'busy-bot',
    source: 'slack',
    workspaceId: 'T-ACME',
    workspaceName: 'Acme HQ',
    requester: { id: 'U-MAYA', name: 'Maya Patel', handle: '@maya', detail: 'maya@acme.com' },
    createdAt: Date.now() - 480_000,
    expiresAt: Date.now() + 86_400_000
  },
  {
    requestId: 'ar-sam',
    botId: 'watch-bot',
    source: 'linear',
    workspaceId: 'LW-ACME',
    workspaceName: 'Acme Eng',
    requester: { id: 'LU-SAM', name: 'Sam Chen', handle: 'samc', detail: 'sam@acme.com' },
    createdAt: Date.now() - 1_200_000,
    expiresAt: Date.now() + 86_400_000
  }
]
const fakeVaultSessions = [
  {
    id: 'vs-1',
    executionHostId: 'local',
    agent: 'claude',
    sessionId: 'coder-session-1',
    title: 'Fix tax rounding in checkout',
    cwd: '/dev/shop',
    branch: 'fix/tax-rounding',
    model: 'claude-sonnet-4-6',
    filePath: '/Users/dev/.claude/projects/shop/coder-session-1.jsonl',
    codexHome: null,
    createdAt: new Date(Date.now() - 3_600_000).toISOString(),
    updatedAt: new Date(Date.now() - 300_000).toISOString(),
    modifiedAt: new Date(Date.now() - 300_000).toISOString(),
    messageCount: 14,
    totalTokens: 12400,
    previewMessages: [
      { role: 'user', text: 'Can you fix the regional tax rounding edge case?', timestamp: new Date(Date.now() - 600_000).toISOString() },
      { role: 'assistant', text: 'Updated calcTax() to round half-even and added unit tests.', timestamp: new Date(Date.now() - 300_000).toISOString() }
    ],
    queuedMessageCount: 0,
    subagentTranscriptCount: 0,
    resumeCommand: 'claude --resume coder-session-1',
    subagent: null,
    structuredSession: { sessionId: 'coder-session-1', workspaceId: 'ws-shop' }
  },
  {
    id: 'vs-2',
    executionHostId: 'local',
    agent: 'codex',
    sessionId: 'codex-hist-2',
    title: 'Add deploy health check',
    cwd: '/dev/shop',
    branch: 'main',
    model: 'gpt-5-codex',
    filePath: '/Users/dev/.codex/sessions/codex-hist-2.jsonl',
    codexHome: null,
    createdAt: new Date(Date.now() - 7_200_000).toISOString(),
    updatedAt: new Date(Date.now() - 1_800_000).toISOString(),
    modifiedAt: new Date(Date.now() - 1_800_000).toISOString(),
    messageCount: 8,
    totalTokens: 6100,
    previewMessages: [
      { role: 'user', text: 'Add /healthz readiness endpoint', timestamp: new Date(Date.now() - 2_000_000).toISOString() },
      { role: 'assistant', text: 'Added /healthz returning DB and cache status.', timestamp: new Date(Date.now() - 1_800_000).toISOString() }
    ],
    queuedMessageCount: 0,
    subagentTranscriptCount: 0,
    resumeCommand: 'codex resume codex-hist-2',
    subagent: null
  }
]
let botHostMcpEnabled = true
let groupThreads: any[] = [
  {
    id: 'th-release',
    createdAt: Date.now() - 180_000,
    title: 'Release checklist',
    members: [
      { botId: 'watch-bot', sessionId: 'gs-t1' },
      { botId: 'busy-bot', sessionId: 'gs-t2' }
    ]
  }
]
const groupMessagesByRoom: Record<string, any[]> = {
  main: [
    {
      id: 'gm-1',
      groupId: 'grp-launch',
      sequence: 1,
      author: { kind: 'owner' },
      text: 'Are we ready for the Q4 release?',
      createdAt: Date.now() - 600_000,
      turns: [
        { operationId: 'op-g1', botId: 'watch-bot', botName: 'Watch', avatar: null, agent: 'claude', sessionId: 'gs-1', reply: 'CI checks are green except one tax rounding test.', outcome: 'completed' },
        { operationId: 'op-g2', botId: 'busy-bot', botName: 'Busy bot', avatar: null, agent: 'claude', sessionId: 'gs-2', reply: 'PR #42 has the fix ready to merge.', outcome: 'completed' }
      ]
    }
  ],
  'th-release': [
    {
      id: 'gm-t1',
      groupId: 'grp-launch',
      threadId: 'th-release',
      sequence: 1,
      author: { kind: 'owner' },
      text: 'Double-check changelog before tagging.',
      createdAt: Date.now() - 120_000,
      turns: [
        { operationId: 'op-gt1', botId: 'watch-bot', botName: 'Watch', avatar: null, agent: 'claude', sessionId: 'gs-t1', reply: 'Changelog updated with PR #42.', outcome: 'completed' }
      ]
    }
  ]
}
const groupRecord = () => {
  const mainMsgs = groupMessagesByRoom.main ?? []
  return {
    id: 'grp-launch',
    name: 'Launch squad',
    hostId: 'local',
    revision: launchRevision,
    sidebarOrder: launchSidebarOrder,
    folder: 'grp-launch',
    folderWorkspaceId: 'folder:grp-launch',
    createdAt: STARTED - DAY,
    members: [
      { botId: 'watch-bot', sessionId: 'gs-1' },
      { botId: 'busy-bot', sessionId: 'gs-2' }
    ],
    threads: groupThreads,
    replyMode: launchReplyMode,
    latest: {
      authorName: 'Busy bot',
      text: mainMsgs.at(-1)?.turns.at(-1)?.reply ?? mainMsgs.at(-1)?.text ?? '',
      at: Date.now() - 300_000
    }
  }
}
let memoryRows: any[] = [
  {
    id: 'mem-1',
    at: Date.now() - 3_600_000,
    by: { kind: 'chat', sessionId: 'question-chat', source: null },
    chat: 'Which colour?',
    change: { added: [{ line: '- Prefer blue for primary buttons', after: null }], removed: [] },
    undoable: true
  }
]
const { BotSuggestionAct, BotUpNextSeen, BotTidyUpAct, BotTidyUpUndo, BotLookAroundSet, BotRequestOutcomeParams } = await import(`${src}/src/shared/rpc-contract/bots-look-around-params.ts`)
let tidyUpState: any = {
  setting: { on: true, every: 'night', at: '03:00' },
  last: {
    at: Date.now() - 21_600_000,
    tookMs: 4200,
    chats: 3,
    rowId: 'tidy-row-1',
    learned: ['Prefer blue for primary buttons'],
    replaced: [],
    filed: [],
    moved: 0,
    merged: 1,
    undone: false
  },
  running: false,
  turnedOff: null,
  error: null
}
const { BotItemAskSchema, botItemAskText, botItemQuestionShape, botItemPickedReplies } = await import(
  `${src}/src/shared/bots/bot-item-ask.ts`
)
const { botItemQuestionView } = await import(`${src}/src/shared/bots/bot-item-question-view.ts`)
const { SubscribeParams, LiveTextShownParams } = await import(
  `${src}/src/shared/rpc-contract/structured-agent-session/structured-agent-session-subscribe-params.ts`
)

// Set BIND to this computer's Wi-Fi address to test from a watch.
const bind = process.env.BIND ?? '127.0.0.1'
// SAY: what the watch calls this address, if something stands between. WAS: an address it has moved from.
const say = process.env.SAY ?? bind
const keys = nacl.box.keyPair()
const token = Buffer.from(nacl.randomBytes(24)).toString('base64url')
const sessionId = crypto.randomUUID()
const context = { protocol: 'orca-mobile-e2ee', initiator: 'mobile', responder: 'desktop', transport: 'direct' }

function check(method: string, schema: any, params: any, session = sessionId, expectedFence = sessionFence(session)) {
  const { envelope, ...fields } = schema.parse(params)
  if (envelope.expectedRuntimeFence !== expectedFence) throw new Error('stale fence')
  if (envelope.payloadFingerprint !== fingerprint({ method, sessionId: session, fields })) {
    throw new Error(`fingerprint mismatch for ${method}`)
  }
  return { envelope, fields }
}

const SERVER = 'runtime:other'
const FRESH = crypto.randomUUID()
const { AutomationList, AutomationId, AutomationRunNow, AutomationRuns } = await import(`${src}/src/shared/rpc-contract/automations/automation-selector-params.ts`).then(async (m) => m.AutomationRunNow ? m : import(`${src}/src/shared/rpc-contract/automations/automation-params.ts`))
let waitActive = true
const { AutomationCreate, AutomationUpdate } = await import(`${src}/src/shared/rpc-contract/automations/automation-params.ts`)
const automation: any = { automation: { id: 'auto', name: 'Morning report', enabled: true, nextRunAt: Date.now() + 3_600_000 } }
let extraAutomations: any[] = []
let nextCreatedAutomationId = 1
const initialAutomationRuns = (): any[] => [
  {
    id: 'run-fail',
    automationId: 'auto',
    title: 'Morning report',
    scheduledFor: Date.now() - 3_600_000,
    dispatchedAt: Date.now() - 3_600_000,
    startedAt: Date.now() - 3_600_000,
    createdAt: Date.now() - 3_600_000,
    status: 'dispatch_failed',
    trigger: 'scheduled',
    workspaceId: null,
    sessionKind: 'terminal',
    chatSessionId: null,
    terminalSessionId: null,
    terminalPaneKey: null,
    terminalPtyId: null,
    outputSnapshot: { format: 'plain_text', content: 'Fetching metrics...\n503 Service Unavailable from upstream', capturedAt: Date.now() - 3_590_000, truncated: false },
    precheckResult: null,
    usage: null,
    error: 'Upstream metrics API timed out'
  },
  {
    id: 'run-ok',
    automationId: 'auto',
    title: 'Morning report',
    scheduledFor: Date.now() - 86_400_000,
    dispatchedAt: Date.now() - 86_400_000,
    startedAt: Date.now() - 86_400_000,
    createdAt: Date.now() - 86_400_000,
    status: 'completed',
    trigger: 'scheduled',
    workspaceId: null,
    sessionKind: 'chat',
    chatSessionId: 'question-chat',
    terminalSessionId: null,
    terminalPaneKey: null,
    terminalPtyId: null,
    outputSnapshot: { format: 'plain_text', content: 'All 14 checks green. Zero open regressions.', capturedAt: Date.now() - 86_390_000, truncated: false },
    precheckResult: null,
    usage: null,
    error: null
  }
]
let automationRuns: any[] = initialAutomationRuns()
const resetAutomations = () => {
  extraAutomations = []
  nextCreatedAutomationId = 1
  automation.automation.enabled = true
  automation.automation.nextRunAt = Date.now() + 3_600_000
  delete automation.lastRun
  automationRuns = initialAutomationRuns()
  waitActive = true
}
const DAY = 86_400_000
const initialSuggestions = () => [
  { id: 's-1', title: 'Review checkout PR #42', why: 'Tests passed 10 minutes ago and it is waiting for your review.', ask: 'Review PR #42 on shop and summarize any issues.', source: 'github', createdAt: Date.now() },
  { id: 's-2', title: 'Triage login crash report', why: 'Two users reported a blank screen after login.', ask: 'Look into the login crash report and propose a fix.', source: 'linear', createdAt: Date.now() - DAY }
]
let suggestions = initialSuggestions()
const initialPrComments = () => [
  { id: 701, author: 'alice', authorAvatarUrl: '', body: 'Please round the tax to two decimal places.', createdAt: new Date(Date.now() - 600_000).toISOString(), url: 'https://github.com/dev/shop/pull/42#r701', path: 'src/Checkout.tsx', line: 18, threadId: 'PRRT_701', isResolved: false },
  { id: 702, author: 'bob', authorAvatarUrl: '', body: 'Nit: rename variable `t` to `tax`.', createdAt: new Date(Date.now() - 300_000).toISOString(), url: 'https://github.com/dev/shop/pull/42#r702', path: 'src/Checkout.tsx', line: 9, threadId: 'PRRT_702', isResolved: true }
]
let prComments = initialPrComments()
let prState: 'open' | 'draft' | 'closed' | 'merged' = 'open'
let prTitle = 'Add checkout tax calculation'
let prBody = 'Adds regional half-up tax rounding for checkout totals.'
const fakeIssueTypes = [
  { id: 'IT_bug', name: 'Bug', color: 'RED', description: 'Unexpected problem or behavior' },
  { id: 'IT_feat', name: 'Feature', color: 'BLUE', description: 'New functionality' }
]
const fakeAssignableUsers = [
  { login: 'narun', name: 'Narun', avatarUrl: '' },
  { login: 'alice', name: 'Alice Chen', avatarUrl: '' },
  { login: 'bob', name: 'Bob Singh', avatarUrl: '' }
]
const initialPrReviewers = () => [{ login: 'alice', name: 'Alice Chen', avatarUrl: '' }]
let prReviewers = initialPrReviewers()
const stagedFiles = new Set<string>()
const seedGitConflicts = (): any[] => [
  { path: 'deleted.txt', status: 'modified', area: 'unstaged', conflictKind: 'deleted_by_them', conflictStatus: 'unresolved' },
  { path: 'gone.txt', status: 'deleted', area: 'unstaged', conflictKind: 'both_deleted', conflictStatus: 'unresolved' },
  { path: 'both.txt', status: 'modified', area: 'unstaged', conflictKind: 'both_modified', conflictStatus: 'unresolved' }
]
let fakeGitConflicts: any[] | null = null
const initialIssueComments = () => [
  { id: 801, author: 'alice', authorAvatarUrl: '', body: 'Reproduced with the SAVE15 promo code on a $19.99 cart.', createdAt: new Date(Date.now() - 480_000).toISOString(), url: 'https://github.com/dev/shop/issues/18#c801' },
  { id: 3123456789, author: 'alice', authorAvatarUrl: '', body: 'Initial project comment', bodyImageUrls: [], createdAt: '2026-12-20T10:00:00Z', url: 'https://github.com/acme/shop/issues/18#issuecomment-3123456789', isBot: false }
]
let issueComments = initialIssueComments()
const initialRepoIssues = () => [
  { id: 'issue:18', type: 'issue', number: 18, title: 'Tax rounding off by 1 cent on discounts', state: 'open', url: 'https://github.com/dev/shop/issues/18', labels: ['bug', 'checkout'], author: 'narun', assignees: [{ login: 'narun', name: 'Narun', avatarUrl: '' }], updatedAt: new Date(Date.now() - 300_000).toISOString() },
  { id: 'issue:21', type: 'issue', number: 21, title: 'Add Apple Pay button on mobile checkout', state: 'open', url: 'https://github.com/dev/shop/issues/21', labels: ['enhancement'], author: 'alice', updatedAt: new Date(Date.now() - 600_000).toISOString() }
]
let repoIssues = initialRepoIssues()
const fakeRepoPrs = () => [
  {
    id: 'pr:42',
    type: 'pr',
    number: 42,
    title: prTitle,
    state: prState,
    url: 'https://github.com/dev/shop/pull/42',
    labels: ['checkout'],
    author: 'narun',
    branchName: 'main',
    baseRefName: 'main',
    headSha: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2',
    checksStatus: 'failure',
    checksSummary: { state: 'failure', total: 3, passed: 1, failed: 1, pending: 1, neutral: 0 },
    reviewDecision: 'APPROVED',
    reviewRequests: prReviewers,
    mergeable: 'MERGEABLE',
    viewerCanMerge: true,
    mergeQueueRequired: false,
    autoMergeAllowed: true,
    autoMergeEnabled: false,
    mergeMethodSettings: { defaultMethod: 'squash', allowedMethods: { merge: true, squash: true, rebase: true } },
    updatedAt: new Date(STARTED).toISOString()
  },
  {
    id: 'pr:45',
    type: 'pr',
    number: 45,
    title: 'Refactor shipping rate table',
    state: 'draft',
    url: 'https://github.com/dev/shop/pull/45',
    labels: ['shipping'],
    author: 'alice',
    branchName: 'feat/shipping-table',
    baseRefName: 'main',
    headSha: 'b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3',
    checksStatus: 'success',
    checksSummary: { state: 'success', total: 2, passed: 2, failed: 0, pending: 0, neutral: 0 },
    reviewDecision: 'REVIEW_REQUIRED',
    mergeable: 'MERGEABLE',
    viewerCanMerge: true,
    mergeQueueRequired: false,
    autoMergeAllowed: true,
    autoMergeEnabled: false,
    mergeMethodSettings: { defaultMethod: 'squash', allowedMethods: { merge: true, squash: true, rebase: true } },
    updatedAt: new Date(STARTED - 120_000).toISOString()
  }
]
const { resolveWorktreeCatalogSnapshot } = await import(`${src}/src/main/runtime/rpc/workspace-client-views/worktree-catalog-snapshot.ts`)
const { WorktreePsParams } = await import(`${src}/src/shared/rpc-contract/workspaces/worktree-query-params.ts`)
const { ClientEventsSubscribeParams, ClientEventsUnsubscribeParams } = await import(`${src}/src/shared/rpc-contract/client-ui/client-events-params.ts`)
const { NotificationsSubscribeParams, NotificationUnsubscribeParams, NotificationGetMissedSinceParams } = await import(`${src}/src/shared/rpc-contract/notifications/notifications-params.ts`)
const { AttachmentReadParams, AttachmentTextReadParams } = await import(`${src}/src/shared/rpc-contract/structured-agent-session/agent-session-attachment-params.ts`)
const { PreflightAgentDetection, PreflightCheck, PreflightProjectAgentDetection, PreflightDetectRemoteAgents, PreflightAgentRefresh } = await import(`${src}/src/shared/rpc-contract/preflight/preflight-params.ts`)
const { AgentLaunchReplay } = await import(`${src}/src/shared/rpc-contract/agent-launch/agent-launch-params.ts`)
const { isAgentLaunchResult } = await import(`${src}/src/shared/agent-launch/contracts/agent-launch-intent.ts`)
const { z } = await import(`${src}/node_modules/zod/index.js`)
const RepoList = z.object({
  deferInlineIcons: z.literal(true).optional(),
  afterSnapshotId: z.string().min(1).max(128).nullable().optional()
}).strict()
const { WorkerApprovalsSubscribeParams, WorkerApprovalsUnsubscribeParams, WorkerApprovalsFrame } = await import(
  `${src}/src/shared/orchestration/orchestration-crew.ts`
)
const { ApprovalAnswerParams } = await import(
  `${src}/src/shared/rpc-contract/orchestration/orchestration-approval-answer-params.ts`
)
const { WorkerDockRead, WorkerDockSnapshot, WorkerDockSubscribe } = await import(
  `${src}/src/shared/orchestration/dock/worker-dock.ts`
)
const { PartyLocationParams } = await import(
  `${src}/src/shared/rpc-contract/orchestration/orchestration-params.ts`
)
const { WorktreeSelector, GitStatusParams, GitCheckIgnored, GitDiff, GitHistory, GitFilePath, GitResolveConflict, GitCommit, GitLocalBranches, GitCommitCompare, GitCommitDiff, GitBranchCompare, GitBranchDiff, GitAbortOperation, FullGitObjectId } = await import(
  `${src}/src/shared/rpc-contract/source-control/git-core-params.ts`
)
const { GitTaskFolderStatus, GitTaskFolderMemberDiff } = await import(
  `${src}/src/shared/rpc-contract/source-control/git-task-folder-params.ts`
)
const MergePr = z.object({
  repo: z.string().min(1),
  prNumber: z.number().int().positive(),
  method: z.enum(['merge', 'squash', 'rebase']).optional(),
  expectedHeadSha: FullGitObjectId.transform((sha: string) => sha.toLowerCase()).nullable().optional()
})
const SetPrAutoMerge = z.object({
  repo: z.string().min(1),
  prNumber: z.number().int().positive(),
  enabled: z.boolean(),
  method: z.enum(['merge', 'squash', 'rebase']).optional()
})
const GitWorktreeOp = z.object({ worktree: z.string().min(1) })
// Matches src/shared/rpc-contract/source-control/git-params.ts:134-168 (direct import pulls in smol-toml).
const GitPushTargetParam = z.object({
  remoteName: z.string(),
  branchName: z.string(),
  remoteUrl: z.string().optional(),
  remoteCreated: z.boolean().optional(),
  localBranchName: z.string().optional()
})
const GitUpstreamStatusParams = z.object({
  worktree: z
    .unknown()
    .transform((v: unknown) => (typeof v === 'string' ? v : ''))
    .pipe(z.string().min(1, 'Missing worktree selector')),
  afterFetch: z.boolean().optional(),
  forSync: z.boolean().optional(),
  pushTarget: GitPushTargetParam.optional(),
  divergedProbeMode: z
    .unknown()
    .transform((value: unknown) => (value === 'fast' ? 'fast' : value === 'exact' ? 'exact' : undefined))
    .optional()
})
const GitPushParams = GitWorktreeOp.extend({
  publish: z.boolean().optional(),
  forceWithLease: z.boolean().optional()
})
const GitRebaseFromBase = z.object({
  worktree: z.string().min(1),
  baseRef: z.string().min(1).refine((v: string) => !v.startsWith('-'))
})
const GitBulkStage = z.object({
  worktree: z.string().min(1),
  filePaths: z.array(z.string().min(1)),
  scope: z.enum(['all', 'tracked']).optional()
})
const GitBulkPaths = z.object({
  worktree: z.string().min(1),
  filePaths: z.array(z.string().min(1))
})
const GitCheckout = z.object({
  worktree: z.string().min(1),
  branch: z.string().min(1).refine((v: string) => !v.startsWith('-')),
  detached: z.boolean().optional()
})
// Mirrors git-params.ts (direct import pulls in smol-toml).
const GitRemoteCommitUrl = WorktreeSelector.extend({
  sha: z
    .unknown()
    .transform((v: unknown) => (typeof v === 'string' ? v : ''))
    .pipe(FullGitObjectId),
  wakeWslDistro: z.boolean().optional()
})
const GitDiscoverCommitMessageModels = WorktreeSelector.extend({
  agentId: z.string().min(1, 'Missing agent id'),
  agentCmdOverrides: z.record(z.string(), z.string()).optional()
})
const GitForkSync = WorktreeSelector.extend({
  expectedUpstream: z.object({
    owner: z.string().trim().min(1),
    repo: z.string().trim().min(1),
    host: z.string().trim().optional()
  }),
  background: z.boolean().optional()
})
const { PrForBranch, PullRequest, PullRequestChecks, PullRequestCheckDetails, PullRequestComments, RerunPullRequestChecks, PullRequestFileContents, PullRequestFileViewed, ReviewThread } = await import(
  `${src}/src/shared/rpc-contract/github/github-pull-request-params.ts`
)
const { GithubProjectListAccessibleParams, ProjectViews, ProjectViewTable, ProjectWorkItemDetailsBySlug, ProjectRef, SlugAssignableUsers, ProjectItemField, ClearProjectItemField, SlugIssueUpdate, SlugIssueComment, SlugIssueCommentEdit, SlugIssueTypeUpdate, SlugPullRequestUpdate } = await import(
  `${src}/src/shared/rpc-contract/github/github-project-params.ts`
)
const { RepoSelector, RepoWithGitHubAccountExpectation, RepoLabelsParams, RepoIdentityRead, GitHubRepoIssueSource, SlugRepo } = await import(
  `${src}/src/shared/rpc-contract/github/github-repo-target-params.ts`
)
const MarkPrReadyForReview = PullRequest
const MarkPrDraft = PullRequest
const UpdatePrTitle = PullRequest.extend({
  title: z.string().trim().min(1)
})
const PrReviewers = PullRequest.extend({
  reviewers: z.array(z.string().min(1)).min(1)
})
const UpdatePrState = PullRequest.extend({
  updates: z.object({ state: z.enum(['open', 'closed']) })
})
const PRReviewCommentReply = PullRequest.extend({
  commentId: z.number().int().positive(),
  body: z.string().trim().min(1),
  threadId: z.string().trim().min(1).optional(),
  path: z.string().trim().min(1).optional(),
  line: z.number().int().positive().optional()
})
// Mirrors github-pull-request-update-params.ts (direct import pulls in git-params.ts / smol-toml).
const UpdatePr = RepoSelector.extend({
  prNumber: z.number().int().positive(),
  updates: z.object({
    title: z.string().optional(),
    body: z.string().optional()
  }),
  prRepo: SlugRepo.nullable().optional()
})
const PRReviewComment = RepoSelector.extend({
  prNumber: z.number().int().positive(),
  prRepo: SlugRepo.nullable().optional(),
  commitId: z.string().min(1, 'Missing PR head SHA'),
  path: z.string().min(1, 'File path required'),
  line: z.number().int().positive(),
  startLine: z.number().int().positive().optional(),
  body: z.string().min(1, 'Comment body required')
})
// Mirrors repo-params.ts (direct import pulls in smol-toml).
const RepoSearchRefs = z.object({
  namespace: z.literal('remote').optional(),
  repo: z.string().min(1, 'Missing repo selector'),
  query: z
    .unknown()
    .transform((v: unknown) => (typeof v === 'string' ? v : undefined))
    .pipe(z.string({ message: 'Missing query' })),
  limit: z.number().finite().optional()
})
const { CreateIssue, UpdateIssue, IssueComment } = await import(
  `${src}/src/shared/rpc-contract/github/github-issue-params.ts`
)
const { WorkItemsList, WorkItemDetails, WorkItem, WorkItemByOwnerRepo } = await import(
  `${src}/src/shared/rpc-contract/github/github-repo-work-item-params.ts`
)
const { IssueId: LinearIssueId, IssueComment: LinearIssueComment, LinearIssueCommentsParams, TeamId: LinearTeamId, IssueUpdate: LinearIssueUpdate, SearchIssues: LinearSearchIssues, WorkspaceSelection: LinearWorkspaceSelection, SelectWorkspace: LinearSelectWorkspace, CreateIssue: LinearCreateIssue, ListProjects: LinearListProjects, ProjectId: LinearProjectId, ProjectIssues: LinearProjectIssues, ListCustomViews, CustomViewId, CustomViewContents } = await import(
  `${src}/src/shared/rpc-contract/linear/linear-params.ts`
)
const { CreateProject: LinearCreateProject } = await import(
  `${src}/src/shared/rpc-contract/linear/linear-project-create-params.ts`
)
const { ManagedServerStatus, ManagedServerUpdate } = await import(
  `${src}/src/shared/rpc-contract/host-management/managed-server-params.ts`
)
const { OrchestrationWorkerSubjectParams, OrchestrationWorkerKeepOpenParams } = await import(
  `${src}/src/shared/rpc-contract/orchestration/orchestration-worker-release-params.ts`
)
const { ListIssues: LinearListIssues, McpListIssues: LinearMcpListIssues } = await import(
  `${src}/src/shared/rpc-contract/linear/linear-issue-list-params.ts`
)
const linearWorkspaces = [
  { id: 'lw-1', displayName: 'Alex', email: 'alex@example.com', organizationId: 'org-acme', organizationName: 'Acme', organizationUrlKey: 'acme' },
  { id: 'lw-2', displayName: 'Alex', email: 'alex@ops.example.com', organizationId: 'org-ops', organizationName: 'Ops', organizationUrlKey: 'ops' }
]
let linearActiveWorkspaceId = 'lw-1'
let linearSelectedWorkspaceId = 'lw-1'
let linearExtraProjects: any[] = []
const linearStatusSnapshot = () => {
  const active = linearWorkspaces.find((w) => w.id === linearActiveWorkspaceId) ?? linearWorkspaces[0]
  return {
    connected: true,
    viewer: {
      displayName: active.displayName,
      email: active.email,
      organizationId: active.organizationId,
      organizationName: active.organizationName,
      organizationUrlKey: active.organizationUrlKey
    },
    workspaces: linearWorkspaces,
    activeWorkspaceId: active.id,
    selectedWorkspaceId: linearSelectedWorkspaceId,
    credentialProtection: 'plaintext'
  }
}
const linearTeams = [
  { id: 't-eng', workspaceId: 'lw-1', workspaceName: 'Acme', name: 'Engineering', key: 'ENG' },
  { id: 't-ops', workspaceId: 'lw-1', workspaceName: 'Acme', name: 'Operations', key: 'OPS' }
]
let linearExtraIssues: any[] = []
const linearTeamStates = [
  { id: 'st-todo', name: 'Todo', type: 'unstarted', color: '#e2e2e2', position: 0 },
  { id: 'st-progress', name: 'In Progress', type: 'started', color: '#f2c94c', position: 1 },
  { id: 'st-review', name: 'In Review', type: 'started', color: '#26b5ce', position: 2 },
  { id: 'st-done', name: 'Done', type: 'completed', color: '#5e6ad2', position: 3 },
  { id: 'st-canceled', name: 'Canceled', type: 'canceled', color: '#95a2b3', position: 4 }
]
const linearTeamLabels = [
  { id: 'lbl-bug', name: 'Bug', color: '#eb5757' },
  { id: 'lbl-ux', name: 'UX', color: '#2f80ed' }
]
const linearTeamMembers = [
  { id: 'mem-maya', displayName: 'Maya Chen', name: 'Maya Chen', email: 'maya@example.com' },
  { id: 'mem-sam', displayName: 'Sam Patel', name: 'Sam Patel', email: 'sam@example.com' }
]
let linearIssueState = linearTeamStates[1]
let linearIssueLabels: string[] = ['checkout', 'q4']
let linearIssueLabelIds: string[] = ['l-1', 'l-2']
let linearIssueAssignee: { id: string; displayName: string } | null = { id: 'u-1', displayName: 'Narun' }
let linearIssuePriority = 2
let linearIssueEstimate: number | null = null
let linearIssueTitle = 'Polish checkout flow for Q4 launch'
const initialLinearComments = () => [
  { id: 'lc-1', body: 'Double-check Safari mobile viewport padding too.', createdAt: new Date(Date.now() - 900_000).toISOString(), user: { displayName: 'Alice' } }
]
let linearComments = initialLinearComments()
const linearIssue142 = (includeWorkspaceName = false) => ({
  id: 'lin-142',
  workspaceId: 'lw-1',
  ...(includeWorkspaceName ? { workspaceName: 'Acme' } : {}),
  identifier: 'ENG-142',
  title: linearIssueTitle,
  description: 'Verify tax rounding on discounted carts and tighten error states.',
  url: 'https://linear.app/acme/issue/ENG-142',
  state: { name: linearIssueState.name, type: linearIssueState.type, color: linearIssueState.color },
  team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
  labels: linearIssueLabels,
  labelIds: linearIssueLabelIds,
  assignee: linearIssueAssignee,
  estimate: linearIssueEstimate,
  priority: linearIssuePriority,
  updatedAt: new Date(STARTED).toISOString()
})
const linearProject1Summary = () => ({
  id: 'proj-1',
  workspaceId: 'lw-1',
  workspaceName: 'Acme',
  name: 'Q4 Checkout',
  url: 'https://linear.app/acme/project/q4-checkout',
  description: 'Polish checkout flow, tax rounding, and mobile submit bar for Q4.',
  status: { id: 'ps-progress', name: 'In Progress', type: 'started', color: '#f2c94c' },
  health: 'onTrack',
  priority: 2,
  priorityLabel: 'High',
  lead: { id: 'u-1', displayName: 'Narun' },
  teams: [{ id: 't-eng', name: 'Engineering', key: 'ENG' }],
  progress: 0.65,
  issueCount: 12,
  completedIssueCount: 8,
  updatedAt: new Date(STARTED).toISOString()
})
const linearProject1Detail = () => ({
  ...linearProject1Summary(),
  milestones: [
    { id: 'ms-beta', name: 'Beta', status: 'done', progress: 1 },
    { id: 'ms-ga', name: 'GA', status: 'next', progress: 0.3 }
  ],
  resources: [],
  latestUpdate: {
    id: 'pu-1',
    body: 'Tax rounding tests green',
    health: 'onTrack',
    createdAt: new Date(STARTED - 3_600_000).toISOString(),
    updatedAt: new Date(STARTED - 3_600_000).toISOString(),
    user: { id: 'u-1', displayName: 'Narun' }
  }
})
const resetLinear = () => {
  linearIssueState = linearTeamStates[1]
  linearIssueLabels = ['checkout', 'q4']
  linearIssueLabelIds = ['l-1', 'l-2']
  linearIssueAssignee = { id: 'u-1', displayName: 'Narun' }
  linearIssuePriority = 2
  linearIssueEstimate = null
  linearIssueTitle = 'Polish checkout flow for Q4 launch'
  linearComments = initialLinearComments()
  linearExtraIssues = []
  linearActiveWorkspaceId = 'lw-1'
  linearSelectedWorkspaceId = 'lw-1'
  linearExtraProjects = []
}
let managedServerActiveVersion = '0.9.3'
let managedServerPreviousVersion = '0.9.2'
let fakeManagedDefer = false
let fakeManagedDeferCode = 'orcad_update_terminals_running'
let managedServerDeferredUpdate: any = null
const resetManagedServer = () => {
  managedServerActiveVersion = '0.9.3'
  managedServerPreviousVersion = '0.9.2'
  fakeManagedDefer = false
  fakeManagedDeferCode = 'orcad_update_terminals_running'
  managedServerDeferredUpdate = null
}
const isProdManagedServerSelector = (selector: string) =>
  selector === 'env-prod' || selector === 'Build box'
const prodManagedServerEnvironment = () => ({
  id: 'env-prod',
  name: 'Build box',
  createdAt: STARTED - DAY,
  updatedAt: Date.now(),
  lastUsedAt: Date.now(),
  runtimeId: 'runtime:env-prod',
  endpoints: [{ id: 'ws-env-prod', kind: 'websocket', label: 'SSH tunnel', endpoint: 'ws://127.0.0.1:6768' }],
  preferredEndpointId: 'ws-env-prod'
})
const workerKeepOpenMap = new Map<string, boolean>()
const workerKeepOpenKey = (params: { paneKey?: string; sessionId?: string; terminal?: string }) =>
  params.paneKey ?? params.sessionId ?? params.terminal ?? ''
const workerAutoCloseReply = (key: string) => {
  const kept = workerKeepOpenMap.get(key) ?? false
  return {
    autoClose: kept
      ? { kept: true }
      : { kept: false, closesAt: new Date(Date.now() + 2 * 60_000).toISOString() }
  }
}
const { WorktreeSet, WorktreeSleepParams, WorktreeActivate, WorktreeListParams, WorktreeShow, WorktreeDetectedListParams, WorktreeResolvePrBase, WorktreeResolveMrBase } = await import(
  `${src}/src/shared/rpc-contract/workspaces/worktree-params.ts`
)
const { FileDirRead, FilePathSearch, FileSearch, FileTreePath, FileOpenTab, FileOpenDiff, FilePathsExist, ChatImageRead, FileReadChunk, DocPreviewFileRead, ServerDirectoryBrowse, ResolveTerminalPath } = await import(`${src}/src/shared/rpc-contract/filesystem/files-params.ts`)
const { FileOpen } = await import(`${src}/src/shared/rpc-contract/filesystem/files-target-params.ts`)
const { TerminalRead, TerminalHandle, TerminalInspectProcess, TerminalListParams, TerminalRename, TerminalFocus } = await import(`${src}/src/shared/rpc-contract/terminal/terminal-handle-params.ts`)
const { HostedReviewDetectProvider, HostedReviewCreationEligibility, HostedReviewCreate, HostedReviewForBranch } = await import(`${src}/src/shared/rpc-contract/source-control/hosted-review-params.ts`)
const { ProjectList } = await import(`${src}/src/shared/rpc-contract/projects/project-runtime-params.ts`)
const { SkillsDiscoverParams } = await import(`${src}/src/shared/rpc-contract/skills/skills-params.ts`)
const GitGeneratePullRequestFields = z.object({
  worktree: z.unknown().transform((v: unknown) => (typeof v === 'string' ? v : '')).pipe(z.string().min(1)),
  base: z.string().min(1),
  title: z.string(),
  body: z.string(),
  draft: z.boolean(),
  provider: z.enum(['github', 'gitlab', 'bitbucket', 'azure-devops', 'gitea', 'unsupported']).optional(),
  useTemplate: z.boolean().optional()
})
const fakeDirs: Record<string, { name: string; isDirectory: boolean }[]> = {
  '': [
    { name: 'src', isDirectory: true },
    { name: 'README.md', isDirectory: false },
    { name: 'package.json', isDirectory: false }
  ],
  src: [
    { name: 'Checkout.tsx', isDirectory: false },
    { name: 'tax.ts', isDirectory: false }
  ]
}
const fakeFiles: Record<string, { content: string; isBinary: boolean; isImage?: boolean; mimeType?: string }> = {
  'README.md': { content: '# Shop\n\nCheckout service with regional tax rounding.', isBinary: false },
  'package.json': { content: '{\n  "name": "shop",\n  "version": "1.0.0"\n}', isBinary: false },
  'src/Checkout.tsx': { content: 'export function Checkout() {\n  return <button>Buy</button>\n}', isBinary: false },
  'src/tax.ts': { content: 'export function calcTax(cents: number) {\n  return Math.round(cents * 0.08)\n}', isBinary: false },
  'docs/preview.html': { content: '<html><body><h1>Checkout Preview</h1><p>Tax rounding ok.</p></body></html>', isBinary: false }
}
// PICTURE names a PNG to send along with a question; otherwise it is a single dot.
const picture = process.env.PICTURE ? Buffer.from(await Bun.file(process.env.PICTURE).arrayBuffer()).toString('base64')
  : 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=='
let coderTitle: string | null = null
let coderState = 'waiting'
let sentAgents = ''
// `kill -WINCH` answers what waits, as if on the computer; again and it all waits once more.
const assertNoParams = (method: string, params: unknown, allowEmptyObject = false) => {
  if (params === undefined || params === null) return
  if (allowEmptyObject && typeof params === 'object' && !Array.isArray(params) && Object.keys(params).length === 0) return
  throw new Error(`${method} expects no params`)
}
const assertAllowedParams = (method: string, params: unknown, allowedKeys: readonly string[]): Record<string, unknown> => {
  if (params === null || typeof params !== 'object' || Array.isArray(params)) {
    throw new Error(`${method} params must be a plain object`)
  }
  const proto = Object.getPrototypeOf(params)
  if (proto !== Object.prototype && proto !== null) {
    throw new Error(`${method} params must be a plain object`)
  }
  const obj = params as Record<string, unknown>
  const allowed = new Set(allowedKeys)
  for (const key of Object.keys(obj)) {
    if (!allowed.has(key)) {
      throw new Error(`${method} received unexpected param: ${key}`)
    }
  }
  return obj
}
let settled = false
const streams = new Map<string, { ws: any; send: (event: unknown) => void }>()
let clientEventSubSeq = 0
const settle = () => {
  settled = !settled
  coderState = settled ? 'done' : 'waiting'
  for (const item of items) if (item.uid === 'i-one') item.status = settled ? 'working' : 'needs_you'
  const counts = { counts: { 'busy-bot': settled ? 2 : 3 }, at: Date.now() }
  for (const sub of streams.values()) {
    // The second says nothing new, as most of Orca's do.
    for (let i = 0; i < 2; i++) sub.send({ type: 'botsChanged', botIds: ['busy-bot'], kinds: ['items'], needsYou: counts })
    sub.send({ type: 'botsChanged', botIds: ['busy-bot'], kinds: ['status'] })
  }
}
process.on('SIGWINCH', settle)
const initialPairedAsks = () => [
  {
    kind: 'server_access',
    messageId: 'mail-srv-1',
    waitingMessageIds: ['mail-srv-1', 'mail-srv-2'],
    environmentId: 'env-build-box',
    serverName: 'Build Box',
    botId: 'busy-bot',
    botName: 'Busy bot',
    botChatSessionId: null,
    rootSession: '',
    from: { label: 'Build Box', sender: null },
    subject: '',
    body: '',
    createdAt: new Date(Date.now() - 180_000).toISOString()
  }
]
let fakePairedAsks = initialPairedAsks()
const capabilities = [
  'bots.items.v1', 'mobile.desktop-relay.v1',
  'bots.item-comment-request-id.v1', 'bots.item-comment-question-id.v1',
  'agent.launch.v2', 'agent.launch.replay-required.v1',
  'orchestration.paired-worker-approvals.v1',
  'orchestration.client-agent-asks.v1',
  'orchestration.worker-keep-open.v1',
  'agent-session.account-usage.phone.v1',
  'agent-session.continue-interrupted.phone.v1',
  'agent-session.queued-messages.v2',
  'agent-session.queued-message-reorder.v1',
  'agent-session.queued-message-edit.v1',
  'agent-session.queue-batch.v1',
  'agent-session.thread-goal.phone.v1',
  'agent-session.rename.phone.v1',
  'agent-session.restart-resume.phone.v1',
  'agent-session.send-recorded.v1',
  'agent-session.status-feed.v1',
  'agent-session.skip-async-questions.v1',
  'agent-session.usage-limit-auto-continue.v1',
  'agent-session.usage-limit-auto-continue.phone-cancel.v1',
  'agent-session.usage-limit-auto-continue.phone-resume.v1',
  'agent-session.item-detail.v1',
  'agent-session.mcp.v1',
  'agent-session.rewind.phone.v1',
  'agent-session.rewind-files.v1',
  'gitlab.updateMR.readyForReview.v1',
  'updater.mobile.v1',
  'updater.remote-control.v1',
  'updater.pinned-version.v1',
  'agent-cli-update.mobile.v1',
  'managedServer.mobile.v1',
  'skills.discover-compact.v1',
  'skills.discover-workspace.v1',
  'agent-session.availability.phone.v1',
  'agent-session.model-catalog.saved-only.v1',
  'agent-session.model-catalog.relist.v1',
  'mobile.relay-host-rows-too-large.v1',
  'aiVault.session-titles.v1',
  'aiVault.antigravity-session-titles.v1',
  'bots.offer-answer.v1',
  'files.readDocPreview',
  'files.pathsExist',
  'agent-session.staged-target-selection.v1',
  'native-chat.text-attachment-read.v1',
  'agent-session.live-text-viewer.v1',
  'session.terminal-scrollback-read.v1',
  'session-tabs.close-force.v1',
  'settings.host-notification-settings.v1',
  'google.connect.v1',
  'google.botAccounts.v1',
  'files.mobile-explorer-mutations.v1',
  'mobile.project-admission.v1',
  'files.mobile-write-if-unchanged.v1',
  'browser.expect-url.v1',
  'browser.stop-hard-reload.v1',
  'browser.mobile-stop.v1'
]
const bots: Record<string, any[]> = {
  '': [
    { id: 'watch-bot', name: 'Watch', permissionMode: 'ask', paused: false, avatarColor: '#b3dbf4', avatarOutfit: 'reviewer', folderWorkspaceId: 'fw-watch' },
    { id: 'slow-bot', name: 'Slow bot', permissionMode: 'ask', paused: false },
    { id: 'busy-bot', name: 'Busy bot', agent: 'claude', firstRun: true, remoteOfferKickoff: true, permissionMode: 'full-access', paused: false, avatarColor: '#f4c4cf', avatarOutfit: 'hard-hat', folderWorkspaceId: 'fw-busy' }
  ],
  [SERVER]: [{ id: 'far-bot', name: 'Far bot', paused: true }],
  'runtime:env-prod': []
}
const botMemoryFiles: Record<string, string> = {
  'folder:fw-watch': '# Memory\n- 2026-12-28 Keep watch summaries concise.\n',
  'folder:fw-busy': '# Memory\n- 2026-12-28 Always run unit tests before opening a PR.\n- 2026-12-27 Deploy freeze on Friday afternoons · from: Slack\n'
}
const botHomeExtras: Record<string, Record<string, string>> = {
  'folder:fw-busy': {
    'SOUL.md': '# Busy bot\nYou triage PRs, track release readiness, and keep replies concise on mobile.',
    'memory/release-process.md': '# Release process\nTag vNext after green CI and confirm staging smoke tests.'
  },
  'folder:fw-watch': {
    'SOUL.md': '# Watch\nConcise wrist assistant for Orca.'
  }
}

/** Items hold real asks, so the watch reads what Orca would send. */
const makeItem = (uid: string, number: number, botId: string, title: string, status: string, ask?: any, more = {}) => {
  const events: any[] = [{ id: 'e1', kind: 'made', actor: { kind: 'bot', botId, chatId: 'c' }, data: {}, at: Date.now() - DAY }]
  if (ask) {
    const data = typeof ask === 'string' ? { text: ask } : { ...(uid === 'i-seen' && { images: [{ path: '/orca/agent-session-attachments/a/plan.png', name: 'plan.png', bytes: 70 }] }), ask: BotItemAskSchema.parse(ask), text: botItemAskText(ask) }
    events.push({ id: 'e2', kind: 'commented', actor: { kind: 'bot', botId, chatId: 'c' }, data, at: Date.now() - DAY })
  }
  return { uid, number, owner: { botId, name: null }, title, status, chat: { id: 'c', kind: 'home', title: null }, doneMeans: null,
    closeNote: null, wait: null, links: [], snoozedUntil: null, lastActivityAt: Date.now() - DAY * (number % 5), events, ...more }
}
const items = [
  makeItem('i-one', 7, 'busy-bot', 'Pick a release day', 'needs_you', {
    context: 'The build is ready and all checks pass.',
    questions: [{ prompt: 'When should it go out?', options: [{ label: 'Today', detail: 'Before 6 pm' }, { label: 'Monday' }], recommended: 1 }]
  }),
  makeItem('i-many', 8, 'busy-bot', 'Settings for the import', 'needs_you', {
    questions: [
      { prompt: '## Which **columns** in `users`?', options: [{ label: 'Name' }, { label: 'Email' }, { label: 'Phone' }], multi: true },
      { prompt: 'Delete the old rows?', options: [{ label: 'Yes' }, { label: 'No' }] }
    ]
  }),
  makeItem('i-seen', 15, 'busy-bot', 'Choose the layout', 'needs_you', { questions: [{ prompt: 'Does this layout look right?', options: [{ label: 'Yes' }, { label: 'No' }] }] }),
  makeItem('i-plain', 9, 'far-bot', 'Need the vendor name', 'needs_you', 'Which vendor should I use?'),
  makeItem('i-snoozed', 10, 'busy-bot', 'Later', 'needs_you', 'Not now', { snoozedUntil: Date.now() + DAY }),
  makeItem('i-old', 11, 'busy-bot', 'Older question', 'working', undefined, { waitingAsk: 'e0' }),
  makeItem('i-move', 14, 'busy-bot', 'Tidy the notes', 'working'),
  makeItem('i-done', 12, 'busy-bot', 'Finished thing', 'done')
]
const itemView = ({ events, ...item }: any) => {
  const asked = item.status === 'needs_you' ? events.find((event: any) => event.data.ask || event.id === 'e2') : null
  return { ...item, question: asked ? botItemQuestionView(asked.id, asked.data) : null, lastEventId: events.at(-1).id,
    othersLastEventId: events.findLast((event: any) => event.actor.kind !== 'owner').id }
}
let slow: { items: any[]; submissions: any[] } | null = null
// The latest connection to follow a chat, so a slow reply reaches a watch that reconnected.
let tellSlow: { ws: any; send: (items: any[]) => void } | null = null
let slowTimer: ReturnType<typeof setTimeout> | null = null
const clearSlowPush = () => {
  if (slowTimer) {
    clearTimeout(slowTimer)
    slowTimer = null
  }
  tellSlow = null
  slow = null
}
// `kill -USR1` cuts every connection, as losing Wi-Fi would.
const sockets = new Set<any>()
process.on('SIGUSR1', () => sockets.forEach((ws) => ws.close()))
// LATE_MS: a new question appears this long after the start, for trying the watch's alerts.
if (process.env.LATE_MS) {
  setTimeout(() => items.push(makeItem('i-late', 13, 'busy-bot', 'Something new', 'needs_you', { questions: [{ prompt: 'Shall I go ahead with the new plan?', options: [{ label: 'Yes' }, { label: 'No' }] }] })), Number(process.env.LATE_MS))
}
const STARTED = Date.now()
// LOG=1 prints what the watch wrote, for scripts that check it.
const log = (what: string) => process.env.LOG && console.log(what)
const posted = new Map<string, string>()
const mutedWorktrees = new Set<string>()
// Deterministic valid 16x16 24-bit RGB PNG (> 128 bytes) for agentSession.readVisualImage pagination checks.
const makeCrc32Table = () => {
  const table = new Uint32Array(256)
  for (let i = 0; i < 256; i++) {
    let c = i
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1)
    table[i] = c >>> 0
  }
  return table
}
const CRC32_TABLE = makeCrc32Table()
const crc32 = (buf: Uint8Array) => {
  let c = 0xffffffff
  for (const byte of buf) c = CRC32_TABLE[(c ^ byte) & 0xff] ^ (c >>> 8)
  return (c ^ 0xffffffff) >>> 0
}
const pngChunk = (type: string, data: Uint8Array) => {
  const typeBytes = Buffer.from(type, 'ascii')
  const out = Buffer.alloc(12 + data.length)
  out.writeUInt32BE(data.length, 0)
  typeBytes.copy(out, 4)
  Buffer.from(data).copy(out, 8)
  out.writeUInt32BE(crc32(out.subarray(4, 8 + data.length)), 8 + data.length)
  return out
}
const VISUAL_PNG_BYTES = (() => {
  const w = 16
  const h = 16
  const ihdr = Buffer.alloc(13)
  ihdr.writeUInt32BE(w, 0)
  ihdr.writeUInt32BE(h, 4)
  ihdr[8] = 8
  ihdr[9] = 2
  const rawRows = Buffer.alloc(h * (1 + w * 3))
  for (let y = 0; y < h; y++) {
    const rowStart = y * (1 + w * 3)
    rawRows[rowStart] = 0
    for (let x = 0; x < w; x++) {
      const p = rowStart + 1 + x * 3
      rawRows[p] = (x * 17 + y * 31) & 0xff
      rawRows[p + 1] = (x * 53 ^ y * 19) & 0xff
      rawRows[p + 2] = (x * 11 + y * 43 + 97) & 0xff
    }
  }
  const sig = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10])
  return Buffer.concat([sig, pngChunk('IHDR', ihdr), pngChunk('IDAT', deflateSync(rawRows)), pngChunk('IEND', Buffer.alloc(0))])
})()

// Inline mirrors for schemas blocked by smol-toml under Bun (client-settings-params.ts, client-ui-params.ts, repo-params.ts).
const TUI_AGENT_IDS = new Set([
  'claude', 'claude-agent-teams', 'codebuddy', 'openclaude', 'codex', 'autohand', 'opencode', 'opencode2',
  'mimo-code', 'minimax-code', 'pi', 'omp', 'qoder', 'qoder-cn', 'gemini', 'antigravity', 'aider', 'goose',
  'amp', 'kilo', 'kiro', 'crush', 'aug', 'cline', 'codebuff', 'freebuff', 'command-code', 'continue', 'cursor',
  'droid', 'kimi', 'mistral-vibe', 'qwen-code', 'rovo', 'hermes', 'openclaw', 'copilot', 'grok', 'devin', 'ante',
  'trae', 'muse', 'zcode', 'prime-agent', 'dsh', 'reasonix', 'jcode'
])
const DESKTOP_ONLY_SETTING_KEYS = new Set([
  'terminalScopeHistoryByWorktree', 'artifactSharingEnabled', 'agentSkillSharingEnabled',
  'nestedWorkerMaxDepth', 'orchestrationWorkerAutoReleaseEnabled', 'orchestrationCoordinatorApprovalsEnabled',
  'chatNaming', 'automaticAccountSwitching', 'experimentalAccountSwitching', 'pausedAccounts'
])
const HostNotificationSettingsUpdateSchema = z.object({
  enabled: z.boolean().optional(),
  agentTaskComplete: z.boolean().optional(),
  agentNeedsInput: z.boolean().optional(),
  terminalBell: z.boolean().optional()
}).strict()
const SettingsUpdate = z.object({
  machineName: z.string().trim().max(120).optional(),
  branchPrefix: z.enum(['git-username', 'custom', 'none']).optional(),
  branchPrefixCustom: z.string().optional(),
  workspaceDir: z.string().optional(),
  nestWorkspaces: z.boolean().optional(),
  refreshLocalBaseRefOnWorktreeCreate: z.boolean().optional(),
  localBaseRefSuggestionDismissed: z.boolean().optional(),
  codexShareHistoryAcrossAccounts: z.boolean().optional(),
  deleteChatHistoryWithWorkspace: z.boolean().optional(),
  deleteOrcaChatsWithWorkspace: z.boolean().optional(),
  deleteAgentTranscriptsWithWorkspace: z.boolean().optional(),
  nativeChatAutoName: z.boolean().optional(),
  antigravityChatNaming: z.boolean().optional(),
  nativeChatAutoContinueAfterUsageLimit: z.boolean().optional(),
  nativeChatIdleStopMinutes: z.number().min(0).optional(),
  nativeChatIdleCompaction: z.boolean().optional(),
  nativeChatBackgroundCompaction: z.boolean().optional(),
  nativeChatClaudeArtifactTool: z.boolean().optional(),
  nativeChatInheritShellEnvironment: z.boolean().optional(),
  nativeChatShellEnvironmentVariables: z.array(z.string()).optional(),
  agentDefaultSurface: z.enum(['chat', 'terminal']).optional(),
  terminalThemeDark: z.string().max(128).optional(),
  terminalThemeLight: z.string().max(128).optional(),
  terminalUseSeparateLightTheme: z.boolean().optional(),
  antigravityGoogleSignIn: z.enum(['auto', 'agy', 'orca']).optional(),
  antigravityServerAutoUpdateEnabled: z.boolean().optional(),
  experimentalSlackQuestionCards: z.boolean().optional(),
  giteaApiBaseUrl: z.string().nullable().optional(),
  defaultTuiAgent: z.union([z.string().refine((v) => v === 'blank' || TUI_AGENT_IDS.has(v), 'Unknown agent'), z.null()]).optional(),
  disabledTuiAgents: z.array(z.string()).optional(),
  agentDefaultArgs: z.record(z.string(), z.string()).optional(),
  agentDefaultEnv: z.record(z.string(), z.record(z.string(), z.string())).optional(),
  defaultTaskSource: z.string().min(1).optional(),
  visibleTaskProviders: z.array(z.string().min(1)).optional(),
  defaultTaskViewPreset: z.string().min(1).optional(),
  experimentalNewWorktreeCardStyle: z.boolean().optional(),
  experimentalWorktreeCardV2: z.boolean().optional(),
  worktreeCardDetailsRow: z.boolean().optional(),
  botsEnabled: z.boolean().optional(),
  agentStatusHooksEnabled: z.boolean().optional(),
  claudeSubagentNavigationEnabled: z.boolean().optional(),
  defaultRepoSelection: z.array(z.string()).nullable().optional(),
  defaultLinearTeamSelection: z.array(z.string()).nullable().optional(),
  compactWorktreeCards: z.boolean().optional(),
  minimaxGroupId: z.string().optional(),
  minimaxUsageModels: z.string().optional(),
  minimaxEndpoint: z.enum(['overseas', 'cn']).optional(),
  zcodePlanSite: z.enum(['zai', 'bigmodel']).optional(),
  nativeChatResumeWorkOnRestart: z.boolean().optional(),
  nativeChatPermissionMode: z.enum(['own', 'ask', 'accept-edits', 'auto', 'full-access']).optional(),
  botFollowUps: z.enum(['queue', 'steer']).optional(),
  nativeChatQueueFollowUps: z.boolean().optional(),
  nativeChatCiResultLines: z.boolean().optional(),
  hostNotifications: HostNotificationSettingsUpdateSchema.optional(),
  prAutoRefresh: z.string().min(1).optional()
}).strict().default({})
const NativeChatSessionOptionPickSchema = z.union([
  z.object({
    modelId: z.string().trim().min(1).max(512),
    adoptModelAsLaunchDefault: z.boolean().optional(),
    optionId: z.enum(['model', 'effort', 'serviceTier']),
    value: z.string().trim().min(1).max(512)
  }).strict(),
  z.object({
    modelId: z.string().trim().min(1).max(512),
    adoptModelAsLaunchDefault: z.boolean().optional(),
    optionId: z.enum(['fastMode', 'thinking']),
    value: z.boolean()
  }).strict()
])
const NativeChatSessionOptionsMutation = z.discriminatedUnion('type', [
  z.object({
    type: z.literal('apply-picks'),
    agent: z.string().refine((v) => TUI_AGENT_IDS.has(v), { message: 'Unknown agent' }),
    picks: z.array(NativeChatSessionOptionPickSchema).min(1).max(8),
    sessionId: z.string().trim().min(1).max(512).optional()
  }).strict(),
  z.object({
    type: z.literal('clear-model-if-missing'),
    agent: z.string().refine((v) => TUI_AGENT_IDS.has(v), { message: 'Unknown agent' }),
    availableModelIds: z.array(z.string().trim().min(1).max(512)).min(1).max(256)
  }).strict()
])
const UiUpdate = z.object({
  lastActiveRepoId: z.string().nullable().optional(),
  lastActiveWorktreeId: z.string().nullable().optional(),
  activeView: z.enum(['terminal', 'settings', 'tasks', 'activity', 'automations', 'space', 'skills', 'plugins', 'botTemplates', 'artifacts', 'mobile']).optional(),
  sidebarWidth: z.number().finite().optional(),
  sidebarOpen: z.boolean().optional(),
  rightSidebarOpen: z.boolean().optional(),
  rightSidebarExplorerView: z.enum(['files', 'search']).optional(),
  rightSidebarWidth: z.number().finite().optional(),
  groupBy: z.enum(['none', 'workspace-status', 'repo', 'pr-status']).optional(),
  showWorkspaceLineage: z.boolean().optional(),
  sortBy: z.enum(['name', 'smart', 'recent', 'repo', 'manual']).optional(),
  projectOrderBy: z.enum(['manual', 'recent']).optional(),
  showActiveOnly: z.boolean().optional(),
  hideSleepingWorkspaces: z.boolean().optional(),
  showSleepingWorkspaces: z.boolean().optional(),
  showInactiveWorkspaces: z.boolean().optional(),
  workspaceHostScope: z.string().optional(),
  visibleWorkspaceHostIds: z.array(z.string()).nullable().optional(),
  agentsVisibleHostIds: z.array(z.string()).nullable().optional(),
  agentsFilterRepoIds: z.array(z.string()).optional(),
  agentsHideWorkspacesFromOtherDevices: z.boolean().optional(),
  agentsHideAutomationGeneratedWorkspaces: z.boolean().optional(),
  agentsHideCliCreatedWorkspaces: z.boolean().optional(),
  hideBotCreatedWorkspaces: z.boolean().optional(),
  botsVisibleHostIds: z.array(z.string()).nullable().optional(),
  agentsShowChildAgents: z.boolean().optional(),
  agentsCompactMode: z.boolean().optional(),
  agentsShowSearch: z.boolean().optional(),
  agentsReadFilter: z.enum(['all', 'unread']).optional(),
  agentsGroupBy: z.enum(['none', 'status', 'project', 'worktree', 'agent']).optional(),
  activityInboxStatusFilter: z.enum(['all', 'attention', 'done', 'failed']).optional(),
  hideDefaultBranchWorkspace: z.boolean().optional(),
  hideAutomationGeneratedWorkspaces: z.boolean().optional(),
  hideCliCreatedWorkspaces: z.boolean().optional(),
  hideDetachedHeadWorkspaces: z.boolean().optional(),
  hideWorkspacesFromOtherDevices: z.boolean().optional(),
  hidePoppedOutWorkspaces: z.boolean().optional(),
  alwaysShowDefaultBranchWorkspace: z.boolean().optional(),
  filterRepoIds: z.array(z.string()).optional(),
  showAgentModels: z.boolean().optional(),
  agentActivityDisplayMode: z.enum(['compact', 'full']).optional(),
  sidebarProjectsFirst: z.boolean().optional(),
  uiZoomLevel: z.number().finite().optional(),
  editorFontZoomLevel: z.number().finite().optional(),
  nativeChatFontSize: z.number().finite().optional(),
  notificationsMutedByWorktree: z.record(z.string(), z.boolean()).optional(),
  collapsedGroups: z.array(z.string()).optional(),
  setupScriptPromptDismissedRepoIds: z.array(z.string()).optional()
}).strict().default({})
const FeatureInteractionIdParam = z.custom<string>(isFeatureInteractionId, { message: 'Unknown feature interaction id' })
const RepoHooksRead = z.object({
  repo: z.string().min(1, 'Missing repo selector'),
  repoHostId: z.string().min(1).optional(),
  createSource: z.union([
    z.object({ kind: z.literal('base'), baseBranch: z.string().optional() }),
    z.object({ kind: z.literal('branch'), ref: z.string().min(1), baseBranch: z.string().optional() })
  ]).optional()
})
// Inline mirrors for the 2 smol-toml blockers (repo-params.ts / repo-update-params.ts via workspace-hook-settings-schema).
const RepoSparsePresetSave = RepoSelector.extend({
  id: z.string().optional(),
  name: z.string().min(1, 'Missing preset name'),
  directories: z.array(z.string())
})
const RepoUpdate = RepoSelector.extend({
  updates: z.object({
    displayName: z.string().optional(),
    badgeColor: z.string().trim().regex(/^#?([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$/).optional(),
    repoIcon: z.unknown().optional(),
    upstream: z.object({ owner: z.string().min(1), repo: z.string().min(1) }).nullable().optional(),
    hookSettings: z.unknown().optional(),
    setupAgentStartupPolicy: z.enum(['start-immediately', 'wait-for-setup']).optional(),
    editorFormatter: z.unknown().optional(),
    worktreeBaseRef: z.string().optional(),
    worktreeBasePath: z.string().optional(),
    kind: z.enum(['git', 'folder']).optional(),
    symlinkPaths: z.array(z.string()).optional(),
    dictationTerms: z.unknown().optional(),
    issueSourcePreference: z.enum(['auto', 'upstream', 'origin']).optional(),
    defaultJiraProject: z.unknown().optional(),
    ghAccount: z.unknown().optional(),
    forkSyncMode: z.enum(['ask', 'safe-auto', 'off']).optional(),
    agentWorkspaceTrust: z.enum(['pre-trust', 'agent-asks']).optional(),
    externalWorktreeVisibility: z.enum(['hide', 'show']).nullable().optional(),
    externalWorktreeVisibilityPromptDismissedAt: z.number().finite().optional(),
    externalWorktreeInboxBaselinePaths: z.array(z.string()).optional(),
    importedExternalWorktreePaths: z.array(z.string()).optional(),
    importedExternalWorktreePathsBase: z.array(z.string()).optional(),
    forgottenWorktreePathsRestore: z.array(z.string()).optional(),
    agentWorktreeVisibility: z.enum(['hide', 'show']).nullable().optional(),
    customWorktreeVisibilitySources: z.unknown().optional(),
    worktreeVisibilitySourcePreferences: z.unknown().optional(),
    externalWorktreeDiscoverySuppressedAt: z.number().finite().nullable().optional(),
    hiddenAt: z.number().finite().nullable().optional(),
    projectGroupId: z.string().nullable().optional(),
    browserProfileId: z.string().nullable().optional(),
    projectGroupOrder: z.number().finite().nullable().optional(),
    sourceControlAi: z.unknown().optional(),
    workspaceCleanupPolicy: z.unknown().optional()
  })
})
const TERMINAL_ARTIFACT_CONTENT = 'Artifact output line 1\nArtifact output line 2'
const COMPOSIO_APPS_FIXTURE = [
  { slug: 'notion', name: 'Notion', description: 'Docs & wiki', logo: '', signIn: 'composio' as const }
]
let fakeGitHubDefaultBotId: string | null = 'busy-bot'
let fakeLinearWorkspaceDefaults: Record<string, string | null> = { 'ws-1': 'busy-bot' }
const initialReposState = (): Record<string, any> => ({
  'r-shop': { id: 'r-shop', displayName: 'shop', path: '/Users/dev/shop', kind: 'git', addedAt: STARTED },
  'r-notes': { id: 'r-notes', displayName: 'notes', path: '/Users/dev/notes', kind: 'folder', addedAt: STARTED }
})
let fakeReposState: Record<string, any> = initialReposState()
const fakeSparsePresets = new Map<string, any>()
const initialRound100Fs = (): Map<string, 'file' | 'dir'> =>
  new Map<string, 'file' | 'dir'>([
    ['README.md', 'file'],
    ['package.json', 'file'],
    ['src', 'dir'],
    ['src/Checkout.tsx', 'file'],
    ['src/tax.ts', 'file'],
    ['docs', 'dir'],
    ['docs/preview.html', 'file']
  ])
let fakeRound100Fs: Map<string, 'file' | 'dir'> = initialRound100Fs()
let fakeTerminalDisplayMode: 'auto' | 'desktop' = 'auto'
const normalizeFsRelPath = (p: string): string => p.replace(/^\/+|\/+$/g, '')
// Inline mirrors of repo-params.ts (avoids transitive smol-toml import).
const RepoPath = z.object({
  path: requiredString('Missing repo path'),
  kind: z.enum(['git', 'folder']).optional(),
  displayName: OptionalString,
  allowWindowsDrive: OptionalBoolean
})
const RepoCreate = z.object({
  parentPath: requiredString('Missing parent path'),
  name: requiredString('Missing repo name'),
  kind: z.enum(['git', 'folder']).optional()
})
const RepoClone = z.object({
  url: requiredString('Missing clone URL'),
  destination: requiredString('Missing clone destination'),
  folderName: z.string().optional()
})
type FakeBrowserTab = {
  browserPageId: string
  history: string[]
  historyIndex: number
  title: string
}
const hasParentPathSegment = (p: string): boolean => /(?:^|[\\/])\.\.(?:$|[\\/])/.test(p)
const isAbsoluteCloneDestination = (p: string): boolean => p.startsWith('/') || /^[A-Za-z]:[\\/]/.test(p)
const isRejectedBrowserScheme = (raw: string): boolean =>
  /^(?:file|javascript|data|blob|ftp|chrome|orca):/i.test(raw.trim())
const resolveSafeBrowserUrl = (raw: string, allowAboutBlank = false): string | null => {
  const trimmed = raw.trim()
  if (trimmed === '' || /^about:blank$/i.test(trimmed)) {
    return allowAboutBlank ? 'about:blank' : null
  }
  if (isRejectedBrowserScheme(trimmed)) return null
  const normalized = normalizeBrowserNavigationUrl(trimmed)
  if (!normalized) return null
  if (normalized === 'data:text/html,') {
    return allowAboutBlank ? 'about:blank' : null
  }
  if (isRejectedBrowserScheme(normalized)) return null
  return normalized
}
const browserExpectUrlMismatch = (tab: FakeBrowserTab, expectUrl: string | undefined) => {
  if (expectUrl === undefined) return null
  const actualUrl = tab.history[tab.historyIndex]
  if (isSameBrowserUrl(expectUrl, actualUrl)) return null
  return {
    expectedUrl: expectUrl,
    actualUrl,
    browserPageId: tab.browserPageId,
    mayHaveStarted: false
  }
}
const initialRound101BrowserTabs = (): Map<string, FakeBrowserTab> =>
  new Map<string, FakeBrowserTab>([
    ['bpage-1', { browserPageId: 'bpage-1', history: ['about:blank'], historyIndex: 0, title: 'New Tab' }]
  ])
let fakeRound101BrowserTabs: Map<string, FakeBrowserTab> = initialRound101BrowserTabs()
let fakeNextBrowserPageSeq = 1
const getOrCreateFakeBrowserTab = (pageId?: string): FakeBrowserTab => {
  const id = pageId ?? 'bpage-1'
  let tab = fakeRound101BrowserTabs.get(id)
  if (!tab) {
    tab = { browserPageId: id, history: ['about:blank'], historyIndex: 0, title: 'New Tab' }
    fakeRound101BrowserTabs.set(id, tab)
  }
  return tab
}
const initialRound101Files = (): Map<string, string> =>
  new Map<string, string>(
    Object.entries(fakeFiles)
      .filter(([, entry]) => !entry.isBinary)
      .map(([path, entry]) => [path, entry.content])
  )
let fakeRound101Files: Map<string, string> = initialRound101Files()
const initialRound101SpeechSetup = () => ({
  enabled: true,
  selectedModelId: 'whisper-small-en',
  dictationMode: 'toggle' as 'toggle' | 'hold',
  dictationHoldToRecord: true,
  removeFillerWords: true,
  stopAfterSilenceSeconds: 3,
  dictationTerms: [{ term: 'Orca' }],
  locale: undefined as string | undefined
})
let fakeRound101SpeechSetup = initialRound101SpeechSetup()
const buildSpeechModelsListPayload = () => ({
  enabled: fakeRound101SpeechSetup.enabled,
  selectedModelId: fakeRound101SpeechSetup.selectedModelId,
  dictationMode: fakeRound101SpeechSetup.dictationMode,
  dictationHoldToRecord: fakeRound101SpeechSetup.dictationHoldToRecord,
  removeFillerWords: fakeRound101SpeechSetup.removeFillerWords,
  stopAfterSilenceSeconds: fakeRound101SpeechSetup.stopAfterSilenceSeconds,
  dictationTerms: fakeRound101SpeechSetup.dictationTerms.map((t) => ({ ...t })),
  models: [
    {
      id: 'whisper-small-en',
      label: 'Whisper Small (EN)',
      provider: 'local',
      sizeBytes: 488_000_000,
      recommended: true,
      status: 'ready',
      progress: null
    }
  ]
})

const initialGlobalSettings = () => ({
  defaultAgent: 'claude',
  botsEnabled: true,
  theme: 'dark',
  notifications: { enabled: true },
  autoUpdate: true,
  compactWorktreeCards: false,
  nativeChatResumeWorkOnRestart: true,
  botFollowUps: 'queue',
  prAutoRefresh: 'default',
  hostNotifications: { enabled: true, agentTaskComplete: true, agentNeedsInput: true, terminalBell: false }
})
let fakeGlobalSettings: Record<string, any> = initialGlobalSettings()
const initialTerminalQuickCommands = () => [
  {
    id: 'qc-test',
    label: 'Run tests',
    scope: { type: 'global' },
    action: 'terminal-command',
    command: 'npm test',
    appendEnter: true
  },
  {
    id: 'qc-review',
    label: 'Review diff',
    scope: { type: 'repo', repoId: 'r-shop' },
    action: 'agent-prompt',
    agent: 'claude',
    prompt: 'Review the current diff for bugs.'
  }
]
let fakeTerminalQuickCommands: any[] = initialTerminalQuickCommands()
const initialUiState = (): Record<string, any> => ({
  agentsReadFilter: 'all',
  agentsGroupBy: 'status',
  activityInboxStatusFilter: 'all',
  showActiveOnly: false,
  hideSleepingWorkspaces: false,
  hideWorkspacesFromOtherDevices: false
})
let fakeUiState: Record<string, any> = initialUiState()
let fakeFeatureInteractions: Record<string, { firstInteractedAt: number; interactionCount: number }> = {}
const initialTrustedOrcaHooks = (): Record<string, any> => ({
  'r-shop': { setup: 'abc123' }
})
let fakeTrustedOrcaHooks: Record<string, any> = initialTrustedOrcaHooks()
const uiPayload = () => ({
  ui: {
    ...fakeUiState,
    notificationsMutedByWorktree: Object.fromEntries([...mutedWorktrees].map((id) => [id, true])),
    trustedOrcaHooks: structuredClone(fakeTrustedOrcaHooks),
    featureInteractions: structuredClone(fakeFeatureInteractions)
  }
})
const ORCA_ACCOUNT_ORGS = [
  { orgId: 'org-acme', name: 'Acme Corp', role: 'owner' },
  { orgId: 'org-labs', name: 'Orca Labs', role: 'member' }
]
let activeOrcaOrgId = 'org-acme'
const buildOrcaAccountStatus = () => {
  const org = ORCA_ACCOUNT_ORGS.find((o) => o.orgId === activeOrcaOrgId) ?? ORCA_ACCOUNT_ORGS[0]
  return {
    state: 'signed-in',
    userId: 'user-alex',
    email: 'alex@example.com',
    displayName: 'Alex Rivera',
    orgId: org.orgId,
    orgName: org.name,
    organizations: ORCA_ACCOUNT_ORGS.map((o) => ({ ...o })),
    lastConfirmedAt: STARTED - 60_000,
    storage: { kind: 'os-keychain' }
  }
}
const GOOGLE_ACCOUNTS_FIXTURE = [
  {
    email: 'alex@example.com',
    status: 'connected' as const,
    services: [
      { service: 'gmail' as const, state: 'ready' as const },
      { service: 'calendar' as const, state: 'ready' as const },
      { service: 'drive' as const, state: 'ready' as const }
    ],
    checkedAt: STARTED - 60_000,
    connectedAt: STARTED - DAY
  },
  {
    email: 'ops@example.com',
    status: 'connected' as const,
    services: [
      { service: 'gmail' as const, state: 'ready' as const },
      { service: 'calendar' as const, state: 'needs-permission' as const },
      { service: 'drive' as const, state: 'ready' as const }
    ],
    checkedAt: STARTED - 60_000,
    connectedAt: STARTED - 3_600_000
  }
]
let fakeGoogleDefaultAccount = 'alex@example.com'
const initialGoogleBotAccess = (): Record<string, { google: boolean; accounts?: string[] }> => ({
  'busy-bot': { google: true, accounts: ['alex@example.com'] },
  'watch-bot': { google: false },
  'slow-bot': { google: false }
})
let fakeGoogleBotAccess = initialGoogleBotAccess()
const buildGoogleStatus = () => ({
  client: {
    clientId: '1234567890-orca.apps.googleusercontent.com',
    projectId: 'orca-watch-demo',
    importedAt: STARTED - DAY
  },
  clientKey: 'works',
  accounts: GOOGLE_ACCOUNTS_FIXTURE.map((a) => ({ ...a, services: a.services.map((s) => ({ ...s })) })),
  defaultAccount: fakeGoogleDefaultAccount,
  bots: bots['']
    .filter((b) => fakeGoogleBotAccess[b.id]?.google === true)
    .map((b) => ({
      id: b.id,
      name: b.name,
      ...(fakeGoogleBotAccess[b.id]?.accounts ? { accounts: [...fakeGoogleBotAccess[b.id].accounts!] } : {})
    }))
})
const buildAccountsSnapshot = () => {
  const now = Date.now()
  return {
    opencode: {
      accounts: fakeDataAccounts.opencode.accounts,
      activeAccountId: fakeDataAccounts.opencode.activeAccountId
    },
    devin: {
      accounts: fakeDataAccounts.devin.accounts,
      activeAccountId: fakeDataAccounts.devin.activeAccountId
    },
    claude: claudeAccountsState(now),
    codex: codexAccountsState(now),
    rateLimits: {
      claude: {
        provider: 'claude',
        session: { usedPercent: 42, windowMinutes: 300, resetsAt: now + 3_600_000, resetDescription: '4:00 PM' },
        weekly: { usedPercent: 18, windowMinutes: 10080, resetsAt: now + 4 * DAY, resetDescription: 'Thu' },
        updatedAt: now,
        error: null,
        status: 'ok'
      },
      codex: {
        provider: 'codex',
        session: { usedPercent: 28, windowMinutes: 300, resetsAt: now + 7_200_000, resetDescription: '5:00 PM' },
        weekly: { usedPercent: 64, windowMinutes: 10080, resetsAt: now + 2 * DAY, resetDescription: 'Tue' },
        planType: 'plus',
        updatedAt: now,
        error: null,
        status: 'ok'
      },
      gemini: null,
      opencodeGo: null,
      kimi: null,
      minimax: null,
      grok: null,
      antigravity: null,
      cursor: null,
      copilot: null,
      zcode: null,
      muse: null,
      deepseek: null,
      mistralVibe: null,
      minimaxCookieConfigured: false,
      minimaxApiKeyConfigured: false,
      opencodeGoApiKeyConfigured: false,
      grokAuthConfigured: false,
      cursorAuthConfigured: false,
      copilotAuthConfigured: false,
      zcodePlanApiKeyConfigured: false,
      deepseekApiKeyConfigured: false,
      claudeTarget: { runtime: 'host', wslDistro: null },
      codexTarget: { runtime: 'host', wslDistro: null },
      antigravityTarget: { runtime: 'host', wslDistro: null },
      inactiveClaudeAccounts: [],
      inactiveCodexAccounts: [],
      antigravityAccounts: []
    }
  }
}
const nativeChatSubs = new Map<string, { ws: any; send: (frame: unknown) => void }>()
const sessionTabSubs = new Map<string, { ws: any; worktree: string; send: (frame: unknown) => void }>()
const sessionTabAllSubs = new Map<string, { ws: any; send: (frame: unknown) => void }>()
const accountsSubs = new Map<string, { ws: any; send: (frame: unknown) => void }>()
const orcaAccountSubs = new Map<string, { ws: any; send: (frame: unknown) => void }>()
let accountsSubSeq = 0
let orcaAccountSubSeq = 0
const notifySessionTabSubs = () => {
  const snapshot = buildSessionTabsSnapshot()
  for (const sub of sessionTabSubs.values()) {
    if (sub.worktree === 'w1') sub.send({ type: 'updated', ...snapshot })
  }
  for (const sub of sessionTabAllSubs.values()) {
    sub.send({ type: 'snapshots', authoritative: true, snapshots: [snapshot] })
  }
}
const tabExists = (tabId: string) =>
  (tabId === 'tab-md-1' && !removedSessionTabIds.has('tab-md-1')) ||
  (tabId === 'tab-term-1' && !removedSessionTabIds.has('tab-term-1')) ||
  extraSessionTabs.has(tabId)
const closeSessionTab = (tabId: string) => {
  if (extraSessionTabs.has(tabId)) {
    extraSessionTabs.delete(tabId)
  } else {
    removedSessionTabIds.add(tabId)
  }
  sessionTabOrder = sessionTabOrder.filter((id) => id !== tabId)
  if (!closedSessionTabIds.includes(tabId)) closedSessionTabIds.push(tabId)
  if (activeSessionTabId === tabId) {
    const nextSnapshot = buildSessionTabsSnapshot()
    activeSessionTabId = nextSnapshot.tabs[0]?.id ?? 'tab-md-1'
  }
  sessionTabSnapshotVersion += 1
  notifySessionTabSubs()
}
const nativeChatMessagesFixture = () => [
  {
    id: 'nc-msg-1',
    role: 'user',
    blocks: [{ type: 'text', text: 'Summarize the checkout rounding fix.' }],
    timestamp: STARTED - 60_000,
    source: 'transcript',
    transcriptOffset: 0,
    transcriptOrder: 0
  },
  {
    id: 'nc-msg-2',
    role: 'assistant',
    blocks: [{ type: 'text', text: 'Updated calcTax() to round half-up on promo discounts.' }],
    timestamp: STARTED - 30_000,
    source: 'transcript',
    transcriptOffset: 1,
    transcriptOrder: 1
  }
]
const launches = new Map<string, any>()
const launchedChats = new Map<string, { items: any[]; submissions: any[]; tell?: (items: any[]) => void }>()
const sessionOptions = new Map<string, { model: string; effort: string }>()
const sessionMcpBySession = new Map<string, any[]>()
const getSessionMcp = (sid: string) => {
  let rows = sessionMcpBySession.get(sid)
  if (!rows) {
    rows = [
      { name: 'github', status: 'connected', source: 'user', toolCount: 6, error: null, canSignIn: false, canReconnect: true, canToggle: true },
      { name: 'linear', status: 'failed', source: 'project', toolCount: null, error: 'Connection refused', canSignIn: false, canReconnect: true, canToggle: true },
      { name: 'notion', status: 'needs-auth', source: 'user', toolCount: null, error: null, canSignIn: true, canReconnect: false, canToggle: false },
      { name: 'sentry', status: 'disabled', source: 'orca', toolCount: null, error: null, canSignIn: false, canReconnect: false, canToggle: true }
    ]
    sessionMcpBySession.set(sid, rows)
  }
  return rows
}
const sessionCommandsFixture = [
  { name: 'review', kind: 'command', builtin: true, description: 'Review the current changes' },
  { name: 'fix', kind: 'command', description: 'Fix a failing check or issue', argumentHint: '<issue-or-error>' },
  { name: 'triage', kind: 'skill', description: 'Triage open items', path: '/skills/triage/SKILL.md' },
  { name: 'linear-sync', kind: 'command', mcp: true, description: 'Sync issues from Linear' },
  { name: 'notion-search', kind: 'command', mcp: true, unavailableReason: 'Needs sign-in in Orca' }
]
const threadGoalBySession = new Map<string, any>([
  ['quiet-chat', { objective: 'Keep all checkout tests green', status: 'active', tokenBudget: null, tokensUsed: 120, timeUsedSeconds: 45, createdAt: STARTED - 45_000, updatedAt: STARTED }]
])
const initialQuietItems = (): any[] => [
  {
    itemId: 'm-old-user-1',
    revision: 1,
    sequence: 1,
    observedAt: STARTED - 10_000,
    turnScope: { kind: 'turn', turnItemId: 'm-old-turn-1' },
    body: {
      kind: 'message',
      role: 'user',
      blocks: [{ type: 'text', text: 'Check the retry cap' }]
    }
  },
  {
    itemId: 'm-old-turn-1',
    revision: 1,
    sequence: 2,
    observedAt: STARTED - 9_500,
    body: {
      kind: 'turn',
      turnId: 'm-old-turn-1',
      state: 'completed',
      outcome: 'success',
      userItemId: 'm-old-user-1'
    }
  },
  {
    itemId: 'm-old-reply-1',
    revision: 1,
    sequence: 3,
    observedAt: STARTED - 9_000,
    turnScope: { kind: 'turn', turnItemId: 'm-old-turn-1' },
    body: {
      kind: 'message',
      role: 'assistant',
      blocks: [{ type: 'text', text: 'Cap is set to 3 retries.' }]
    }
  },
  {
    itemId: 'm-user-1',
    revision: 1,
    sequence: 4,
    observedAt: STARTED - 2_000,
    turnScope: { kind: 'turn', turnItemId: 'm-turn-1' },
    body: {
      kind: 'message',
      role: 'user',
      blocks: [{ type: 'text', text: 'Tidy the checkout tests' }]
    }
  },
  {
    itemId: 'm-turn-1',
    revision: 1,
    sequence: 5,
    observedAt: STARTED - 1_500,
    body: {
      kind: 'turn',
      turnId: 'm-turn-1',
      state: 'completed',
      outcome: 'success',
      userItemId: 'm-user-1'
    }
  },
  {
    itemId: 'm-short-1',
    revision: 1,
    sequence: 6,
    observedAt: STARTED,
    shortened: true,
    turnScope: { kind: 'turn', turnItemId: 'm-turn-1' },
    body: {
      kind: 'message',
      role: 'assistant',
      blocks: [{ type: 'text', text: 'Short preview…' }]
    }
  }
]
const sessionEpochById = new Map<string, string>()
const sessionFenceById = new Map<string, number>()
const sessionItemsById = new Map<string, any[]>([['quiet-chat', initialQuietItems()]])
const sessionEpoch = (sid: string) => sessionEpochById.get(sid) ?? 'e1'
const sessionFence = (sid: string) => sessionFenceById.get(sid) ?? 7
const nextSessionEpoch = (current: string) => {
  const m = /^e(\d+)$/.exec(current)
  return m ? `e${Number(m[1]) + 1}` : `${current}-r`
}
const getSessionItems = (sid: string): any[] => {
  if (sid === 'quiet-chat') {
    let list = sessionItemsById.get(sid)
    if (!list) {
      list = initialQuietItems()
      sessionItemsById.set(sid, list)
    }
    return list
  }
  return sessionItemsById.get(sid) ?? []
}
const queuedBySession = new Map<string, any[]>()
const queuePauseBySession = new Map<string, { reason: string } | null>()
const QUEUED_MESSAGE_EDIT_LEASE_MS = 120_000
type QueuedEditLease = {
  sessionId: string
  messageId: string
  fingerprint: string
  state: string
  expiresAt: number
}
const queuedEditLeases = new Map<string, QueuedEditLease>()
const isQueuedBodyEditable = (body: any): boolean =>
  Boolean(
    body &&
    !body.command &&
    body.origin !== 'automation-run' &&
    Array.isArray(body.blocks) &&
    body.blocks.every((block: any) => block?.type === 'text' || block?.type === 'image-ref')
  )
const isUnsettledQueuedRow = (row: any): boolean =>
  !row.state || row.state === 'waiting' || row.state === 'returned'
const pruneExpiredQueuedEditLeases = (now: number) => {
  for (const [editId, lease] of queuedEditLeases) {
    if (lease.expiresAt <= now) queuedEditLeases.delete(editId)
  }
}
const retireQueuedEditLeasesForMessage = (sid: string, messageId: string) => {
  for (const [editId, lease] of queuedEditLeases) {
    if (lease.sessionId === sid && lease.messageId === messageId) {
      queuedEditLeases.delete(editId)
    }
  }
}
const notifEpoch = 'e'
const notifSeq = 1
const missedNotifications = [
  {
    type: 'notification',
    source: 'agent-task-complete',
    title: 'Orca',
    body: 'Checkout tests finished while you were away.',
    worktreeId: 'w1',
    paneKey: 'quiet-chat',
    notificationId: 'notif-missed-1',
    attentionKey: 'notif-missed-1',
    agentState: 'done',
    emittedAt: STARTED - 60_000,
    notificationSeq: notifSeq,
    notificationEpoch: notifEpoch
  }
]
const initialRestartResumable = (): any[] => [
  {
    sessionId: 'restart-chat-1',
    workspaceId: 'w1',
    agent: 'claude',
    work: { kind: 'turn', id: 'turn-r1' },
    trigger: 'update',
    recordedAt: STARTED - 600_000,
    latestPrompt: 'Finish checkout migration',
    executionHostId: '',
    workspaceKind: 'git-worktree',
    model: 'claude-sonnet',
    activity: { state: 'waiting', prompts: [], tasks: [] }
  },
  {
    sessionId: 'dispatch-term-r1',
    workspaceId: 'w1',
    agent: 'codex',
    work: { kind: 'turn', id: 'turn-r2' },
    trigger: 'crash',
    recordedAt: STARTED - 300_000,
    latestPrompt: 'Run integration tests',
    executionHostId: '',
    workspaceKind: 'git-worktree',
    surface: 'terminal'
  }
]
let restartSessions: any[] = initialRestartResumable()
let restartFailed: any[] = []
let asyncQuestionsSkippedThrough: string | null = null
let usageLimitContinueState: 'scheduled' | 'cancelled' = 'scheduled'
const resetQuietStatus = () => {
  asyncQuestionsSkippedThrough = null
  usageLimitContinueState = 'scheduled'
}
let activeClaudeId: string | null = 'cl-work'
let activeCodexId: string | null = 'cx-main'
let activeCodexWsl: Record<string, string | null> = { Ubuntu: 'cx-wsl' }
const initialClaudeDisplayNames = (): Record<string, string> => ({
  'cl-work': 'Work Claude',
  'cl-personal': 'Personal Claude'
})
const initialCodexDisplayNames = (): Record<string, string> => ({
  'cx-main': 'Main Codex',
  'cx-wsl': 'WSL Codex'
})
let claudeDisplayNames: Record<string, string> = initialClaudeDisplayNames()
let codexDisplayNames: Record<string, string> = initialCodexDisplayNames()
const resetAccounts = () => {
  activeClaudeId = 'cl-work'
  activeCodexId = 'cx-main'
  activeCodexWsl = { Ubuntu: 'cx-wsl' }
  claudeDisplayNames = initialClaudeDisplayNames()
  codexDisplayNames = initialCodexDisplayNames()
  fakeDataAccounts.opencode.activeAccountId = null
  fakeDataAccounts.devin.activeAccountId = DATA_ACCOUNT_DEVIN_1
}
const normalizeAccountDisplayName = (input: string | null): string | null => {
  const trimmed = (input ?? '').trim()
  if (!trimmed) return null
  if (trimmed.length > 120) {
    throw new Error('Account names can be at most 120 characters.')
  }
  return trimmed
}
const claudeAccountsState = (now: number) => ({
  accounts: [
    {
      id: 'cl-work',
      ...(claudeDisplayNames['cl-work'] ? { displayName: claudeDisplayNames['cl-work'] } : {}),
      email: 'work@example.com',
      managedAuthRuntime: 'host',
      authMethod: 'subscription-oauth',
      createdAt: STARTED - 30 * DAY,
      updatedAt: now,
      lastAuthenticatedAt: now
    },
    {
      id: 'cl-personal',
      ...(claudeDisplayNames['cl-personal'] ? { displayName: claudeDisplayNames['cl-personal'] } : {}),
      email: 'me@example.com',
      managedAuthRuntime: 'host',
      authMethod: 'subscription-oauth',
      createdAt: STARTED - 30 * DAY,
      updatedAt: now,
      lastAuthenticatedAt: now
    }
  ],
  activeAccountId: activeClaudeId,
  activeAccountIdsByRuntime: { host: activeClaudeId, wsl: {} },
  systemDefaultEmail: 'personal@orca.test'
})
const codexAccountsState = (now: number) => ({
  accounts: [
    {
      id: 'cx-main',
      ...(codexDisplayNames['cx-main'] ? { displayName: codexDisplayNames['cx-main'] } : {}),
      email: 'main@example.com',
      managedHomeRuntime: 'host',
      createdAt: STARTED - 30 * DAY,
      updatedAt: now,
      lastAuthenticatedAt: now
    },
    {
      id: 'cx-wsl',
      ...(codexDisplayNames['cx-wsl'] ? { displayName: codexDisplayNames['cx-wsl'] } : {}),
      email: 'wsl@example.com',
      managedHomeRuntime: 'wsl',
      wslDistro: 'Ubuntu',
      createdAt: STARTED - 30 * DAY,
      updatedAt: now,
      lastAuthenticatedAt: now
    }
  ],
  activeAccountId: activeCodexId,
  activeAccountIdsByRuntime: { host: activeCodexId, wsl: { ...activeCodexWsl } }
})
const currentQuietStatus = () => ({
  sessionId: 'quiet-chat',
  workspaceId: 'w1',
  agent: 'claude',
  status: 'idle',
  latestPrompt: '',
  updatedAt: Date.now(),
  ...(asyncQuestionsSkippedThrough
    ? { asyncQuestionsSkippedThrough }
    : {
        awaitsAnswer: true,
        awaitsQuestion: { itemId: 'aq-1', text: 'Should I run e2e tests too?' }
      }),
  usageLimitContinue: {
    turnItemId: 'turn-ul-1',
    resetsAt: STARTED + 3_600_000,
    continueAt: STARTED + 3_600_000,
    state: usageLimitContinueState,
    limitedAccount: 'Work Claude'
  }
})
const statusStreams = new Map<any, Set<(event: unknown) => void>>()
const emitQuietStatus = () => {
  const event = { type: 'status', session: currentQuietStatus() }
  for (const [subWs, sends] of statusStreams) {
    if (subWs.readyState !== 1) {
      statusStreams.delete(subWs)
      continue
    }
    for (const send of sends) send(event)
  }
}

function comment(params: any) {
  const { item: uid, text, requestId, questionId } = BotItemsOwnerComment.parse(params)
  if (requestId && posted.has(requestId)) return { eventId: posted.get(requestId) }
  const item: any = items.find((entry) => entry.uid === uid)
  const asked = item.events.find((event: any) => event.id === questionId)
  if (questionId && (!asked || item.status !== 'needs_you')) throw new Error('The question changed')
  // Say back how Orca itself reads the answer, so the test sees each line matched to its question.
  const picks = asked ? botItemPickedReplies(botItemQuestionShape(asked.data), { text }) : []
  const heard = JSON.stringify(picks.map((replies: any[]) => replies.map((reply) => reply.label)))
  const id = `e${item.events.length + 1}`
  log(`answered ${uid}: ${text}`)
  item.events.push({ id, kind: 'commented', actor: { kind: 'owner' }, data: { text }, at: Date.now() })
  item.events.push({ id: `${id}0`, kind: 'commented', actor: { kind: 'bot' }, data: { text: `Orca read ${heard}` }, at: Date.now() })
  if (asked) item.status = 'working'
  if (requestId) posted.set(requestId, id)
  return { eventId: id }
}

const workerSession = crypto.randomUUID()
let workerApprovalOpen = true
const workerStreams = new Map<string, { ws: any; push: () => void; end: () => void }>()
const workerDockStreams = new Map<string, { ws: any; push: () => void; end: () => void }>()
const workerDockSnapshot = (party: string) => {
  if (party === 'orca_session_id:question-chat' || party === 'orca_session_id:quiet-chat') {
    const rows = [
      {
        kind: 'worker',
        id: 'ctx-codex-1',
        dispatchId: 'ctx-codex-1',
        source: party,
        name: 'Codex',
        title: 'Fix login tests',
        agent: 'codex',
        model: 'gpt-5.4',
        state: 'running',
        changedAt: STARTED,
        startedAt: STARTED,
        reason: null,
        progressNote: 'Running unit tests',
        settlement: null,
        resultId: null,
        stoppable: true,
        ownerActionsAvailable: true
      },
      {
        kind: 'worker',
        id: 'ctx-term-1',
        dispatchId: 'ctx-term-1',
        source: party,
        name: 'Shell',
        title: 'Watch build',
        agent: 'claude',
        model: null,
        state: 'waiting',
        changedAt: STARTED,
        startedAt: STARTED,
        reason: null,
        progressNote: 'Waiting on coordinator',
        settlement: null,
        resultId: null,
        stoppable: true,
        ownerActionsAvailable: true
      }
    ]
    const identities = rows.map((row) => ({
      kind: row.kind,
      id: row.id,
      dispatchId: row.dispatchId,
      state: row.state,
      changedAt: row.changedAt,
      ownerActionsAvailable: row.ownerActionsAvailable,
      settlement: row.settlement,
      hasModel: row.model !== null
    }))
    return WorkerDockSnapshot.parse({
      revision: 1,
      currentOnly: true,
      hasUnverifiedWorkers: false,
      unavailable: false,
      expired: false,
      identities,
      rows,
      elsewhere: [],
      anchor: null
    })
  }
  return WorkerDockSnapshot.parse({
    revision: 1,
    currentOnly: true,
    hasUnverifiedWorkers: false,
    unavailable: false,
    expired: false,
    identities: [],
    rows: [],
    elsewhere: [],
    anchor: null
  })
}
const initialSharedBots = (): any[] => [
  {
    shareId: 'sh-1',
    botId: 'shared-1',
    botName: 'Deploy Helper',
    ownerName: 'Alice',
    environmentId: 'env-shared-1'
  }
]
const initialSharedBotRequests = (): any[] => [
  {
    shareId: 'sh-req-1',
    botId: 'shared-2',
    botName: 'Triage Bot',
    ownerName: 'Bob',
    botPurpose: 'Triage incoming alerts'
  }
]
let fakeSharedBots: any[] = initialSharedBots()
let fakeSharedBotRequests: any[] = initialSharedBotRequests()

const chatTree = (botId: string) => {
  const chat = (chatId: string, title: string, origin: string, more = {}) => ({
    chatId, title, origin, live: 'idle', lastActiveAt: STARTED, unread: false, closed: false,
    running: [], runningTotal: 0, finished: [], finishedTotal: 0, failedTotal: 0, ...more
  })
  if (botId !== 'busy-bot') return { chats: [chat('home', 'Home', 'home', { liveSessionId: sessionId })], workspaceChats: {} }
  return { workspaceChats: {}, chats: [
    chat('side', 'Which colour?', 'side', { live: 'needs-you', liveSessionId: 'question-chat' }),
    chat('home', 'Home', 'home', { live: fakePairedAsks.some((c) => c.botId === 'busy-bot') ? 'needs-you' : 'idle', liveSessionId: workerSession, running: workerApprovalOpen ? [{ key: 'w', title: 'Fix login', state: 'needs-you', startedAt: 1 }] : [], runningTotal: workerApprovalOpen ? 1 : 0 }),
    chat('old', 'Closed one', 'side', { closed: true })
  ] }
}
const question = (state: string) => ({
  itemId: 'q', revision: 2, sequence: 4, turnScope: { kind: 'turn', turnItemId: 't' },
  body: { kind: 'question', question: 'Two things', options: [], resolution: { state }, questions: [
    { id: 'colour', question: 'Which colour?', multiSelect: false, options: [{ id: 'r', label: 'Red' }, { id: 'b', label: 'Blue' }] },
    { id: 'name', question: 'What name?', multiSelect: false, options: [], freeTextQuestionId: 'name' }
  ] }
})
type CurrentRequestsMode =
  | 'normal'
  | 'subagent-approval'
  | 'chunked-emoji'
  | 'restart-once'
  | 'empty-override'
  | 'permanent-method-not-found'
  | 'permanent-corrupt'
  | 'transient-once'
  | 'legacy-no-marker'
const CURRENT_REQUESTS_CAPABILITY = 'agent-session.current-requests.v1'
const CURRENT_REQUESTS_PIECE_UNITS = 24 * 1024
const VALID_CURRENT_REQUESTS_MODES = new Set<string>([
  'normal',
  'subagent-approval',
  'chunked-emoji',
  'restart-once',
  'empty-override',
  'permanent-method-not-found',
  'permanent-corrupt',
  'transient-once',
  'legacy-no-marker'
])
const clientReadsCurrentRequests = (d: any): boolean =>
  d.capabilities?.includes(CURRENT_REQUESTS_CAPABILITY) === true
const stripSubagentRows = (rows: any[]): any[] =>
  rows.filter((row) => row?.agentId === undefined || row?.agentId === null)
const currentRequestsPublisher = crypto.randomUUID()
let currentRequestsGlobalMode: CurrentRequestsMode = 'normal'
const currentRequestsModeBySession = new Map<string, CurrentRequestsMode>()
let currentRequestsCalls = 0
let currentRequestsLastParams: any = null
let currentRequestsRevision = 0
const currentRequestsVersions: string[] = []
type CurrentRequestsProjection = { marker: any; items: any[]; signature: string }
const currentRequestsProjectionBySession = new Map<string, CurrentRequestsProjection>()
const currentRequestsRestartDone = new Set<string>()
const currentRequestsTransientFailed = new Set<string>()
const currentRequestsResolvedSubagentApproval = new Set<string>()
const currentRequestsPendingRootApproval = new Set<string>()
const currentRequestsResolvedQuestion = new Set<string>()
type CurrentRequestsSub = {
  ws: any
  d: any
  sessionId: string
  streamId: any
  send: (result: unknown) => void
}
const sessionSubs = new Set<CurrentRequestsSub>()
const dropSessionSubsForSocket = (ws: any) => {
  for (const sub of sessionSubs) {
    if (sub.ws === ws) sessionSubs.delete(sub)
  }
}
const getCurrentRequestsMode = (sid: string): CurrentRequestsMode =>
  currentRequestsModeBySession.get(sid) ?? currentRequestsGlobalMode
const makeFullPendingApproval = (
  itemId: string,
  revision: number,
  sequence: number,
  opts: { agentId?: string; parentAgentId?: string; title?: string; detail?: string; turnItemId?: string } = {}
) => ({
  itemId,
  revision,
  sequence,
  observedAt: STARTED,
  turnScope: { kind: 'turn', turnItemId: opts.turnItemId ?? 't' },
  ...(opts.agentId !== undefined ? { agentId: opts.agentId } : {}),
  ...(opts.parentAgentId !== undefined ? { parentAgentId: opts.parentAgentId } : {}),
  body: {
    kind: 'approval',
    title: opts.title ?? 'Run a command',
    detail: opts.detail ?? 'echo hi',
    options: [
      { id: 'y', label: 'Yes', intent: 'allow_once' },
      { id: 'n', label: 'No', intent: 'reject_once' }
    ],
    resolution: {
      state: 'pending',
      selectedOptionId: null,
      resolvedBy: null,
      resolvedAt: null
    }
  }
})
const makeSubagentApprovalItem = () =>
  makeFullPendingApproval('p-sub-1', 4, 6, {
    agentId: 'sub-1',
    parentAgentId: 'root',
    title: 'Subagent command',
    detail: 'echo from subagent'
  })
const makeStaleRootApprovalItem = () =>
  makeFullPendingApproval('p-stale', 1, 4, {
    title: 'Stale approval',
    detail: 'Should be overridden by empty currentRequests'
  })
const makeFullPendingQuestion = () => {
  const base = question('pending')
  return {
    ...base,
    observedAt: STARTED,
    body: {
      ...base.body,
      resolution: {
        state: 'pending',
        selectedOptionId: null,
        resolvedBy: null,
        resolvedAt: null
      }
    }
  }
}
const makeChunkedEmojiItems = () => {
  const rocket = '\uD83D\uDE80'
  const targetIndex = CURRENT_REQUESTS_PIECE_UNITS - 1
  const build = (padLen: number) => [
    {
      itemId: 'q-emoji',
      revision: 1,
      sequence: 6,
      observedAt: STARTED,
      turnScope: { kind: 'turn', turnItemId: 't' },
      body: {
        kind: 'question',
        question: `${'a'.repeat(padLen)}${rocket}${'b'.repeat(200)}`,
        options: [
          { id: 'y', label: 'Yes' },
          { id: 'n', label: 'No' }
        ],
        resolution: {
          state: 'pending',
          selectedOptionId: null,
          resolvedBy: null,
          resolvedAt: null
        }
      }
    }
  ]
  const baseIdx = JSON.stringify(build(0)).indexOf(rocket)
  if (baseIdx < 0 || baseIdx > targetIndex) {
    throw new Error(`chunked-emoji base index out of range: ${baseIdx}`)
  }
  const items = build(targetIndex - baseIdx)
  const json = JSON.stringify(items)
  if (
    json.length <= CURRENT_REQUESTS_PIECE_UNITS ||
    json.charCodeAt(targetIndex) !== 0xD83D ||
    json.charCodeAt(targetIndex + 1) !== 0xDE80
  ) {
    throw new Error(
      `chunked-emoji alignment failed: len=${json.length} u24575=0x${json.charCodeAt(targetIndex).toString(16)} u24576=0x${json.charCodeAt(targetIndex + 1).toString(16)}`
    )
  }
  return items
}
const getCurrentRequestsItems = (sid: string): any[] => {
  const mode = getCurrentRequestsMode(sid)
  if (mode === 'empty-override' || mode === 'legacy-no-marker') return []
  if (mode === 'subagent-approval') {
    return currentRequestsResolvedSubagentApproval.has(sid) ? [] : [makeSubagentApprovalItem()]
  }
  if (mode === 'chunked-emoji') return makeChunkedEmojiItems()
  const items: any[] = []
  if (sid === 'question-chat' && !currentRequestsResolvedQuestion.has(sid)) {
    items.push(makeFullPendingQuestion())
  }
  if (currentRequestsPendingRootApproval.has(sid)) {
    items.push(makeFullPendingApproval('p', 4, 4, { title: 'Run a command', detail: 'echo hi' }))
  }
  return items
}
const mintCurrentRequestsProjection = (sid: string, items: any[], signature: string): CurrentRequestsProjection => {
  const version = crypto.randomUUID()
  currentRequestsRevision += 1
  currentRequestsVersions.push(version)
  const projection: CurrentRequestsProjection = {
    items,
    signature,
    marker: {
      contract: CURRENT_REQUESTS_CAPABILITY,
      sessionId: sid,
      epoch: sessionEpoch(sid),
      publisher: currentRequestsPublisher,
      revision: currentRequestsRevision,
      owner: `${currentRequestsPublisher}:${sid}`,
      version
    }
  }
  currentRequestsProjectionBySession.set(sid, projection)
  return projection
}
const getCurrentRequestsProjection = (sid: string): CurrentRequestsProjection => {
  const mode = getCurrentRequestsMode(sid)
  const items = getCurrentRequestsItems(sid)
  const signature = `${sessionEpoch(sid)}|${mode}|${JSON.stringify(items)}`
  const existing = currentRequestsProjectionBySession.get(sid)
  if (existing && existing.signature === signature) return existing
  return mintCurrentRequestsProjection(sid, items, signature)
}
const resetCurrentRequests = () => {
  currentRequestsGlobalMode = 'normal'
  currentRequestsModeBySession.clear()
  currentRequestsCalls = 0
  currentRequestsLastParams = null
  currentRequestsRevision = 0
  currentRequestsVersions.length = 0
  currentRequestsProjectionBySession.clear()
  currentRequestsRestartDone.clear()
  currentRequestsTransientFailed.clear()
  currentRequestsResolvedSubagentApproval.clear()
  currentRequestsPendingRootApproval.clear()
  currentRequestsResolvedQuestion.clear()
  for (const sub of sessionSubs) sub.send({ type: 'end' })
  sessionSubs.clear()
  clearSlowPush()
}
const decorateSubscribeItems = (rawItems: any[], sid: string): any[] => {
  const mode = getCurrentRequestsMode(sid)
  const out = [...rawItems]
  if (
    mode === 'subagent-approval' &&
    !currentRequestsResolvedSubagentApproval.has(sid) &&
    !out.some((item) => item?.itemId === 'p-sub-1')
  ) {
    out.push(makeSubagentApprovalItem())
  }
  if (mode === 'empty-override' && !out.some((item) => item?.itemId === 'p-stale')) {
    out.push(makeStaleRootApprovalItem())
  }
  return out
}
const registerSessionSub = (ws: any, d: any, sid: string, streamId: any) => {
  for (const existing of sessionSubs) {
    if (existing.ws === ws && existing.streamId === streamId) sessionSubs.delete(existing)
  }
  sessionSubs.add({
    ws,
    d,
    sessionId: sid,
    streamId,
    send: (result: unknown) => {
      if (ws.readyState === 1) {
        ws.send(d.session.sealText(JSON.stringify({ id: streamId, ok: true, streaming: true, result })))
      }
    }
  })
}

// Orca's relay: a director that names the server, and the server, which lets a watch with a good pass through.
const relaySrc = `${src}/src/shared/remote-runtime/relay`
const { PairingProvisionRelayParamsSchema, PairingGetEndpointsParamsSchema, PairingGetEndpointsResultSchema, DeviceCredentialInstalledSchema } = await import(
  `${relaySrc}/mobile-relay-credential-contract.ts`
)
const { RelayPhoneHelloSchema } = await import(`${relaySrc}/mobile-relay-phone-protocol.ts`)
const { hashRelayCredential } = await import(`${relaySrc}/relay-credential-hash.ts`)
const relayHostId = 'RelayHostForTest'
const installs = new Map<string, any>()
let pass: { hash: string; version: number } | null = null
let relayDials = 0
const cleanupSocket = (ws: any) => {
  for (const [id, sub] of streams) {
    if (sub.ws === ws) streams.delete(id)
  }
  if (tellSlow?.ws === ws) tellSlow = null
  statusStreams.delete(ws)
  dropSessionSubsForSocket(ws)
  for (const [id, sub] of workerStreams) {
    if (sub.ws === ws) workerStreams.delete(id)
  }
  for (const [id, sub] of workerDockStreams) {
    if (sub.ws === ws) workerDockStreams.delete(id)
  }
  for (const [id, sub] of nativeChatSubs) {
    if (sub.ws === ws) nativeChatSubs.delete(id)
  }
  for (const [id, sub] of sessionTabSubs) {
    if (sub.ws === ws) sessionTabSubs.delete(id)
  }
  for (const [id, sub] of sessionTabAllSubs) {
    if (sub.ws === ws) sessionTabAllSubs.delete(id)
  }
  for (const [id, sub] of accountsSubs) {
    if (sub.ws === ws) accountsSubs.delete(id)
  }
  for (const [id, sub] of orcaAccountSubs) {
    if (sub.ws === ws) orcaAccountSubs.delete(id)
  }
  sockets.delete(ws)
}

const relay = Bun.serve<any>({
  hostname: bind,
  port: 0,
  async fetch(req, s) {
    const { pathname } = new URL(req.url)
    if (pathname === '/v1/resolve') {
      const body = await req.json()
      if (body.v !== 1 || body.relayHostId !== relayHostId || !pass || hashRelayCredential(body.resumeToken) !== pass.hash) return new Response('no', { status: 401 })
      return Response.json({ v: 1, cellUrl: `http://${say}:${relay.port}`, assignmentEpoch: 2, leaseExpiresAt: Date.now() + 60_000 })
    }
    if (pathname !== `/v1/connect/${relayHostId}`) return new Response('no', { status: 404 })
    const bearer = req.headers.get('authorization')?.replace('Bearer ', '') ?? ''
    // Every other call acts as an older relay does, which ignores the headers.
    const hello = ++relayDials % 2 ? req.headers.get('x-orca-e2ee-hello') : null
    return s.upgrade(req, { data: { relay: true, bearer, hello } }) ? undefined : new Response('no', { status: 400 })
  },
  websocket: {
    message(ws, raw) {
      const d = ws.data
      if (d.outer) return host.message(ws, raw)
      const auth = JSON.parse(String(raw))
      if (auth.type !== 'relay-auth' || auth.credential !== d.bearer || !pass || hashRelayCredential(auth.credential) !== pass.hash) {
        ws.send(JSON.stringify({ type: 'relay-hello', ok: false, code: 4401 }))
        return ws.close(4401)
      }
      d.outer = true
      ws.send(JSON.stringify(RelayPhoneHelloSchema.parse({
        type: 'relay-hello', ok: true, credentialKind: 'resume', leaseExpiresAt: Date.now() + 60_000, acceptedCredentialVersion: pass.version,
        acceptedAs: 'current', resumeExpiresAt: Date.now() + 30 * DAY, ...(d.hello && { e2eeHelloForwarded: true })
      })))
      if (d.hello) host.message(ws, Buffer.from(d.hello, 'base64url').toString())
    },
    close(ws) {
      cleanupSocket(ws)
    }
  }
})

const host = {
    close(ws: any) {
      cleanupSocket(ws)
    },
    message(ws: any, raw: any) {
      const d = ws.data
      if (!d.session) {
        d.session = DesktopMobileE2EEV2Session.create({
          hello: JSON.parse(String(raw)), serverSecretKey: keys.secretKey,
          expectedContext: d.relay ? { ...context, transport: 'relay', relayHostId } : context
        })
        if (!d.session) return ws.close()
        return void ws.send(JSON.stringify(d.session.ready))
      }
      sockets.add(ws)
      const text = d.session.openText(String(raw))
      if (text === null) return ws.close()
      const msg = JSON.parse(text)
      const seal = (value: unknown) => ws.send(d.session.sealText(JSON.stringify(value)))
      if (msg.type === 'e2ee_auth') {
        if (msg.deviceToken !== token) {
          return seal({ type: 'e2ee_error', error: { code: 'unauthorized', message: 'no' } })
        }
        return seal({ type: 'e2ee_authenticated', v: 2, transcriptHashB64: d.session.transcriptHashB64 })
      }
      const reply = (result: unknown) => seal({ id: msg.id, ok: true, result })
      const fail = (code: string, message: string) => seal({ id: msg.id, ok: false, error: { code, message } })
      const failWithData = (code: string, message: string, data?: unknown) =>
        seal({ id: msg.id, ok: false, error: { code, message, ...(data !== undefined ? { data } : {}) } })
      const emit = (items: any[], submissions: any[] = [], forSession = sessionId) => {
        const mode = getCurrentRequestsMode(forSession)
        const readsCr = clientReadsCurrentRequests(d) && mode !== 'legacy-no-marker'
        const filtered = readsCr ? stripSubagentRows(items) : items
        const marker = readsCr ? getCurrentRequestsProjection(forSession).marker : undefined
        return seal({
          id: d.stream, ok: true, streaming: true,
          result: {
            type: 'batch',
            sessionId: forSession,
            fence: sessionFence(forSession),
            ...(marker ? { currentRequests: marker } : {}),
            batch: { cursor: { epoch: sessionEpoch(forSession), sequence: 9 }, items: filtered, removedItemIds: [], submissions }
          }
        })
      }
      const emitQueue = (forSession = sessionId) => {
        if (d.stream === undefined) return
        const queuedMessages = queuedBySession.get(forSession) ?? []
        const queuePause = queuePauseBySession.get(forSession) ?? null
        seal({
          id: d.stream, ok: true, streaming: true,
          result: {
            type: 'batch', sessionId: forSession, fence: sessionFence(forSession),
            batch: { cursor: { epoch: sessionEpoch(forSession), sequence: 10 }, items: [], removedItemIds: [], submissions: [] },
            queuedMessages,
            queuePause,
            nextQueuedMessageId: queuedMessages[0]?.messageId ?? null
          }
        })
      }
      const turn = (state: string) => ({ itemId: 't', revision: 1, sequence: 3, body: { kind: 'turn', turnId: 't', state } })
      const scope = { kind: 'turn', turnItemId: 't' }
      const ask = (state: string) => ({
        itemId: 'p', revision: 4, sequence: 4, turnScope: scope,
        body: {
          kind: 'approval', title: 'Run a command', detail: 'echo hi', resolution: { state },
          options: [{ id: 'y', label: 'Yes', intent: 'allow_once' }, { id: 'n', label: 'No', intent: 'reject_once' }]
        }
      })
      try {
        if (
          !msg.method.startsWith('standin.') &&
          !MOBILE_RPC_METHOD_ALLOWLIST.has(msg.method) &&
          !KNOWN_DESKTOP_ONLY_METHODS.has(msg.method)
        ) {
          throw new Error(`mobile_method_not_allowed: ${msg.method}`)
        }
        // As Orca's own gate does before any chat call.
        if (msg.method.startsWith('agentSession.') && !d.capabilities?.includes('agent-session.structured.v1')) {
          throw new Error('structured_agent_session_unsupported')
        }
        switch (msg.method) {
          case 'runtime.clientCapabilities.update': {
            const parsed = ClientCapabilitiesUpdate.parse(msg.params)
            d.capabilities = parsed.clientCapabilities
            return reply(parsed)
          }
          case 'pairing.getEndpoints': {
            const { installReqId, resumeConfirmReqId } = PairingGetEndpointsParamsSchema.parse(msg.params)
            const result = installs.get(installReqId ?? '')
            const origin = `https://relay.test`
            // Checked as Orca would write it; only the addresses then become this stand-in's.
            const answer = PairingGetEndpointsResultSchema.parse({
              v: 1,
              relay: { v: 1, directorUrl: origin, cellUrl: origin, assignmentEpoch: 1, relayHostId, e2eeFraming: 2 },
              ...(installReqId && { installStatus: result ? { v: 1, reqId: installReqId, state: 'committed', result } : { v: 1, reqId: installReqId, state: 'not-found' } }),
              ...(resumeConfirmReqId && d.relay && { resumeConfirmation: { v: 1, reqId: resumeConfirmReqId, currentVersion: pass!.version, acceptedAs: 'current', renewed: true, resumeExpiresAt: Date.now() + 60 * DAY } })
            })
            const here = `http://${say}:${relay.port}`
            return reply({ ...answer, relay: { ...answer.relay, directorUrl: here, cellUrl: here } })
          }
          case 'pairing.provisionRelay': {
            const { reqId, newResumeTokenHash, expectedCurrentHash } = PairingProvisionRelayParamsSchema.parse(msg.params)
            if (expectedCurrentHash && expectedCurrentHash !== pass?.hash) throw new Error('current_hash_mismatch')
            pass = { hash: newResumeTokenHash, version: (pass?.version ?? 0) + 1 }
            const installed = DeviceCredentialInstalledSchema.parse({ v: 1, reqId, authorizationMode: d.relay ? 'relay-basis' : 'authenticated-direct', currentVersion: pass.version, resumeExpiresAt: Date.now() + 30 * DAY })
            installs.set(reqId, installed)
            return reply(installed)
          }
          case 'status.get':
            StatusGetParams.parse(msg.params)
            return reply({ capabilities })
          case 'mobileRelay.hosts.list':
            assertNoParams('mobileRelay.hosts.list', msg.params)
            return reply({ hosts: [
              { hostId: SERVER, label: 'other-mac', relay: 'ready' },
              { hostId: 'runtime:asleep', label: 'sleepy-mac', relay: 'unavailable' },
              { hostId: 'runtime:env-prod', label: 'Build box', health: 'available', relay: 'ready', managedOverSsh: true }
            ] })
          case 'mobileRelay.hosts.worktrees': {
            const parsed = MobileRelayHostWorktreesParamsSchema.parse(msg.params)
            return reply({
              worktrees: [
                {
                  hostId: parsed.hostId,
                  worktreeId: 'w-far-1',
                  repoId: 'r-infra',
                  repo: 'infra',
                  path: '/Users/dev/infra',
                  branch: 'main',
                  isArchived: false,
                  isMainWorktree: true,
                  hasHostSidebarActivity: true,
                  parentWorktreeId: null,
                  childWorktreeIds: [],
                  displayName: 'Infra deploy',
                  workspaceStatus: 'working',
                  sortOrder: 0,
                  lastActivityAt: STARTED,
                  linkedIssue: null,
                  linkedPR: null,
                  linkedLinearIssue: null,
                  linkedGitLabMR: null,
                  linkedGitLabIssue: null,
                  comment: '',
                  isPinned: false,
                  isActive: true,
                  unread: false,
                  liveTerminalCount: 1,
                  hasAttachedPty: true,
                  lastOutputAt: STARTED,
                  preview: 'Applying Terraform plan for staging.',
                  status: 'working',
                  agents: [
                    {
                      paneKey: 'tab-far-1:leaf-1',
                      address: 'orca_session_id:s-far',
                      orcaSessionId: 's-far',
                      parentPaneKey: null,
                      state: 'working',
                      agentType: 'claude',
                      prompt: 'Deploy infra',
                      taskTitle: 'Deploy',
                      displayName: 'Deploy',
                      conversationName: 'Deploy',
                      lastAssistantMessage: 'Applying Terraform plan for staging.',
                      toolName: 'Bash',
                      toolInput: 'terraform apply -auto-approve',
                      interrupted: false,
                      stateStartedAt: STARTED - 60_000,
                      updatedAt: STARTED
                    }
                  ]
                }
              ]
            })
          }
          case 'mobileRelay.hosts.unwatchRows':
            assertNoParams('mobileRelay.hosts.unwatchRows', msg.params)
            return reply({ ok: true })
          case 'bots.list':
            assertNoParams('bots.list', msg.params)
            return reply({ bots: bots[msg.executionHost ?? ''] })
          case 'bots.roster': {
            const parsed = BotRoster.parse(msg.params ?? {})
            const callerSessionId = parsed.callerSessionId
            const own = (bots[''] ?? []).map((b: any) => {
              const entry: any = {
                id: b.id,
                name: b.name,
                agent: b.agent ?? 'claude',
                paused: b.paused === true,
                specialty: b.id === 'busy-bot'
                  ? 'Triage PRs, track release readiness, and keep replies concise on mobile.'
                  : b.id === 'watch-bot'
                    ? 'Concise wrist assistant for Orca.'
                    : null,
                linked: b.id === 'busy-bot' ? ['slack:#eng-alerts'] : [],
                ...(!parsed.withoutChats
                  ? {
                      chats: b.id === 'busy-bot'
                        ? {
                            count: 2,
                            home: true,
                            ...(callerSessionId === 'quiet-chat'
                              ? { current: { home: true, title: 'Checkout tests' } }
                              : callerSessionId === 'question-chat'
                                ? { current: { home: false, title: 'Which colour?' } }
                                : {})
                          }
                        : { count: 1, home: true }
                    }
                  : {})
              }
              if (b.id === 'busy-bot' && (callerSessionId === 'quiet-chat' || callerSessionId === 'question-chat')) {
                entry.self = true
              }
              return entry
            })
            const extra = parsed.allComputers
              ? (bots[SERVER] ?? []).map((b: any) => ({
                  id: b.id,
                  name: b.name,
                  agent: b.agent ?? 'claude',
                  paused: b.paused === true,
                  specialty: null,
                  linked: [],
                  server: { name: 'Other', on: 'other' }
                }))
              : []
            log(`bots roster (${own.length + extra.length}, allComputers=${Boolean(parsed.allComputers)})`)
            return reply({ bots: [...own, ...extra] })
          }
          case 'bots.chats': {
            const parsed = BotChats.parse(msg.params ?? {})
            const hostBots = bots[msg.executionHost ?? ''] ?? []
            const botId = parsed.botId ?? (parsed.callerSessionId === 'quiet-chat' || parsed.callerSessionId === 'question-chat' ? 'busy-bot' : 'busy-bot')
            const bot = hostBots.find((b: any) => b.id === botId)
            if (!bot) return fail('bot_not_found', `Bot not found: ${botId}`)
            const chats = bot.id === 'busy-bot'
              ? [
                  {
                    id: 'quiet-chat',
                    title: 'Checkout tests',
                    lastActivityAt: STARTED - 60_000,
                    lastAsked: 'Keep all checkout tests green',
                    lastSaid: 'All checks are green.',
                    home: true,
                    homeOf: { kind: 'owner' },
                    self: parsed.callerSessionId === 'quiet-chat',
                    closed: false
                  },
                  {
                    id: 'question-chat',
                    title: 'Which colour?',
                    lastActivityAt: STARTED - 120_000,
                    lastAsked: 'Which colour?',
                    lastSaid: 'Waiting for your pick.',
                    home: false,
                    self: parsed.callerSessionId === 'question-chat',
                    closed: false
                  },
                  ...(parsed.all
                    ? [
                        {
                          id: 'old-chat',
                          title: 'Old release',
                          lastActivityAt: STARTED - DAY,
                          lastAsked: null,
                          lastSaid: 'Release shipped.',
                          home: false,
                          self: false,
                          closed: true,
                          reason: 'ended'
                        }
                      ]
                    : [])
                ]
              : [
                  {
                    id: `${bot.id}-home`,
                    title: 'Home',
                    lastActivityAt: STARTED - 300_000,
                    lastAsked: null,
                    lastSaid: null,
                    home: true,
                    homeOf: { kind: 'owner' },
                    self: false,
                    closed: false
                  }
                ]
            log(`bots chats ${bot.id} (${chats.length}, all=${Boolean(parsed.all)})`)
            return reply({ bot: bot.name, chats })
          }
          case 'bots.agentChoices': {
            const parsed = BotAgentChoices.parse(msg.params ?? {})
            const choices = {
              agents: ['claude', 'codex'],
              defaultAgent: 'claude',
              newChatAgents: [
                { agent: 'claude', label: 'Claude', unavailable: null },
                { agent: 'codex', label: 'Codex', unavailable: null }
              ],
              unavailable: {}
            }
            if (parsed.proposedName === undefined) {
              log('bots agentChoices')
              return reply(choices)
            }
            const wanted = parsed.proposedName.toLowerCase()
            const nameTaken = (bots[msg.executionHost ?? ''] ?? []).some((b: any) => String(b.name).toLowerCase() === wanted)
            const offer = { botsEnabled: true, nameTaken, accountReady: true }
            log(`bots agentChoices proposedName=${parsed.proposedName} nameTaken=${nameTaken}`)
            return reply(nameTaken ? { agents: [], offer } : { ...choices, offer })
          }
          case 'bots.skillProjects.scan': {
            const parsed = BotSkillProjectsScan.parse(msg.params)
            const projects = parsed.repoIds.map((repoId: string) =>
              repoId === 'r-shop'
                ? {
                    repoId,
                    name: 'shop',
                    status: 'local',
                    skillsDir: '/dev/shop/.claude/skills',
                    skills: [{ name: 'release', description: 'Cut a release tag and verify changelog.' }]
                  }
                : { repoId, name: repoId, status: 'missing', skillsDir: null, skills: [] }
            )
            const bot = parsed.botId ? (bots[msg.executionHost ?? ''] ?? []).find((b: any) => b.id === parsed.botId) : undefined
            const own = bot
              ? {
                  skillsDir: `/Users/dev/bots/${bot.id}/skills`,
                  skills: [
                    { name: 'triage', description: 'Triage PRs and summarize failures.', folder: 'triage', loadedBy: ['claude'] }
                  ],
                  agentOnly: []
                }
              : undefined
            log(`bots skillProjects.scan (${projects.length}, bot=${bot?.id ?? 'none'})`)
            return reply(own ? { projects, own } : { projects })
          }
          case 'bots.update': {
            const { botId, updates } = BotUpdate.parse(msg.params)
            const bot = bots[msg.executionHost ?? ''].find((entry) => entry.id === botId)
            if (!bot) throw new Error('bot_not_found')
            if (updates.paused !== undefined) bot.paused = updates.paused
            if (updates.permissionMode !== undefined) bot.permissionMode = updates.permissionMode
            log(`bot ${botId} paused=${bot.paused} mode=${bot.permissionMode ?? 'default'}`)
            return reply({ bot })
          }
          case 'bots.kickoff.retry': {
            const { botId } = BotChat.parse(msg.params)
            const bot = bots[msg.executionHost ?? ''].find((entry) => entry.id === botId)
            if (!bot) throw new Error('bot_not_found')
            log(`bots kickoff retry ${botId}`)
            return reply({ retried: true })
          }
          case 'bots.chats.seen': {
            const { sessionIds } = BotChatsSeen.parse(msg.params)
            log(`chats seen ${sessionIds.join(',')}`)
            return reply({ ok: true })
          }
          case 'bots.chats.own': {
            const parsed = BotChatsOwn.parse(msg.params ?? {})
            const wanted = parsed.botIds ? new Set(parsed.botIds) : null
            const chats: Record<string, { paneKey: string; title: string }[]> = {}
            const othersWork: Record<string, any> = {}
            for (const bot of bots[msg.executionHost ?? ''] ?? []) {
              if (wanted && !wanted.has(bot.id)) continue
              chats[bot.id] = bot.id === 'busy-bot'
                ? [{ paneKey: 'question-chat', title: 'Which colour?' }]
                : []
            }
            log(`bots chats.own (${Object.keys(chats).length})`)
            return reply({ chats, othersWork })
          }
          case 'bots.avatar.read': {
            const parsed = BotAvatarRead.parse(msg.params)
            const bot = (bots[msg.executionHost ?? ''] ?? []).find((b: any) => b.id === parsed.botId)
            if (!bot) return fail('bot_not_found', `Bot not found: ${parsed.botId}`)
            if (parsed.catalogRevision !== undefined) {
              log(`bots avatar.read revision ${parsed.botId}`)
              return reply({
                revision: parsed.catalogRevision,
                epoch: parsed.catalogEpoch ?? '00000000-0000-4000-8000-000000000001'
              })
            }
            const rawPng = bot.id === 'busy-bot'
              ? BRIGHT_CYAN_PNG_DATA_URL.replace(/^data:image\/png;base64,/, '')
              : null
            log(`bots avatar.read ${parsed.botId} png=${rawPng !== null}`)
            return reply({ png: rawPng, avatar: bot.avatar ?? null })
          }
          case 'bots.share.status': {
            const { botId } = BotShareStatusParams.parse(msg.params ?? {})
            log(`bots share.status ${botId ?? 'all'}`)
            return reply({
              status: 'ok',
              value: [
                {
                  id: 'share-busy-1',
                  url: 'https://orca.dev/b/share-busy-1',
                  packageId: 'pkg-busy-1',
                  name: 'bot-busybot',
                  createdAt: new Date(STARTED - DAY).toISOString(),
                  canonical: true,
                  pinnedVersionId: 'ver-1',
                  ...(botId === 'busy-bot'
                    ? {
                        pinnedPublishedAt: new Date(STARTED - 3_600_000).toISOString(),
                        pinnedDigest: 'd'.repeat(64)
                      }
                    : {})
                }
              ]
            })
          }
          case 'bots.request.outcome': {
            const { messageId, onClient } = BotRequestOutcomeParams.parse(msg.params)
            log(`bots request.outcome ${messageId} onClient=${Boolean(onClient)}`)
            if (onClient && messageId === 'mail-client-1') {
              return reply({
                outcome: 'answered',
                answer: 'Restarted worker.',
                mailIds: [],
                chatId: null,
                botName: 'Ops Bot',
                delivered: true
              })
            }
            if (messageId === 'mail-req-1') {
              return reply({
                outcome: 'answered',
                answer: 'Checked logs — timeout came from staging DB failover.',
                mailIds: ['mail-reply-1'],
                chatId: 'quiet-chat',
                delivered: true
              })
            }
            return reply({ outcome: null, answer: null, mailIds: [], chatId: null })
          }
          case 'bots.import.sources': {
            BotImportSources.parse(msg.params ?? {})
            log('bots import.sources')
            return reply({
              sources: [
                {
                  app: 'openclaw',
                  home: '~/.openclaw',
                  bots: [
                    {
                      agent: 'research',
                      name: 'Research desk',
                      path: '~/.openclaw/workspace-research',
                      absolutePath: '/Users/dev/.openclaw/workspace-research'
                    }
                  ]
                }
              ]
            })
          }
          case 'bots.sendRunAgain': {
            const { botId, sessionId: targetSid, runId } = BotRunSendAgainParams.parse(msg.params)
            const bot = (bots[msg.executionHost ?? ''] ?? []).find((b: any) => b.id === botId)
            if (!bot) return fail('bot_not_found', `Bot not found: ${botId}`)
            if (runId !== 'run-not-started-1') return fail('invalid_argument', 'run_not_found')
            if (sentAgainRunIds.has(runId)) {
              return fail('invalid_argument', 'This run was already sent again.')
            }
            sentAgainRunIds.add(runId)
            log(`bots sendRunAgain ${botId}/${targetSid}/${runId}`)
            return reply({ sessionId: targetSid })
          }
          case 'bots.offer.answer': {
            const { botId, sessionId: targetSid, text } = BotOfferAnswerParams.parse(msg.params)
            const bot = (bots[msg.executionHost ?? ''] ?? []).find((b: any) => b.id === botId)
            if (!bot) return fail('bot_not_found', `Bot not found: ${botId}`)
            botOfferAnswersLog.push({ botId, sessionId: targetSid ?? 'home', text, at: Date.now() })
            log(`bots offer.answer ${botId}/${targetSid ?? 'home'}`)
            return reply({ sent: true })
          }
          case 'bots.chats.search': {
            const { botId, query, limit } = BotChatSearch.parse(msg.params)
            const needle = query.trim().toLowerCase()
            const all = chatTree(botId).chats.filter((c) => c.title.toLowerCase().includes(needle))
            const cap = limit ?? 15
            log(`chats search ${botId}: ${query} (${all.length})`)
            return reply({
              chats: all.slice(0, cap),
              matches: all.slice(0, cap).map((c) => ({ chatId: c.chatId, where: ['title'] })),
              more: Math.max(0, all.length - cap)
            })
          }
          case 'bots.memory.history': {
            const { botId } = BotChat.parse(msg.params)
            log(`memory history ${botId}`)
            return reply({ rows: botId === 'busy-bot' ? memoryRows : [] })
          }
          case 'bots.memory.edit': {
            const { botId, text, fact } = BotMemoryEdit.parse(msg.params)
            const line = `- ${text.trim()}`
            const folderKey = botId === 'busy-bot' ? 'folder:fw-busy' : botId === 'watch-bot' ? 'folder:fw-watch' : null
            if (fact) {
              if (folderKey && botMemoryFiles[folderKey] != null) {
                botMemoryFiles[folderKey] = botMemoryFiles[folderKey]
                  .split('\n')
                  .map((l) => (l.includes(fact) ? line : l))
                  .join('\n')
              }
              memoryRows = [{
                id: `mem-${memoryRows.length + 1}`,
                at: Date.now(),
                by: { kind: 'owner' },
                chat: null,
                change: { added: [{ line, after: null }], removed: [{ line: `- ${fact}`, after: null }] },
                undoable: true
              }, ...memoryRows]
              log(`memory reword ${botId}: ${fact} -> ${text.trim()}`)
              return reply({ alreadyInMemory: false })
            }
            const already = memoryRows.some((r) => r.change.added.some((a: any) => a.line === line))
            if (!already) {
              if (folderKey && botMemoryFiles[folderKey] != null) {
                botMemoryFiles[folderKey] = `${botMemoryFiles[folderKey].trimEnd()}\n${line}\n`
              }
              memoryRows = [{
                id: `mem-${memoryRows.length + 1}`,
                at: Date.now(),
                by: { kind: 'owner' },
                chat: null,
                change: { added: [{ line, after: null }], removed: [] },
                undoable: true
              }, ...memoryRows]
            }
            log(`memory add ${botId}: ${text.trim()}`)
            return reply({ alreadyInMemory: already })
          }
          case 'bots.memory.forget': {
            const { botId, fact } = BotMemoryForget.parse(msg.params)
            const folderKey = botId === 'busy-bot' ? 'folder:fw-busy' : botId === 'watch-bot' ? 'folder:fw-watch' : null
            if (folderKey && botMemoryFiles[folderKey] != null) {
              botMemoryFiles[folderKey] = botMemoryFiles[folderKey]
                .split('\n')
                .filter((line) => !line.includes(fact))
                .join('\n')
            }
            memoryRows = [{
              id: `mem-${memoryRows.length + 1}`,
              at: Date.now(),
              by: { kind: 'owner' },
              chat: null,
              change: { added: [], removed: [{ line: `- ${fact}`, after: null }] },
              undoable: true
            }, ...memoryRows]
            log(`memory forget ${botId}: ${fact}`)
            return reply({ ok: true })
          }
          case 'bots.memory.undo': {
            const { botId, id } = BotMemoryUndo.parse(msg.params)
            const found = memoryRows.find((r) => r.id === id && r.undoable)
            if (found) {
              found.undoable = false
              memoryRows = [{
                id: `mem-undo-${memoryRows.length + 1}`,
                at: Date.now(),
                by: { kind: 'undo', of: id },
                chat: null,
                change: { added: [], removed: found.change.added },
                undoable: false
              }, ...memoryRows]
            }
            log(`memory undo ${botId} ${id}`)
            return reply({ undone: Boolean(found) })
          }
          case 'bots.tidyUp.get': {
            const { botId } = BotTidyUpAct.parse(msg.params)
            log(`tidyUp get ${botId}`)
            return reply({ tidyUp: tidyUpState })
          }
          case 'bots.tidyUp.now': {
            const { botId } = BotTidyUpAct.parse(msg.params)
            log(`tidyUp now ${botId}`)
            tidyUpState = { ...tidyUpState, running: true }
            return reply({ started: true })
          }
          case 'bots.tidyUp.undo': {
            const { botId, rowId } = BotTidyUpUndo.parse(msg.params)
            if (tidyUpState.last?.rowId !== rowId) throw new Error('tidy_up_stale')
            const wasUndone = tidyUpState.last.undone
            tidyUpState = { ...tidyUpState, running: false, last: { ...tidyUpState.last, undone: true } }
            log(`tidyUp undo ${botId} ${rowId}`)
            return reply({ undone: !wasUndone, tidyUp: tidyUpState })
          }
          case 'bots.tools.list': {
            const { botId } = BotToolsList.parse(msg.params)
            log(`tools list ${botId}`)
            return reply({
              agent: 'claude',
              own: [
                { name: 'github', detail: 'https://api.githubcopilot.com/mcp/', remote: true },
                { name: 'stripe', detail: 'https://mcp.stripe.com', remote: true, keyMissing: true }
              ],
              inherited: [
                { name: 'filesystem', plugin: false },
                { name: 'playwright', plugin: true }
              ],
              hostMcpServers: botHostMcpEnabled
            })
          }
          case 'bots.tools.problems': {
            const { botId, scope } = BotToolProblems.parse(msg.params)
            log(`tools problems ${botId} (${scope ?? 'all'})`)
            return reply({
              problems: {
                stripe: { kind: 'sign-in', reason: 'lost-login', detail: 'Token missing' }
              }
            })
          }
          case 'bots.tools.setHostMcpServers': {
            const { botId, enabled } = BotToolsSetHostMcpServers.parse(msg.params)
            botHostMcpEnabled = enabled
            log(`tools hostMcp ${botId}=${enabled}`)
            return reply({ hostMcpServers: enabled })
          }
          case 'bots.tools.details': {
            const { botId, name } = BotToolTarget.parse(msg.params)
            const urls: Record<string, string> = {
              github: 'https://api.githubcopilot.com/mcp/',
              stripe: 'https://mcp.stripe.com'
            }
            if (!(name in urls)) {
              return fail('tool_gone', `Tool not found: ${name}`)
            }
            log(`tools details ${botId ?? 'busy-bot'}/${name}`)
            return reply({
              version: 'b'.repeat(64),
              server: {
                name,
                url: urls[name],
                transport: 'http',
                headers: [{ key: 'Authorization', configured: true }]
              }
            })
          }
          case 'bots.tools.context': {
            const { botId } = BotToolsList.parse(msg.params)
            const resolved = botId ?? 'busy-bot'
            log(`tools context ${resolved}`)
            return reply({
              folder: `/Users/dev/bots/${resolved}`,
              platform: process.platform,
              agent: 'claude'
            })
          }
          case 'bots.tools.cancelProblems': {
            const { botId } = BotToolsList.parse(msg.params)
            log(`tools cancelProblems ${botId ?? 'busy-bot'}`)
            return reply({ cancelled: true })
          }
          case 'bots.tools.signInStatus': {
            const { botId, name } = BotToolTarget.parse(msg.params)
            const key = `${botId ?? 'busy-bot'}:${name}`
            const status = botToolSignInStatuses[key] ?? 'none'
            log(`tools signInStatus ${key}=${status}`)
            return reply({ status })
          }
          case 'bots.groups.list': {
            assertNoParams('bots.groups.list', msg.params)
            log('groups list')
            return reply({ groups: [groupRecord(), ...extraGroups] })
          }
          case 'bots.groups.create': {
            const { name, botIds } = BotGroupCreate.parse(msg.params)
            const id = `grp-${extraGroups.length + 2}`
            const created = {
              id,
              name,
              hostId: 'local',
              revision: 1,
              folder: id,
              folderWorkspaceId: `folder:${id}`,
              createdAt: Date.now(),
              members: botIds.map((botId: string, i: number) => ({ botId, sessionId: `${id}-s-${i + 1}` })),
              threads: [],
              replyMode: { kind: 'all' }
            }
            extraGroups = [...extraGroups, created]
            groupMessagesByRoom[`${id}:main`] = []
            log(`groups create ${name} (${botIds.length} bots)`)
            return reply({ group: created })
          }
          case 'bots.groups.read': {
            const { groupId, threadId } = BotGroupRead.parse(msg.params)
            const found = groupId === 'grp-launch' ? groupRecord() : extraGroups.find((g) => g.id === groupId)
            if (!found) throw new Error('group_not_found')
            const room = groupId === 'grp-launch' ? (threadId ?? 'main') : `${groupId}:${threadId ?? 'main'}`
            log(`groups read ${groupId} (${threadId ?? 'main'})`)
            return reply({ group: found, messages: groupMessagesByRoom[room] ?? [], hasMore: false })
          }
          case 'bots.groups.send': {
            const { groupId, threadId, messageId, text } = BotGroupSend.parse(msg.params)
            if (groupId !== 'grp-launch') throw new Error('group_not_found')
            const room = threadId ?? 'main'
            const prev = groupMessagesByRoom[room] ?? []
            const msgRow = {
              id: messageId,
              groupId,
              ...(threadId ? { threadId } : {}),
              sequence: prev.length + 1,
              author: { kind: 'owner' },
              text,
              createdAt: Date.now(),
              turns: [
                { operationId: `op-${messageId}`, botId: 'watch-bot', botName: 'Watch', avatar: null, agent: 'claude', sessionId: 'gs-1', reply: `On it: ${text}`, outcome: 'completed' }
              ]
            }
            groupMessagesByRoom[room] = [...prev, msgRow]
            if (threadId) {
              const t = groupThreads.find((entry) => entry.id === threadId)
              if (t && !t.title) t.title = text.slice(0, 60)
            }
            log(`groups send ${groupId} (${room}): ${text}`)
            return reply({ message: msgRow })
          }
          case 'bots.groups.stop': {
            const { groupId, threadId } = BotGroupStop.parse(msg.params)
            if (groupId !== 'grp-launch') throw new Error('group_not_found')
            log(`groups stop ${groupId} (${threadId ?? 'main'})`)
            return reply({ results: [] })
          }
          case 'bots.groups.newThread': {
            const { groupId } = BotGroupNewThread.parse(msg.params)
            if (groupId !== 'grp-launch') throw new Error('group_not_found')
            const threadId = `th-${groupThreads.length + 1}`
            groupThreads = [
              ...groupThreads,
              {
                id: threadId,
                createdAt: Date.now(),
                members: [
                  { botId: 'watch-bot', sessionId: `gs-${threadId}-1` },
                  { botId: 'busy-bot', sessionId: `gs-${threadId}-2` }
                ]
              }
            ]
            groupMessagesByRoom[threadId] = []
            log(`groups newThread ${groupId} -> ${threadId}`)
            return reply({ group: groupRecord(), threadId })
          }
          case 'bots.groups.renameThread': {
            const { groupId, threadId, title } = BotGroupRenameThread.parse(msg.params)
            if (groupId !== 'grp-launch') throw new Error('group_not_found')
            const found = groupThreads.find((t) => t.id === threadId)
            if (!found) throw new Error('thread_not_found')
            found.title = title
            log(`groups renameThread ${groupId}/${threadId} -> ${title}`)
            return reply({ group: groupRecord() })
          }
          case 'bots.groups.update': {
            const { groupId, replyMode } = BotGroupUpdate.parse(msg.params)
            if (groupId === 'grp-launch') {
              if (replyMode) launchReplyMode = replyMode
              launchRevision += 1
              log(`groups update ${groupId} replyMode=${launchReplyMode.kind}`)
              return reply({ group: groupRecord() })
            }
            const found = extraGroups.find((g) => g.id === groupId)
            if (!found) throw new Error('group_not_found')
            if (replyMode) found.replyMode = replyMode
            found.revision += 1
            log(`groups update ${groupId} replyMode=${found.replyMode?.kind}`)
            return reply({ group: found })
          }
          case 'bots.groups.delete': {
            const { groupId } = BotGroupDelete.parse(msg.params)
            const before = extraGroups.length
            extraGroups = extraGroups.filter((g) => g.id !== groupId)
            if (extraGroups.length === before && groupId !== 'grp-launch') throw new Error('group_not_found')
            log(`groups delete ${groupId}`)
            return reply({ deleted: true })
          }
          case 'bots.groups.turnRows': {
            const { groupId, threadId, operationId } = BotGroupTurnRows.parse(msg.params)
            const found = groupId === 'grp-launch' ? groupRecord() : extraGroups.find((g) => g.id === groupId)
            if (!found) throw new Error('group_not_found')
            const room = groupId === 'grp-launch' ? (threadId ?? 'main') : `${groupId}:${threadId ?? 'main'}`
            const messages = groupMessagesByRoom[room] ?? []
            const turn = messages.flatMap((m: any) => m.turns ?? []).find((t: any) => t.operationId === operationId)
            const items = turn
              ? [
                  {
                    id: `ti-${operationId}`,
                    sequence: 1,
                    body: {
                      kind: 'message',
                      role: 'assistant',
                      blocks: [{ type: 'text', text: turn.reply ?? 'Completed.' }]
                    }
                  }
                ]
              : []
            log(`groups turnRows ${groupId}/${operationId} (${items.length})`)
            return reply({ items })
          }
          case 'bots.groups.reorder': {
            const { groupId, sidebarOrder } = BotGroupReorder.parse(msg.params)
            if (groupId === 'grp-launch') {
              launchSidebarOrder = sidebarOrder
            } else {
              const found = extraGroups.find((g) => g.id === groupId)
              if (!found) throw new Error('group_not_found')
              found.sidebarOrder = sidebarOrder
            }
            log(`groups reorder ${groupId}=${sidebarOrder}`)
            return reply({ ok: true })
          }
          case 'aiVault.listSessions': {
            const parsed = AiVaultListSessionsParams.parse(msg.params ?? {})
            const list = parsed.limit != null ? fakeVaultSessions.slice(0, parsed.limit) : fakeVaultSessions
            log(`aiVault list (${list.length})`)
            return reply({ sessions: list, issues: [] })
          }
          case 'aiVault.searchSessions': {
            const parsed = AiVaultSearchRequestSchema.parse(msg.params)
            const q = parsed.query.trim().toLowerCase()
            const hits = fakeVaultSessions
              .filter((s) => !q || s.title.toLowerCase().includes(q) || s.previewMessages.some((m) => m.text.toLowerCase().includes(q)))
              .map((s) => ({
                accountHome: null,
                agent: s.agent,
                sessionId: s.sessionId,
                title: s.title,
                cwd: s.cwd,
                branch: s.branch,
                updatedAt: s.updatedAt,
                messageCount: s.messageCount,
                score: 0.95,
                source: { presence: 'present', filePath: s.filePath },
                evidence: {
                  snippet: s.previewMessages.at(-1)?.text ?? s.title,
                  role: 'assistant',
                  timestamp: s.updatedAt
                },
                resumeCommand: s.resumeCommand,
                ...(s.structuredSession ? { structuredSession: s.structuredSession } : {})
              }))
            log(`aiVault search "${parsed.query}" (${hits.length})`)
            return reply({
              kind: 'results',
              hits,
              page: { cursor: null, hasMore: false },
              generation: 1,
              truncated: { candidates: false, snippets: 0, query: false, freshness: false },
              durationMs: 4
            })
          }
          case 'aiVault.searchStatus': {
            AiVaultSearchStatusRequestSchema.parse(msg.params ?? {})
            log('aiVault searchStatus')
            return reply({
              enabled: true,
              phase: 'current',
              filesIndexed: 42,
              filesDue: 0,
              filesFailed: 0,
              messagesIndexed: 318,
              degradedRoots: [],
              lastReconcileAt: STARTED - 60_000,
              lastSweepCompletedAt: STARTED - 120_000,
              generation: 1
            })
          }
          case 'aiVault.prepareSessionResume': {
            const parsed = AiVaultPrepareSessionResumeParams.parse(msg.params)
            if ('sourceChat' in parsed) {
              log(`aiVault prepareSessionResume fork ${parsed.sourceChat.sessionId}`)
              return reply({
                useRealCodexHome: false,
                cliForkSource: {
                  agent: 'claude',
                  sessionId: parsed.sourceChat.sessionId,
                  filePath: '/Users/dev/.claude/projects/shop/coder-session-1.jsonl',
                  cwd: '/dev/shop',
                  codexHome: null,
                  executionHostPlatform: process.platform,
                  sourceAgent: 'claude'
                }
              })
            }
            log(`aiVault prepareSessionResume ${parsed.agent}/${parsed.sessionId ?? ''}`)
            return reply({ useRealCodexHome: false })
          }
          case 'webhooks.list': {
            const { botId } = WebhooksList.parse(msg.params)
            const hooks = fakeWebhooks.filter((h) => h.botId === botId)
            log(`webhooks list ${botId} (${hooks.length})`)
            return reply({ hooks })
          }
          case 'webhooks.card': {
            const { hookId } = WebhookCard.parse(msg.params)
            const hook = fakeWebhooks.find((h) => h.hookId === hookId)
            if (!hook) return fail('webhook_not_found', `Webhook not found: ${hookId}`)
            log(`webhooks card ${hookId}`)
            return reply({
              hookId: hook.hookId,
              botId: hook.botId,
              automationId: hook.automationId,
              state: hook.state,
              url: hook.url,
              adapter: hook.adapter,
              lastCall: hook.lastCall,
              host: hook.host,
              automationName: hook.automationName,
              deletesAutomation: false,
              resultsTo: hook.resultsTo,
              filters: hook.filters,
              pendingCalls: hook.pendingCalls,
              keyGeneration: hook.keyGeneration,
              previousKeyExpiresAt: hook.previousKeyExpiresAt
            })
          }
          case 'webhooks.calls': {
            const { hookId } = WebhookCalls.parse(msg.params)
            const calls = fakeWebhookCalls[hookId] ?? []
            log(`webhooks calls ${hookId} (${calls.length})`)
            return reply({ calls })
          }
          case 'webhooks.pause': {
            const { hookId, paused } = WebhookPause.parse(msg.params)
            const hook = fakeWebhooks.find((h) => h.hookId === hookId)
            if (!hook) throw new Error('webhook_not_found')
            hook.state = paused ? 'paused' : 'live'
            log(`webhooks pause ${hookId}=${paused}`)
            return reply({ ok: true })
          }
          case 'bots.access.list': {
            assertNoParams('bots.access.list', msg.params)
            log(`access list (${fakeAccessRequests.length})`)
            return reply({ ok: true, value: fakeAccessRequests })
          }
          case 'bots.access.decide': {
            const { requestId, decision } = BotAccessDecide.parse(msg.params)
            const found = fakeAccessRequests.some((r) => r.requestId === requestId)
            if (!found) return reply({ ok: false, error: 'expired' })
            fakeAccessRequests = fakeAccessRequests.filter((r) => r.requestId !== requestId)
            log(`access decide ${requestId}=${decision}`)
            return reply({ ok: true })
          }
          case 'pairedServerAsks.list': {
            const { botId } = PairedServerAskListParams.parse(msg.params ?? {})
            const hostBotIds = new Set((bots[msg.executionHost ?? ''] ?? []).map((b) => b.id))
            const cards = fakePairedAsks.filter((c) => hostBotIds.has(c.botId) && (!botId || c.botId === botId))
            log(`pairedServerAsks list (${cards.length})`)
            return reply({ cards })
          }
          case 'standin.resetPairedAsks':
            assertNoParams('standin.resetPairedAsks', msg.params)
            fakePairedAsks = initialPairedAsks()
            return reply({})
          case 'pairedServerAsks.decide': {
            const { messageId, decision } = PairedServerAskDecideParams.parse(msg.params)
            const found = fakePairedAsks.some((c) => c.messageId === messageId)
            if (!found) return reply({ decided: false })
            fakePairedAsks = fakePairedAsks.filter((c) => c.messageId !== messageId)
            log(`pairedServerAsks decide ${messageId}=${decision}`)
            return reply({ decided: true })
          }
          case 'pairedServerAsks.servers': {
            PairedServerServersParams.parse(msg.params ?? {})
            const servers = [
              { environmentId: 'env-build', serverName: 'Build Box', serverKey: 'SHA256:buildbox123', platform: 'linux', access: 'allowed', supported: true },
              { environmentId: 'env-staging', serverName: 'Staging Mac', serverKey: 'SHA256:staging456', platform: 'darwin', access: null, supported: true, sharedAgentName: 'Ops Bot' }
            ]
            log(`pairedServerAsks servers (${servers.length})`)
            return reply({ servers })
          }
          case 'ssh.listTargetSummaries': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('ssh.listTargetSummaries expects no params')
            }
            if (sshSummariesMissing) {
              return fail('method_not_found', 'Method not found: ssh.listTargetSummaries')
            }
            log('ssh listTargetSummaries')
            return reply({ targets: sshTargetSummaryRows() })
          }
          case 'ssh.listTargets': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('ssh.listTargets expects no params')
            }
            log('ssh listTargets')
            return reply({ targets: sshTargetSummaryRows() })
          }
          case 'ssh.listRemovedTargetLabels': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('ssh.listRemovedTargetLabels expects no params')
            }
            log('ssh listRemovedTargetLabels')
            return reply({ labels: { 'ssh-old': 'Retired staging box' } })
          }
          case 'standin.setSshSummariesMissing': {
            const p = assertAllowedParams('standin.setSshSummariesMissing', msg.params, ['missing'])
            const missing = p.missing
            if (typeof missing !== 'boolean') {
              throw new Error('standin.setSshSummariesMissing requires boolean missing')
            }
            sshSummariesMissing = missing
            return reply({ missing })
          }
          case 'ssh.getState': {
            const { targetId } = SshTarget.parse(msg.params)
            log(`ssh getState ${targetId}`)
            return reply({ state: sshTargetStates[targetId] ?? null })
          }
          case 'ssh.connect': {
            const { targetId, automatic } = SshConnect.parse(msg.params)
            log(`ssh connect ${targetId} automatic=${automatic === true}`)
            const current = sshTargetStates[targetId]
            if (!current) throw new Error('ssh_target_not_found')
            if (current.status === 'auth-failed') {
              const authFailed = {
                ...current,
                status: 'auth-failed',
                error: 'SSH authentication failed'
              }
              sshTargetStates[targetId] = authFailed
              return reply({ state: authFailed })
            }
            const connected = {
              ...current,
              status: 'connected',
              error: null,
              reconnectAttempt: 0
            }
            sshTargetStates[targetId] = connected
            return reply({ state: connected })
          }
          case 'standin.resetSsh':
            assertNoParams('standin.resetSsh', msg.params)
            resetSsh()
            return reply({})
          case 'managedServer.status': {
            const { selector, skipTerminalCensus } = ManagedServerStatus.parse(msg.params)
            if (!isProdManagedServerSelector(selector)) throw new Error(`Unknown environment: ${selector}`)
            log(`managedServer status ${selector} skipTerminalCensus=${skipTerminalCensus === true}`)
            return reply({
              environmentId: 'env-prod',
              sshTargetId: 'ssh-prod',
              activeVersion: managedServerActiveVersion,
              previousVersion: managedServerPreviousVersion,
              activatedAt: new Date(STARTED - 3_600_000).toISOString(),
              rollbackAvailable: true,
              recovery: null,
              terminals: skipTerminalCensus
                ? {
                    liveSessions: null,
                    startedSinceActivation: null,
                    daemonProtocolVersion: null
                  }
                : {
                    liveSessions: 1,
                    startedSinceActivation: 1,
                    daemonProtocolVersion: 1,
                    inProcessSessions: 0,
                    liveRelays: 0,
                    chatSessions: 0
                  },
              migration: null,
              deferredUpdate: managedServerDeferredUpdate,
              activeAppVersion: managedServerActiveVersion,
              availableUpdate: managedServerActiveVersion === '0.9.5' ? null : '0.9.5'
            })
          }
          case 'managedServer.update': {
            const { selector, force, endInProcessTerminals, pastLiveTerminals } = ManagedServerUpdate.parse(msg.params)
            if (!isProdManagedServerSelector(selector)) throw new Error(`Unknown environment: ${selector}`)
            if (force === true || endInProcessTerminals === true) {
              return fail('managed_server_update_option_not_allowed', 'managed_server_update_option_not_allowed')
            }
            if (fakeManagedDefer && !pastLiveTerminals) {
              const reasonByCode: Record<string, string> = {
                orcad_update_terminals_running: '2 live terminals running',
                orcad_update_terminal_census_unavailable: 'Could not check live terminals',
                orcad_update_chats_running: '2 active chats running',
                orcad_update_chats_uncounted: 'Could not count active chats'
              }
              const deferral = {
                outcome: 'deferred',
                candidateVersion: '0.9.5',
                code: fakeManagedDeferCode,
                reason: reasonByCode[fakeManagedDeferCode] ?? 'Update deferred',
                forceable: true,
                ...(fakeManagedDeferCode === 'orcad_update_terminals_running' ? { liveTerminals: 2 } : {})
              }
              managedServerDeferredUpdate = { ...deferral, deferredAt: new Date().toISOString() }
              log(`managedServer update ${selector} deferred (${fakeManagedDeferCode})`)
              return reply(deferral)
            }
            managedServerPreviousVersion = managedServerActiveVersion
            managedServerActiveVersion = '0.9.5'
            managedServerDeferredUpdate = null
            log(`managedServer update ${selector} -> ${managedServerActiveVersion}${pastLiveTerminals ? ' (pastLiveTerminals)' : ''}`)
            return reply({
              outcome: 'updated',
              environment: prodManagedServerEnvironment(),
              activeVersion: managedServerActiveVersion
            })
          }
          case 'standin.setManagedServerDefer': {
            const p = assertAllowedParams('standin.setManagedServerDefer', msg.params, ['defer', 'code'])
            if (typeof p.defer !== 'boolean') {
              throw new Error('standin.setManagedServerDefer requires boolean defer')
            }
            if (p.code !== undefined) {
              if (typeof p.code !== 'string' || !p.code.trim()) {
                throw new Error('standin.setManagedServerDefer code must be a non-empty string')
              }
              fakeManagedDeferCode = p.code
            } else {
              fakeManagedDeferCode = 'orcad_update_terminals_running'
            }
            fakeManagedDefer = p.defer
            return reply({})
          }
          case 'standin.resetManagedServer':
            assertNoParams('standin.resetManagedServer', msg.params)
            resetManagedServer()
            return reply({})
          case 'diagnostics.memory': {
            const params = DiagnosticsMemoryParams.parse(msg.params)
            const includeAgents = params.includeAgents === true
            log(`diagnostics memory includeAgents=${includeAgents}`)
            return reply({
              app: {
                cpu: 12.4,
                memory: 612 * 1024 * 1024,
                main: { cpu: 3.1, memory: 210 * 1024 * 1024 },
                renderer: { cpu: 8.5, memory: 340 * 1024 * 1024 },
                other: { cpu: 0.8, memory: 62 * 1024 * 1024 },
                history: [580e6, 612e6]
              },
              worktrees: [
                {
                  worktreeId: 'w1',
                  worktreeName: 'checkout-app',
                  repoId: 'r-shop',
                  repoName: 'shop',
                  cpu: includeAgents ? 10.6 : 4.2,
                  memory: 420 * 1024 * 1024,
                  sessions: [{ sessionId: 'term_1', paneKey: 'term_1', pid: 41201, cpu: 4.2, memory: 160 * 1024 * 1024 }],
                  ...(includeAgents ? { chats: [{ agentSessionId: 'question-chat', agent: 'claude', name: 'Checkout tests', cpu: 6.4, memory: 260 * 1024 * 1024 }] } : {}),
                  history: [400 * 1024 * 1024, 420 * 1024 * 1024]
                },
                {
                  worktreeId: 'w2',
                  worktreeName: 'watch-client',
                  repoId: 'r-watch',
                  repoName: 'dartfish',
                  cpu: includeAgents ? 5.1 : 1.9,
                  memory: 195 * 1024 * 1024,
                  sessions: [{ sessionId: 'term_2', paneKey: 'term_2', pid: 41202, cpu: 1.9, memory: 75 * 1024 * 1024 }],
                  ...(includeAgents ? { chats: [{ agentSessionId: 'watch-chat', agent: 'codex', name: 'Round 71 watch UI', cpu: 3.2, memory: 120 * 1024 * 1024 }] } : {}),
                  history: [185 * 1024 * 1024, 195 * 1024 * 1024]
                }
              ],
              ...(includeAgents ? { agentProcesses: { cpu: 18.2, memory: 840 * 1024 * 1024 } } : {}),
              host: {
                totalMemory: 32 * 1024 * 1024 * 1024,
                freeMemory: 9 * 1024 * 1024 * 1024,
                availableMemory: 12 * 1024 * 1024 * 1024,
                availableMemorySource: 'memory-pressure',
                usedMemory: 20 * 1024 * 1024 * 1024,
                memoryUsagePercent: 62.5,
                cpuCoreCount: 10,
                loadAverage1m: 1.85
              },
              processMemoryMetric: 'footprint',
              totalCpu: 30.6,
              totalMemory: includeAgents ? 2_067_000_000 : 1_227_000_000,
              collectedAt: Date.now()
            })
          }
          case 'stats.summary':
            assertNoParams('stats.summary', msg.params)
            log('stats summary')
            return reply({
              totalAgentsSpawned: 42,
              totalPRsCreated: 11,
              totalAgentTimeMs: 14_700_000,
              firstEventAt: STARTED - 86_400_000 * 14
            })
          case 'updater.getStatus':
            assertNoParams('updater.getStatus', msg.params)
            log('updater getStatus')
            return reply(updaterSnapshot())
          case 'updater.check': {
            UpdaterCheckParams.parse(msg.params ?? {})
            log('updater check')
            return reply(updaterSnapshot())
          }
          case 'updater.download':
            assertNoParams('updater.download', msg.params)
            log('updater download')
            fakeUpdaterState = 'downloaded'
            return reply(updaterSnapshot())
          case 'updater.install': {
            const { expectedVersion } = UpdaterInstallParams.parse(msg.params ?? {})
            const targetVersion = fakeUpdaterState === 'downloaded' ? fakeUpdaterVersion : undefined
            if (expectedVersion !== undefined && targetVersion !== expectedVersion) {
              return fail('remote_update_version_mismatch', 'remote_update_version_mismatch')
            }
            if (fakeUpdaterState !== 'downloaded') {
              return fail('invalid_argument', 'No downloaded update is ready to install')
            }
            log(`updater install ${fakeUpdaterVersion}${expectedVersion ? ` (expected=${expectedVersion})` : ''}`)
            return reply({
              accepted: true,
              fromVersion: '0.9.4',
              targetVersion: fakeUpdaterVersion,
              runtimeId: 'fake-runtime'
            })
          }
          case 'standin.setUpdaterState': {
            const p = assertAllowedParams('standin.setUpdaterState', msg.params, ['state', 'version'])
            const next = p.state
            if (next !== 'idle' && next !== 'available' && next !== 'downloaded') {
              throw new Error(`Invalid updater state: ${String(next)}`)
            }
            if (p.version !== undefined) {
              if (typeof p.version !== 'string' || !p.version.trim()) {
                throw new Error(`Invalid updater version: ${String(p.version)}`)
              }
              fakeUpdaterVersion = p.version.trim()
            }
            fakeUpdaterState = next
            return reply({})
          }
          case 'standin.resetUpdater':
            assertNoParams('standin.resetUpdater', msg.params)
            fakeUpdaterState = 'downloaded'
            fakeUpdaterVersion = '0.9.5'
            return reply({})
          case 'updater.restartImpact':
            assertNoParams('updater.restartImpact', msg.params)
            log('updater restartImpact')
            return reply({
              chats: [{ sessionId: 'question-chat', agent: 'claude', worktreeId: 'w1', title: 'Checkout tests' }],
              terminalPtyIds: ['pty-1'],
              plainSshTerminals: []
            })
          case 'ui.get':
            assertNoParams('ui.get', msg.params)
            return reply(uiPayload())
          case 'ui.setWorkspaceNotificationMuted': {
            const { worktreeId, muted } = UiSetWorkspaceNotificationMuted.parse(msg.params)
            if (muted) mutedWorktrees.add(worktreeId)
            else mutedWorktrees.delete(worktreeId)
            log(`ui mute ${worktreeId}=${muted}`)
            return reply(uiPayload())
          }
          case 'standin.resetUiMutes':
            assertNoParams('standin.resetUiMutes', msg.params)
            mutedWorktrees.clear()
            return reply({})
          case 'agentCliUpdate.check': {
            AgentCliUpdateCheckParams.parse(msg.params ?? {})
            log('agentCliUpdate check')
            return reply({
              updates: [
                {
                  agent: 'claude',
                  installedVersion: '2.1.0',
                  latestVersion: '2.1.4',
                  command: 'npm i -g @anthropic-ai/claude-code',
                  runnable: true
                }
              ],
              current: ['codex']
            })
          }
          case 'agentCliUpdate.run': {
            const { agent } = AgentCliUpdateRunParams.parse(msg.params)
            log(`agentCliUpdate run ${agent}`)
            return reply(fakeCliUpdateResult)
          }
          case 'standin.setCliUpdateResult': {
            const p = assertAllowedParams('standin.setCliUpdateResult', msg.params, ['ok', 'output', 'command'])
            if (p.ok === true && p.output === undefined && p.command === undefined) {
              fakeCliUpdateResult = { ok: true }
            } else if (p.ok === false && typeof p.output === 'string') {
              if (p.command !== undefined && p.command !== null && typeof p.command !== 'string') {
                throw new Error('standin.setCliUpdateResult command must be a string or null')
              }
              fakeCliUpdateResult = {
                ok: false,
                output: p.output,
                ...(typeof p.command === 'string' ? { command: p.command } : {})
              }
            } else {
              throw new Error('standin.setCliUpdateResult requires { ok: true } or { ok: false, output: string, command?: string }')
            }
            return reply({})
          }
          case 'standin.resetCliUpdate':
            assertNoParams('standin.resetCliUpdate', msg.params)
            resetCliUpdate()
            return reply({})
          case 'gitlab.todos': {
            const params = RepoReadWithWslWake.parse(msg.params)
            log(`gitlab todos ${params.repo}`)
            return reply([
              { id: 101, actionName: 'review_requested', targetType: 'MergeRequest', targetIid: 77, targetTitle: 'Add timeout retries', targetUrl: 'https://gitlab.example/dev/shop/-/merge_requests/77', projectPath: 'dev/shop', authorUsername: 'maya', authorAvatarUrl: '', updatedAt: new Date(STARTED - 120_000).toISOString(), state: 'pending' },
              { id: 102, actionName: 'assigned', targetType: 'Issue', targetIid: 12, targetTitle: 'Fix retry backoff', targetUrl: 'https://gitlab.example/dev/shop/-/issues/12', projectPath: 'dev/shop', authorUsername: 'sam', authorAvatarUrl: '', updatedAt: new Date(STARTED - 300_000).toISOString(), state: 'pending' }
            ])
          }
          case 'gitlab.listWorkItems': {
            const params = GitLabWorkItemsList.parse(msg.params)
            log(`gitlab listWorkItems ${params.repo}`)
            const needle = params.query?.trim().toLowerCase() ?? ''
            const items = fakeGitLabWorkItems(params.repo).filter((item) => {
              if (params.state && params.state !== 'all' && item.state !== params.state) return false
              if (needle) {
                return item.title.toLowerCase().includes(needle) || String(item.number).includes(needle)
              }
              return true
            })
            return reply({
              items,
              page: params.page ?? 1,
              perPage: params.perPage ?? 20,
              totalCount: items.length,
              totalPages: 1
            })
          }
          case 'gitlab.workItemDetails': {
            const params = GitLabWorkItemDetails.parse(msg.params)
            log(`gitlab workItemDetails ${params.type} ${params.iid}`)
            const match = fakeGitLabWorkItems(params.repo).find((entry) => entry.type === params.type && entry.number === params.iid)
            if (!match) return reply(null)
            const { repoId: _repoId, ...item } = match
            if (params.type === 'mr' && params.iid === 77) {
              const failed = fakeGitLabJob901Status === 'failed'
              return reply({
                item,
                body: 'Adds configurable timeout retries for outbound HTTP calls.\n\n- Retries transient 5xx responses up to 3 times.\n- Respects cancellation deadlines.',
                comments: getGitLabMr77Comments().map((comment) =>
                  comment.threadId === 'disc-1' ? { ...comment, isResolved: fakeGitLabDisc1Resolved } : comment
                ),
                pipeline: {
                  id: 500,
                  status: failed ? 'failed' : 'running',
                  checkStatus: failed ? 'failure' : 'pending',
                  ref: 'feat/gitlab-mr'
                },
                pipelineJobs: fakeGitLabPipelineJobs(),
                reviewers: resolveGitLabReviewers(fakeGitLabMr77ReviewerIds),
                approvalState: { approvalsRequired: 1, approvalsLeft: 1, approvedBy: [], rules: [] }
              })
            }
            if (params.type === 'mr' && params.iid === 78) {
              return reply({
                item,
                body: 'Streams live diff chunks to the watch client for large merge requests.',
                comments: [],
                reviewers: resolveGitLabReviewers(fakeGitLabMr78ReviewerIds),
                approvalState: { approvalsRequired: 1, approvalsLeft: 1, approvedBy: [], rules: [] }
              })
            }
            if (params.type === 'issue' && params.iid === 12) {
              return reply({
                item,
                body: 'Exponential retry backoff resets to zero after a timeout error.',
                comments: [
                  { id: 9201, author: 'sam', authorAvatarUrl: '', body: 'Reproduced locally with `go test -run TestRetryBackoff`.', createdAt: new Date(STARTED - 180_000).toISOString(), url: 'https://gitlab.example/dev/shop/-/issues/12#note_9201' }
                ],
                assignees: ['sam']
              })
            }
            if (params.type === 'issue') {
              const extra = fakeGitLabExtraIssues.find((entry) => entry.number === params.iid)
              if (extra) {
                return reply({
                  item,
                  body: extra.body,
                  comments: [],
                  assignees: []
                })
              }
            }
            return reply(null)
          }
          case 'gitlab.workItemByPath': {
            const params = GitLabWorkItemByPath.parse(msg.params)
            log(`gitlab workItemByPath ${params.host}/${params.path} ${params.type} ${params.iid}`)
            if (params.host !== fakeGitLabProjectRef.host || params.path !== fakeGitLabProjectRef.path) {
              return reply(null)
            }
            const match = fakeGitLabWorkItems(params.repo).find(
              (entry) => entry.type === params.type && entry.number === params.iid
            )
            return reply(match ?? null)
          }
          case 'gitlab.jobTrace': {
            const params = GitLabJobTrace.parse(msg.params)
            log(`gitlab jobTrace ${params.jobId} excerpt=${Boolean(params.logExcerpt)}`)
            if (params.jobId === 901) {
              return reply({
                ok: true,
                trace: 'Running go test ./...\n--- FAIL: TestRetryBackoff (0.12s)\n    retry_test.go:42: expected 3 attempts, got 1\nFAIL\nexit status 1'
              })
            }
            if (params.jobId === 902) {
              return reply({ ok: true, trace: 'Build succeeded in 18.2s\n' })
            }
            return reply({ ok: false, error: 'Job not found' })
          }
          case 'gitlab.retryJob': {
            const params = GitLabRetryJob.parse(msg.params)
            log(`gitlab retryJob ${params.jobId}`)
            if (params.jobId === 901) {
              fakeGitLabJob901Status = 'pending'
              return reply({ ok: true, job: fakeGitLabPipelineJobs()[0] })
            }
            return reply({ ok: false, error: 'Job not retryable' })
          }
          case 'standin.resetGitLabJobs':
            assertNoParams('standin.resetGitLabJobs', msg.params)
            resetGitLabJobs()
            return reply({})
          case 'gitlab.mergeMR': {
            const params = MergeMr.parse(msg.params)
            log(`gitlab mergeMR ${params.iid}`)
            if (params.iid === 77) {
              fakeGitLabMr77State = 'merged'
              return reply({ ok: true })
            }
            return reply({ ok: false, error: 'MR not found' })
          }
          case 'gitlab.listAssignableUsers': {
            const params = RepoReadWithWslWake.parse(msg.params)
            log(`gitlab listAssignableUsers ${params.repo}`)
            return reply(fakeGitLabAssignableUsers)
          }
          case 'gitlab.updateMR': {
            const params = UpdateMr.parse(msg.params)
            log(`gitlab updateMR ${params.iid}`)
            const target = params.iid === 77
              ? {
                  getState: () => fakeGitLabMr77State,
                  setState: (s: 'opened' | 'closed' | 'merged' | 'draft') => { fakeGitLabMr77State = s },
                  getTitle: () => fakeGitLabMr77Title,
                  setTitle: (t: string) => { fakeGitLabMr77Title = t }
                }
              : params.iid === 78
                ? {
                    getState: () => fakeGitLabMr78State,
                    setState: (s: 'opened' | 'closed' | 'merged' | 'draft') => { fakeGitLabMr78State = s },
                    getTitle: () => fakeGitLabMr78Title,
                    setTitle: (t: string) => { fakeGitLabMr78Title = t }
                  }
                : null
            if (!target) return reply({ ok: false, error: 'MR not found' })
            if (params.updates.readyForReview && params.updates.title !== undefined) {
              return reply({
                ok: false,
                error: 'Cannot update the title while marking a merge request ready',
                errorCode: 'gitlab.readyTitleConflict'
              })
            }
            if (params.updates.readyForReview) {
              if (target.getState() === 'draft') target.setState('opened')
              target.setTitle(target.getTitle().replace(GITLAB_DRAFT_TITLE_PREFIX, ''))
            }
            if (params.updates.title !== undefined) {
              const trimmed = params.updates.title.trim()
              if (!trimmed) {
                return reply({ ok: false, error: 'Title is required', errorCode: 'titleRequired' })
              }
              target.setTitle(trimmed)
            }
            return reply({ ok: true })
          }
          case 'gitlab.updateMRReviewers': {
            const params = UpdateMrReviewers.parse(msg.params)
            log(`gitlab updateMRReviewers ${params.iid} [${params.reviewerIds.join(',')}]`)
            const uniqueValidIds = [...new Set<number>(params.reviewerIds)].filter((id) =>
              fakeGitLabAssignableUsers.some((u) => u.id === id)
            )
            if (params.iid === 77) {
              fakeGitLabMr77ReviewerIds = uniqueValidIds
              return reply({ ok: true, reviewers: resolveGitLabReviewers(fakeGitLabMr77ReviewerIds) })
            }
            if (params.iid === 78) {
              fakeGitLabMr78ReviewerIds = uniqueValidIds
              return reply({ ok: true, reviewers: resolveGitLabReviewers(fakeGitLabMr78ReviewerIds) })
            }
            return reply({ ok: false, error: 'MR not found' })
          }
          case 'gitlab.updateMRState': {
            const params = UpdateMrState.parse(msg.params)
            log(`gitlab updateMRState ${params.iid} ${params.state}`)
            if (params.iid === 77) {
              fakeGitLabMr77State = params.state
              return reply({ ok: true })
            }
            return reply({ ok: false, error: 'MR not found' })
          }
          case 'gitlab.resolveMRDiscussion': {
            const params = ResolveMRDiscussion.parse(msg.params)
            log(`gitlab resolveMRDiscussion ${params.iid} ${params.discussionId}=${params.resolved}`)
            if (params.iid === 77 && params.discussionId === 'disc-1') {
              fakeGitLabDisc1Resolved = params.resolved
              return reply({ ok: true })
            }
            return reply({ ok: false, error: 'Discussion not found' })
          }
          case 'gitlab.addMRComment': {
            const params = AddMRComment.parse(msg.params)
            log(`gitlab addMRComment ${params.iid}`)
            const comment = {
              id: fakeGitLabNextCommentId++,
              author: 'you',
              authorAvatarUrl: '',
              body: params.body,
              createdAt: new Date().toISOString(),
              url: '',
              isBot: false
            }
            if (params.iid === 77) getGitLabMr77Comments().push(comment)
            return reply({ ok: true, comment })
          }
          case 'gitlab.addIssueComment': {
            const params = AddIssueComment.parse(msg.params)
            log(`gitlab addIssueComment ${params.number}`)
            const comment = {
              id: fakeGitLabNextCommentId++,
              author: 'you',
              authorAvatarUrl: '',
              body: params.body,
              createdAt: new Date().toISOString(),
              url: '',
              isBot: false
            }
            return reply({ ok: true, comment })
          }
          case 'gitlab.createIssue': {
            const params = GitLabCreateIssue.parse(msg.params)
            const number = 13 + fakeGitLabExtraIssues.length
            const url = `https://gitlab.example/dev/shop/-/issues/${number}`
            fakeGitLabExtraIssues.push({
              id: `issue-${number}`,
              type: 'issue',
              number,
              title: params.title,
              state: 'opened',
              url,
              labels: [],
              updatedAt: new Date().toISOString(),
              author: 'you',
              projectRef: fakeGitLabProjectRef,
              body: params.body
            })
            log(`gitlab createIssue #${number}`)
            return reply({ ok: true, number, url })
          }
          case 'gitlab.updateIssue': {
            const params = GitLabUpdateIssue.parse(msg.params)
            log(`gitlab updateIssue ${params.number}`)
            if (params.number === 12) {
              if (params.updates.state) fakeGitLabIssue12State = params.updates.state
              return reply({ ok: true })
            }
            const extra = fakeGitLabExtraIssues.find((entry) => entry.number === params.number)
            if (extra) {
              if (params.updates.state) extra.state = params.updates.state
              if (params.updates.title !== undefined) extra.title = params.updates.title
              if (params.updates.body !== undefined) extra.body = params.updates.body
              return reply({ ok: true })
            }
            return reply({ ok: false, error: 'Issue not found' })
          }
          case 'standin.resetGitLabIssues':
            assertNoParams('standin.resetGitLabIssues', msg.params)
            resetGitLabIssues()
            return reply({})
          case 'standin.resetGitLabMr':
            assertNoParams('standin.resetGitLabMr', msg.params)
            resetGitLabMr()
            return reply({})
          case 'jira.status': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('jira.status expects no params')
            }
            log('jira status')
            return reply({
              connected: true,
              viewer: { accountId: 'j1', displayName: 'Alex', email: 'alex@example.com' },
              sites: [
                {
                  id: 's1',
                  siteUrl: 'https://acme.atlassian.net',
                  email: 'alex@example.com',
                  displayName: 'Acme Jira',
                  accountId: 'j1',
                  authType: 'cloud'
                }
              ],
              activeSiteId: 's1',
              selectedSiteId: 's1'
            })
          }
          case 'jira.listIssues': {
            const parsed = JiraListIssues.parse(msg.params) ?? {}
            let list = parsed.filter === 'assigned'
              ? fakeJiraIssues.filter((i) => i.assignee?.accountId === 'u-me')
              : fakeJiraIssues
            const statusFilter = parsed.filters?.statuses
            if (statusFilter && statusFilter.length > 0) {
              const wanted = new Set(statusFilter.map((s: string) => s.trim().toLowerCase()))
              list = list.filter(
                (i) =>
                  wanted.has(i.status.name.toLowerCase()) ||
                  wanted.has(i.status.categoryName.toLowerCase())
              )
            }
            log(`jira list (${parsed.filter ?? 'assigned'}, ${list.length})`)
            return reply(list.slice(0, parsed.limit ?? 30))
          }
          case 'jira.searchIssues': {
            const parsed = JiraSearchIssues.parse(msg.params)
            const rawJql = parsed.jql.trim()
            const clauses = rawJql.split(/\s+AND\s+/i).map((c: string) => c.trim()).filter(Boolean)
            const hits = fakeJiraIssues.filter((issue) => {
              return clauses.every((clause: string) => {
                const neStatus = clause.match(/^status\s*!=\s*(?:"([^"]+)"|'([^']+)'|(.+))$/i)
                if (neStatus) {
                  const val = (neStatus[1] ?? neStatus[2] ?? neStatus[3]).trim().toLowerCase()
                  return issue.status.name.toLowerCase() !== val && issue.status.categoryName.toLowerCase() !== val
                }
                const eqStatus = clause.match(/^status\s*=\s*(?:"([^"]+)"|'([^']+)'|(.+))$/i)
                if (eqStatus) {
                  const val = (eqStatus[1] ?? eqStatus[2] ?? eqStatus[3]).trim().toLowerCase()
                  return issue.status.name.toLowerCase() === val || issue.status.categoryName.toLowerCase() === val
                }
                const eqProject = clause.match(/^project\s*=\s*(?:"([^"]+)"|'([^']+)'|(\S+))$/i)
                if (eqProject) {
                  const val = (eqProject[1] ?? eqProject[2] ?? eqProject[3]).trim().toLowerCase()
                  return issue.project.key.toLowerCase() === val
                }
                const q = clause.toLowerCase()
                const haystack = `${issue.key} ${issue.title} ${issue.description} ${issue.status.name} ${(issue.labels ?? []).join(' ')}`.toLowerCase()
                if (haystack.includes(q)) return true
                return issue.title.toLowerCase().split(/\s+/).some((w) => w.length > 3 && q.includes(w))
              })
            })
            log(`jira search (${hits.length})`)
            return reply(hits.slice(0, parsed.limit ?? 30))
          }
          case 'jira.getIssue': {
            const { key } = JiraIssueKey.parse(msg.params)
            const found = fakeJiraIssues.find((i) => i.key.toUpperCase() === key.toUpperCase()) ?? null
            log(`jira get ${key}`)
            return reply(found)
          }
          case 'jira.issueComments': {
            const { key } = JiraIssueKey.parse(msg.params)
            const list = fakeJiraComments[key.toUpperCase()] ?? []
            log(`jira comments ${key} (${list.length})`)
            return reply(list)
          }
          case 'bots.items.owner.list': {
            const { botId, needsYouOnly } = BotItemsOwnerList.parse(msg.params)
            if (!bots[msg.executionHost ?? ''].some((bot) => bot.id === botId)) throw new Error('wrong computer')
            return reply({ items: items.filter((item) => item.owner.botId === botId && (!needsYouOnly || item.status === 'needs_you')).map(itemView) })
          }
          case 'bots.items.owner.show': {
            const item = items.find((entry) => entry.uid === BotItemsOwnerShow.parse(msg.params).item)!
            return reply({ item: itemView(item), events: item.events })
          }
          case 'bots.items.owner.comment':
            return reply(comment(msg.params))
          case 'bots.items.owner.status': {
            const { items: uids, status, reason } = BotItemsOwnerStatus.parse(msg.params)
            if (status === 'canceled' && !reason) throw new Error('Canceling needs a reason')
            for (const item of items.filter((entry) => uids.includes(entry.uid))) item.status = status
            return reply({ items: uids.map((uid: string) => ({ uid, eventId: null, woke: false })) })
          }
          case 'bots.items.owner.snooze': {
            const { items: entries, until } = BotItemsOwnerSnooze.parse(msg.params)
            for (const entry of entries) {
              const item: any = items.find((one) => one.uid === entry.item)
              if (itemView(item).othersLastEventId !== entry.othersLastEventId) throw new Error('item_changed')
              item.snoozedUntil = until
              log(`snoozed ${entry.item} for ${Math.round((until - Date.now()) / 60_000)} min`)
            }
            return reply({ items: [] })
          }
          case 'bots.items.owner.opened': {
            const { botId, seenEventId } = BotItemsOwnerOpened.parse(msg.params)
            log(`items opened ${botId} ${seenEventId ?? 'latest'}`)
            return reply({ seenEventId: seenEventId ?? 'e2' })
          }
          case 'bots.items.owner.reassign': {
            const { botId, item: uid, assignee } = BotItemsOwnerReassign.parse(msg.params)
            const target = assignee.kind === 'bot' ? assignee.botId : 'owner'
            log(`reassigned ${uid} from ${botId} to ${target}`)
            return reply({ uid, reassignedTo: target })
          }
          case 'bots.items.owner.mark': {
            const params = BotItemsOwnerMark.parse(msg.params)
            const entries = Object.entries(params.marks)
            if (params.clearedThrough !== undefined || params.prune !== undefined || entries.length !== 1) {
              return reply({ ok: false, error: 'mobile_item_clear_required' })
            }
            const [uid, mark] = entries[0]
            if (!mark || mark.cleared === undefined || Object.keys(mark).some((key) => key !== 'cleared')) {
              return reply({ ok: false, error: 'mobile_item_clear_required' })
            }
            log(`bots items mark ${uid}=${mark.cleared}`)
            return reply({ marks: { [uid]: { cleared: mark.cleared } } })
          }
          // Only for tests: how the last list of agents was sent, and a new name for one of them.
          case 'standin.agents': {
            if (msg.params !== undefined && msg.params !== null) {
              const p = assertAllowedParams('standin.agents', msg.params, ['rename'])
              const rename = p.rename
              if (rename !== undefined && rename !== null && typeof rename !== 'string') {
                throw new Error('standin.agents rename must be a string or null')
              }
              if (rename !== undefined) coderTitle = rename
            }
            return reply({ sent: sentAgents })
          }
          case 'standin.settle':
            assertNoParams('standin.settle', msg.params)
            settle()
            return reply({})
          case 'runtime.clientEvents.subscribe': {
            ClientEventsSubscribeParams.parse(msg.params)
            const subscriptionId = `s-${++clientEventSubSeq}`
            const send = (result: unknown) =>
              ws.readyState === 1 && seal({ id: msg.id, ok: true, streaming: true, result })
            streams.set(subscriptionId, { ws, send })
            return seal({ id: msg.id, ok: true, streaming: true, result: { type: 'ready', subscriptionId } })
          }
          case 'runtime.clientEvents.unsubscribe': {
            const { subscriptionId } = ClientEventsUnsubscribeParams.parse(msg.params)
            const sub = streams.get(subscriptionId)
            if (sub && sub.ws === ws) streams.delete(subscriptionId)
            return reply({ ok: true })
          }
          case 'notifications.subscribe':
            NotificationsSubscribeParams.parse(msg.params)
            return seal({ id: msg.id, ok: true, streaming: true, result: { type: 'ready', subscriptionId: 'n', epoch: notifEpoch, seq: notifSeq } })
          case 'notifications.unsubscribe':
            NotificationUnsubscribeParams.parse(msg.params)
            return reply({ ok: true })
          case 'notifications.getMissedSince': {
            const { lastSeenSeq, epoch } = NotificationGetMissedSinceParams.parse(msg.params)
            const replay = epoch !== undefined && epoch !== notifEpoch
              ? [...missedNotifications]
              : missedNotifications.filter((entry) => entry.notificationSeq > lastSeenSeq)
            log(`notifications getMissedSince seq=${lastSeenSeq} epoch=${epoch ?? 'none'} (${replay.length})`)
            return reply({ notifications: replay, epoch: notifEpoch })
          }
          case 'accounts.list': {
            const parsed = ListAccountsParams.parse(msg.params ?? {})
            log(
              parsed.refreshUsage
                ? `accounts list refreshUsage=true${parsed.refreshProvider ? ` provider=${parsed.refreshProvider}` : ''}`
                : 'accounts list'
            )
            return reply(buildAccountsSnapshot())
          }
          case 'accounts.selectClaude': {
            const params = SelectClaudeAccountParams.parse(msg.params)
            log(`accounts selectClaude ${params.accountId ?? 'system'} running=${params.runningSessions ?? 'default'}`)
            activeClaudeId = params.accountId
            return reply({
              ...claudeAccountsState(Date.now()),
              runningSessions: { restarting: 0, notMoved: 1 }
            })
          }
          case 'accounts.selectCodex': {
            const params = SelectAccountParams.parse(msg.params)
            log(`accounts selectCodex ${params.accountId ?? 'system'}`)
            if (params.accountId === 'cx-wsl') {
              activeCodexWsl.Ubuntu = 'cx-wsl'
            } else {
              activeCodexId = params.accountId
            }
            return reply(codexAccountsState(Date.now()))
          }
          case 'accounts.selectCodexForTarget': {
            const params = SelectCodexAccountForTargetParams.parse(msg.params)
            log(`accounts selectCodexForTarget ${params.accountId ?? 'system'} target=${params.target.runtime}:${params.target.wslDistro ?? 'all'}`)
            if (params.target.runtime === 'host') {
              activeCodexId = params.accountId
            } else if (params.target.wslDistro === null) {
              activeCodexWsl = {}
            } else {
              activeCodexWsl[params.target.wslDistro] = params.accountId
            }
            return reply(codexAccountsState(Date.now()))
          }
          case 'accounts.renameClaude': {
            const params = RenameAccountParams.parse(msg.params)
            if (!(params.accountId in initialClaudeDisplayNames())) {
              throw new Error('account_not_found')
            }
            const nextName = normalizeAccountDisplayName(params.displayName)
            if (nextName === null) {
              delete claudeDisplayNames[params.accountId]
            } else {
              claudeDisplayNames[params.accountId] = nextName
            }
            log(`accounts renameClaude ${params.accountId}=${nextName ?? 'default'}`)
            return reply(claudeAccountsState(Date.now()))
          }
          case 'accounts.renameCodex': {
            const params = RenameAccountParams.parse(msg.params)
            if (!(params.accountId in initialCodexDisplayNames())) {
              throw new Error('account_not_found')
            }
            const nextName = normalizeAccountDisplayName(params.displayName)
            if (nextName === null) {
              delete codexDisplayNames[params.accountId]
            } else {
              codexDisplayNames[params.accountId] = nextName
            }
            log(`accounts renameCodex ${params.accountId}=${nextName ?? 'default'}`)
            return reply(codexAccountsState(Date.now()))
          }
          case 'accounts.selectData': {
            const { provider, accountId } = SelectDataAccountParams.parse(msg.params)
            const bucket = fakeDataAccounts[provider]
            if (accountId !== null && !bucket.accounts.some((a) => a.id === accountId)) {
              return fail('account_not_found', `Data account not found: ${accountId}`)
            }
            bucket.activeAccountId = accountId
            log(`accounts selectData ${provider}=${accountId ?? 'system'}`)
            return reply({ accounts: bucket.accounts, activeAccountId: bucket.activeAccountId })
          }
          case 'standin.resetAccounts':
            assertNoParams('standin.resetAccounts', msg.params)
            resetAccounts()
            return reply({})
          case 'agentSessionAttachment.read':
            if (!AttachmentReadParams.parse(msg.params).path.endsWith('plan.png')) throw new Error('file_too_large')
            return reply({ content: picture, isBinary: true, isImage: true, mimeType: 'image/png' })
          case 'agentSessionAttachment.readTextChunk': {
            const { path, offset, length, expectedSnapshot } = AttachmentTextReadParams.parse(msg.params)
            if (path !== FAKE_TEXT_ATTACHMENT_PATH && !path.endsWith('notes.txt')) {
              return fail('file_not_found', `Attachment not found: ${path}`)
            }
            if (expectedSnapshot && expectedSnapshot !== FAKE_TEXT_ATTACHMENT_SNAPSHOT) {
              return fail('invalid_argument', 'Attachment changed. Close it and try again.')
            }
            const buf = Buffer.from(FAKE_TEXT_ATTACHMENT_CONTENT, 'utf8')
            if (offset > buf.length) {
              return fail('invalid_argument', 'Attachment offset is beyond its end')
            }
            const slice = buf.subarray(offset, Math.min(buf.length, offset + length))
            log(`agentSessionAttachment readTextChunk ${path} offset=${offset} len=${slice.length}`)
            return reply({
              size: buf.length,
              snapshot: FAKE_TEXT_ATTACHMENT_SNAPSHOT,
              contentBase64: slice.toString('base64'),
              bytesRead: slice.length,
              eof: offset + slice.length === buf.length
            })
          }
          case 'bots.activity': {
            const { botId } = BotActivityRead.parse(msg.params)
            const isBusy = botId === 'busy-bot'
            return reply({
              activity: {
                workers: isBusy
                  ? [{ kind: 'worker', key: 'w-act', dispatchId: 'd-fix', title: 'Fix login', dot: 'working', origin: { kind: 'chat' }, paneKey: null, workspaceId: 'w1', at: STARTED, worker: { sessionId: 'question-chat', agent: 'claude' } }]
                  : [],
                inProgress: isBusy
                  ? [
                      { kind: 'thread', key: 'th-rel', title: '#releases: Q4 rollout check', source: 'slack', dot: 'working' },
                      { kind: 'worker', key: 'w-test', title: 'Verify tax rounding', dot: 'working', origin: { kind: 'chat' }, tool: { name: 'Bash', input: 'npm test' } }
                    ]
                  : [],
                completed: isBusy
                  ? [
                      { kind: 'run', key: 'r-morn', automationName: 'Morning summary', status: 'completed', dot: 'done', at: Date.now() - 900_000 },
                      { kind: 'run', key: 'r-sync', automationName: 'Nightly sync', status: 'dispatch_failed', dot: 'failed', at: Date.now() - 3_600_000 }
                    ]
                  : [{ kind: 'run', key: 'r-watch', automationName: 'Inbox check', status: 'completed', dot: 'done', at: Date.now() - 600_000 }],
                waits: isBusy && waitActive
                  ? [{ automation: { id: 'wait-1', name: 'Follow up on deploy', enabled: true, once: { by: Date.now() + 7_200_000 } } }]
                  : [],
                automations: isBusy ? [automation] : [],
                ...(isBusy ? { upNext: { state: { running: false, seenAt: STARTED - 60_000 }, items: suggestions } } : {})
              }
            })
          }
          case 'bots.suggestions.start': {
            const { botId, suggestionId } = BotSuggestionAct.parse(msg.params)
            const found = suggestions.find((s) => s.id === suggestionId)
            if (botId !== 'busy-bot' || !found) throw new Error('suggestion_not_found')
            suggestions = suggestions.filter((s) => s.id !== suggestionId)
            log(`suggestion start ${suggestionId}`)
            return reply({ ask: found.ask })
          }
          case 'bots.suggestions.dismiss': {
            const { botId, suggestionId } = BotSuggestionAct.parse(msg.params)
            const found = suggestions.find((s) => s.id === suggestionId)
            if (botId !== 'busy-bot' || !found) throw new Error('suggestion_not_found')
            suggestions = suggestions.filter((s) => s.id !== suggestionId)
            log(`suggestion dismiss ${suggestionId}`)
            return reply({ dismissed: true })
          }
          case 'bots.upNext.unseen': {
            assertNoParams('bots.upNext.unseen', msg.params)
            log('bots upNext unseen')
            return reply({ unseen: msg.executionHost ? {} : { 'busy-bot': 2 } })
          }
          case 'bots.upNext.seen': {
            const { botId } = BotUpNextSeen.parse(msg.params)
            log(`upNext seen ${botId}`)
            return reply({ seen: true })
          }
          case 'standin.resetSuggestions':
            assertNoParams('standin.resetSuggestions', msg.params)
            suggestions = initialSuggestions()
            return reply({})
          case 'standin.hang':
            assertNoParams('standin.hang', msg.params)
            return
          case 'automation.list': {
            AutomationList.parse(msg.params ?? {})
            log('automation list')
            const list = [automation.automation, ...extraAutomations]
            return reply({
              automations: list,
              items: list.map((a) => ({ automationId: a.id, selector: { kind: 'self' } })),
              orphanCount: 1
            })
          }
          case 'automation.show': {
            const { id } = AutomationId.parse(msg.params)
            const found = [automation.automation, ...extraAutomations].find((entry) => entry.id === id)
            if (!found) return fail('not_found', `automation_not_found: ${id}`)
            log(`automation show ${id}`)
            return reply({
              automation: found,
              owner: { selector: { kind: 'self' } }
            })
          }
          case 'automation.create': {
            const parsed = AutomationCreate.parse(msg.params)
            const id = `auto-created-${nextCreatedAutomationId++}`
            const created = {
              id,
              name: parsed.name,
              prompt: parsed.prompt,
              agentId: parsed.agentId,
              rrule: parsed.rrule,
              dtstart: parsed.dtstart,
              enabled: parsed.enabled ?? true,
              nextRunAt: parsed.dtstart,
              ...(parsed.timezone !== undefined ? { timezone: parsed.timezone } : {}),
              ...(parsed.repo !== undefined ? { repo: parsed.repo } : {}),
              ...(parsed.workspace !== undefined ? { workspace: parsed.workspace } : {}),
              ...(parsed.bot !== undefined ? { bot: parsed.bot } : {})
            }
            extraAutomations.push(created)
            log(`automation create ${id} (${parsed.name})`)
            return reply({ automation: created })
          }
          case 'standin.resetAutomations':
            assertNoParams('standin.resetAutomations', msg.params)
            resetAutomations()
            return reply({})
          case 'automation.runNow': {
            if (AutomationRunNow.parse(msg.params).id !== 'auto') throw new Error('no such automation')
            const now = Date.now()
            automation.lastRun = { status: 'completed', at: now }
            automationRuns.unshift({
              id: `run-${now}`,
              automationId: 'auto',
              title: 'Morning report',
              scheduledFor: now,
              dispatchedAt: now,
              startedAt: now,
              createdAt: now,
              status: 'completed',
              trigger: 'manual',
              workspaceId: null,
              sessionKind: 'chat',
              chatSessionId: 'question-chat',
              terminalSessionId: null,
              terminalPaneKey: null,
              terminalPtyId: null,
              outputSnapshot: { format: 'plain_text', content: 'Manual report finished cleanly.', capturedAt: now, truncated: false },
              precheckResult: null,
              usage: null,
              error: null
            })
            return reply({ run: {} })
          }
          case 'automation.runs': {
            const { automationId, limit } = AutomationRuns.parse(msg.params)
            if (automationId !== 'auto') return reply({ runs: [], nextCursor: null })
            log(`automation runs ${automationId}`)
            return reply({ runs: automationRuns.slice(0, limit ?? 6), nextCursor: null })
          }
          case 'automation.update':
            automation.automation.enabled = AutomationUpdate.parse(msg.params).updates.enabled
            return reply({ automation: automation.automation })
          case 'automation.delete': {
            const { id } = AutomationId.parse(msg.params)
            if (id === 'wait-1') waitActive = false
            else if (id !== 'auto') throw new Error('no such automation')
            log(`automation delete ${id}`)
            return reply({ deleted: true })
          }
          case 'repo.list': {
            RepoList.parse(msg.params ?? {})
            return reply({
              repos: msg.executionHost ? [] : Object.values(fakeReposState).map((r) => structuredClone(r)),
              repoIconIds: msg.executionHost ? {} : { 'local|r-shop': 'icon-shop-1' }
            })
          }
          case 'project.list': {
            ProjectList.parse(msg.params ?? {})
            log('project list')
            return reply({
              projects: [
                {
                  id: 'proj-shop',
                  displayName: 'Shop',
                  shortCode: 'SHP',
                  badgeColor: '#4da6ff',
                  kind: 'git',
                  sourceRepoIds: ['r-shop'],
                  createdAt: STARTED,
                  updatedAt: STARTED
                }
              ]
            })
          }
          case 'projectGroup.list': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('projectGroup.list expects no params')
            }
            log('projectGroup list')
            return reply({
              groups: [
                {
                  id: 'pg-core',
                  name: 'Core apps',
                  parentPath: null,
                  parentGroupId: null,
                  createdFrom: 'manual',
                  tabOrder: 0,
                  isCollapsed: false,
                  color: '#4da6ff',
                  createdAt: STARTED,
                  updatedAt: STARTED
                }
              ]
            })
          }
          case 'skills.discover': {
            const parsed = SkillsDiscoverParams.parse(msg.params ?? {})
            if (
              typeof parsed.worktreeId === 'string' &&
              parsed.worktreeId.length > 0 &&
              !parsed.worktreeId.startsWith('folder:') &&
              parsed.worktreeId !== 'w1' &&
              parsed.worktreeId !== 'id:w1'
            ) {
              return fail('selector_not_found', 'selector_not_found')
            }
            log(`skills discover compact=${parsed.compact === true}`)
            if (parsed.compact === true) {
              return reply({
                compact: true,
                roots: ['/workspace/.orca/skills'],
                skills: [
                  {
                    name: 'ship-check',
                    description: 'Run pre-release checks before opening a PR.',
                    sourceKind: 'repo',
                    rootIndex: 0,
                    skillFilePath: '/ship-check/SKILL.md'
                  }
                ]
              })
            }
            return reply({
              skills: [
                {
                  id: 'skill-ship-check',
                  name: 'ship-check',
                  description: 'Run pre-release checks before opening a PR.',
                  providers: ['claude', 'agent-skills'],
                  sourceKind: 'repo',
                  sourceLabel: 'Workspace skills',
                  rootPath: '/workspace/.orca/skills',
                  directoryPath: '/workspace/.orca/skills/ship-check',
                  skillFilePath: '/workspace/.orca/skills/ship-check/SKILL.md',
                  installed: true,
                  updatedAt: STARTED
                }
              ],
              sources: [
                {
                  id: 'src-repo-skills',
                  label: 'Workspace skills',
                  path: '/workspace/.orca/skills',
                  sourceKind: 'repo',
                  providers: ['claude', 'agent-skills'],
                  owner: null,
                  exists: true
                }
              ],
              scannedAt: Date.now()
            })
          }
          case 'preflight.installedAgents': {
            PreflightAgentDetection.parse(msg.params ?? {})
            return reply({
              agents: ['aider', 'codex', 'claude', 'gemini'],
              settings: { defaultTuiAgent: 'claude', disabledTuiAgents: ['gemini'] }
            })
          }
          case 'agent.launchReplay': {
            if (!d.capabilities?.includes('agent.launch.v2')) throw new Error('agent_launch_replay_unsupported')
            const { agent, operationId, target, prompt } = AgentLaunchReplay.parse(msg.params)
            if (launches.has(operationId)) return reply(launches.get(operationId))
            let worktreeId: string
            let label: string
            if (target.kind === 'existing' && target.worktree === 'id:w1') {
              worktreeId = 'w1'
              label = target.worktree
            } else if (target.kind === 'create-worktree' && target.create.repo === 'r-shop') {
              worktreeId = 'w-new'
              label = `new:${target.create.repo}`
            } else {
              throw new Error('selector_not_found')
            }
            const text = prompt?.text ?? ''
            log(`launched ${agent} in ${label}: ${text}`)
            let res: any
            if (agent === 'aider') {
              res = {
                outcome: { kind: 'terminal', handle: 'term_launch_1', paneKey: 't1:l1' },
                worktreeId,
                receipt: { mode: 'terminal', preferred: 'structured', reason: 'agent_without_structured_session', detail: 'Aider has no chat; started a terminal agent instead.' },
                prompt: { delivery: 'submit', outcome: 'handed-to-terminal' }
              }
            } else {
              const launchedSession = crypto.randomUUID()
              const launchedMsg = `${Date.now()}-${crypto.randomUUID().replaceAll('-', '')}`
              const launchedNow = Date.now()
              const submission = {
                clientMessageId: launchedMsg,
                fence: sessionFence(launchedSession),
                payloadFingerprint: fingerprint({
                  method: 'agentSession.send',
                  sessionId: launchedSession,
                  fields: { body: { blocks: text ? [{ type: 'text', text }] : [] } }
                }),
                dispatchState: 'accepted',
                providerItemId: null,
                reason: null,
                submittedAt: launchedNow,
                resolvedAt: launchedNow,
                submittedSequence: 1
              }
              const tool = { itemId: 'lt', revision: 1, sequence: 3, turnScope: scope, body: { kind: 'tool-call', name: 'Read', input: { file_path: '/shop/src/Checkout.tsx' }, state: 'running' } }
              const done = [
                { itemId: 'lr', revision: 1, sequence: 4, turnScope: scope, body: { kind: 'message', role: 'assistant', blocks: [{ type: 'text', text: `Started ${agent}: ${text}` }] } },
                turn('completed')
              ]
              const state = { items: [turn('running'), tool], submissions: [submission], tell: undefined as ((items: any[]) => void) | undefined }
              launchedChats.set(launchedSession, state)
              setTimeout(() => {
                state.items = done
                state.tell?.(done)
              }, Number(process.env.LAUNCH_MS ?? 600))
              res = {
                outcome: { kind: 'structured', sessionId: launchedSession, handle: 'chat_launch_1' },
                worktreeId,
                receipt: { mode: 'structured', preferred: 'structured', reason: 'user_default', detail: 'Started a structured chat session.' },
                prompt: { delivery: 'submit', outcome: 'journaled', messageId: launchedMsg }
              }
            }
            if (!isAgentLaunchResult(res)) throw new Error('invalid launch result')
            launches.set(operationId, res)
            return reply(res)
          }
          case 'worktree.ps': {
            const agent = (id: string, state: string, conversationName: string | null, updatedAt: number, address = `orca_session_id:${id}`, more: Record<string, unknown> = {}) => ({
              paneKey: id === 'quiet-chat' ? 'tab-1:leaf-q' : `tab-1:leaf-${id}`,
              address,
              orcaSessionId: id,
              state,
              agentType: 'claude',
              prompt: 'Pick the button colour\nNow',
              conversationName,
              updatedAt,
              activity: {
                listed: true,
                status: state,
                unread: true,
                clearable: state === 'done',
                sortAt: STARTED - 60_000
              },
              ...more
            })
            const { afterSnapshotId, acceptRowDelta } = WorktreePsParams.parse(msg.params)
            const answer: any = resolveWorktreeCatalogSnapshot({ worktrees: msg.executionHost ? [] : [
              { worktreeId: 'w1', repoId: 'r-shop', repo: 'shop', branch: process.env.NO_LINKED_PR === '1' ? 'refs/heads/feat/tax' : 'refs/heads/main', displayName: 'Checkout page', comment: 'Q4 checkout polish', lastOutputAt: STARTED, isPinned: true, isMainWorktree: false, linkedIssue: 18, linkedLinearIssue: 'ENG-142',
                ...(process.env.NO_LINKED_PR === '1' ? {} : { linkedPR: { number: 42, state: 'open', title: 'Add checkout tax calculation', url: 'https://github.com/dev/shop/pull/42', checksStatus: 'failure', checksSummary: { state: 'failure', total: 3, passed: 1, failed: 1, pending: 1, neutral: 0 } } }),
                agents: [
                agent('older-chat', 'done', 'Old work', 1), agent('quiet-chat', 'done', 'Tidy the tests', 2), agent('question-chat', coderState, coderTitle, 3), agent('typed', 'working', 'In a terminal', 4, 'term_1')
              ] },
              { worktreeId: 'home', repo: '', displayName: 'Busy bot', botHome: true, agents: [agent('bots-own', 'working', 'y', 5)] }
            ] }, { afterSnapshotId, acceptRowDelta })
            if (!msg.executionHost) sentAgents = answer.unchanged ? 'unchanged' : answer.rowsFromBase?.map((row: any) => typeof row).join() ?? 'all'
            return reply(answer)
          }
          case 'worktree.lineageList': {
            assertNoParams('worktree.lineageList', msg.params)
            log('worktree lineageList')
            return reply({
              lineage: {},
              workspaceLineage: msg.executionHost ? {} : {
                'worktree:w1': {
                  childWorkspaceKey: 'worktree:w1',
                  parentWorkspaceKey: 'worktree:w-main',
                  origin: 'orchestration',
                  capture: { source: 'bot-hand-over', confidence: 'explicit' },
                  createdAt: STARTED - 600_000
                }
              },
              crossStoreLineage: {},
              installationId: 'inst-fake'
            })
          }
          case 'orchestration.workerApprovalsSubscribe': {
            if (msg.orchestrationContractVersion !== 1) throw new Error('missing orchestrationContractVersion')
            const { party } = WorkerApprovalsSubscribeParams.parse(msg.params)
            const sendFrame = (frame: unknown) =>
              ws.readyState === 1 && seal({ id: msg.id, ok: true, streaming: true, result: WorkerApprovalsFrame.parse(frame) })
            const push = () => {
              sendFrame({ type: 'begin' })
              if (party === `orca_session_id:${workerSession}` && workerApprovalOpen) {
                sendFrame({
                  type: 'approval',
                  entry: {
                    at: new Date(STARTED).toISOString(),
                    worker: { partyKey: 'dispatch:d-fix', role: 'worker', label: 'Fix login', agentKind: 'claude', status: 'needs-you', task: { title: 'Fix login', state: 'running' } },
                    approval: {
                      v: 1,
                      approvalId: 'wa-1',
                      state: 'open',
                      worker: { handle: 'w-1', dispatchId: 'd-fix', taskId: 't-fix' },
                      summary: { title: 'Run git push', tool: 'Bash', detail: 'git push origin fix-login', reason: null },
                      allowedActions: ['allow', 'deny']
                    }
                  }
                })
              }
              sendFrame({ type: 'complete' })
            }
            const end = () =>
              ws.readyState === 1 && seal({ id: msg.id, ok: true, streaming: true, result: { type: 'end' } })
            workerStreams.set(String(msg.id), { ws, push, end })
            push()
            return
          }
          case 'orchestration.workerApprovalsUnsubscribe': {
            const { subscriptionId } = WorkerApprovalsUnsubscribeParams.parse(msg.params)
            const wsSub = workerStreams.get(subscriptionId)
            if (wsSub && wsSub.ws === ws) workerStreams.delete(subscriptionId)
            const dockSub = workerDockStreams.get(subscriptionId)
            if (dockSub && dockSub.ws === ws) workerDockStreams.delete(subscriptionId)
            return reply({ unsubscribed: true })
          }
          case 'orchestration.approvalAnswer': {
            if (msg.orchestrationContractVersion !== 1) throw new Error('missing orchestrationContractVersion')
            if (!d.capabilities?.includes('orchestration.person-approvals.v1')) throw new Error('approval_requires_person')
            const { dispatch, prompt, decision, reason } = ApprovalAnswerParams.parse(msg.params)
            if (dispatch !== 'd-fix' || prompt !== 'wa-1') throw new Error('approval_not_open')
            if (decision === 'deny' && !reason) throw new Error('missing deny reason')
            log(`worker approval: ${decision}`)
            workerApprovalOpen = false
            for (const sub of workerStreams.values()) sub.push()
            return reply({ approvalId: prompt, dispatchId: dispatch, decision, option: decision === 'allow' ? 'Allow' : 'Deny', reasonMessageId: null })
          }
          case 'orchestration.workerDockRead': {
            if (msg.orchestrationContractVersion !== 1) throw new Error('missing orchestrationContractVersion')
            const { party } = WorkerDockRead.parse(msg.params)
            return reply(workerDockSnapshot(party))
          }
          case 'orchestration.workerDockSubscribe': {
            if (msg.orchestrationContractVersion !== 1) throw new Error('missing orchestrationContractVersion')
            const { party } = WorkerDockSubscribe.parse(msg.params)
            const push = () => {
              if (ws.readyState === 1) {
                seal({ id: msg.id, ok: true, streaming: true, result: workerDockSnapshot(party) })
              }
            }
            const end = () =>
              ws.readyState === 1 && seal({ id: msg.id, ok: true, streaming: true, result: { type: 'end' } })
            workerDockStreams.set(String(msg.id), { ws, push, end })
            push()
            return
          }
          case 'orchestration.partyLocation': {
            if (msg.orchestrationContractVersion !== 1) throw new Error('missing orchestrationContractVersion')
            const { address } = PartyLocationParams.parse(msg.params)
            if (address === 'dispatch:ctx-codex-1') {
              return reply({ location: { kind: 'chat', sessionId: 'quiet-chat', worktreeId: 'w1' } })
            }
            if (address === 'dispatch:ctx-term-1') {
              return reply({ location: { kind: 'terminal', handle: 'term_1' } })
            }
            return reply({ location: null, lost: 'chat' })
          }
          case 'orchestration.partyOpen': {
            if (msg.orchestrationContractVersion !== 1) throw new Error('missing orchestrationContractVersion')
            const { address } = PartyLocationParams.parse(msg.params)
            log(`orchestration partyOpen ${address}`)
            if (address === 'dispatch:ctx-codex-1') {
              return reply({ location: { kind: 'chat', sessionId: 'quiet-chat', worktreeId: 'w1' } })
            }
            if (address === 'dispatch:ctx-term-1') {
              return reply({ location: { kind: 'terminal', handle: 'term_1' } })
            }
            return reply({ location: null, lost: 'chat' })
          }
          case 'orchestration.workerAutoClose': {
            if (msg.orchestrationContractVersion !== 1) throw new Error('missing orchestrationContractVersion')
            const params = OrchestrationWorkerSubjectParams.parse(msg.params)
            const key = workerKeepOpenKey(params)
            log(`orchestration workerAutoClose ${key}`)
            return reply(workerAutoCloseReply(key))
          }
          case 'orchestration.workerKeepOpen': {
            if (msg.orchestrationContractVersion !== 1) throw new Error('missing orchestrationContractVersion')
            const params = OrchestrationWorkerKeepOpenParams.parse(msg.params)
            const key = workerKeepOpenKey(params)
            workerKeepOpenMap.set(key, params.keep)
            log(`orchestration workerKeepOpen ${key}=${params.keep}`)
            return reply(workerAutoCloseReply(key))
          }
          case 'standin.resetWorker':
          case 'standin.resetWorkers':
            assertNoParams(msg.method, msg.params)
            workerApprovalOpen = true
            workerKeepOpenMap.clear()
            for (const sub of workerStreams.values()) sub.end()
            for (const sub of workerDockStreams.values()) sub.end()
            workerStreams.clear()
            workerDockStreams.clear()
            return reply({})
          case 'bots.session.start':
            d.bot = BotSessionStart.parse(msg.params).botId
            return reply({ sessionId: FRESH })
          case 'bots.chatTree': {
            const { botId } = BotChatTreeRead.parse(msg.params)
            return reply(chatTree(botId))
          }
          case 'bots.chat.open': {
            d.bot = BotChat.parse(msg.params).botId
            return reply({ sessionId })
          }
          case 'bots.chat.reset': {
            const { botId } = BotChatReset.parse(msg.params)
            log(`reset home chat for ${botId}`)
            return reply({ sessionId: FRESH })
          }
          case 'bots.lookAround.lookNow': {
            const { botId } = BotSessionStart.parse(msg.params)
            if (botId === 'slow-bot') throw new Error('look_now_disabled')
            log(`lookNow ${botId}`)
            return reply({ started: true })
          }
          case 'bots.lookAround.set': {
            const parsed = BotLookAroundSet.parse(msg.params)
            const target = Object.values(bots).flat().find((b: any) => b.id === parsed.botId)
            if (!target) throw new Error('bot_not_found')
            const prev = (target as any).lookAround ?? { on: true, every: 'every-4h', weekdaysOnly: true, focus: '' }
            ;(target as any).lookAround = {
              on: parsed.on ?? prev.on,
              every: parsed.every ?? prev.every,
              weekdaysOnly: parsed.weekdaysOnly ?? prev.weekdaysOnly,
              focus: parsed.focus ?? prev.focus
            }
            log(`lookAround set ${parsed.botId}`)
            return reply({ bot: target, change: 'Look around updated' })
          }
          case 'git.status': {
            const { worktree } = GitStatusParams.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            if (fakeGitConflicts != null) {
              return reply({
                conflictOperation: 'merge',
                branch: 'main',
                upstreamStatus: { hasUpstream: true, ahead: 1, behind: 2 },
                entries: fakeGitConflicts
              })
            }
            if (process.env.NO_LINKED_PR === '1') {
              return reply({
                conflictOperation: 'unknown',
                branch: 'feat/tax',
                upstreamStatus: { hasUpstream: true, ahead: 1, behind: 2 },
                entries: []
              })
            }
            return reply({
              conflictOperation: 'unknown',
              branch: 'main',
              upstreamStatus: { hasUpstream: true, ahead: 1, behind: 2 },
              entries: [
                { path: 'src/Checkout.tsx', status: 'modified', area: stagedFiles.has('src/Checkout.tsx') ? 'staged' : 'unstaged', added: 18, removed: 4 },
                { path: 'src/Checkout.test.tsx', status: 'added', area: stagedFiles.has('src/Checkout.test.tsx') ? 'staged' : 'untracked', added: 42, removed: 0 }
              ]
            })
          }
          case 'standin.setGitConflict':
            assertNoParams('standin.setGitConflict', msg.params)
            fakeGitConflicts = seedGitConflicts()
            return reply({})
          case 'standin.resetGitConflict':
            assertNoParams('standin.resetGitConflict', msg.params)
            fakeGitConflicts = null
            return reply({})
          case 'git.resolveConflict': {
            const { worktree, filePath, resolution } = GitResolveConflict.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git resolveConflict ${filePath} ${resolution}`)
            if (!fakeGitConflicts) throw new Error(`unknown_conflict_path: ${filePath}`)
            const idx = fakeGitConflicts.findIndex((entry) => entry.path === filePath)
            if (idx === -1) throw new Error(`unknown_conflict_path: ${filePath}`)
            const entry = fakeGitConflicts[idx]
            const allowedResolutions =
              entry.conflictStatus !== 'unresolved' || !entry.conflictKind || entry.submoduleRoot
                ? []
                : entry.status === 'deleted' || entry.conflictKind === 'both_deleted'
                  ? ['keep_deletion']
                  : entry.conflictKind === 'deleted_by_us' || entry.conflictKind === 'deleted_by_them'
                    ? ['keep_file', 'keep_deletion']
                    : ['mark_resolved']
            if (!allowedResolutions.includes(resolution)) {
              throw new Error(`invalid_resolution: ${resolution} for ${entry.conflictKind}`)
            }
            fakeGitConflicts.splice(idx, 1)
            return reply({ ok: true })
          }
          case 'git.upstreamStatus': {
            const { worktree } = GitUpstreamStatusParams.parse(msg.params)
            log(`git upstreamStatus ${worktree}`)
            return reply({
              hasUpstream: true,
              upstreamName: 'origin/main',
              ahead: 1,
              behind: 2,
              hasConfiguredPushTarget: true,
              behindCommitsArePatchEquivalent: true,
              hasPatchIdCollision: false,
              pullFastForwardOnly: false,
              pushesToUpstream: true,
              headOid: 'abc1234',
              upstreamOid: 'def5678'
            })
          }
          case 'git.stage': {
            const { worktree, filePath } = GitFilePath.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            stagedFiles.add(filePath)
            log(`git stage ${filePath}`)
            return reply({ staged: true })
          }
          case 'git.bulkStage': {
            const { worktree, filePaths, scope } = GitBulkStage.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            for (const p of filePaths) stagedFiles.add(p)
            if (scope === 'all') {
              stagedFiles.add('src/Checkout.tsx')
              stagedFiles.add('src/Checkout.test.tsx')
            }
            log(`git bulkStage ${worktree} (${scope ?? filePaths.length})`)
            return reply({ staged: true })
          }
          case 'git.generateCommitMessage': {
            const { worktree } = GitWorktreeOp.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git generateCommitMessage ${worktree}`)
            return reply({ success: true, message: 'Add checkout tax calculation and tests', agentLabel: 'Claude' })
          }
          case 'git.cancelGenerateCommitMessage': {
            const { worktree } = GitWorktreeOp.parse(msg.params)
            log(`git cancelGenerateCommitMessage ${worktree}`)
            return reply({ cancelled: true })
          }
          case 'git.remoteCommitUrl': {
            const { worktree, sha } = GitRemoteCommitUrl.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const normalized = sha.toLowerCase()
            const url = /^0+$/.test(normalized) ? null : `https://github.com/dev/shop/commit/${normalized}`
            log(`git remoteCommitUrl ${normalized.slice(0, 7)} -> ${url ?? 'null'}`)
            return reply(url)
          }
          case 'git.discoverCommitMessageModels': {
            const { worktree, agentId } = GitDiscoverCommitMessageModels.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const models = [
              { id: 'claude-sonnet-4-6', label: 'Claude Sonnet 4.6', isDefault: true },
              { id: 'claude-opus-4-6', label: 'Claude Opus 4.6' }
            ]
            log(`git discoverCommitMessageModels ${agentId}`)
            return reply({
              success: true,
              capability: {
                id: agentId,
                label: agentId === 'claude' ? 'Claude' : agentId,
                modelSource: 'dynamic',
                models,
                defaultModelId: 'claude-sonnet-4-6'
              },
              models,
              defaultModelId: 'claude-sonnet-4-6',
              catalogOrigin: 'probe'
            })
          }
          case 'git.forkSync': {
            const { worktree, expectedUpstream } = GitForkSync.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git forkSync ${expectedUpstream.owner}/${expectedUpstream.repo}`)
            return reply({
              status: 'synced',
              originRemote: 'origin',
              upstreamRemote: 'upstream',
              branchName: 'main',
              ahead: 0,
              behind: 0
            })
          }
          case 'git.taskFolderStatus': {
            const { worktree } = GitTaskFolderStatus.parse(msg.params)
            log(`git taskFolderStatus ${worktree}`)
            return reply({
              workspaceRoot: '/Users/dev/task-checkout',
              repositories: [
                {
                  rootPath: '/Users/dev/task-checkout/api',
                  relativePath: 'api',
                  displayName: 'api',
                  memberId: 'mem-api',
                  statusToken: 'tok-api-1',
                  branch: 'feat/timeout',
                  upstream: 'origin/feat/timeout',
                  ahead: 1,
                  behind: 0,
                  changes: [
                    {
                      path: 'src/routes.ts',
                      indexStatus: 'M',
                      worktreeStatus: ' ',
                      staged: true,
                      unstaged: false,
                      untracked: false
                    }
                  ]
                },
                {
                  rootPath: '/Users/dev/task-checkout/web',
                  relativePath: 'web',
                  displayName: 'web',
                  memberId: 'mem-web',
                  statusToken: 'tok-web-1',
                  branch: 'main',
                  upstream: 'origin/main',
                  ahead: 0,
                  behind: 0,
                  changes: []
                }
              ],
              totalChangedFiles: 1,
              scannedAt: Date.now()
            })
          }
          case 'git.taskFolderMemberDiff': {
            const { worktree, memberRootPath, filePath } = GitTaskFolderMemberDiff.parse(msg.params)
            log(`git taskFolderMemberDiff ${worktree} ${memberRootPath} ${filePath}`)
            return reply({
              diff: 'diff --git a/src/routes.ts b/src/routes.ts\nindex 1111111..2222222 100644\n--- a/src/routes.ts\n+++ b/src/routes.ts\n@@ -10,3 +10,3 @@\n const port = 3000\n-const timeout = 5000\n+const timeout = 15000\n'
            })
          }
          case 'git.unstage': {
            const { worktree, filePath } = GitFilePath.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            stagedFiles.delete(filePath)
            log(`git unstage ${filePath}`)
            return reply({ unstaged: true })
          }
          case 'git.bulkUnstage': {
            const { worktree, filePaths } = GitBulkPaths.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            for (const p of filePaths) stagedFiles.delete(p)
            log(`git bulkUnstage ${worktree} (${filePaths.length})`)
            return reply({ unstaged: true })
          }
          case 'git.localBranches': {
            const { worktree } = GitLocalBranches.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            return reply({
              current: 'main',
              branches: ['main', 'fix-tax-rounding', 'release-v2'],
              committedAt: { main: STARTED, 'fix-tax-rounding': STARTED - 60_000, 'release-v2': STARTED - DAY },
              worktreePaths: { main: '/Users/dev/shop', 'release-v2': '/Users/dev/shop-release' }
            })
          }
          case 'git.checkout': {
            const { worktree, branch } = GitCheckout.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git checkout ${worktree} ${branch}`)
            return reply({ branch })
          }
          case 'git.commit': {
            const { worktree, message } = GitCommit.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            stagedFiles.clear()
            log(`git commit ${worktree}: ${message}`)
            return reply({ oid: 'deadbeef00000000000000000000000000000000' })
          }
          case 'git.diff': {
            const { worktree, filePath } = GitDiff.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            if (filePath === 'src/Checkout.tsx') {
              return reply({
                kind: 'text',
                originalContent: 'const price = 10\nconst label = "Buy"\nreturn label',
                modifiedContent: 'const price = 10\nconst label = "Checkout"\nconst tax = 2\nreturn label',
                originalIsBinary: false,
                modifiedIsBinary: false
              })
            }
            return reply({ kind: 'binary', originalContent: '', modifiedContent: '', originalIsBinary: true, modifiedIsBinary: true })
          }
          case 'git.history': {
            const { worktree } = GitHistory.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            return reply({
              hasIncomingChanges: false,
              hasOutgoingChanges: true,
              hasMore: false,
              limit: 12,
              items: [
                { id: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2', displayId: 'a1b2c3d', parentIds: ['9f8e7d6c5b4a9f8e7d6c5b4a9f8e7d6c5b4a9f8e'], subject: 'Add tax calculation to checkout', message: 'Add tax calculation to checkout\n\nRounds subtotal to 2 decimals before applying regional tax.', author: 'Narun', timestamp: STARTED - 300_000, statistics: { files: 2, insertions: 60, deletions: 4 } },
                { id: '9f8e7d6c5b4a9f8e7d6c5b4a9f8e7d6c5b4a9f8e', displayId: '9f8e7d6', parentIds: [], subject: 'Initial checkout layout', message: 'Initial checkout layout', author: 'Narun', timestamp: STARTED - DAY }
              ]
            })
          }
          case 'git.commitCompare': {
            const { worktree, commitId } = GitCommitCompare.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            if (commitId !== 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2') {
              return reply({ summary: { commitOid: commitId, parentOid: null, compareRef: commitId, baseRef: '', changedFiles: 0, status: 'invalid-commit', errorMessage: 'Commit not found' }, entries: [] })
            }
            log(`git commitCompare ${commitId.slice(0, 7)}`)
            return reply({
              summary: {
                commitOid: commitId,
                parentOid: '9f8e7d6c5b4a9f8e7d6c5b4a9f8e7d6c5b4a9f8e',
                compareRef: commitId,
                baseRef: '9f8e7d6c5b4a9f8e7d6c5b4a9f8e7d6c5b4a9f8e',
                changedFiles: 2,
                status: 'ready'
              },
              entries: [
                { path: 'src/Checkout.tsx', status: 'modified', added: 42, removed: 4 },
                { path: 'src/tax.ts', status: 'added', added: 18, removed: 0 }
              ]
            })
          }
          case 'git.commitDiff': {
            const { worktree, commitOid, filePath } = GitCommitDiff.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git commitDiff ${commitOid.slice(0, 7)} ${filePath}`)
            if (filePath === 'src/tax.ts') {
              return reply({
                kind: 'text',
                originalContent: '',
                modifiedContent: 'export function calcTax(cents: number) {\n  return Math.round(cents * 0.08)\n}',
                originalIsBinary: false,
                modifiedIsBinary: false,
                modifiedFromCommit: true
              })
            }
            return reply({
              kind: 'text',
              originalContent: 'const total = subtotal\nreturn total',
              modifiedContent: 'const tax = calcTax(subtotal)\nconst total = subtotal + tax\nreturn total',
              originalIsBinary: false,
              modifiedIsBinary: false,
              modifiedFromCommit: true
            })
          }
          case 'git.branchCompare': {
            const { worktree, baseRef } = GitBranchCompare.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git branchCompare ${baseRef}`)
            return reply({
              summary: {
                baseRef,
                baseOid: '9f8e7d6c5b4a9f8e7d6c5b4a9f8e7d6c5b4a9f8e',
                compareRef: 'HEAD',
                headOid: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2',
                mergeBase: '9f8e7d6c5b4a9f8e7d6c5b4a9f8e7d6c5b4a9f8e',
                changedFiles: 2,
                commitsAhead: 2,
                commitsBehind: 0,
                status: 'ready'
              },
              entries: [
                { path: 'src/Checkout.tsx', status: 'modified', added: 42, removed: 4 },
                { path: 'src/tax.ts', status: 'added', added: 18, removed: 0 }
              ]
            })
          }
          case 'git.branchDiff': {
            const { worktree, filePath } = GitBranchDiff.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git branchDiff ${filePath}`)
            return reply({
              kind: 'text',
              originalContent: 'const total = subtotal\nreturn total',
              modifiedContent: 'const tax = calcTax(subtotal)\nconst total = subtotal + tax\nreturn total',
              originalIsBinary: false,
              modifiedIsBinary: false,
              modifiedFromCommit: true
            })
          }
          case 'files.list': {
            const { worktree } = WorktreeSelector.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const files = Object.keys(fakeFiles)
              .sort((a, b) => a.localeCompare(b))
              .map((relativePath) => ({
                relativePath,
                basename: relativePath.split('/').pop() ?? relativePath,
                kind: fakeFiles[relativePath].isBinary ? 'binary' : 'text'
              }))
            log(`files list (${files.length})`)
            return reply({ worktree: 'w1', rootPath: '/Users/dev/shop', files, totalCount: files.length, truncated: false })
          }
          case 'files.read': {
            const { worktree, relativePath } = FileOpen.parse(msg.params)
            const key = relativePath.replace(/^\/+|\/+$/g, '')
            if (key === 'MEMORY.md' && worktree in botMemoryFiles) {
              const content = botMemoryFiles[worktree]
              log(`files read ${worktree}/${key}`)
              return reply({ worktree, relativePath: key, content, truncated: false, byteLength: Buffer.byteLength(content, 'utf8') })
            }
            if (worktree in botHomeExtras && key in botHomeExtras[worktree]) {
              const content = botHomeExtras[worktree][key]
              log(`files read ${worktree}/${key}`)
              return reply({ worktree, relativePath: key, content, truncated: false, byteLength: Buffer.byteLength(content, 'utf8') })
            }
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const found = fakeFiles[key]
            if (!found) return fail('file_not_found', `File not found: ${key}`)
            if (found.isBinary) return fail('binary_file', 'binary_file')
            const content = fakeRound101Files.get(key) ?? found.content
            log(`files read ${key}`)
            return reply({ worktree: 'w1', relativePath: key, content, truncated: false, byteLength: Buffer.byteLength(content, 'utf8') })
          }
          case 'files.readChunk': {
            const { worktree, relativePath, offset, length } = FileReadChunk.parse(msg.params)
            const key = relativePath.replace(/^\/+|\/+$/g, '')
            const raw = key === 'MEMORY.md' && worktree in botMemoryFiles
              ? botMemoryFiles[worktree]
              : worktree in botHomeExtras && key in botHomeExtras[worktree]
                ? botHomeExtras[worktree][key]
                : worktree === 'id:w1'
                  ? fakeFiles[key]?.content
                  : undefined
            if (raw === undefined) return fail('file_not_found', `File not found: ${key}`)
            const buf = Buffer.from(raw, 'utf8')
            const start = Math.min(offset, buf.length)
            const slice = buf.subarray(start, Math.min(buf.length, start + length))
            log(`files readChunk ${key} offset=${start} len=${slice.length}`)
            return reply({
              contentBase64: slice.toString('base64'),
              bytesRead: slice.length,
              eof: start + slice.length >= buf.length,
              size: buf.length,
              mtime: STARTED,
              ctime: STARTED
            })
          }
          case 'files.readDocPreview': {
            const { worktree, relativePath } = DocPreviewFileRead.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const key = relativePath.replace(/^\/+|\/+$/g, '')
            const found = fakeFiles[key]
            if (!found) return fail('file_not_found', `File not found: ${key}`)
            log(`files readDocPreview ${key}`)
            return reply({
              content: found.content,
              isBinary: found.isBinary,
              ...(found.mimeType ? { mimeType: found.mimeType } : {})
            })
          }
          case 'files.pathsExist': {
            const { worktree, relativePaths } = FilePathsExist.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`files pathsExist (${relativePaths.length})`)
            return reply(
              relativePaths.map((p: string) => {
                const key = p.replace(/^\/+|\/+$/g, '')
                return { exists: key === '' || key in fakeFiles || key in fakeDirs }
              })
            )
          }
          case 'files.readChatImage': {
            const { worktree, path } = ChatImageRead.parse(msg.params)
            if (worktree !== 'id:w1' && !worktree.startsWith('folder:') && !worktree.startsWith('id:folder:')) {
              throw new Error('selector_not_found')
            }
            if (!/\.(png|jpe?g|webp)$/i.test(path)) return fail('not_an_image', 'not_an_image')
            log(`files readChatImage ${path}`)
            return reply({ content: picture, isBinary: true, isImage: true, mimeType: 'image/png' })
          }
          case 'files.open': {
            const { worktree, relativePath } = FileOpenTab.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const key = relativePath.replace(/^\/+|\/+$/g, '')
            if (key in fakeDirs) return fail('invalid_argument', `EISDIR: illegal operation on a directory, open '${key}'`)
            const found = fakeFiles[key]
            if (!found) return fail('file_not_found', `ENOENT: no such file or directory, open '${key}'`)
            const kind = found.isImage ? 'image' : found.isBinary ? 'binary' : key.endsWith('.md') ? 'markdown' : 'text'
            log(`files open ${key}`)
            return reply({ worktree: 'w1', relativePath: key, kind, opened: true })
          }
          case 'files.openDiff': {
            const { worktree, relativePath } = FileOpenDiff.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const key = relativePath.replace(/^\/+|\/+$/g, '')
            const found = fakeFiles[key]
            const kind = found?.isBinary ? 'binary' : key.endsWith('.md') ? 'markdown' : 'text'
            log(`files openDiff ${key}`)
            return reply({ worktree: 'w1', relativePath: key, kind, opened: true })
          }
          case 'files.readDir': {
            const { worktree, relativePath, limit } = FileDirRead.parse(msg.params)
            const key = relativePath.replace(/^\/+|\/+$/g, '')
            if (worktree in botHomeExtras) {
              const prefix = key ? `${key}/` : ''
              const entries = Object.keys(botHomeExtras[worktree])
                .filter((p) => p.startsWith(prefix) && !p.slice(prefix.length).includes('/'))
                .map((p) => ({ name: p.slice(prefix.length), isDirectory: false }))
              log(`files readDir ${worktree}/${key || '.'} (${entries.length})`)
              return reply({ entries: entries.slice(0, limit ?? entries.length), total: entries.length, hasMore: false })
            }
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const all = fakeDirs[key] ?? []
            const cap = limit ?? all.length
            log(`files readDir ${key || '.'}`)
            return reply({ entries: all.slice(0, cap), total: all.length, hasMore: all.length > cap })
          }
          case 'files.readPreview': {
            const { worktree, relativePath } = FileOpen.parse(msg.params)
            const key = relativePath.replace(/^\/+|\/+$/g, '')
            if (key === 'MEMORY.md' && worktree in botMemoryFiles) {
              log(`files readPreview ${worktree}/${key}`)
              return reply({ content: botMemoryFiles[worktree], isBinary: false })
            }
            if (worktree in botHomeExtras && key in botHomeExtras[worktree]) {
              log(`files readPreview ${worktree}/${key}`)
              return reply({ content: botHomeExtras[worktree][key], isBinary: false })
            }
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const found = fakeFiles[key]
            if (!found) throw new Error('file_not_found')
            log(`files readPreview ${key}`)
            return reply(found)
          }
          case 'files.searchPaths': {
            const { worktree, query, limit } = FilePathSearch.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const needle = query.trim().toLowerCase()
            const matched = Object.keys(fakeFiles)
              .filter((p) => p.toLowerCase().includes(needle))
              .map((relativePath) => ({
                relativePath,
                basename: relativePath.split('/').pop() ?? relativePath,
                kind: fakeFiles[relativePath].isBinary ? 'binary' : 'text'
              }))
            const cap = limit ?? 16
            log(`files searchPaths ${query} (${matched.length})`)
            return reply({
              worktree: 'w1',
              rootPath: '/Users/dev/shop',
              files: matched.slice(0, cap),
              totalCount: matched.length,
              truncated: matched.length > cap
            })
          }
          case 'files.search': {
            const { worktree, query, caseSensitive, maxResults } = FileSearch.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            const needle = caseSensitive ? query : query.toLowerCase()
            const cap = maxResults ?? 20
            const files: any[] = []
            let totalMatches = 0
            for (const [relativePath, entry] of Object.entries(fakeFiles)) {
              if (entry.isBinary) continue
              const matches: any[] = []
              entry.content.split('\n').forEach((lineContent, idx) => {
                const hay = caseSensitive ? lineContent : lineContent.toLowerCase()
                const col = hay.indexOf(needle)
                if (col >= 0 && totalMatches < cap) {
                  matches.push({ line: idx + 1, column: col + 1, matchLength: query.length, lineContent })
                  totalMatches++
                }
              })
              if (matches.length > 0) files.push({ filePath: `/Users/dev/shop/${relativePath}`, relativePath, matches, matchCount: matches.length })
            }
            log(`files search ${query} (${totalMatches})`)
            return reply({ files, totalMatches, truncated: false })
          }
          case 'git.abortMerge': {
            const { worktree } = GitAbortOperation.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git abortMerge ${worktree}`)
            return reply({ aborted: true })
          }
          case 'git.abortRebase': {
            const { worktree } = GitAbortOperation.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git abortRebase ${worktree}`)
            return reply({ aborted: true })
          }
          case 'git.push': {
            const { worktree, publish } = GitPushParams.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git push ${worktree}${publish ? ' publish=true' : ''}`)
            return reply({ pushed: true })
          }
          case 'git.pull': {
            const { worktree } = GitWorktreeOp.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git pull ${worktree}`)
            return reply({ autostashConflict: false })
          }
          case 'git.fetch': {
            const { worktree } = GitWorktreeOp.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git fetch ${worktree}`)
            return reply({ fetched: true })
          }
          case 'git.fastForward': {
            const { worktree } = GitWorktreeOp.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git fastForward ${worktree}`)
            return reply({ ok: true, autostashConflict: false })
          }
          case 'git.rebaseFromBase': {
            const { worktree, baseRef } = GitRebaseFromBase.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git rebaseFromBase ${worktree} onto ${baseRef}`)
            return reply({ ok: true, autostashConflict: false, headOid: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2' })
          }
          case 'git.completeMerge': {
            const { worktree } = GitWorktreeOp.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git completeMerge ${worktree}`)
            return reply({ success: true })
          }
          case 'git.atRiskLocalFiles': {
            const { worktree } = GitWorktreeOp.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`git atRiskLocalFiles ${worktree}`)
            return reply({ count: 1, samplePaths: ['.env.local'], complete: true })
          }
          case 'terminal.read': {
            const { terminal, limit } = TerminalRead.parse(msg.params)
            if (terminal !== 'term_1') throw new Error('terminal_not_found')
            const tail = [
              '\u001b[32mPASS\u001b[0m src/Checkout.test.tsx',
              'Running integration checks\r\u001b[36mBuilding bundle…\u001b[0m',
              'Watching for file changes.'
            ].slice(-(limit ?? 30))
            log(`terminal read ${terminal}`)
            return reply({
              terminal: {
                handle: terminal,
                status: 'running',
                tail,
                truncated: false,
                nextCursor: '3',
                source: 'screen'
              }
            })
          }
          case 'terminal.agentStatus': {
            const { terminal } = TerminalHandle.parse(msg.params)
            return reply({ agentStatus: { handle: terminal, isRunningAgent: true, status: 'working' } })
          }
          case 'terminal.inspectProcess': {
            const params = TerminalInspectProcess.parse(msg.params)
            if (params.terminal !== 'term_1') throw new Error('terminal_gone')
            log(`terminal inspectProcess ${params.terminal} scan=${params.scanChildProcesses === true} cmd=${params.includeForegroundCommandLines === true}`)
            return reply({
              process: {
                foregroundProcess: 'npm',
                hasChildProcesses: true,
                childProcessEvidence: 'children',
                runningWork: 'running',
                ...(params.includeForegroundCommandLines === true
                  ? { foregroundCommandLines: ['npm run dev', 'vite'] }
                  : {})
              }
            })
          }
          case 'hostedReview.forBranch': {
            const params = HostedReviewForBranch.parse(msg.params)
            log(`hostedReview forBranch ${params.repo} ${params.branch}`)
            const review = params.branch.includes('gitlab')
              ? {
                  provider: 'gitlab',
                  number: 77,
                  state: 'open',
                  title: 'Add timeout retries',
                  url: 'https://gitlab.com/dev/shop/-/merge_requests/77',
                  status: 'success',
                  checksSummary: { state: 'success', total: 4, passed: 4, failed: 0, pending: 0, neutral: 0 },
                  updatedAt: new Date(STARTED).toISOString(),
                  mergeable: 'MERGEABLE',
                  reviewDecision: 'APPROVED',
                  baseRefName: 'main',
                  headSha: 'c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4',
                  gitlabProject: { host: 'gitlab.com', path: 'dev/shop' }
                }
              : {
                  provider: 'github',
                  number: 42,
                  state: prState,
                  title: prTitle,
                  url: 'https://github.com/dev/shop/pull/42',
                  status: 'failure',
                  checksSummary: { state: 'failure', total: 3, passed: 1, failed: 1, pending: 1, neutral: 0 },
                  updatedAt: new Date(STARTED).toISOString(),
                  mergeable: 'MERGEABLE',
                  reviewDecision: 'APPROVED',
                  mergeQueueRequired: false,
                  autoMergeAllowed: true,
                  autoMergeEnabled: false,
                  baseRefName: 'main',
                  headSha: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2'
                }
            return reply(params.reportReadOutcome === true ? { review, readOutcome: 'provider' } : review)
          }
          case 'hostedReview.detectProvider': {
            const parsed = HostedReviewDetectProvider.parse(msg.params)
            log(`hostedReview detectProvider ${parsed.repo}`)
            return reply('github')
          }
          case 'hostedReview.getCreationEligibility': {
            const parsed = HostedReviewCreationEligibility.parse(msg.params)
            log(`pr eligibility ${parsed.repo} ${parsed.branch}`)
            return reply({
              provider: 'github',
              review: null,
              canCreate: parsed.hasUpstream === true && !parsed.hasUncommittedChanges,
              blockedReason: parsed.hasUncommittedChanges ? 'dirty' : parsed.hasUpstream === true ? null : 'no_upstream',
              nextAction: parsed.hasUncommittedChanges ? 'commit' : parsed.hasUpstream === true ? null : 'publish',
              reviewLookupOutcome: 'not_found',
              defaultBaseRef: 'main',
              head: parsed.branch,
              stackedCreationSupported: true
            })
          }
          case 'git.generatePullRequestFields': {
            const parsed = GitGeneratePullRequestFields.parse(msg.params)
            log(`pr draft ${parsed.worktree} -> ${parsed.base}`)
            return reply({
              success: true,
              fields: {
                base: parsed.base,
                title: 'Add checkout tax calculation',
                body: 'Implements regional tax rounding.\nAdds unit tests for discounts.',
                draft: parsed.draft
              },
              agentLabel: 'Claude'
            })
          }
          case 'git.cancelGeneratePullRequestFields': {
            const { worktree } = GitWorktreeOp.parse(msg.params)
            log(`git cancelGeneratePullRequestFields ${worktree}`)
            return reply({ cancelled: true })
          }
          case 'hostedReview.create': {
            const parsed = HostedReviewCreate.parse(msg.params)
            log(`pr create ${parsed.repo} ${parsed.head} -> ${parsed.base}: ${parsed.title}`)
            return reply({
              ok: true,
              number: 46,
              url: 'https://github.com/dev/shop/pull/46'
            })
          }
          case 'hostedReview.createStacked': {
            const parsed = HostedReviewCreate.parse(msg.params)
            const head = parsed.head?.trim() ?? ''
            if (!head || head === parsed.base.trim()) {
              return reply({
                ok: false,
                code: 'validation',
                reason: 'stack_same_parent',
                error: 'Head and base branches are the same'
              })
            }
            log(`pr createStacked ${parsed.repo} ${head} -> ${parsed.base}: ${parsed.title}`)
            return reply({
              ok: true,
              number: 99,
              url: 'https://github.com/dev/shop/pull/99',
              stackNumber: 2,
              parentReview: {
                number: 42,
                state: 'open',
                title: 'Add checkout tax calculation',
                url: 'https://github.com/dev/shop/pull/42'
              }
            })
          }
          case 'git.discard': {
            const { worktree, filePath } = GitFilePath.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            stagedFiles.delete(filePath)
            log(`git discard ${filePath}`)
            return reply({ discarded: true })
          }
          case 'github.prForBranch': {
            const { repo, branch } = PrForBranch.parse(msg.params)
            if (process.env.NO_LINKED_PR === '1' || repo !== 'r-shop' || branch !== 'main') return reply({ kind: 'no-pr', fetchedAt: Date.now() })
            return reply({
              kind: 'found',
              fetchedAt: Date.now(),
              pr: {
                number: 42,
                title: prTitle,
                state: prState,
                url: 'https://github.com/dev/shop/pull/42',
                checksStatus: 'failure',
                checksSummary: { state: 'failure', total: 3, passed: 1, failed: 1, pending: 1, neutral: 0 },
                updatedAt: new Date(STARTED).toISOString(),
                mergeable: 'MERGEABLE',
                reviewDecision: 'APPROVED',
                viewerCanMerge: true,
                mergeQueueRequired: false,
                autoMergeAllowed: true,
                autoMergeEnabled: false,
                mergeMethodSettings: { defaultMethod: 'squash', allowedMethods: { merge: true, squash: true, rebase: true } },
                baseRefName: 'main',
                headSha: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2',
                failingCheckNames: ['unit-tests']
              }
            })
          }
          case 'github.prChecks': {
            const { repo, prNumber } = PullRequestChecks.parse(msg.params)
            if (repo !== 'r-shop') throw new Error('pr_not_found')
            if (prNumber === 45) {
              return reply([
                { name: 'lint', status: 'completed', conclusion: 'success', url: null, checkRunId: 201 },
                { name: 'unit-tests', status: 'completed', conclusion: 'success', url: null, checkRunId: 202 }
              ])
            }
            if (prNumber !== 42) throw new Error('pr_not_found')
            return reply([
              { name: 'lint', status: 'completed', conclusion: 'success', url: null, checkRunId: 101 },
              { name: 'deploy-preview', status: 'in_progress', conclusion: null, url: null, checkRunId: 102 },
              { name: 'unit-tests', status: 'completed', conclusion: 'failure', url: 'https://github.com/dev/shop/runs/103', checkRunId: 103, workflowRunId: 501 }
            ])
          }
          case 'github.prCheckDetails': {
            const { repo, checkRunId, checkName } = PullRequestCheckDetails.parse(msg.params)
            if (repo !== 'r-shop' || (checkRunId !== 103 && checkName !== 'unit-tests')) throw new Error('check_not_found')
            return reply({
              name: 'unit-tests',
              status: 'completed',
              conclusion: 'failure',
              url: 'https://github.com/dev/shop/runs/103',
              detailsUrl: null,
              startedAt: new Date(STARTED - 60_000).toISOString(),
              completedAt: new Date(STARTED).toISOString(),
              title: '1 test failed in Checkout.test.tsx',
              summary: 'Expected tax total to equal 12.00, received 10.00.',
              text: null,
              annotations: [
                { path: 'src/Checkout.test.tsx', startLine: 28, endLine: 28, annotationLevel: 'failure', title: 'AssertionError', message: 'Expected 12.00, got 10.00', rawDetails: null }
              ],
              jobs: [
                {
                  id: 103,
                  name: 'unit-tests',
                  status: 'completed',
                  conclusion: 'failure',
                  startedAt: null,
                  completedAt: null,
                  url: null,
                  logTail: 'FAIL src/Checkout.test.tsx\n  × calculates tax\n    Expected: 12.00\n    Received: 10.00',
                  logState: 'available',
                  steps: [
                    { name: 'Install deps', status: 'completed', conclusion: 'success', startedAt: null, completedAt: null },
                    { name: 'Run vitest', status: 'completed', conclusion: 'failure', startedAt: null, completedAt: null }
                  ]
                }
              ]
            })
          }
          case 'github.rerunPRChecks': {
            const { repo, prNumber, failedOnly } = RerunPullRequestChecks.parse(msg.params)
            if (repo !== 'r-shop' || prNumber !== 42) return reply({ ok: false, error: 'pr_not_found' })
            log(`rerun checks pr=${prNumber} failedOnly=${failedOnly}`)
            return reply({ ok: true, count: failedOnly ? 1 : 3 })
          }
          case 'github.prComments': {
            const { repo, prNumber } = PullRequestComments.parse(msg.params)
            if (repo !== 'r-shop') throw new Error('pr_not_found')
            if (prNumber === 45) return reply([])
            if (prNumber !== 42) throw new Error('pr_not_found')
            return reply(prComments)
          }
          case 'github.addIssueComment': {
            const { repo, number, body, type } = IssueComment.parse(msg.params)
            if (repo !== 'r-shop' || (number !== 42 && number !== 18)) return reply({ ok: false, error: 'pr_not_found' })
            const comment = {
              id: (number === 42 ? 700 + prComments.length : 800 + issueComments.length) + 1,
              author: 'you',
              authorAvatarUrl: '',
              body,
              createdAt: new Date().toISOString(),
              url: `https://github.com/dev/shop/${number === 42 ? 'pull' : 'issues'}/${number}#c${Date.now()}`
            }
            if (number === 42) prComments = [...prComments, comment]
            if (number === 18) issueComments = [...issueComments, comment]
            log(`pr comment ${type ?? 'issue'} #${number}: ${body}`)
            return reply({ ok: true, comment })
          }
          case 'github.resolveReviewThread': {
            const { repo, threadId, resolve } = ReviewThread.parse(msg.params)
            if (repo !== 'r-shop') return reply(false)
            prComments = prComments.map((c) => (c.threadId === threadId ? { ...c, isResolved: resolve } : c))
            log(`thread ${threadId} resolved=${resolve}`)
            return reply(true)
          }
          case 'github.addPRReviewCommentReply': {
            const { repo, prNumber, commentId, body, threadId, path, line } = PRReviewCommentReply.parse(msg.params)
            if (repo !== 'r-shop' || prNumber !== 42) return reply({ ok: false, error: 'pr_not_found' })
            const parent = prComments.find((c) => c.id === commentId)
            const comment = {
              id: 700 + prComments.length + 1,
              author: 'you',
              authorAvatarUrl: '',
              body,
              createdAt: new Date().toISOString(),
              url: `https://github.com/dev/shop/pull/${prNumber}#r${700 + prComments.length + 1}`,
              path: path ?? parent?.path,
              line: line ?? parent?.line,
              threadId: threadId ?? parent?.threadId,
              isResolved: parent?.isResolved ?? false
            }
            prComments = [...prComments, comment]
            log(`pr reply #${prNumber} on ${commentId}: ${body}`)
            return reply({ ok: true, comment })
          }
          case 'github.markPRReadyForReview': {
            const { repo, prNumber } = MarkPrReadyForReview.parse(msg.params)
            if (repo !== 'r-shop' || prNumber !== 42) return reply({ ok: false, error: 'pr_not_found' })
            prState = 'open'
            log(`pr #${prNumber} marked ready`)
            return reply({ ok: true })
          }
          case 'github.updatePRTitle': {
            const { repo, prNumber, title } = UpdatePrTitle.parse(msg.params)
            if (repo !== 'r-shop' || prNumber !== 42) return reply(false)
            prTitle = title
            log(`pr #${prNumber} title=${title}`)
            return reply(true)
          }
          case 'github.listAssignableUsers': {
            const { repo } = RepoWithGitHubAccountExpectation.parse(msg.params)
            if (repo !== 'r-shop') return reply([])
            return reply(fakeAssignableUsers)
          }
          case 'github.listLabels': {
            const { repo } = RepoLabelsParams.parse(msg.params)
            if (repo !== 'r-shop') return reply([])
            return reply(['bug', 'checkout', 'enhancement', 'high-priority'])
          }
          case 'github.requestPRReviewers': {
            const { repo, prNumber, reviewers } = PrReviewers.parse(msg.params)
            if (repo !== 'r-shop' || prNumber !== 42) return reply({ ok: false, error: 'pr_not_found' })
            for (const login of reviewers) {
              if (!prReviewers.some((r) => r.login.toLowerCase() === login.toLowerCase())) {
                const known = fakeAssignableUsers.find((u) => u.login.toLowerCase() === login.toLowerCase())
                prReviewers = [...prReviewers, known ?? { login, name: null, avatarUrl: '' }]
              }
            }
            log(`pr #${prNumber} requested reviewers=${reviewers.join(',')}`)
            return reply({ ok: true })
          }
          case 'github.removePRReviewers': {
            const { repo, prNumber, reviewers } = PrReviewers.parse(msg.params)
            if (repo !== 'r-shop' || prNumber !== 42) return reply({ ok: false, error: 'pr_not_found' })
            const drop = new Set(reviewers.map((r) => r.toLowerCase()))
            prReviewers = prReviewers.filter((r) => !drop.has(r.login.toLowerCase()))
            log(`pr #${prNumber} removed reviewers=${reviewers.join(',')}`)
            return reply({ ok: true })
          }
          case 'github.markPRDraft': {
            const { repo, prNumber } = MarkPrDraft.parse(msg.params)
            if (repo !== 'r-shop' || prNumber !== 42) return reply({ ok: false, error: 'pr_not_found' })
            prState = 'draft'
            log(`pr #${prNumber} converted to draft`)
            return reply({ ok: true })
          }
          case 'github.updatePRState': {
            const { repo, prNumber, updates } = UpdatePrState.parse(msg.params)
            if (repo !== 'r-shop' || prNumber !== 42) return reply({ ok: false, error: 'pr_not_found' })
            prState = updates.state
            log(`pr #${prNumber} state=${updates.state}`)
            return reply({ ok: true })
          }
          case 'github.mergePR': {
            const { repo, prNumber, method, expectedHeadSha } = MergePr.parse(msg.params)
            if (repo !== 'r-shop' || prNumber !== 42) return reply({ ok: false, error: 'pr_not_found' })
            if (expectedHeadSha && expectedHeadSha !== 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2') {
              return reply({ ok: false, error: 'head_changed' })
            }
            log(`pr #${prNumber} merged (${method ?? 'squash'})`)
            return reply({ ok: true })
          }
          case 'github.setPRAutoMerge': {
            const { repo, prNumber, enabled, method } = SetPrAutoMerge.parse(msg.params)
            if (repo !== 'r-shop' || prNumber !== 42) return reply({ ok: false, error: 'pr_not_found' })
            log(`pr #${prNumber} auto-merge=${enabled} (${method ?? 'squash'})`)
            return reply({ ok: true })
          }
          case 'github.countWorkItems': {
            const params = z.object({
              repo: z.string().min(1),
              query: z.string().optional(),
              wakeWslDistro: z.boolean().optional()
            }).parse(msg.params)
            log(`github countWorkItems ${params.repo} ${params.query ?? ''}`)
            if (params.repo !== 'r-shop') return reply(0)
            const tokens = (params.query ?? '').trim().split(/\s+/).filter(Boolean).map((t) => t.toLowerCase())
            const wantPr = tokens.includes('is:pr') || tokens.includes('is:pull-request')
            const wantIssue = tokens.includes('is:issue')
            const wantOpen = tokens.includes('is:open') || tokens.includes('state:open')
            const wantClosed = tokens.includes('is:closed') || tokens.includes('state:closed')
            const wantMerged = tokens.includes('is:merged') || tokens.includes('state:merged')
            const wantAll = tokens.includes('state:all')
            const terms = tokens.filter((t) => !t.startsWith('is:') && !t.startsWith('state:'))
            const pool = wantPr && !wantIssue
              ? fakeRepoPrs()
              : wantIssue && !wantPr
                ? repoIssues
                : [...fakeRepoPrs(), ...repoIssues]
            const count = pool.filter((item: any) => {
              if (!wantAll) {
                if (wantMerged && item.state !== 'merged') return false
                if (wantOpen && item.state !== 'open' && item.state !== 'draft') return false
                if (wantClosed && item.state !== 'closed' && item.state !== 'merged') return false
              }
              if (terms.length) {
                const body = item.type === 'pr'
                  ? `Details for PR #${item.number}.`
                  : item.number === 18
                    ? 'When a 15% promo code is applied, tax should round half-up to the nearest cent.'
                    : ''
                const hay = `${item.title ?? ''} ${body}`.toLowerCase()
                if (!terms.every((term) => hay.includes(term))) return false
              }
              return true
            }).length
            return reply(count)
          }
          case 'github.listWorkItems': {
            const { repo, limit, query } = WorkItemsList.parse(msg.params)
            if (repo !== 'r-shop') return reply({ items: [], sources: { issues: null, prs: null, originCandidate: null, upstreamCandidate: null } })
            const needle = query?.trim().toLowerCase() ?? ''
            const combined = [...fakeRepoPrs(), ...repoIssues].filter((item: any) => {
              if (!needle) return true
              const hay = `${item.number} ${item.title} ${(item.labels ?? []).join(' ')} ${item.author ?? ''}`.toLowerCase()
              return hay.includes(needle)
            })
            return reply({
              items: combined.slice(0, limit ?? 32),
              sources: {
                issues: { owner: 'dev', repo: 'shop' },
                prs: { owner: 'dev', repo: 'shop' },
                originCandidate: { owner: 'dev', repo: 'shop' },
                upstreamCandidate: null
              }
            })
          }
          case 'github.workItemDetails': {
            const { repo, number, type } = WorkItemDetails.parse(msg.params)
            if (repo !== 'r-shop') throw new Error('work_item_not_found')
            if (type === 'pr') {
              const pr = fakeRepoPrs().find((p) => p.number === number)
              if (!pr) throw new Error('pr_not_found')
              if (number === 42) {
                return reply({
                  item: { ...pr, isCrossRepository: false },
                  body: `Details for PR #${number}.`,
                  comments: prComments,
                  baseSha: 'base0001',
                  headSha: 'head0042',
                  pullRequestId: 'PR_kwDO42',
                  isCrossRepository: false,
                  files: [
                    {
                      path: 'src/tax.ts',
                      status: 'modified',
                      additions: 12,
                      deletions: 3,
                      isBinary: false,
                      viewed: pr42FileViewed,
                      viewerViewedState: pr42FileViewed ? 'VIEWED' : 'UNVIEWED'
                    }
                  ]
                })
              }
              return reply({ item: pr, body: `Details for PR #${number}.`, comments: [], headSha: pr.headSha })
            }
            const issue = repoIssues.find((i) => i.number === number)
            if (!issue) throw new Error('issue_not_found')
            const body = number === 18
              ? 'When a 15% promo code is applied, tax should round half-up to the nearest cent.'
              : ''
            const assignees = (issue.assignees ?? []).map((a: any) => (typeof a === 'string' ? a : a.login))
            return reply({ item: issue, body, comments: number === 18 ? issueComments : [], assignees })
          }
          case 'github.createIssue': {
            const { repo, title } = CreateIssue.parse(msg.params)
            if (repo !== 'r-shop') return reply({ ok: false, error: 'repo_not_found' })
            const number = 22 + repoIssues.length - 2
            repoIssues = [{ id: `issue:${number}`, type: 'issue', number, title, state: 'open', url: `https://github.com/dev/shop/issues/${number}`, labels: [], author: 'narun', assignees: [], updatedAt: new Date().toISOString() }, ...repoIssues]
            log(`issue created #${number}: ${title}`)
            return reply({ ok: true, number, url: `https://github.com/dev/shop/issues/${number}` })
          }
          case 'github.updateIssue': {
            const { repo, number, updates } = UpdateIssue.parse(msg.params)
            const target: any = repo === 'r-shop' ? repoIssues.find((i) => i.number === number) : null
            if (!target) return reply({ ok: false, error: 'issue_not_found' })
            if (updates.state) target.state = updates.state
            if (updates.title) target.title = updates.title
            if (updates.addLabels?.length) {
              const cur: string[] = target.labels ?? []
              target.labels = [...cur, ...updates.addLabels.filter((l: string) => !cur.some((c) => c.toLowerCase() === l.toLowerCase()))]
            }
            if (updates.removeLabels?.length) {
              const drop = new Set(updates.removeLabels.map((l: string) => l.toLowerCase()))
              target.labels = (target.labels ?? []).filter((l: string) => !drop.has(l.toLowerCase()))
            }
            if (updates.addAssignees?.length) {
              const cur: any[] = target.assignees ?? []
              for (const login of updates.addAssignees) {
                if (!cur.some((a) => (typeof a === 'string' ? a : a.login).toLowerCase() === login.toLowerCase())) {
                  const known = fakeAssignableUsers.find((u) => u.login.toLowerCase() === login.toLowerCase())
                  cur.push(known ?? { login, name: null, avatarUrl: '' })
                }
              }
              target.assignees = cur
            }
            if (updates.removeAssignees?.length) {
              const drop = new Set(updates.removeAssignees.map((a: string) => a.toLowerCase()))
              target.assignees = (target.assignees ?? []).filter((a: any) => !drop.has((typeof a === 'string' ? a : a.login).toLowerCase()))
            }
            log(`issue #${number} updated ${JSON.stringify(updates)}`)
            return reply({ ok: true })
          }
          case 'linear.getIssue': {
            const { id } = LinearIssueId.parse(msg.params)
            const issue = [
              linearIssue142(true),
              {
                id: 'lin-150',
                workspaceId: 'lw-1',
                workspaceName: 'Acme',
                identifier: 'ENG-150',
                title: 'Mobile Safari viewport keyboard overlap',
                description: 'Keep the checkout submit bar visible when the mobile keyboard opens.',
                url: 'https://linear.app/acme/issue/ENG-150',
                state: { name: 'Todo', type: 'unstarted', color: '#e2e2e2' },
                team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                labels: ['mobile'],
                labelIds: ['l-3'],
                assignee: { id: 'u-2', displayName: 'Alice' },
                priority: 3,
                updatedAt: new Date(STARTED - 60_000).toISOString()
              }
            ].find((i) => i.identifier === id || i.id === id)
            if (!issue) return reply(null)
            log(`linear getIssue ${id}`)
            return reply(issue)
          }
          case 'linear.status': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('linear.status expects no params')
            }
            log('linear status')
            return reply(linearStatusSnapshot())
          }
          case 'linear.listIssues': {
            const parsed: any = LinearListIssues.parse(msg.params ?? {})
            const all = [
              ...linearExtraIssues,
              linearIssue142(),
              {
                id: 'lin-150',
                workspaceId: 'lw-1',
                identifier: 'ENG-150',
                title: 'Mobile Safari viewport keyboard overlap',
                description: 'Keep the checkout submit bar visible when the mobile keyboard opens.',
                url: 'https://linear.app/acme/issue/ENG-150',
                state: { name: 'Todo', type: 'unstarted', color: '#e2e2e2' },
                team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                labels: ['mobile'],
                labelIds: ['l-3'],
                assignee: { id: 'u-2', displayName: 'Alice' },
                priority: 3,
                updatedAt: new Date(STARTED - 60_000).toISOString()
              }
            ]
            const filter = parsed?.filter ?? 'assigned'
            const items = filter === 'assigned' ? all.filter((i) => i.assignee?.displayName === 'Narun') : all
            log(`linear listIssues ${filter} (${items.length})`)
            return reply({ items, hasMore: false })
          }
          case 'linear.listTeams': {
            LinearWorkspaceSelection.parse(msg.params ?? {})
            log(`linear listTeams (${linearTeams.length})`)
            return reply(linearTeams)
          }
          case 'linear.listProjects': {
            const parsed = LinearListProjects.parse(msg.params ?? {})
            const needle = parsed?.query?.trim().toLowerCase() ?? ''
            const ws = parsed?.workspaceId
            let projects = [linearProject1Summary(), ...linearExtraProjects].filter((p) => {
              if (ws && ws !== 'all' && p.workspaceId !== ws) return false
              if (needle && !`${p.name} ${p.description ?? ''}`.toLowerCase().includes(needle)) return false
              return true
            })
            if (parsed?.limit !== undefined) {
              projects = projects.slice(0, Math.max(0, Math.floor(parsed.limit)))
            }
            log(`linear listProjects (${projects.length})`)
            return reply({ items: projects, hasMore: false })
          }
          case 'linear.getProject': {
            const { id, workspaceId } = LinearProjectId.parse(msg.params)
            if (id === 'proj-1') {
              log(`linear getProject ${id} (${workspaceId})`)
              return reply(linearProject1Detail())
            }
            const extra = linearExtraProjects.find((p) => p.id === id && p.workspaceId === workspaceId)
            log(`linear getProject ${id} (${workspaceId})`)
            return reply(extra ?? null)
          }
          case 'linear.listProjectIssues': {
            const { projectId, workspaceId, limit } = LinearProjectIssues.parse(msg.params)
            if (projectId !== 'proj-1') return reply({ items: [], hasMore: false })
            const cap = limit !== undefined ? Math.max(0, Math.floor(limit)) : 20
            const items = [linearIssue142(true)].slice(0, cap)
            log(`linear listProjectIssues ${projectId} (${workspaceId}, ${items.length})`)
            return reply({ items, hasMore: false })
          }
          case 'linear.createIssue': {
            const { teamId, title, description } = LinearCreateIssue.parse(msg.params)
            const team = linearTeams.find((t) => t.id === teamId)
            if (!team) return reply({ ok: false, error: 'Team not found' })
            const num = 151 + linearExtraIssues.length
            const identifier = `${team.key}-${num}`
            const created = {
              id: `lin-${num}`,
              workspaceId: team.workspaceId,
              identifier,
              title,
              description: description ?? '',
              url: `https://linear.app/acme/issue/${identifier}`,
              state: { name: 'Todo', type: 'unstarted', color: '#e2e2e2' },
              team: { id: team.id, name: team.name, key: team.key },
              labels: [],
              labelIds: [],
              assignee: { id: 'u-1', displayName: 'Narun' },
              priority: 0,
              updatedAt: new Date().toISOString()
            }
            linearExtraIssues = [created, ...linearExtraIssues]
            log(`linear createIssue ${identifier}: ${title}`)
            return reply({ ok: true, id: created.id, identifier, title, url: created.url })
          }
          case 'linear.searchIssues': {
            const { query } = LinearSearchIssues.parse(msg.params)
            const needle = query.trim().toLowerCase()
            const all = [
              linearIssue142(),
              {
                id: 'lin-150',
                workspaceId: 'lw-1',
                identifier: 'ENG-150',
                title: 'Mobile Safari viewport keyboard overlap',
                description: 'Keep the checkout submit bar visible when the mobile keyboard opens.',
                url: 'https://linear.app/acme/issue/ENG-150',
                state: { name: 'Todo', type: 'unstarted', color: '#e2e2e2' },
                team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                labels: ['mobile'],
                labelIds: ['l-3'],
                assignee: { id: 'u-2', displayName: 'Alice' },
                priority: 3,
                updatedAt: new Date(STARTED - 60_000).toISOString()
              }
            ]
            const items = all.filter((i) => `${i.identifier} ${i.title} ${i.description}`.toLowerCase().includes(needle))
            log(`linear searchIssues ${query} (${items.length})`)
            return reply(items)
          }
          case 'linear.issueComments': {
            const { issueId } = LinearIssueCommentsParams.parse(msg.params)
            if (issueId !== 'lin-142' && issueId !== 'ENG-142') return reply([])
            log(`linear issueComments ${issueId}`)
            return reply(linearComments)
          }
          case 'linear.addIssueComment': {
            const { issueId, body } = LinearIssueComment.parse(msg.params)
            if (issueId !== 'lin-142' && issueId !== 'ENG-142') return reply({ ok: false, error: 'Issue not found' })
            const id = `lc-${linearComments.length + 1}`
            linearComments = [...linearComments, { id, body, createdAt: new Date().toISOString(), user: { displayName: 'Narun' } }]
            log(`linear comment ${issueId}: ${body}`)
            return reply({ ok: true, id })
          }
          case 'linear.teamStates': {
            const { teamId } = LinearTeamId.parse(msg.params)
            if (teamId !== 't-eng') return reply([])
            log(`linear teamStates ${teamId}`)
            return reply(linearTeamStates)
          }
          case 'linear.teamLabels': {
            const { teamId } = LinearTeamId.parse(msg.params)
            log(`linear teamLabels ${teamId}`)
            return reply(linearTeamLabels)
          }
          case 'linear.teamMembers': {
            const { teamId } = LinearTeamId.parse(msg.params)
            log(`linear teamMembers ${teamId}`)
            return reply(linearTeamMembers)
          }
          case 'linear.updateIssue': {
            const { id, updates } = LinearIssueUpdate.parse(msg.params)
            if (id !== 'lin-142' && id !== 'ENG-142') return reply({ ok: false, error: 'Issue not found' })
            const nextState = updates.stateId ? linearTeamStates.find((s) => s.id === updates.stateId) : null
            if (nextState) {
              linearIssueState = nextState
              log(`linear state ${id} -> ${nextState.name}`)
            }
            if (updates.labelIds !== undefined) {
              const legacyLabelNames: Record<string, string> = { 'l-1': 'checkout', 'l-2': 'q4' }
              linearIssueLabelIds = [...updates.labelIds]
              linearIssueLabels = updates.labelIds.map(
                (labelId: string) =>
                  linearTeamLabels.find((l) => l.id === labelId)?.name ??
                  legacyLabelNames[labelId] ??
                  labelId
              )
              log(`linear labels ${id} -> [${linearIssueLabels.join(',')}]`)
            }
            if (updates.assigneeId !== undefined) {
              if (updates.assigneeId === null) {
                linearIssueAssignee = null
              } else {
                const knownMember = linearTeamMembers.find((m) => m.id === updates.assigneeId)
                const legacyMembers: Record<string, { id: string; displayName: string }> = {
                  'u-1': { id: 'u-1', displayName: 'Narun' },
                  'u-2': { id: 'u-2', displayName: 'Alice' }
                }
                linearIssueAssignee = knownMember
                  ? { id: knownMember.id, displayName: knownMember.displayName }
                  : legacyMembers[updates.assigneeId] ?? { id: updates.assigneeId, displayName: updates.assigneeId }
              }
              log(`linear assignee ${id} -> ${linearIssueAssignee?.displayName ?? 'none'}`)
            }
            if (updates.priority !== undefined) {
              linearIssuePriority = updates.priority
              log(`linear priority ${id} -> ${linearIssuePriority}`)
            }
            if (updates.estimate !== undefined) {
              linearIssueEstimate = updates.estimate
              log(`linear estimate ${id} -> ${String(linearIssueEstimate)}`)
            }
            if (updates.title !== undefined) {
              linearIssueTitle = updates.title
              log(`linear title ${id} -> ${linearIssueTitle}`)
            }
            return reply({ ok: true })
          }
          case 'standin.resetLinear':
            assertNoParams('standin.resetLinear', msg.params)
            resetLinear()
            return reply({})
          case 'worktree.set': {
            const { worktree, isPinned, comment, isArchived } = WorktreeSet.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            if (isPinned !== undefined) log(`worktree ${worktree} pinned=${isPinned}`)
            if (comment !== undefined) log(`worktree ${worktree} note=${comment}`)
            if (isArchived !== undefined) log(`worktree ${worktree} archived=${isArchived}`)
            return reply({ worktree: { id: 'w1', isPinned, comment, isArchived } })
          }
          case 'worktree.sleep': {
            const { worktree, markChatsAsleep } = WorktreeSleepParams.parse(msg.params)
            if (worktree !== 'id:w1') throw new Error('selector_not_found')
            log(`worktree ${worktree} sleep markChatsAsleep=${markChatsAsleep !== false}`)
            return reply({ worktreeId: 'w1', accepted: true })
          }
          case 'worktree.activate': {
            const { worktree } = WorktreeActivate.parse(msg.params)
            const known: Record<string, { repoId: string; worktreeId: string; hostWindow?: 'requested' }> = {
              'id:w1': { repoId: 'r-shop', worktreeId: 'w1', hostWindow: 'requested' },
              'id:home': { repoId: '', worktreeId: 'home' }
            }
            const target = known[worktree]
            if (!target) return fail('selector_not_found', 'selector_not_found')
            log(`worktree activate ${worktree}`)
            return reply({
              repoId: target.repoId,
              worktreeId: target.worktreeId,
              activated: true,
              ...(target.hostWindow ? { hostWindow: target.hostWindow } : {})
            })
          }
          case 'standin.resetPrComments':
            assertNoParams('standin.resetPrComments', msg.params)
            prComments = initialPrComments()
            issueComments = initialIssueComments()
            prState = 'open'
            prTitle = 'Add checkout tax calculation'
            prBody = 'Adds regional half-up tax rounding for checkout totals.'
            pr42FileViewed = false
            prReviewers = initialPrReviewers()
            repoIssues = initialRepoIssues()
            return reply({})
          case 'standin.resetMcpSessions':
            assertNoParams('standin.resetMcpSessions', msg.params)
            fakeMcpStaleCount = 1
            fakeMcpStaleRestartable = 1
            cancelledMcpProblemRequestIds.clear()
            return reply({})
          case 'standin.resetRestartResumable':
            assertNoParams('standin.resetRestartResumable', msg.params)
            restartSessions = initialRestartResumable()
            restartFailed = []
            return reply({})
          case 'standin.resetSessionStatus':
            assertNoParams('standin.resetSessionStatus', msg.params)
            resetQuietStatus()
            for (const [subWs, sends] of statusStreams) {
              if (subWs.readyState !== 1) continue
              for (const send of sends) send({ type: 'end' })
            }
            statusStreams.clear()
            clearSlowPush()
            return reply({})
          case 'standin.resetSessionMcp':
            assertNoParams('standin.resetSessionMcp', msg.params)
            sessionMcpBySession.clear()
            return reply({})
          case 'agentActivity.setRead': {
            const params = AgentActivitySetReadParams.parse(msg.params)
            log(`agentActivity setRead ${params.paneKeys.join(',')}`)
            return reply({ applied: true })
          }
          case 'agentActivity.clear': {
            const params = AgentActivityClearParams.parse(msg.params)
            const cutoff = params.upToTimestamp === undefined
              ? Date.now()
              : Math.min(params.upToTimestamp, Date.now())
            for (const key of params.paneKeys) {
              if ((clearedActivityByPaneKey.get(key) ?? 0) < cutoff) {
                clearedActivityByPaneKey.set(key, cutoff)
              }
            }
            log(`agentActivity clear ${params.paneKeys.join(',')}`)
            return reply({ applied: true })
          }
          case 'standin.clearedActivity':
            assertNoParams('standin.clearedActivity', msg.params)
            return reply({ cleared: Object.fromEntries(clearedActivityByPaneKey) })
          case 'standin.resetActivity':
            assertNoParams('standin.resetActivity', msg.params)
            resetActivity()
            return reply({})
          case 'agentSession.sendRecorded': {
            const { clientMessageId } = SendRecordedParams.parse(msg.params)
            return reply({ recorded: clientMessageId.startsWith('recorded-') })
          }
          case 'agentSession.subscribeStatus': {
            assertNoParams('agentSession.subscribeStatus', msg.params, true)
            const send = (result: unknown) =>
              ws.readyState === 1 && seal({ id: msg.id, ok: true, streaming: true, result })
            let subs = statusStreams.get(ws)
            if (!subs) {
              subs = new Set()
              statusStreams.set(ws, subs)
            }
            subs.add(send)
            return send({
              type: 'snapshot',
              sessions: [
                currentQuietStatus(),
                {
                  sessionId: 'question-chat',
                  workspaceId: 'w1',
                  agent: 'claude',
                  status: coderState === 'done' ? 'idle' : 'attention',
                  latestPrompt: '',
                  updatedAt: Date.now()
                }
              ]
            })
          }
          case 'agentSession.skipAsyncQuestions': {
            const { itemId } = SkipAsyncQuestionsParams.parse(msg.params)
            asyncQuestionsSkippedThrough = itemId
            emitQuietStatus()
            log(`skipAsyncQuestions ${itemId}`)
            return reply({ ok: true })
          }
          case 'agentSession.cancelUsageLimitContinue': {
            CancelUsageLimitContinueParams.parse(msg.params)
            usageLimitContinueState = 'cancelled'
            emitQuietStatus()
            log('cancelUsageLimitContinue')
            return reply({ ok: true })
          }
          case 'agentSession.resumeUsageLimitContinue': {
            CancelUsageLimitContinueParams.parse(msg.params)
            usageLimitContinueState = 'scheduled'
            emitQuietStatus()
            log('resumeUsageLimitContinue')
            return reply({ ok: true })
          }
          case 'agentSession.item': {
            const { itemId } = ItemParams.parse(msg.params)
            if (itemId === 'missing-item') return reply({ item: null })
            return reply({
              item: {
                itemId,
                revision: 1,
                sequence: 1,
                observedAt: STARTED,
                body: {
                  kind: 'message',
                  role: 'assistant',
                  blocks: [{ type: 'text', text: 'Full expanded message from agentSession.item for watch verification.' }]
                }
              }
            })
          }
          case 'agentSession.options': {
            const { sessionId: sid } = OptionsParams.parse(msg.params)
            const picked = sessionOptions.get(sid) ?? { model: 'claude-sonnet', effort: 'medium' }
            return reply({
              models: [
                { id: 'claude-sonnet', label: 'Sonnet 4.6', isDefault: true, efforts: ['low', 'medium', 'high'] },
                { id: 'claude-opus', label: 'Opus 4.6', isDefault: false, efforts: ['medium', 'high'] }
              ],
              contextUsage: { current: { used: { kind: 'percentage', percentage: 24, capturedAt: Date.now() } } },
              accountUsage: true,
              rewind: { supported: true, portable: true },
              threadGoal: { current: threadGoalBySession.get(sid) ?? null, contextFloor: { epoch: sessionEpoch(sid), sequence: 0 } },
              current: { permissionMode: d.bot === 'watch-bot' ? 'ask' : 'full-access', model: picked.model, effort: picked.effort }
            })
          }
          case 'agentSession.mcp': {
            const params = AgentSessionMcpParams.parse(msg.params)
            const op = params.operation
            const servers = getSessionMcp(params.sessionId)
            if (op.action === 'status') {
              return reply({ status: 'ok', servers })
            }
            if (op.action === 'reconnect') {
              log(`agentSession mcp reconnect ${params.sessionId} ${op.server}`)
              const row = servers.find((s) => s.name === op.server)
              if (row) {
                row.status = 'connected'
                row.error = null
                row.toolCount = row.toolCount ?? 3
              }
              return reply({ status: 'ok', servers })
            }
            if (op.action === 'toggle') {
              log(`agentSession mcp toggle ${params.sessionId} ${op.server}=${op.enabled}`)
              const row = servers.find((s) => s.name === op.server)
              if (row) {
                row.status = op.enabled ? 'connected' : 'disabled'
                row.error = null
              }
              return reply({ status: 'ok', servers })
            }
            if (op.action === 'signIn' || op.action === 'finishSignIn') {
              return reply({ status: 'unsupported' })
            }
            return reply({ status: 'unsupported' })
          }
          case 'agentSession.commands': {
            const params = CommandsParams.parse(msg.params)
            log(`agentSession commands ${params.sessionId}`)
            return reply({ commands: sessionCommandsFixture, commandsPending: false })
          }
          case 'agentSession.accountUsage': {
            OptionsParams.parse(msg.params)
            return reply({
              status: 'ok',
              account: { kind: 'managed', email: 'dev@orca.test', displayName: 'Work' },
              rateLimits: {
                provider: 'claude',
                status: 'ok',
                session: { usedPercent: 42, windowMinutes: 300, resetsAt: Date.now() + 3_600_000, resetDescription: '4:00 PM' },
                weekly: { usedPercent: 18, windowMinutes: 10080, resetsAt: Date.now() + 86_400_000, resetDescription: 'Thu' }
              }
            })
          }
          case 'agentSession.continueInterrupted': {
            const { sessionId, turnItemId } = ContinueInterruptedParams.parse(msg.params)
            log(`continueInterrupted ${sessionId} ${turnItemId}`)
            return reply({ sessionId, outcome: 'pending' })
          }
          case 'agentSession.restartResumable': {
            RestartResumableParams.parse(msg.params ?? {})
            if (msg.executionHost) return reply({ sessions: [], failed: [] })
            return reply({ sessions: restartSessions, failed: restartFailed })
          }
          case 'agentSession.restartContinue': {
            const { sessionIds } = RestartResumeParams.parse(msg.params ?? {})
            const target = sessionIds ? new Set(sessionIds) : null
            const matched = restartSessions.filter((s) => !target || target.has(s.sessionId))
            const matchedIds = new Set(matched.map((s) => s.sessionId))
            restartSessions = restartSessions.filter((s) => !matchedIds.has(s.sessionId))
            log(`restartContinue ${matched.map((s) => s.sessionId).join(',') || 'none'}`)
            return reply({
              resumed: matched
                .filter((s) => s.surface !== 'terminal')
                .map((s) => ({ sessionId: s.sessionId, outcome: 'resumed' })),
              continued: matched.map((s) => ({ sessionId: s.sessionId, outcome: 'continued' })),
              sessions: restartSessions,
              failed: restartFailed
            })
          }
          case 'agentSession.restartResumableDismiss': {
            const { sessionIds } = RestartResumableParams.parse(msg.params ?? {})
            const target = sessionIds ? new Set(sessionIds) : null
            const before = restartSessions.length
            restartSessions = target ? restartSessions.filter((s) => !target.has(s.sessionId)) : []
            const dismissed = before - restartSessions.length
            log(`restartResumableDismiss ${dismissed}`)
            return reply({ dismissed, sessions: restartSessions, failed: restartFailed })
          }
          case 'agentSession.conversationCommand': {
            const { envelope, fields } = check('agentSession.conversationCommand', ConversationCommandParams, msg.params, msg.params?.envelope?.sessionId)
            log(`conversationCommand ${fields.command}`)
            return reply({
              ok: true,
              replayed: false,
              fence: envelope.expectedRuntimeFence ?? 1,
              cursor: { sequence: 99, revision: 1 },
              value: { command: fields.command, state: 'completed' }
            })
          }
          case 'agentSession.threadGoal': {
            const sid = msg.params?.envelope?.sessionId
            const { fields } = check('agentSession.threadGoal', ThreadGoalParams, msg.params, sid)
            const now = Date.now()
            let item: any
            if (fields.change.kind === 'set') {
              const goal = {
                objective: fields.change.objective.trim(),
                status: 'active',
                tokenBudget: null,
                tokensUsed: 0,
                timeUsedSeconds: 0,
                createdAt: now,
                updatedAt: now
              }
              threadGoalBySession.set(sid, goal)
              item = {
                itemId: `tg-${now}`,
                revision: 1,
                sequence: 11,
                body: {
                  kind: 'status',
                  text: `Goal set: ${goal.objective}`,
                  presentation: 'thread-goal',
                  threadGoal: { state: 'set', goal }
                }
              }
            } else if (fields.change.kind === 'status') {
              const prev = threadGoalBySession.get(sid)
              if (!prev) throw new Error('thread_goal_missing')
              const goal = { ...prev, status: fields.change.status, updatedAt: now }
              threadGoalBySession.set(sid, goal)
              item = {
                itemId: `tg-${now}`,
                revision: 1,
                sequence: 11,
                body: {
                  kind: 'status',
                  text: fields.change.status === 'paused' ? 'Goal paused' : 'Goal resumed',
                  presentation: 'thread-goal',
                  threadGoal: { state: 'set', goal }
                }
              }
            } else {
              threadGoalBySession.delete(sid)
              item = {
                itemId: `tg-${now}`,
                revision: 1,
                sequence: 11,
                body: {
                  kind: 'status',
                  text: 'Goal cleared',
                  presentation: 'thread-goal',
                  threadGoal: { state: 'cleared' }
                }
              }
            }
            log(`threadGoal ${sid} ${fields.change.kind}`)
            if (d.stream !== undefined) emit([item], [], sid)
            return reply({ ok: true, value: { change: fields.change.kind } })
          }
          case 'agentSession.rename': {
            const { sessionId: sid, name } = RenameParams.parse(msg.params)
            const trimmed = name.trim()
            log(`rename ${sid}: ${trimmed}`)
            return reply({ name: trimmed || null, applied: trimmed.length > 0 })
          }
          case 'agentSession.setOption': {
            const sid = msg.params?.envelope?.sessionId
            const { fields } = check('agentSession.setOption', SetOptionParams, msg.params, sid)
            const picked = sessionOptions.get(sid) ?? { model: 'claude-sonnet', effort: 'medium' }
            if (fields.key === 'model') picked.model = fields.value
            if (fields.key === 'effort') picked.effort = fields.value
            sessionOptions.set(sid, picked)
            log(`option ${fields.key}=${fields.value}`)
            return reply({ ok: true, value: {} })
          }
          case 'agentSession.setTargetSelection': {
            const sid = msg.params?.envelope?.sessionId
            const { fields } = check('agentSession.setTargetSelection', SetTargetSelectionParams, msg.params, sid)
            stagedTargetSelectionBySession.set(sid, fields.targetSelection)
            log(`agentSession setTargetSelection ${sid}=${fields.targetSelection?.agent ?? 'null'}`)
            return reply({ ok: true, value: { stagedTargetSelection: fields.targetSelection } })
          }
          case 'agentSession.liveTextShown': {
            const parsed = LiveTextShownParams.parse(msg.params)
            const key = `${parsed.sessionId}:${parsed.viewerId}`
            const prev = liveTextViewers.get(key)
            if (!prev || parsed.seq > prev.seq) {
              liveTextViewers.set(key, { shown: parsed.shown, seq: parsed.seq })
            }
            log(`agentSession liveTextShown ${parsed.sessionId} shown=${parsed.shown} seq=${parsed.seq}`)
            return reply({ ok: true })
          }
          case 'agentSession.unsubscribe': {
            const unsub = UnsubscribeParams.parse(msg.params)
            for (const sub of sessionSubs) {
              if (sub.ws === ws && sub.sessionId === unsub.sessionId) sessionSubs.delete(sub)
            }
            return reply({})
          }
          case 'agentSession.rewindCheckpoint': {
            const params = RewindCheckpointParams.parse(msg.params)
            log(`agentSession rewindCheckpoint ${params.sessionId} ${params.itemId}`)
            if (rewindCheckpointState.canRestoreFiles) {
              return reply({ canRestoreFiles: true })
            }
            return reply({
              canRestoreFiles: false,
              reason: rewindCheckpointState.reason ?? 'no-checkpoint'
            })
          }
          case 'standin.setRewindCheckpoint': {
            const p = assertAllowedParams('standin.setRewindCheckpoint', msg.params, [
              'canRestoreFiles',
              'reason',
              'filesRollbackIncomplete'
            ])
            if (typeof p.canRestoreFiles !== 'boolean') {
              throw new Error('standin.setRewindCheckpoint requires boolean canRestoreFiles')
            }
            const allowedReasons = new Set([
              'no-checkpoint',
              'non-git',
              'checkpoint-unavailable',
              'workspace-busy',
              'capture-failed',
              'unsupported'
            ])
            if (p.reason !== undefined && (typeof p.reason !== 'string' || !allowedReasons.has(p.reason))) {
              throw new Error(`Invalid rewind checkpoint reason: ${String(p.reason)}`)
            }
            if (p.filesRollbackIncomplete !== undefined && typeof p.filesRollbackIncomplete !== 'boolean') {
              throw new Error('standin.setRewindCheckpoint requires boolean filesRollbackIncomplete')
            }
            rewindCheckpointState = {
              canRestoreFiles: p.canRestoreFiles,
              ...(typeof p.reason === 'string' ? { reason: p.reason } : {}),
              ...(p.filesRollbackIncomplete !== undefined
                ? { filesRollbackIncomplete: p.filesRollbackIncomplete }
                : {})
            }
            return reply({})
          }
          case 'standin.resetRewindCheckpoint':
            assertNoParams('standin.resetRewindCheckpoint', msg.params)
            resetRewindCheckpoint()
            return reply({})
          case 'agentSession.rewind': {
            const params = RewindParams.parse(msg.params)
            const sid = params.envelope.sessionId
            check('agentSession.rewind', RewindParams, msg.params, sid, sessionFence(sid))
            log(`agentSession rewind ${sid} ${params.itemId}${params.restoreFiles !== undefined ? ` restoreFiles=${params.restoreFiles}` : ''}`)
            const currentEpoch = sessionEpoch(sid)
            if (params.expectedEpoch !== currentEpoch) {
              return reply({
                ok: false,
                refusal: {
                  code: 'agent_session_operation_invalid',
                  message: 'agent_session_rewind:stale-epoch',
                  details: { reason: 'rewindRefused', rewindReason: 'stale-epoch' },
                  rewindReason: 'stale-epoch'
                }
              })
            }
            const currentItems = getSessionItems(sid)
            const target = currentItems.find((item) => item.itemId === params.itemId)
            if (
              !target ||
              target.body?.kind !== 'message' ||
              target.body?.role !== 'user' ||
              typeof target.sequence !== 'number'
            ) {
              return reply({
                ok: false,
                refusal: {
                  code: 'agent_session_operation_invalid',
                  message: 'agent_session_rewind:invalid-target',
                  details: { reason: 'rewindRefused', rewindReason: 'invalid-target' },
                  rewindReason: 'invalid-target'
                }
              })
            }
            const remaining = currentItems.filter((item) => item.sequence < target.sequence)
            const nextEpoch = nextSessionEpoch(currentEpoch)
            const nextFence = sessionFence(sid) + 1
            const nextSeq = remaining.reduce((max, item) => Math.max(max, item.sequence ?? 0), 0)
            const cursor = { epoch: nextEpoch, sequence: nextSeq }
            sessionItemsById.set(sid, remaining)
            sessionEpochById.set(sid, nextEpoch)
            sessionFenceById.set(sid, nextFence)
            if (d.stream !== undefined) {
              const oldest = remaining.length > 0 ? { epoch: nextEpoch, sequence: remaining[0].sequence } : null
              const newest = remaining.length > 0 ? { epoch: nextEpoch, sequence: remaining[remaining.length - 1].sequence } : null
              seal({
                id: d.stream,
                ok: true,
                streaming: true,
                result: {
                  type: 'reset',
                  sessionId: sid,
                  reset: 'epoch_changed',
                  fence: nextFence,
                  page: {
                    sessionId: sid,
                    epoch: nextEpoch,
                    fence: nextFence,
                    direction: 'tail',
                    items: remaining,
                    removedItemIds: [],
                    submissions: [],
                    window: { oldest, newest, nextCursor: cursor },
                    liveCursor: cursor,
                    hasOlder: false,
                    hasNewer: false
                  }
                }
              })
            }
            return reply({
              ok: true,
              replayed: false,
              fence: nextFence,
              cursor,
              value: {
                itemId: params.itemId,
                epoch: nextEpoch,
                sequence: nextSeq,
                ...(params.restoreFiles === true && rewindCheckpointState.canRestoreFiles
                  ? { filesRestored: !rewindCheckpointState.filesRollbackIncomplete }
                  : {}),
                ...(rewindCheckpointState.filesRollbackIncomplete === true
                  ? { filesRollbackIncomplete: true }
                  : {})
              }
            })
          }
          case 'standin.resetCurrentRequests':
            assertNoParams('standin.resetCurrentRequests', msg.params)
            resetCurrentRequests()
            return reply({})
          case 'standin.setCurrentRequestsMode': {
            const p = assertAllowedParams('standin.setCurrentRequestsMode', msg.params, ['mode', 'sessionId'])
            const mode = p.mode
            if (typeof mode !== 'string' || !VALID_CURRENT_REQUESTS_MODES.has(mode)) {
              throw new Error(`standin.setCurrentRequestsMode invalid mode: ${String(mode)}`)
            }
            const targetSid = p.sessionId
            if (targetSid !== undefined && (typeof targetSid !== 'string' || !targetSid.trim())) {
              throw new Error('standin.setCurrentRequestsMode sessionId must be a non-empty string')
            }
            if (targetSid) {
              currentRequestsModeBySession.set(targetSid, mode as CurrentRequestsMode)
              currentRequestsRestartDone.delete(targetSid)
              currentRequestsTransientFailed.delete(targetSid)
              currentRequestsResolvedSubagentApproval.delete(targetSid)
              currentRequestsProjectionBySession.delete(targetSid)
            } else {
              currentRequestsGlobalMode = mode as CurrentRequestsMode
              currentRequestsModeBySession.clear()
              currentRequestsRestartDone.clear()
              currentRequestsTransientFailed.clear()
              currentRequestsResolvedSubagentApproval.clear()
              currentRequestsProjectionBySession.clear()
            }
            for (const sub of sessionSubs) {
              if (targetSid && sub.sessionId !== targetSid) continue
              if (sub.ws.readyState !== 1) continue
              if (!clientReadsCurrentRequests(sub.d)) continue
              const subMode = getCurrentRequestsMode(sub.sessionId)
              if (subMode === 'legacy-no-marker') continue
              const marker = getCurrentRequestsProjection(sub.sessionId).marker
              const batchItems = subMode === 'empty-override' ? [makeStaleRootApprovalItem()] : []
              sub.send({
                type: 'batch',
                sessionId: sub.sessionId,
                fence: sessionFence(sub.sessionId),
                currentRequests: marker,
                batch: {
                  cursor: { epoch: sessionEpoch(sub.sessionId), sequence: 9 },
                  items: batchItems,
                  removedItemIds: [],
                  submissions: []
                }
              })
            }
            return reply({
              mode,
              sessionId: targetSid ?? null,
              ...(targetSid && mode !== 'legacy-no-marker'
                ? { marker: getCurrentRequestsProjection(targetSid).marker }
                : {})
            })
          }
          case 'standin.getCurrentRequestsStats': {
            let targetSid: string | undefined
            if (msg.params !== undefined && msg.params !== null) {
              const p = assertAllowedParams('standin.getCurrentRequestsStats', msg.params, ['sessionId'])
              const rawSid = p.sessionId
              if (rawSid !== undefined && rawSid !== null) {
                if (typeof rawSid !== 'string' || !rawSid.trim()) {
                  throw new Error('standin.getCurrentRequestsStats sessionId must be a non-empty string')
                }
                targetSid = rawSid
              }
            }
            return reply({
              calls: currentRequestsCalls,
              lastParams: currentRequestsLastParams,
              mode: targetSid
                ? getCurrentRequestsMode(targetSid)
                : currentRequestsGlobalMode,
              globalMode: currentRequestsGlobalMode,
              sessionModes: Object.fromEntries(currentRequestsModeBySession),
              versions: [...currentRequestsVersions]
            })
          }
          case 'agentSession.currentRequests': {
            const params = CurrentRequestsParams.parse(msg.params)
            if (!clientReadsCurrentRequests(d)) {
              return failWithData(
                'structured_agent_session_unsupported',
                'structured_agent_session_unsupported',
                {
                  refusal: {
                    code: 'structured_agent_session_unsupported',
                    details: { reason: 'clientCapabilityMissing' }
                  }
                }
              )
            }
            currentRequestsCalls += 1
            currentRequestsLastParams = params
            const sid = params.sessionId
            const mode = getCurrentRequestsMode(sid)
            log(`agentSession currentRequests ${sid} mode=${mode} cursor=${params.cursor ?? 0}`)
            if (mode === 'permanent-method-not-found' || mode === 'legacy-no-marker') {
              return fail('method_not_found', 'Method not found: agentSession.currentRequests')
            }
            if (mode === 'permanent-corrupt') {
              return failWithData(
                'agent_session_journal_unreadable',
                'agent_session_journal_unreadable',
                {
                  refusal: {
                    code: 'agent_session_journal_unreadable',
                    details: { reason: 'journalCorrupt' }
                  }
                }
              )
            }
            if (mode === 'transient-once' && !currentRequestsTransientFailed.has(sid)) {
              currentRequestsTransientFailed.add(sid)
              return fail('internal_error', 'Transient currentRequests failure')
            }
            const projection = getCurrentRequestsProjection(sid)
            if (
              mode === 'restart-once' &&
              !currentRequestsRestartDone.has(sid) &&
              params.version === projection.marker.version
            ) {
              currentRequestsRestartDone.add(sid)
              const restarted = mintCurrentRequestsProjection(sid, projection.items, projection.signature)
              return reply({ marker: restarted.marker, json: '', nextCursor: 0, restart: true })
            }
            if (params.version !== projection.marker.version) {
              return reply({ marker: projection.marker, json: '', nextCursor: 0, restart: true })
            }
            const fullJson = JSON.stringify(projection.items)
            const cursor = params.cursor ?? 0
            if (!Number.isSafeInteger(cursor) || cursor < 0 || cursor >= fullJson.length) {
              throw new Error('Invalid current-request cursor')
            }
            const end = Math.min(cursor + CURRENT_REQUESTS_PIECE_UNITS, fullJson.length)
            return reply({
              marker: projection.marker,
              json: fullJson.slice(cursor, end),
              nextCursor: end < fullJson.length ? end : null
            })
          }
          case 'agentSession.history': {
            const params = HistoryParams.parse(msg.params)
            const sid = params.sessionId
            log(`agentSession history ${sid} ${params.direction} ${params.cursor?.sequence ?? 'tail'}`)
            const epoch = sessionEpoch(sid)
            const fence = sessionFence(sid)
            const mode = getCurrentRequestsMode(sid)
            const readsCr = clientReadsCurrentRequests(d) && mode !== 'legacy-no-marker'
            const rawAllItems = decorateSubscribeItems(getSessionItems(sid), sid)
            const sortedRawItems = [...rawAllItems].sort((a, b) => (a.sequence ?? 0) - (b.sequence ?? 0))
            const maxSeq = sortedRawItems.reduce((max, item) => Math.max(max, item.sequence ?? 0), 0)
            const allItems = readsCr ? stripSubagentRows(sortedRawItems) : sortedRawItems
            const liveCursor = { epoch, sequence: maxSeq }
            if (params.cursor && params.cursor.epoch !== epoch) {
              const tailItems = allItems.length > 3 ? allItems.filter((item) => item.sequence >= 4) : allItems
              const firstSentSeq = tailItems[0]?.sequence ?? 0
              const lastSentSeq = tailItems[tailItems.length - 1]?.sequence ?? 0
              const oldest = tailItems.length > 0 ? { epoch, sequence: firstSentSeq } : null
              const newest = tailItems.length > 0 ? { epoch, sequence: lastSentSeq } : null
              return reply({
                ok: false,
                reset: 'epoch_changed',
                fence,
                page: {
                  sessionId: sid,
                  epoch,
                  fence,
                  direction: 'tail',
                  items: tailItems,
                  removedItemIds: [],
                  submissions: [],
                  window: { oldest, newest, nextCursor: oldest ?? liveCursor },
                  liveCursor,
                  hasOlder: firstSentSeq > 0 && allItems.some((item) => item.sequence < firstSentSeq),
                  hasNewer: false
                }
              })
            }
            const limit = params.limit ?? 50
            let pageItems: any[]
            if (params.direction === 'before') {
              if (!params.cursor) throw new Error('agentSession.history before requires cursor')
              const candidates = allItems.filter(
                (item) =>
                  item.sequence < params.cursor!.sequence &&
                  (params.fromSequence === undefined || item.sequence >= params.fromSequence)
              )
              pageItems = candidates.slice(-limit)
            } else if (params.direction === 'after') {
              const afterSeq = params.cursor?.sequence ?? 0
              const candidates = allItems.filter((item) => item.sequence > afterSeq)
              pageItems = candidates.slice(0, limit)
            } else {
              pageItems = allItems.slice(-limit)
            }
            const oldest = pageItems.length > 0 ? { epoch, sequence: pageItems[0].sequence } : null
            const newest = pageItems.length > 0 ? { epoch, sequence: pageItems[pageItems.length - 1].sequence } : null
            const nextCursor =
              params.direction === 'after'
                ? newest ?? params.cursor ?? liveCursor
                : oldest ?? params.cursor ?? { epoch, sequence: 0 }
            const hasOlder =
              oldest !== null
                ? allItems.some((item) => item.sequence < oldest.sequence)
                : params.direction === 'before' && params.cursor
                  ? allItems.some((item) => item.sequence < params.cursor!.sequence)
                  : false
            const hasNewer =
              params.direction === 'before'
                ? params.cursor
                  ? allItems.some((item) => item.sequence >= params.cursor!.sequence)
                  : true
                : params.direction === 'after'
                  ? newest !== null && allItems.some((item) => item.sequence > newest.sequence)
                  : false
            return reply({
              ok: true,
              page: {
                sessionId: sid,
                epoch,
                fence,
                direction: params.direction,
                items: pageItems,
                removedItemIds: [],
                submissions: [],
                window: { oldest, newest, nextCursor },
                liveCursor,
                hasOlder,
                hasNewer
              }
            })
          }
          case 'agentSession.subscribe': {
            SubscribeParams.parse(msg.params)
            d.stream = msg.id
            const targetSid = msg.params.sessionId
            const mode = getCurrentRequestsMode(targetSid)
            const readsCr = clientReadsCurrentRequests(d) && mode !== 'legacy-no-marker'
            registerSessionSub(ws, d, targetSid, msg.id)
            const launched = launchedChats.get(targetSid)
            if (launched) {
              launched.tell = (items) => ws.readyState === 1 && emit(items, [], targetSid)
              const rawItems = decorateSubscribeItems(launched.items, targetSid)
              const items = readsCr ? stripSubagentRows(rawItems) : rawItems
              const marker = readsCr ? getCurrentRequestsProjection(targetSid).marker : undefined
              return seal({ id: msg.id, ok: true, streaming: true, result: {
                type: 'snapshot', sessionId: targetSid, fence: sessionFence(targetSid),
                ...(marker ? { currentRequests: marker } : {}),
                page: {
                  sessionId: targetSid,
                  epoch: sessionEpoch(targetSid),
                  fence: sessionFence(targetSid),
                  items,
                  removedItemIds: [],
                  submissions: launched.submissions
                } } })
            }
            if (targetSid === 'quiet-chat') {
              const quietItems = decorateSubscribeItems(getSessionItems('quiet-chat'), 'quiet-chat')
              const rawTailItems = quietItems.length > 3 ? quietItems.filter((item) => item.sequence >= 4) : quietItems
              const tailItems = readsCr ? stripSubagentRows(rawTailItems) : rawTailItems
              const epoch = sessionEpoch('quiet-chat')
              const fence = sessionFence('quiet-chat')
              const firstSentSeq = tailItems[0]?.sequence ?? 0
              const lastSentSeq = tailItems[tailItems.length - 1]?.sequence ?? 0
              const liveCursor = { epoch, sequence: lastSentSeq }
              const oldest = tailItems.length > 0 ? { epoch, sequence: firstSentSeq } : null
              const newest = tailItems.length > 0 ? { epoch, sequence: lastSentSeq } : null
              const hasOlder = firstSentSeq > 0 && quietItems.some((item) => item.sequence < firstSentSeq)
              const marker = readsCr ? getCurrentRequestsProjection('quiet-chat').marker : undefined
              return seal({ id: msg.id, ok: true, streaming: true, result: {
                type: 'snapshot', sessionId: 'quiet-chat', fence,
                ...(marker ? { currentRequests: marker } : {}),
                page: {
                  sessionId: 'quiet-chat',
                  epoch,
                  fence,
                  direction: 'tail',
                  items: tailItems,
                  removedItemIds: [],
                  submissions: [],
                  window: { oldest, newest, nextCursor: liveCursor },
                  liveCursor,
                  hasOlder,
                  hasNewer: false
                } } })
            }
            if (targetSid === 'question-chat') {
              currentRequestsResolvedQuestion.delete('question-chat')
            }
            tellSlow = { ws, send: (items) => ws.readyState === 1 && emit(items) }
            const baseItems = targetSid === 'question-chat'
              ? [turn('running'), question('pending')]
              : d.bot === 'slow-bot' || targetSid === sessionId && !d.bot
                ? slow?.items ?? []
                : []
            const rawItems = decorateSubscribeItems(baseItems, targetSid)
            const items = readsCr ? stripSubagentRows(rawItems) : rawItems
            const epoch = sessionEpoch(targetSid)
            const fence = sessionFence(targetSid)
            const marker = readsCr ? getCurrentRequestsProjection(targetSid).marker : undefined
            return seal({ id: msg.id, ok: true, streaming: true, result: {
              type: 'snapshot', sessionId: targetSid, fence,
              ...(marker ? { currentRequests: marker } : {}),
              page: {
                sessionId: targetSid,
                epoch,
                fence,
                items,
                removedItemIds: [],
                submissions: !d.bot || d.bot === 'slow-bot' ? slow?.submissions ?? [] : []
              } } })
          }
          case 'agentSession.respondToQuestion': {
            const { fields } = check('agentSession.respondTo:question', RespondToQuestionParams, msg.params, 'question-chat')
            const valid = isValidAgentSessionQuestionAnswers(agentSessionPromptQuestions(question('pending').body), fields.answers)
            if (!valid || fields.expectedRevision !== 2) throw new Error('bad answers')
            currentRequestsResolvedQuestion.add('question-chat')
            reply({ ok: true, value: {} })
            return emit([question('resolved'), turn('completed'),
              { itemId: 'r', revision: 1, sequence: 5, turnScope: scope, body: { kind: 'message', role: 'assistant', blocks: [{ type: 'text', text: JSON.stringify(fields.answers) }] } }], [], 'question-chat')
          }
          case 'agentSession.send': {
            const rawSid = msg.params?.envelope?.sessionId
            const sid = rawSid === FRESH || rawSid === 'question-chat' || rawSid === 'quiet-chat' ? rawSid : sessionId
            const { envelope, fields } = check('agentSession.send', SendParams, msg.params, sid)
            d.text = fields.body.blocks[0]?.text ?? ''
            log(`said: ${d.text}`)
            if (fields.delivery === 'queue-if-active') {
              const queue = [...(queuedBySession.get(sid) ?? [])]
              const position = queue.length
              queue.push({
                messageId: envelope.clientOperationId,
                position,
                state: 'waiting',
                batchRevision: 'rev-1',
                body: fields.body
              })
              queuedBySession.set(sid, queue)
              emitQueue(sid)
              return reply({
                ok: true,
                value: {
                  clientMessageId: envelope.clientOperationId,
                  queued: { messageId: envelope.clientOperationId, position, state: 'waiting' }
                }
              })
            }
            const sentNow = Date.now()
            const submission = {
              clientMessageId: envelope.clientOperationId,
              fence: envelope.expectedRuntimeFence,
              payloadFingerprint: envelope.payloadFingerprint,
              dispatchState: 'accepted',
              providerItemId: null,
              reason: null,
              submittedAt: sentNow,
              resolvedAt: sentNow,
              submittedSequence: 2
            }
            reply({ ok: true, value: { clientMessageId: envelope.clientOperationId, submission } })
            if (d.bot === 'slow-bot') {
              // Finishes later, and remembers it for a watch that comes back on a new connection.
              const done = [{ itemId: 'r', revision: 1, sequence: 5, turnScope: scope, body: { kind: 'message', role: 'assistant', blocks: [{ type: 'text', text: `Finished: ${d.text}` }] } }, turn('completed')]
              const tool = { itemId: 'tool', revision: 1, sequence: 4, turnScope: scope, body: { kind: 'tool-call', name: 'Read', input: { file_path: '/shop/src/Checkout.tsx' }, state: 'running' } }
              slow = { items: [turn('running'), tool], submissions: [submission] }
              emit(slow.items, slow.submissions)
              if (slowTimer) clearTimeout(slowTimer)
              slowTimer = setTimeout(() => {
                slowTimer = null
                if (slow) {
                  slow.items = done
                  tellSlow?.send(done)
                }
              }, Number(process.env.SLOW_MS ?? 1500))
              return
            }
            currentRequestsPendingRootApproval.add(sid)
            emit([turn('running')], [submission], sid)
            return emit([ask('pending')], [], sid)
          }
          case 'agentSession.queuedMessageSend': {
            const sid = msg.params?.envelope?.sessionId
            const { envelope, fields } = check('agentSession.queuedMessageSend', QueuedMessageActionParams, msg.params, sid)
            const remaining = (queuedBySession.get(sid) ?? [])
              .filter((entry) => entry.messageId !== fields.messageId)
              .map((entry, index) => ({ ...entry, position: index }))
            queuedBySession.set(sid, remaining)
            retireQueuedEditLeasesForMessage(sid, fields.messageId)
            queuePauseBySession.set(sid, null)
            log(`queued send: ${fields.messageId}`)
            emitQueue(sid)
            const now = Date.now()
            return reply({
              ok: true,
              value: {
                clientMessageId: envelope.clientOperationId,
                submission: {
                  clientMessageId: envelope.clientOperationId,
                  fence: envelope.expectedRuntimeFence,
                  payloadFingerprint: envelope.payloadFingerprint,
                  dispatchState: 'accepted',
                  providerItemId: null,
                  reason: null,
                  submittedAt: now,
                  resolvedAt: now
                }
              }
            })
          }
          case 'agentSession.queuedMessageDelete': {
            const sid = msg.params?.envelope?.sessionId
            const { fields } = check('agentSession.queuedMessageDelete', QueuedMessageActionParams, msg.params, sid)
            const remaining = (queuedBySession.get(sid) ?? [])
              .filter((entry) => entry.messageId !== fields.messageId)
              .map((entry, index) => ({ ...entry, position: index }))
            queuedBySession.set(sid, remaining)
            retireQueuedEditLeasesForMessage(sid, fields.messageId)
            log(`queued delete: ${fields.messageId}`)
            emitQueue(sid)
            return reply({
              ok: true,
              value: { deleted: true, messageId: fields.messageId }
            })
          }
          case 'agentSession.queuedMessageEditHold': {
            const params = QueuedMessageEditHoldParams.parse(msg.params)
            const now = Date.now()
            pruneExpiredQueuedEditLeases(now)
            const { sessionId: sid, messageId, editId } = params
            if (params.action === 'release') {
              const existing = queuedEditLeases.get(editId)
              if (existing && existing.sessionId === sid && existing.messageId === messageId) {
                queuedEditLeases.delete(editId)
              }
              log(`agentSession queuedMessageEditHold ${sid} ${messageId} release`)
              return reply({ status: 'released' })
            }
            const queue = queuedBySession.get(sid) ?? []
            const row = queue.find((entry) => entry.messageId === messageId)
            if (params.action === 'renew') {
              const existing = queuedEditLeases.get(editId)
              if (
                !existing ||
                existing.sessionId !== sid ||
                existing.messageId !== messageId ||
                !row ||
                !isUnsettledQueuedRow(row) ||
                agentSessionSendBodyFingerprint(sid, row.body) !== existing.fingerprint ||
                (row.state ?? 'waiting') !== existing.state
              ) {
                if (existing && existing.sessionId === sid && existing.messageId === messageId) {
                  queuedEditLeases.delete(editId)
                }
                log(`agentSession queuedMessageEditHold ${sid} ${messageId} renew -> expired`)
                return reply({ status: 'expired' })
              }
              existing.expiresAt = now + QUEUED_MESSAGE_EDIT_LEASE_MS
              log(`agentSession queuedMessageEditHold ${sid} ${messageId} renew -> held`)
              return reply({
                status: 'held',
                fingerprint: existing.fingerprint,
                leaseDurationMs: QUEUED_MESSAGE_EDIT_LEASE_MS,
                remainingMs: QUEUED_MESSAGE_EDIT_LEASE_MS
              })
            }
            if (row && !isQueuedBodyEditable(row.body)) {
              log(`agentSession queuedMessageEditHold ${sid} ${messageId} acquire -> not-editable`)
              return reply({ status: 'not-editable' })
            }
            const existing = queuedEditLeases.get(editId)
            if (existing) {
              const existingRow = (queuedBySession.get(existing.sessionId) ?? []).find(
                (entry) => entry.messageId === existing.messageId
              )
              if (
                !existingRow ||
                !isUnsettledQueuedRow(existingRow) ||
                agentSessionSendBodyFingerprint(existing.sessionId, existingRow.body) !== existing.fingerprint ||
                (existingRow.state ?? 'waiting') !== existing.state
              ) {
                queuedEditLeases.delete(editId)
              } else if (
                existing.sessionId === sid &&
                existing.messageId === messageId &&
                existing.fingerprint === params.expectedBodyFingerprint
              ) {
                log(`agentSession queuedMessageEditHold ${sid} ${messageId} acquire -> held (existing)`)
                return reply({
                  status: 'held',
                  fingerprint: existing.fingerprint,
                  leaseDurationMs: QUEUED_MESSAGE_EDIT_LEASE_MS,
                  remainingMs: Math.max(0, existing.expiresAt - now)
                })
              } else {
                log(`agentSession queuedMessageEditHold ${sid} ${messageId} acquire -> changed (existing lease)`)
                return reply({ status: 'changed' })
              }
            }
            if (!row || !isUnsettledQueuedRow(row)) {
              log(`agentSession queuedMessageEditHold ${sid} ${messageId} acquire -> gone`)
              return reply({ status: 'gone' })
            }
            const currentFingerprint = agentSessionSendBodyFingerprint(sid, row.body)
            if (currentFingerprint !== params.expectedBodyFingerprint) {
              log(`agentSession queuedMessageEditHold ${sid} ${messageId} acquire -> changed`)
              return reply({ status: 'changed' })
            }
            queuedEditLeases.set(editId, {
              sessionId: sid,
              messageId,
              fingerprint: currentFingerprint,
              state: row.state ?? 'waiting',
              expiresAt: now + QUEUED_MESSAGE_EDIT_LEASE_MS
            })
            log(`agentSession queuedMessageEditHold ${sid} ${messageId} acquire -> held`)
            return reply({
              status: 'held',
              fingerprint: currentFingerprint,
              leaseDurationMs: QUEUED_MESSAGE_EDIT_LEASE_MS,
              remainingMs: QUEUED_MESSAGE_EDIT_LEASE_MS
            })
          }
          case 'agentSession.queuedMessageUpdate': {
            const sid = msg.params?.envelope?.sessionId
            const { fields } = check('agentSession.queuedMessageUpdate', QueuedMessageUpdateParams, msg.params, sid, sessionFence(sid))
            const messageId = fields.messageId
            const fence = sessionFence(sid)
            const cursor = { epoch: sessionEpoch(sid), sequence: 0 }
            const replyUpdate = (value: Record<string, unknown>) => {
              log(`agentSession queuedMessageUpdate ${sid} ${messageId} ${String(value.status)}`)
              return reply({ ok: true, replayed: false, fence, cursor, value })
            }
            const queue = [...(queuedBySession.get(sid) ?? [])]
            const rowIndex = queue.findIndex((entry) => entry.messageId === messageId)
            const row = rowIndex === -1 ? null : queue[rowIndex]
            if (!row || !isUnsettledQueuedRow(row)) {
              const disposition = !row ? 'missing' : row.state === 'dispatched' ? 'dispatched' : 'withdrawn'
              return replyUpdate({ status: 'gone', messageId, disposition })
            }
            if (!isQueuedBodyEditable(row.body)) {
              return replyUpdate({ status: 'not-editable', messageId })
            }
            const currentImages = row.body.blocks.filter((b: any) => b.type === 'image-ref')
            if (!fields.text.trim() && (fields.images ? fields.images.length === 0 : currentImages.length === 0)) {
              return replyUpdate({ status: 'not-editable', messageId })
            }
            const currentEditableText = row.body.blocks
              .flatMap((b: any) => (b.type === 'text' ? [b.text] : []))
              .join('\n')
            const sameImages =
              !fields.images ||
              (fields.images.length === currentImages.length &&
                fields.images.every(
                  (img: any, i: number) =>
                    img.path === currentImages[i]?.path &&
                    img.url === currentImages[i]?.url &&
                    img.alt === currentImages[i]?.alt
                ))
            let editedBody: any
            if (
              fields.text === currentEditableText &&
              sameImages &&
              (fields.skills === undefined || JSON.stringify(fields.skills) === JSON.stringify(row.body.skills ?? []))
            ) {
              editedBody = row.body
            } else {
              const {
                skills: _pickedSkills,
                origin: _delivered,
                asker: _asker,
                connectorConversation: _conversation,
                leaveEligible: _leaveEligible,
                memorySource: _run,
                triggeredBy: _trigger,
                quoted: _quoted,
                from: _sender,
                typedBy: _typedBefore,
                ...withoutMetadata
              } = row.body
              let nextBlocks: any[]
              if (fields.images) {
                nextBlocks = [
                  ...(fields.text.trim() ? [{ type: 'text', text: fields.text.trimEnd() }] : []),
                  ...fields.images
                ]
              } else {
                nextBlocks = []
                let placed = false
                for (const block of row.body.blocks) {
                  if (block.type !== 'text') {
                    nextBlocks.push(block)
                  } else if (!placed) {
                    nextBlocks.push({ type: 'text', text: fields.text })
                    placed = true
                  }
                }
                if (!placed) {
                  nextBlocks.unshift({ type: 'text', text: fields.text })
                }
              }
              editedBody = {
                ...withoutMetadata,
                ...(row.body.itemOwner !== undefined ? { itemOwner: row.body.itemOwner } : {}),
                blocks: nextBlocks,
                ...(fields.skills?.length ? { skills: fields.skills } : {})
              }
            }
            const currentFingerprint = agentSessionSendBodyFingerprint(sid, row.body)
            const nextFingerprint = agentSessionSendBodyFingerprint(sid, editedBody)
            if (currentFingerprint === nextFingerprint) {
              return replyUpdate({ status: 'unchanged', messageId, fingerprint: currentFingerprint })
            }
            if (currentFingerprint !== fields.expectedBodyFingerprint) {
              return replyUpdate({ status: 'changed', messageId })
            }
            queue[rowIndex] = {
              ...row,
              ...(row.itemOwner !== undefined ? { itemOwner: row.itemOwner } : {}),
              body: editedBody
            }
            queuedBySession.set(sid, queue)
            retireQueuedEditLeasesForMessage(sid, messageId)
            emitQueue(sid)
            return replyUpdate({ status: 'updated', messageId, fingerprint: nextFingerprint })
          }
          case 'agentSession.queuedMessageMove': {
            const sid = msg.params?.envelope?.sessionId
            const { fields } = check('agentSession.queuedMessageMove', QueuedMessageMoveParams, msg.params, sid, sessionFence(sid))
            const messageId = fields.messageId
            const fence = sessionFence(sid)
            const cursor = { epoch: sessionEpoch(sid), sequence: 0 }
            const replyMove = (status: 'moved' | 'unchanged' | 'stale' | 'gone') => {
              log(`agentSession queuedMessageMove ${sid} ${messageId} ${status}`)
              return reply({ ok: true, replayed: false, fence, cursor, value: { messageId, status } })
            }
            const queue = [...(queuedBySession.get(sid) ?? [])]
            const movingIndex = queue.findIndex((entry) => entry.messageId === messageId)
            if (movingIndex === -1) return replyMove('gone')
            if (
              ('beforeMessageId' in fields && fields.beforeMessageId === messageId) ||
              ('afterMessageId' in fields && fields.afterMessageId === messageId)
            ) {
              return replyMove('unchanged')
            }
            const moving = queue[movingIndex]
            const rest = queue.filter((entry) => entry.messageId !== messageId)
            let insertAt: number
            if ('beforeMessageId' in fields) {
              if (fields.beforeMessageId === null) {
                insertAt = rest.length
              } else {
                const idx = rest.findIndex((entry) => entry.messageId === fields.beforeMessageId)
                if (idx === -1) return replyMove('stale')
                insertAt = idx
              }
            } else {
              const idx = rest.findIndex((entry) => entry.messageId === fields.afterMessageId)
              if (idx === -1) return replyMove('stale')
              insertAt = idx + 1
            }
            rest.splice(insertAt, 0, moving)
            const reordered = rest.map((entry, index) => ({ ...entry, position: index }))
            const changed = reordered.some((entry, index) => entry.messageId !== queue[index]?.messageId || queue[index]?.position !== index)
            if (changed) {
              queuedBySession.set(sid, reordered)
              emitQueue(sid)
            }
            return replyMove(changed ? 'moved' : 'unchanged')
          }
          case 'agentSession.queuedMessagesSendAll': {
            const sid = msg.params?.envelope?.sessionId
            const { envelope, fields } = check('agentSession.queuedMessagesSendAll', QueuedMessagesSendAllParams, msg.params, sid)
            const matchedIds = new Set(fields.batch.messageIds)
            const remaining = (queuedBySession.get(sid) ?? [])
              .filter((entry) => !matchedIds.has(entry.messageId))
              .map((entry, index) => ({ ...entry, position: index }))
            queuedBySession.set(sid, remaining)
            for (const id of matchedIds) retireQueuedEditLeasesForMessage(sid, id)
            queuePauseBySession.set(sid, null)
            log(`queued sendAll: ${fields.batch.messageIds.join(',')}`)
            emitQueue(sid)
            return reply({
              ok: true,
              replayed: false,
              fence: envelope.expectedRuntimeFence,
              cursor: { epoch: sessionEpoch(sid), sequence: 11, revision: 1 },
              value: { clientMessageId: envelope.clientOperationId }
            })
          }
          case 'agentSession.queuedMessagesResume': {
            const sid = msg.params?.envelope?.sessionId
            check('agentSession.queuedMessagesResume', QueuedMessagesResumeParams, msg.params, sid)
            queuePauseBySession.set(sid, null)
            log(`queued resume: ${sid}`)
            emitQueue(sid)
            return reply({
              ok: true,
              value: { resumed: true }
            })
          }
          case 'agentSession.cancel': {
            const { fields } = check('agentSession.cancel', CancelParams, msg.params)
            if (fields.turnId !== 't') throw new Error('wrong turn')
            currentRequestsPendingRootApproval.delete(sessionId)
            reply({ ok: true, value: {} })
            slow = null
            return emit([ask('resolved'), turn('interrupted')])
          }
          case 'agentSession.respondToApproval': {
            const sid = msg.params?.envelope?.sessionId
            const { fields } = check('agentSession.respondTo:approval', RespondParams, msg.params, sid, sessionFence(sid))
            log(`approval: ${fields.optionId}`)
            if (fields.itemId === 'p-sub-1' && getCurrentRequestsMode(sid) === 'subagent-approval') {
              if (fields.expectedRevision !== 4) throw new Error('wrong approval')
              currentRequestsResolvedSubagentApproval.add(sid)
              reply({ ok: true, value: {} })
              const said = fields.optionId === 'y' ? 'Allowed subagent' : 'Denied subagent'
              const marker = getCurrentRequestsProjection(sid).marker
              const resolvedSubItem = {
                ...makeSubagentApprovalItem(),
                body: {
                  ...makeSubagentApprovalItem().body,
                  resolution: {
                    state: 'resolved',
                    selectedOptionId: fields.optionId,
                    resolvedBy: 'owner',
                    resolvedAt: Date.now()
                  }
                }
              }
              for (const sub of sessionSubs) {
                if (sub.sessionId !== sid || sub.ws.readyState !== 1) continue
                const readsCr = clientReadsCurrentRequests(sub.d) && getCurrentRequestsMode(sid) !== 'legacy-no-marker'
                sub.send({
                  type: 'batch',
                  sessionId: sid,
                  fence: sessionFence(sid),
                  ...(readsCr ? { currentRequests: marker } : {}),
                  batch: {
                    cursor: { epoch: sessionEpoch(sid), sequence: 9 },
                    items: readsCr ? [] : [resolvedSubItem],
                    removedItemIds: [],
                    submissions: []
                  }
                })
              }
              return emit([
                { itemId: 'r', revision: 1, sequence: 7, turnScope: scope, body: { kind: 'message', role: 'assistant', blocks: [{ type: 'text', text: said }] } },
                turn('completed')
              ], [], sid)
            }
            if (fields.itemId !== 'p' || fields.expectedRevision !== 4) throw new Error('wrong approval')
            currentRequestsPendingRootApproval.delete(sid)
            reply({ ok: true, value: {} })
            emit([ask('resolved')], [], sid)
            const said = fields.optionId === 'y' ? `Allowed: ${d.text}` : 'Denied'
            return emit([
              { itemId: 'r', revision: 1, sequence: 5, turnScope: scope, body: { kind: 'message', role: 'assistant', blocks: [{ type: 'text', text: said }] } },
              turn('completed')
            ], [], sid)
          }
          case 'host.platform':
            assertNoParams('host.platform', msg.params)
            return reply({ platform: 'darwin' })
          case 'host.gitBash.isAvailable':
            assertNoParams('host.gitBash.isAvailable', msg.params)
            return reply(false)
          case 'host.pwsh.isAvailable':
            assertNoParams('host.pwsh.isAvailable', msg.params)
            return reply(false)
          case 'host.wsl.isAvailable':
            assertNoParams('host.wsl.isAvailable', msg.params)
            return reply(false)
          case 'host.wsl.listDistros':
            assertNoParams('host.wsl.listDistros', msg.params)
            return reply([])
          case 'projectHostSetup.list':
            assertNoParams('projectHostSetup.list', msg.params)
            return reply({
              setups: [
                {
                  id: 'phs-1',
                  projectId: 'proj-shop',
                  hostId: 'local',
                  repoId: 'r-shop',
                  path: '/dev/shop',
                  displayName: 'Shop',
                  setupState: 'ready',
                  setupMethod: 'legacy-repo',
                  createdAt: STARTED,
                  updatedAt: STARTED
                }
              ]
            })
          case 'artifacts.mobileAvailability':
            assertNoParams('artifacts.mobileAvailability', msg.params)
            return reply(true)
          case 'artifacts.mobileList': {
            MobileArtifactListParams.parse(msg.params ?? {})
            return reply({
              status: 'ok',
              value: {
                artifacts: [
                  {
                    shareUrl: 'https://orca.example/a/checkout-spec',
                    artifact: {
                      slug: 'checkout-spec',
                      title: 'Checkout Spec',
                      originalFileName: 'spec.md',
                      sourceContentType: 'text/markdown',
                      updatedAt: new Date(STARTED).toISOString(),
                      expiresAt: new Date(STARTED + 7 * DAY).toISOString()
                    }
                  }
                ]
              }
            })
          }
          case 'preflight.check': {
            PreflightCheck.parse(msg.params ?? {})
            return reply({
              git: { installed: true },
              gh: { installed: true, authenticated: true },
              glab: { installed: true, authenticated: false }
            })
          }
          case 'preflight.detectAgents': {
            PreflightProjectAgentDetection.parse(msg.params ?? {})
            return reply(['claude', 'codex'])
          }
          case 'preflight.detectRemoteAgents': {
            PreflightDetectRemoteAgents.parse(msg.params)
            return reply(['claude'])
          }
          case 'preflight.refreshAgents': {
            PreflightAgentRefresh.parse(msg.params ?? {})
            return reply({
              agents: ['claude', 'codex'],
              addedPathSegments: ['/opt/homebrew/bin'],
              shellHydrationOk: true,
              pathSource: 'login-shell',
              pathFailureReason: 'none'
            })
          }
          case 'agentSession.agents': {
            AgentsParams.parse(msg.params ?? {})
            return reply({
              agents: [
                {
                  agent: 'claude',
                  capabilities: {
                    rewind: true,
                    compact: true,
                    threadGoal: true,
                    mcpServers: true,
                    contextUsage: true,
                    imagePrompts: true,
                    steering: 'queue',
                    approvalEnforcement: 'orca'
                  }
                },
                {
                  agent: 'codex',
                  capabilities: {
                    rewind: true,
                    compact: true,
                    threadGoal: true,
                    mcpServers: true,
                    contextUsage: true,
                    imagePrompts: false,
                    steering: 'queue',
                    approvalEnforcement: 'provider'
                  }
                }
              ]
            })
          }
          case 'agentSession.subscribeAvailability': {
            AvailabilityParams.parse(msg.params ?? {})
            return seal({
              id: msg.id,
              ok: true,
              streaming: true,
              result: {
                type: 'availability',
                agents: [
                  { agent: 'claude', state: 'available', chatProgram: 'available' },
                  { agent: 'codex', state: 'available', chatProgram: 'available' }
                ]
              }
            })
          }
          case 'agentSession.earlierOperations': {
            EarlierOperationsParams.parse(msg.params)
            return reply({ earliestSequence: 1, supportsFromSequence: true })
          }
          case 'aiVault.resolveSessionTitles': {
            const parsed = AiVaultSessionTitlesParams.parse(msg.params)
            return reply({
              titles: parsed.requests.map((r: any) => ({
                agent: r.agent,
                sessionId: r.sessionId,
                title: 'Checkout tax refactor',
                kind: 'named'
              }))
            })
          }
          case 'aiVault.prepareSessionHandoffPrompt': {
            AiVaultPrepareSessionHandoffPromptParams.parse(msg.params)
            return reply({
              focused: 'Continue fixing tax rounding in checkout.',
              full: '# Full handoff\nContinue fixing tax rounding in checkout.'
            })
          }
          case 'agentSession.modelCatalog': {
            ModelCatalogParams.parse(msg.params)
            return reply({
              origin: 'probe',
              models: [
                { id: 'claude-sonnet-4-6', label: 'Claude Sonnet 4.6' },
                { id: 'claude-opus-4-6', label: 'Claude Opus 4.6' }
              ],
              fetchedAt: STARTED
            })
          }
          case 'agentSession.createSupport': {
            CreateSupportParams.parse(msg.params)
            return reply({ supported: true })
          }
          case 'agentSession.handoffStatus': {
            HandoffStatusParams.parse(msg.params)
            return reply({
              owner: 'native',
              direction: null,
              phase: 'idle',
              stage: 'idle',
              operationId: null
            })
          }
          case 'agentSession.reveal': {
            const parsed = RevealParams.parse(msg.params)
            const known = new Set(['quiet-chat', 'question-chat', 'coder-session-1'])
            if (!known.has(parsed.sessionId)) {
              return reply({
                ok: false,
                refusal: { code: 'agent_session_not_found', message: 'This chat is no longer on this host.' }
              })
            }
            log(`agentSession reveal ${parsed.sessionId}`)
            return reply({
              ok: true,
              sessionId: parsed.sessionId,
              workspaceId: 'w1',
              agent: 'claude',
              readable: true
            })
          }
          case 'agentSession.readVisual': {
            const parsed = ReadVisualParams.parse(msg.params)
            if (parsed.sessionId !== 'quiet-chat' && parsed.sessionId !== 'question-chat') {
              return reply({ ok: false, error: 'session_not_found' })
            }
            if (parsed.file !== 'status.html' && parsed.file !== 'summary.html') {
              return reply({ ok: false, error: 'not_found' })
            }
            const html = parsed.file === 'status.html'
              ? '<html><body><h1>Checkout Status</h1><p>All tests green.</p></body></html>'
              : '<html><body><h1>Summary</h1><p>Tax rounding fix ready.</p></body></html>'
            const revision = '0123456789abcdef'
            const sizeBytes = Buffer.byteLength(html, 'utf8')
            const filePath = `/dev/shop/${parsed.file}`
            log(`agentSession readVisual ${parsed.sessionId}/${parsed.file}`)
            if (parsed.knownRevision === revision) {
              return reply({ ok: true, revision, sizeBytes, path: filePath, unchanged: true })
            }
            return reply({ ok: true, revision, sizeBytes, path: filePath, html })
          }
          case 'agentSession.readVisualImage': {
            const parsed = ReadVisualImageParams.parse(msg.params)
            if (parsed.sessionId && parsed.sessionId !== 'quiet-chat' && parsed.sessionId !== 'question-chat') {
              return reply({ ok: false, error: 'session_not_found' })
            }
            if (!parsed.src.endsWith('chart.png') && !parsed.src.endsWith('plan.png')) {
              return reply({ ok: false, error: 'not_found' })
            }
            const revision = '1122334455667788'
            log(`agentSession readVisualImage ${parsed.src}`)
            if (parsed.knownRevision === revision) {
              return reply({ ok: true, revision, unchanged: true })
            }
            const raw = VISUAL_PNG_BYTES
            if (parsed.maxBytes !== undefined && raw.length > parsed.maxBytes) {
              return reply({ ok: false, error: 'too_large' })
            }
            const offset = parsed.offset ?? 0
            const windowBytes = raw.length > 128 ? 128 : raw.length
            const start = Math.min(Math.max(0, offset), raw.length)
            const end = Math.min(raw.length, start + windowBytes)
            const slice = raw.subarray(start, end)
            return reply({
              ok: true,
              revision,
              mimeType: 'image/png',
              sizeBytes: raw.length,
              offset,
              bytesRead: slice.length,
              base64: slice.toString('base64')
            })
          }
          case 'git.checkIgnored': {
            const parsed = GitCheckIgnored.parse(msg.params)
            return reply(parsed.paths.filter((p: string) => p === 'dist' || p.startsWith('dist/')))
          }
          case 'session.tabs.list': {
            const parsed = SessionTabListRead.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            return reply(buildSessionTabsSnapshot())
          }
          case 'markdown.readTab': {
            const parsed = ReadMarkdownTab.parse(msg.params)
            return reply({
              tabId: parsed.tabId,
              filePath: '/dev/shop/PLAN.md',
              relativePath: 'PLAN.md',
              content: markdownTabContent,
              isDirty: false,
              version: markdownTabVersion,
              source: 'file',
              editable: true
            })
          }
          case 'sharedBots.phone.list':
            assertNoParams('sharedBots.phone.list', msg.params)
            return reply({ shares: fakeSharedBots, requests: fakeSharedBotRequests })
          case 'sharedBots.phone.accept': {
            const { shareId } = SharedBotsPhoneAnswerParams.parse(msg.params)
            const idx = fakeSharedBotRequests.findIndex((r) => r.shareId === shareId)
            if (idx === -1) return reply({ answered: false })
            const [req] = fakeSharedBotRequests.splice(idx, 1)
            fakeSharedBots.push({
              shareId: req.shareId,
              botId: req.botId,
              botName: req.botName,
              ownerName: req.ownerName,
              environmentId: `env-${req.botId}`
            })
            return reply({ answered: true })
          }
          case 'sharedBots.phone.decline': {
            const { shareId } = SharedBotsPhoneAnswerParams.parse(msg.params)
            const idx = fakeSharedBotRequests.findIndex((r) => r.shareId === shareId)
            if (idx === -1) return reply({ answered: false })
            fakeSharedBotRequests.splice(idx, 1)
            return reply({ answered: true })
          }
          case 'standin.resetSharedBots':
            assertNoParams('standin.resetSharedBots', msg.params)
            fakeSharedBots = initialSharedBots()
            fakeSharedBotRequests = initialSharedBotRequests()
            return reply({})
          case 'sidebarInputs.repoIcons': {
            const parsed = RepoIconDataUrlsParams.parse(msg.params)
            return reply({
              icons: parsed.ids.map((id: string) => ({
                id,
                dataUrl: id === 'icon-shop-1' ? BRIGHT_CYAN_PNG_DATA_URL : null
              }))
            })
          }
          case 'folderWorkspace.list':
            assertNoParams('folderWorkspace.list', msg.params)
            return reply({
              folderWorkspaces: [
                {
                  id: 'fw-notes',
                  projectGroupId: 'pg-core',
                  name: 'Notes',
                  folderPath: '/Users/dev/notes',
                  isArchived: false,
                  isUnread: false,
                  isPinned: true,
                  workspaceStatus: 'active',
                  lastActivityAt: STARTED,
                  externalConversations: [
                    {
                      source: 'slack',
                      externalId: 'T-ACME:C-ENG:1735520000.000100',
                      slackPlace: { teamId: 'T-ACME', channelId: 'C-ENG', threadTs: '1735520000.000100' },
                      bot: { kind: 'bot', botId: 'busy-bot' },
                      botId: 'busy-bot',
                      sessionId: 'quiet-chat',
                      agent: 'claude',
                      paneKey: 'quiet-chat',
                      title: 'Checkout thread',
                      place: '#eng-alerts',
                      mirror: slackMirrorOn,
                      mirrorChosen: true,
                      mirrorExternal: false,
                      mirrorBlocked: slackMirrorBlocked,
                      mirrorPosts: slackMirrorPosts,
                      createdAt: STARTED
                    }
                  ]
                }
              ]
            })
          case 'connector.slackMirror.status': {
            ConnectorSlackMirrorStatus.parse(msg.params)
            return reply({ status: { channelName: 'eng-alerts', customize: false } })
          }
          case 'mobileRelay.projectSections':
            assertNoParams('mobileRelay.projectSections', msg.params)
            return reply({
              catalog: {
                repos: [{ id: 'r-shop', displayName: 'shop', path: '/dev/shop', badgeColor: '#4da6ff' }],
                projects: [{ id: 'proj-shop', displayName: 'Shop' }],
                setups: [
                  {
                    id: 'phs-1',
                    projectId: 'proj-shop',
                    hostId: 'local',
                    repoId: 'r-shop',
                    path: '/dev/shop',
                    displayName: 'Shop',
                    setupMethod: 'legacy-repo'
                  }
                ],
                projectOrderBy: 'manual',
                projectGroups: [
                  {
                    id: 'pg-core',
                    name: 'Core apps',
                    parentPath: null,
                    parentGroupId: null,
                    createdFrom: 'manual',
                    tabOrder: 0,
                    isCollapsed: false,
                    color: '#4da6ff',
                    createdAt: STARTED,
                    updatedAt: STARTED
                  }
                ]
              }
            })
          case 'agent.list': {
            const parsed = AgentListParams.parse(msg.params ?? {})
            const allRows = [
              {
                orcaSessionId: 'question-chat',
                kind: 'chat',
                agent: 'claude',
                state: coderState,
                worktreeId: 'w1',
                workspace: 'Checkout page',
                repo: 'shop',
                hostId: 'local',
                paneKey: 'tab-1:leaf-question-chat',
                title: coderTitle ?? 'Checkout tests',
                lastAssistantMessage: 'Pick the button colour before I apply the patch.',
                updatedAt: STARTED
              },
              {
                orcaSessionId: 'quiet-chat',
                kind: 'chat',
                agent: 'claude',
                state: 'done',
                worktreeId: 'w1',
                workspace: 'Checkout page',
                repo: 'shop',
                hostId: 'local',
                paneKey: 'tab-1:leaf-q',
                title: 'Tidy the tests',
                lastAssistantMessage: 'Removed duplicate fixtures.',
                updatedAt: STARTED - 60_000
              },
              {
                orcaSessionId: 'older-chat',
                kind: 'chat',
                agent: 'claude',
                state: 'done',
                worktreeId: 'w1',
                workspace: 'Checkout page',
                repo: 'shop',
                hostId: 'local',
                paneKey: 'tab-1:leaf-older-chat',
                title: 'Old work',
                lastAssistantMessage: 'All checks passed.',
                updatedAt: STARTED - 120_000
              },
              {
                orcaSessionId: 'typed',
                kind: 'terminal',
                agent: 'claude',
                state: 'working',
                worktreeId: 'w1',
                workspace: 'Checkout page',
                repo: 'shop',
                hostId: 'local',
                paneKey: 'tab-1:leaf-typed',
                title: 'In a terminal',
                lastAssistantMessage: 'Running unit tests.',
                updatedAt: STARTED - 10_000
              },
              {
                orcaSessionId: 'bots-own',
                kind: 'chat',
                agent: 'claude',
                state: 'working',
                worktreeId: 'home',
                workspace: 'Busy bot',
                hostId: 'local',
                paneKey: 'tab-1:leaf-bots-own',
                title: 'y',
                lastAssistantMessage: 'Checking inbox.',
                updatedAt: STARTED - 5_000
              }
            ]
            const agents = allRows.filter((row) => {
              if (parsed.worktreeId && row.worktreeId !== parsed.worktreeId) return false
              if (parsed.state && row.state !== parsed.state) return false
              return true
            })
            log(`agent list (${agents.length})`)
            return reply({
              agents,
              truncated: false,
              hostScope: { hostIds: ['local'], omittedHostIds: [] }
            })
          }
          case 'agent.show': {
            const { id } = AgentShowParams.parse(msg.params)
            const allRows = [
              {
                orcaSessionId: 'question-chat',
                kind: 'chat',
                agent: 'claude',
                state: coderState,
                worktreeId: 'w1',
                workspace: 'Checkout page',
                repo: 'shop',
                hostId: 'local',
                paneKey: 'tab-1:leaf-question-chat',
                title: coderTitle ?? 'Checkout tests',
                lastAssistantMessage: 'Pick the button colour before I apply the patch.',
                updatedAt: STARTED
              },
              {
                orcaSessionId: 'quiet-chat',
                kind: 'chat',
                agent: 'claude',
                state: 'done',
                worktreeId: 'w1',
                workspace: 'Checkout page',
                repo: 'shop',
                hostId: 'local',
                paneKey: 'tab-1:leaf-q',
                title: 'Tidy the tests',
                lastAssistantMessage: 'Removed duplicate fixtures.',
                updatedAt: STARTED - 60_000
              },
              {
                orcaSessionId: 'older-chat',
                kind: 'chat',
                agent: 'claude',
                state: 'done',
                worktreeId: 'w1',
                workspace: 'Checkout page',
                repo: 'shop',
                hostId: 'local',
                paneKey: 'tab-1:leaf-older-chat',
                title: 'Old work',
                lastAssistantMessage: 'All checks passed.',
                updatedAt: STARTED - 120_000
              },
              {
                orcaSessionId: 'typed',
                kind: 'terminal',
                agent: 'claude',
                state: 'working',
                worktreeId: 'w1',
                workspace: 'Checkout page',
                repo: 'shop',
                hostId: 'local',
                paneKey: 'tab-1:leaf-typed',
                title: 'In a terminal',
                lastAssistantMessage: 'Running unit tests.',
                updatedAt: STARTED - 10_000
              },
              {
                orcaSessionId: 'bots-own',
                kind: 'chat',
                agent: 'claude',
                state: 'working',
                worktreeId: 'home',
                workspace: 'Busy bot',
                hostId: 'local',
                paneKey: 'tab-1:leaf-bots-own',
                title: 'y',
                lastAssistantMessage: 'Checking inbox.',
                updatedAt: STARTED - 5_000
              }
            ]
            const places = allRows.filter((row) => row.orcaSessionId === id)
            if (places.length === 0) return fail('agent_unknown', `Unknown agent: ${id}`)
            log(`agent show ${id}`)
            return reply({
              orcaSessionId: places[0].orcaSessionId,
              kind: places[0].kind,
              places
            })
          }
          case 'agent.read': {
            const { id, limit } = AgentReadParams.parse(msg.params)
            const known: Record<string, { kind: 'chat' | 'terminal'; agent: string; state: string }> = {
              'question-chat': { kind: 'chat', agent: 'claude', state: coderState },
              'quiet-chat': { kind: 'chat', agent: 'claude', state: 'done' },
              'older-chat': { kind: 'chat', agent: 'claude', state: 'done' },
              typed: { kind: 'terminal', agent: 'claude', state: 'working' },
              'bots-own': { kind: 'chat', agent: 'claude', state: 'working' }
            }
            const info = known[id]
            if (!info) return fail('agent_unknown', `Unknown agent: ${id}`)
            const entries = [
              { kind: 'message', role: 'user', text: 'Pick the button colour and tidy the checkout tests.' },
              {
                kind: 'message',
                role: 'assistant',
                text: 'Checked checkout tests and button styles.',
                tools: [{ name: 'Read', state: 'completed' }]
              },
              { kind: 'tool', name: 'Bash', state: 'completed' },
              {
                kind: 'question',
                text: 'Which colour should the primary button use?',
                pending: info.state === 'waiting'
              }
            ]
            const cap = limit ?? 20
            log(`agent read ${id} limit=${cap}`)
            return reply({
              orcaSessionId: id,
              kind: info.kind,
              agent: info.agent,
              source: info.kind === 'chat' ? 'chat' : 'transcript',
              state: info.state,
              entries: entries.slice(0, cap),
              limited: entries.length > cap
            })
          }
          case 'worktree.list': {
            const parsed = WorktreeListParams.parse(msg.params ?? {})
            const records = [
              {
                id: 'w1',
                repoId: 'r-shop',
                projectId: 'proj-shop',
                hostId: 'local',
                displayName: 'Checkout page',
                comment: 'Q4 checkout polish',
                linkedIssue: 18,
                linkedPR: 42,
                linkedLinearIssue: 'ENG-142',
                isArchived: false,
                isUnread: true,
                isPinned: true,
                sortOrder: 0,
                lastActivityAt: STARTED,
                createdAt: STARTED - 86_400_000,
                workspaceStatus: 'active',
                path: '/Users/dev/shop/.worktrees/checkout',
                head: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2',
                branch: 'refs/heads/feat/tax',
                isBare: false,
                isMainWorktree: false,
                parentWorktreeId: 'w-main',
                childWorktreeIds: [],
                lineage: null,
                workspaceLineage: null,
                git: {
                  path: '/Users/dev/shop/.worktrees/checkout',
                  head: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2',
                  branch: 'refs/heads/feat/tax',
                  isBare: false,
                  isMainWorktree: false
                }
              },
              {
                id: 'w-main',
                repoId: 'r-shop',
                projectId: 'proj-shop',
                hostId: 'local',
                displayName: 'shop',
                comment: '',
                linkedIssue: null,
                linkedPR: null,
                linkedLinearIssue: null,
                isArchived: false,
                isUnread: false,
                isPinned: false,
                sortOrder: 1,
                lastActivityAt: STARTED - 3_600_000,
                createdAt: STARTED - 604_800_000,
                workspaceStatus: 'active',
                path: '/Users/dev/shop',
                head: 'b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3',
                branch: 'refs/heads/main',
                isBare: false,
                isMainWorktree: true,
                parentWorktreeId: null,
                childWorktreeIds: ['w1'],
                lineage: null,
                workspaceLineage: null,
                git: {
                  path: '/Users/dev/shop',
                  head: 'b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3',
                  branch: 'refs/heads/main',
                  isBare: false,
                  isMainWorktree: true
                }
              }
            ]
            const repoFilter = parsed.repo?.replace(/^id:/, '')
            const filtered = repoFilter
              ? records.filter((w) => w.repoId === repoFilter || (repoFilter === 'shop' && w.repoId === 'r-shop') || (repoFilter === '/Users/dev/shop' && w.repoId === 'r-shop'))
              : records
            const cap = parsed.limit !== undefined ? Math.max(0, Math.floor(parsed.limit)) : filtered.length
            const sliced = filtered.slice(0, cap)
            log(`worktree list (${sliced.length}/${filtered.length})`)
            return reply({
              worktrees: sliced,
              totalCount: filtered.length,
              truncated: sliced.length < filtered.length,
              hostScope: { hostIds: ['local'], omittedHostIds: [] }
            })
          }
          case 'worktree.show': {
            const parsed = WorktreeShow.parse(msg.params)
            const key = parsed.worktree.replace(/^(?:id|path|name):/, '')
            const records = [
              {
                id: 'w1',
                repoId: 'r-shop',
                projectId: 'proj-shop',
                hostId: 'local',
                displayName: 'Checkout page',
                comment: 'Q4 checkout polish',
                linkedIssue: 18,
                linkedPR: 42,
                linkedLinearIssue: 'ENG-142',
                isArchived: false,
                isUnread: true,
                isPinned: true,
                sortOrder: 0,
                lastActivityAt: STARTED,
                createdAt: STARTED - 86_400_000,
                workspaceStatus: 'active',
                path: '/Users/dev/shop/.worktrees/checkout',
                head: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2',
                branch: 'refs/heads/feat/tax',
                isBare: false,
                isMainWorktree: false,
                parentWorktreeId: 'w-main',
                childWorktreeIds: [],
                lineage: null,
                workspaceLineage: null,
                git: {
                  path: '/Users/dev/shop/.worktrees/checkout',
                  head: 'a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2',
                  branch: 'refs/heads/feat/tax',
                  isBare: false,
                  isMainWorktree: false
                }
              },
              {
                id: 'w-main',
                repoId: 'r-shop',
                projectId: 'proj-shop',
                hostId: 'local',
                displayName: 'shop',
                comment: '',
                linkedIssue: null,
                linkedPR: null,
                linkedLinearIssue: null,
                isArchived: false,
                isUnread: false,
                isPinned: false,
                sortOrder: 1,
                lastActivityAt: STARTED - 3_600_000,
                createdAt: STARTED - 604_800_000,
                workspaceStatus: 'active',
                path: '/Users/dev/shop',
                head: 'b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3',
                branch: 'refs/heads/main',
                isBare: false,
                isMainWorktree: true,
                parentWorktreeId: null,
                childWorktreeIds: ['w1'],
                lineage: null,
                workspaceLineage: null,
                git: {
                  path: '/Users/dev/shop',
                  head: 'b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3',
                  branch: 'refs/heads/main',
                  isBare: false,
                  isMainWorktree: true
                }
              }
            ]
            const found = records.find((w) => w.id === key || w.path === key || w.displayName === key)
            if (!found) return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            log(`worktree show ${parsed.worktree}`)
            return reply({ worktree: found })
          }
          case 'worktree.listRetiredNames': {
            const { repo } = WorktreeDetectedListParams.parse(msg.params)
            const repoKey = repo.replace(/^id:/, '')
            if (repoKey !== 'r-shop' && repoKey !== 'shop') {
              return reply({ retiredNamesByRepo: {}, retiredNameTiersByRepo: {} })
            }
            log(`worktree listRetiredNames ${repo}`)
            return reply({
              retiredNamesByRepo: { 'r-shop': ['old-checkout', 'tax-spike'] },
              retiredNameTiersByRepo: { 'r-shop': 0 }
            })
          }
          case 'github.repoSlug': {
            const { repo } = RepoIdentityRead.parse(msg.params)
            const repoKey = repo.replace(/^id:/, '')
            log(`github repoSlug ${repo}`)
            return reply(repoKey === 'r-shop' ? { owner: 'dev', repo: 'shop' } : null)
          }
          case 'github.repoIssueSource': {
            const { repo } = GitHubRepoIssueSource.parse(msg.params)
            const repoKey = repo.replace(/^id:/, '')
            log(`github repoIssueSource ${repo}`)
            return reply(repoKey === 'r-shop' ? { owner: 'dev', repo: 'shop' } : null)
          }
          case 'github.workItem': {
            const { repo, number, type } = WorkItem.parse(msg.params)
            if (repo !== 'r-shop') return reply(null)
            const item =
              type === 'pr'
                ? fakeRepoPrs().find((p) => p.number === number)
                : type === 'issue'
                  ? repoIssues.find((i) => i.number === number)
                  : repoIssues.find((i) => i.number === number) ?? fakeRepoPrs().find((p) => p.number === number)
            log(`github workItem ${repo} #${number} (${type ?? 'any'})`)
            return reply(item ?? null)
          }
          case 'github.workItemByOwnerRepo': {
            const { repo, owner, ownerRepo, number, type } = WorkItemByOwnerRepo.parse(msg.params)
            if (repo !== 'r-shop' || owner !== 'dev' || ownerRepo !== 'shop') return reply(null)
            const item =
              type === 'pr'
                ? fakeRepoPrs().find((p) => p.number === number)
                : repoIssues.find((i) => i.number === number)
            log(`github workItemByOwnerRepo ${owner}/${ownerRepo}#${number} (${type})`)
            return reply(item ?? null)
          }
          case 'linear.listCustomViews': {
            const parsed = ListCustomViews.parse(msg.params)
            const allViews = [
              {
                id: 'view-issues-1',
                slugId: 'q4-triage',
                workspaceId: 'lw-1',
                workspaceName: 'Acme',
                name: 'Q4 Triage',
                description: 'Checkout bugs and launch blockers.',
                model: 'issue',
                url: 'https://linear.app/acme/view/q4-triage',
                color: '#4da6ff',
                icon: 'bug',
                shared: true,
                team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                owner: { id: 'u-1', displayName: 'Narun' },
                createdAt: new Date(STARTED - 604_800_000).toISOString(),
                updatedAt: new Date(STARTED - 3_600_000).toISOString()
              },
              {
                id: 'view-projects-1',
                slugId: 'q4-roadmap',
                workspaceId: 'lw-1',
                workspaceName: 'Acme',
                name: 'Q4 Roadmap',
                description: 'Active Q4 initiatives.',
                model: 'project',
                url: 'https://linear.app/acme/view/q4-roadmap',
                color: '#5e6ad2',
                shared: true,
                owner: { id: 'u-1', displayName: 'Narun' },
                createdAt: new Date(STARTED - 604_800_000).toISOString(),
                updatedAt: new Date(STARTED - 3_600_000).toISOString()
              }
            ]
            let items = allViews.filter((v) => {
              if (v.model !== parsed.model) return false
              if (parsed.workspaceId && parsed.workspaceId !== 'all' && v.workspaceId !== parsed.workspaceId) return false
              return true
            })
            if (parsed.limit !== undefined) items = items.slice(0, Math.max(0, Math.floor(parsed.limit)))
            log(`linear listCustomViews ${parsed.model} (${items.length})`)
            return reply({ items, hasMore: false })
          }
          case 'linear.getCustomView': {
            const parsed = CustomViewId.parse(msg.params)
            const allViews = [
              {
                id: 'view-issues-1',
                slugId: 'q4-triage',
                workspaceId: 'lw-1',
                workspaceName: 'Acme',
                name: 'Q4 Triage',
                description: 'Checkout bugs and launch blockers.',
                model: 'issue',
                url: 'https://linear.app/acme/view/q4-triage',
                color: '#4da6ff',
                icon: 'bug',
                shared: true,
                team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                owner: { id: 'u-1', displayName: 'Narun' },
                createdAt: new Date(STARTED - 604_800_000).toISOString(),
                updatedAt: new Date(STARTED - 3_600_000).toISOString()
              },
              {
                id: 'view-projects-1',
                slugId: 'q4-roadmap',
                workspaceId: 'lw-1',
                workspaceName: 'Acme',
                name: 'Q4 Roadmap',
                description: 'Active Q4 initiatives.',
                model: 'project',
                url: 'https://linear.app/acme/view/q4-roadmap',
                color: '#5e6ad2',
                shared: true,
                owner: { id: 'u-1', displayName: 'Narun' },
                createdAt: new Date(STARTED - 604_800_000).toISOString(),
                updatedAt: new Date(STARTED - 3_600_000).toISOString()
              }
            ]
            const found = allViews.find(
              (v) => v.id === parsed.viewId && v.model === parsed.model && v.workspaceId === parsed.workspaceId
            )
            log(`linear getCustomView ${parsed.viewId} (${parsed.model})`)
            return reply(found ?? null)
          }
          case 'linear.listCustomViewIssues': {
            const parsed = CustomViewContents.parse(msg.params)
            if (parsed.viewId !== 'view-issues-1' || parsed.workspaceId !== 'lw-1') {
              return reply({ items: [], hasMore: false })
            }
            const cap = parsed.limit !== undefined ? Math.max(0, Math.floor(parsed.limit)) : 20
            const items = [
              linearIssue142(true),
              {
                id: 'lin-150',
                workspaceId: 'lw-1',
                workspaceName: 'Acme',
                identifier: 'ENG-150',
                title: 'Mobile Safari viewport keyboard overlap',
                description: 'Keep the checkout submit bar visible when the mobile keyboard opens.',
                url: 'https://linear.app/acme/issue/ENG-150',
                state: { name: 'Todo', type: 'unstarted', color: '#e2e2e2' },
                team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                labels: ['mobile'],
                labelIds: ['l-3'],
                assignee: { id: 'u-2', displayName: 'Alice' },
                priority: 3,
                updatedAt: new Date(STARTED - 60_000).toISOString()
              }
            ].slice(0, cap)
            log(`linear listCustomViewIssues ${parsed.viewId} (${items.length})`)
            return reply({ items, hasMore: false })
          }
          case 'linear.listCustomViewProjects': {
            const parsed = CustomViewContents.parse(msg.params)
            if (parsed.viewId !== 'view-projects-1' || parsed.workspaceId !== 'lw-1') {
              return reply({ items: [], hasMore: false })
            }
            const cap = parsed.limit !== undefined ? Math.max(0, Math.floor(parsed.limit)) : 20
            const items = [linearProject1Summary()].slice(0, cap)
            log(`linear listCustomViewProjects ${parsed.viewId} (${items.length})`)
            return reply({ items, hasMore: false })
          }
          case 'linear.resolveCurrentIssue': {
            const ctx = LinearCurrentContext.parse(msg.params)
            if (!ctx || (!ctx.terminalHandle && !ctx.cwd)) {
              return fail('linear_issue_required', 'linear_issue_required: Pass a terminalHandle or cwd.')
            }
            if (ctx.terminalHandle && ctx.worktreeId && ctx.worktreeId !== 'w1') {
              return fail('linear_permission_denied', 'linear_permission_denied: Terminal handle does not belong to requested worktree.')
            }
            const isCheckoutCwd =
              ctx.cwd === '/Users/dev/shop/.worktrees/checkout' ||
              (ctx.cwd?.startsWith('/Users/dev/shop/.worktrees/checkout/') ?? false)
            const isMainCwd =
              ctx.cwd === '/Users/dev/shop' ||
              (ctx.cwd?.startsWith('/Users/dev/shop/') ?? false)
            if (ctx.terminalHandle === 'term_1' || isCheckoutCwd) {
              log('linear resolveCurrentIssue -> ENG-142')
              return reply({
                identifier: 'ENG-142',
                workspaceId: 'lw-1',
                organizationUrlKey: 'acme',
                worktreeId: 'w1',
                worktreePath: '/Users/dev/shop/.worktrees/checkout'
              })
            }
            if (isMainCwd) {
              return fail('linear_no_linked_issue', 'linear_no_linked_issue: The current worktree is not linked to Linear.')
            }
            return fail('linear_no_linked_issue', 'linear_no_linked_issue: No Linear issue linked to this context.')
          }
          case 'linear.issueContext': {
            const parsed = AgentIssueContext.parse(msg.params)
            const ref = parsed.current && !parsed.input ? 'ENG-142' : (parsed.input ?? '')
            const is142 = ref === 'ENG-142' || ref === 'lin-142' || ref.includes('/ENG-142')
            const is150 = ref === 'ENG-150' || ref === 'lin-150' || ref.includes('/ENG-150')
            if (!is142 && !is150) {
              return fail('linear_issue_not_found', `Linear issue ${ref} was not found.`)
            }
            const base = is142
              ? {
                  id: 'lin-142',
                  identifier: 'ENG-142',
                  title: linearIssueTitle,
                  url: 'https://linear.app/acme/issue/ENG-142',
                  description: 'Verify tax rounding on discounted carts and tighten error states.',
                  state: { id: linearIssueState.id, name: linearIssueState.name, type: linearIssueState.type, color: linearIssueState.color },
                  team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                  project: { id: 'proj-1', name: 'Q4 Checkout' },
                  assignee: linearIssueAssignee ? { id: linearIssueAssignee.id, displayName: linearIssueAssignee.displayName, avatarUrl: null } : null,
                  labels: linearIssueLabels.map((name, idx) => ({ id: linearIssueLabelIds[idx] ?? `lbl-${idx}`, name })),
                  priority: linearIssuePriority,
                  priorityLabel: linearIssuePriority === 1 ? 'urgent' : linearIssuePriority === 2 ? 'high' : linearIssuePriority === 3 ? 'medium' : linearIssuePriority === 4 ? 'low' : 'none',
                  estimate: linearIssueEstimate,
                  dueDate: null,
                  branchName: 'feat/tax',
                  createdAt: new Date(STARTED - 86_400_000).toISOString(),
                  updatedAt: new Date(STARTED).toISOString()
                }
              : {
                  id: 'lin-150',
                  identifier: 'ENG-150',
                  title: 'Mobile Safari viewport keyboard overlap',
                  url: 'https://linear.app/acme/issue/ENG-150',
                  description: 'Keep the checkout submit bar visible when the mobile keyboard opens.',
                  state: { id: 'st-todo', name: 'Todo', type: 'unstarted', color: '#e2e2e2' },
                  team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                  project: { id: 'proj-1', name: 'Q4 Checkout' },
                  assignee: { id: 'u-2', displayName: 'Alice', avatarUrl: null },
                  labels: [{ id: 'l-3', name: 'mobile' }],
                  priority: 3,
                  priorityLabel: 'medium',
                  estimate: null,
                  dueDate: null,
                  branchName: 'fix/safari-keyboard',
                  createdAt: new Date(STARTED - 172_800_000).toISOString(),
                  updatedAt: new Date(STARTED - 60_000).toISOString()
                }
            const sections: Record<string, { returned: number; cap: number; capReached: boolean }> = {}
            const result: Record<string, unknown> = {
              issue: base,
              inlineMedia: [],
              meta: {
                requested: {
                  id: parsed.input,
                  current: parsed.current === true,
                  workspaceId: parsed.workspaceId,
                  include: parsed.include,
                  depth: parsed.depth
                },
                resolved: {
                  id: base.id,
                  identifier: base.identifier,
                  workspaceId: 'lw-1',
                  workspaceName: 'Acme',
                  ...(parsed.current ? { worktreeId: 'w1', worktreePath: '/Users/dev/shop/.worktrees/checkout' } : {})
                },
                partial: false,
                includeErrors: [],
                sections
              }
            }
            if (parsed.include.comments) {
              const comments = is142
                ? linearComments.map((c) => ({
                    id: c.id,
                    body: c.body,
                    bodyTruncated: false,
                    createdAt: c.createdAt,
                    updatedAt: c.createdAt,
                    parentId: null,
                    user: { id: 'u-comment', displayName: c.user?.displayName ?? 'Alice', avatarUrl: null }
                  }))
                : []
              result.comments = comments
              sections.comments = { returned: comments.length, cap: 500, capReached: false }
            }
            if (parsed.include.children) {
              const children = is142
                ? [
                    {
                      id: 'lin-143',
                      identifier: 'ENG-143',
                      title: 'Add tax unit tests',
                      state: { name: 'In Progress', type: 'started' }
                    }
                  ]
                : []
              result.children = children
              sections.children = { returned: children.length, cap: 200, capReached: false }
            }
            if (parsed.include.attachments) {
              const attachments = is142
                ? [
                    {
                      id: 'att-1',
                      title: 'Tax spec',
                      subtitle: 'Notion',
                      url: 'https://example.com/tax-spec',
                      source: 'notion',
                      metadataOnly: true
                    }
                  ]
                : []
              result.attachments = attachments
              sections.attachments = { returned: attachments.length, cap: 100, capReached: false }
            }
            if (parsed.include.relations) {
              const relations = is142
                ? [
                    {
                      id: 'rel-1',
                      type: 'blocks',
                      direction: 'outbound',
                      relationship: 'blocks',
                      relatedIssue: {
                        id: 'lin-150',
                        identifier: 'ENG-150',
                        title: 'Ship checkout v2',
                        url: 'https://linear.app/acme/issue/ENG-150',
                        state: { name: 'Todo', type: 'unstarted' }
                      }
                    }
                  ]
                : []
              result.relations = relations
              sections.relations = { returned: relations.length, cap: 100, capReached: false }
            }
            if (parsed.include.activity) {
              result.activity = []
              sections.activity = { returned: 0, cap: 250, capReached: false }
            }
            log(`linear issueContext ${base.identifier}`)
            return reply(result)
          }
          case 'linear.agentSearchIssues': {
            const parsed = AgentSearchIssues.parse(msg.params)
            const needle = parsed.query.trim().toLowerCase()
            const limit = Math.min(Math.max(1, Math.floor(parsed.limit ?? 20)), 50)
            const candidates = [
              {
                id: 'lin-142',
                identifier: 'ENG-142',
                title: linearIssueTitle,
                url: 'https://linear.app/acme/issue/ENG-142',
                state: { id: linearIssueState.id, name: linearIssueState.name, type: linearIssueState.type, color: linearIssueState.color },
                team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                project: { id: 'proj-1', name: 'Q4 Checkout' },
                assignee: linearIssueAssignee ? { id: linearIssueAssignee.id, displayName: linearIssueAssignee.displayName, avatarUrl: null } : null,
                priority: linearIssuePriority,
                priorityLabel: linearIssuePriority === 1 ? 'urgent' : linearIssuePriority === 2 ? 'high' : linearIssuePriority === 3 ? 'medium' : linearIssuePriority === 4 ? 'low' : 'none',
                estimate: linearIssueEstimate,
                dueDate: null,
                updatedAt: new Date(STARTED).toISOString(),
                workspace: { id: 'lw-1', name: 'Acme' }
              },
              {
                id: 'lin-150',
                identifier: 'ENG-150',
                title: 'Mobile Safari viewport keyboard overlap',
                url: 'https://linear.app/acme/issue/ENG-150',
                state: { id: 'st-todo', name: 'Todo', type: 'unstarted', color: '#e2e2e2' },
                team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                project: { id: 'proj-1', name: 'Q4 Checkout' },
                assignee: { id: 'u-2', displayName: 'Alice', avatarUrl: null },
                priority: 3,
                priorityLabel: 'medium',
                estimate: null,
                dueDate: null,
                updatedAt: new Date(STARTED - 60_000).toISOString(),
                workspace: { id: 'lw-1', name: 'Acme' }
              }
            ]
            const matched = candidates.filter((i) => `${i.identifier} ${i.title}`.toLowerCase().includes(needle))
            const issues = matched.slice(0, limit)
            const truncated = matched.length > limit
            log(`linear agentSearchIssues ${parsed.query} (${issues.length})`)
            return reply({
              issues,
              truncated,
              meta: {
                query: parsed.query,
                workspaceId: parsed.workspaceId ?? 'all',
                limit,
                returned: issues.length,
                total: matched.length,
                limitReached: truncated,
                partial: false,
                workspaceErrors: []
              }
            })
          }
          case 'accounts.antigravityList': {
            const parsed = AntigravityAccountListParams.parse(msg.params)
            log(`accounts antigravityList runtime=${parsed.runtime}`)
            return reply({
              accounts: [
                {
                  id: 'ag-1',
                  email: 'alex@example.com',
                  displayName: 'Alex Personal',
                  subject: 'sub-ag-1',
                  authMethod: 'google-personal',
                  createdAt: STARTED - 604_800_000,
                  updatedAt: STARTED - 60_000
                }
              ],
              activeAccountId: 'ag-1',
              currentAccount: {
                email: 'alex@example.com',
                subject: 'sub-ag-1',
                authMethod: 'google-personal',
                identityKnown: true
              },
              selectedAccountId: 'ag-1',
              restoresSelectionAtLaunch: true,
              chatUsesAgy: true,
              chatAgyVersion: '1.2.3',
              agyInstalled: true,
              chatGoogleSignInInUse: 'agy',
              ...(parsed.runtime === 'wsl' ? { resolvedWslDistro: parsed.wslDistro ?? 'Ubuntu' } : {})
            })
          }
          case 'orcaAccount.status': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('orcaAccount.status expects no params')
            }
            log('orcaAccount status')
            return reply(buildOrcaAccountStatus())
          }
          case 'files.stat': {
            const { worktree, relativePath } = FileTreePath.parse(msg.params)
            if (worktree !== 'id:w1') return fail('selector_not_found', `Worktree not found: ${worktree}`)
            const key = relativePath.replace(/^\/+|\/+$/g, '')
            if (key in fakeDirs) {
              log(`files stat dir ${key || '.'}`)
              return reply({ size: 0, isDirectory: true, mtime: STARTED, mode: 0o40755, ctime: STARTED })
            }
            const file = fakeFiles[key]
            if (!file) return fail('file_not_found', `File not found: ${key}`)
            log(`files stat file ${key}`)
            return reply({
              size: Buffer.byteLength(file.content, 'utf8'),
              isDirectory: false,
              mtime: STARTED,
              mode: 0o100644,
              ctime: STARTED
            })
          }
          case 'settings.getAgentLaunch': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('settings.getAgentLaunch expects no params')
            }
            log('settings getAgentLaunch')
            return reply({
              settings: {
                defaultTuiAgent: 'claude',
                newWorkspaceSetupOnly: false,
                disabledTuiAgents: [],
                agentCmdOverrides: {},
                agentDefaultArgs: { claude: '--verbose' },
                environmentNames: { claude: ['ANTHROPIC_MODEL'] },
                permissionMode: 'manual'
              }
            })
          }
          case 'settings.getTerminalQuickCommands': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('settings.getTerminalQuickCommands expects no params')
            }
            log('settings getTerminalQuickCommands')
            return reply({
              terminalQuickCommands: fakeTerminalQuickCommands.map((c) => structuredClone(c))
            })
          }
          case 'ui.getJiraQuickFilters': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('ui.getJiraQuickFilters expects no params')
            }
            log('ui getJiraQuickFilters')
            return reply({ statuses: [...jiraQuickFilterStatuses] })
          }
          case 'ui.getJiraSavedFilters': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('ui.getJiraSavedFilters expects no params')
            }
            log('ui getJiraSavedFilters')
            return reply({
              filters: jiraSavedFilterState.filters.map((f) => ({ ...f })),
              activeFilterId: jiraSavedFilterState.activeFilterId
            })
          }
          case 'session.tabs.listAll': {
            if (
              msg.params !== undefined &&
              msg.params !== null &&
              (typeof msg.params !== 'object' || Array.isArray(msg.params) || Object.keys(msg.params).length > 0)
            ) {
              throw new Error('session.tabs.listAll expects no params')
            }
            log('session.tabs.listAll')
            return reply({
              snapshots: [buildSessionTabsSnapshot()],
              authoritative: true
            })
          }
          case 'session.tabs.activate': {
            const parsed = BotLinkActivateTab.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            const known = parsed.tabId === 'tab-md-1' || parsed.tabId === 'tab-term-1' || extraSessionTabs.has(parsed.tabId)
            if (!known) {
              return fail('tab_not_found', `Tab not found: ${parsed.tabId}`)
            }
            activeSessionTabId = parsed.tabId
            activeSessionLeafId = parsed.leafId ?? null
            sessionTabSnapshotVersion += 1
            log(`session.tabs.activate ${parsed.worktree} ${parsed.tabId}${activeSessionLeafId ? `/${activeSessionLeafId}` : ''}`)
            return reply(buildSessionTabsSnapshot(activeSessionLeafId))
          }
          case 'session.tabs.openFile': {
            const parsed = OpenFileTab.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            const key = parsed.relativePath.replace(/^\/+|\/+$/g, '')
            const tabId = `tab-file-${key.replace(/[^a-zA-Z0-9_-]/g, '-')}`
            extraSessionTabs.set(tabId, {
              type: key.endsWith('.md') ? 'markdown' : 'file',
              id: tabId,
              title: key.split('/').pop() ?? key,
              filePath: `/dev/shop/${key}`,
              relativePath: key,
              isDirty: false
            })
            if (!sessionTabOrder.includes(tabId)) sessionTabOrder = [...sessionTabOrder, tabId]
            if (parsed.activate !== false) activeSessionTabId = tabId
            sessionTabSnapshotVersion += 1
            log(`session.tabs.openFile ${parsed.worktree} ${key}`)
            return reply(buildSessionTabsSnapshot())
          }
          case 'session.tabs.move': {
            const parsed = MoveTab.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            if (!tabExists(parsed.tabId)) {
              return fail('tab_not_found', `Tab not found: ${parsed.tabId}`)
            }
            if (parsed.targetGroupId !== 'grp-main') {
              return fail('target_group_not_found', 'target_group_not_found')
            }
            if (parsed.kind === 'reorder') {
              const currentOrder = buildSessionTabsSnapshot().tabGroups[0].tabOrder as string[]
              const uniqueRequested = new Set(parsed.tabOrder)
              const exactMatch =
                parsed.tabOrder.length === currentOrder.length &&
                uniqueRequested.size === currentOrder.length &&
                parsed.tabOrder.every((id: string) => currentOrder.includes(id))
              if (!exactMatch) {
                return fail('invalid_tab_order', 'invalid_tab_order')
              }
              sessionTabOrder = [...parsed.tabOrder]
            }
            sessionTabSnapshotVersion += 1
            notifySessionTabSubs()
            log(`session.tabs.move ${parsed.kind} ${parsed.tabId}`)
            return reply({ moved: true })
          }
          case 'session.tabs.reopenClosed': {
            const parsed = WorktreeTabSelector.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            if (closedSessionTabIds.length === 0) {
              log(`session.tabs.reopenClosed ${parsed.worktree} -> empty`)
              return reply({ reopened: false })
            }
            const tabId = closedSessionTabIds.pop()!
            log(`session.tabs.reopenClosed ${parsed.worktree} -> ${tabId}`)
            return reply({ reopened: true, tabId })
          }
          case 'connector.slackMirror.set': {
            const { sessionId: sid, on } = ConnectorSlackMirrorSet.parse(msg.params)
            if (sid !== 'quiet-chat' || slackMirrorBlocked !== null) {
              log(`connector slackMirror.set rejected ${sid}=${on} blocked=${slackMirrorBlocked}`)
              return reply({ ok: false })
            }
            slackMirrorOn = on
            log(`connector slackMirror.set ${sid}=${on}`)
            return reply({ ok: true })
          }
          case 'connector.slackMirror.post': {
            const { sessionId: sid, itemId, action } = ConnectorSlackMirrorPost.parse(msg.params)
            const existing = slackMirrorPosts[itemId]
            if (
              sid !== 'quiet-chat' ||
              !itemId.startsWith('orca:') ||
              existing?.state !== 'failed' ||
              (action === 'retry' && slackMirrorBlocked !== null)
            ) {
              log(`connector slackMirror.post rejected ${sid}/${itemId}=${action}`)
              return reply({ ok: false })
            }
            if (action === 'retry') {
              slackMirrorPosts[itemId] = { state: 'posted', at: Date.now() }
            } else if (action === 'dismiss') {
              delete slackMirrorPosts[itemId]
            } else {
              log(`connector slackMirror.post rejected delete on failed ${sid}/${itemId}`)
              return reply({ ok: false })
            }
            slackMirrorPostActions.set(`${sid}:${itemId}`, action)
            log(`connector slackMirror.post ${sid}/${itemId}=${action}`)
            return reply({ ok: true })
          }
          case 'linkPreview.image': {
            const { url } = LinkPreviewGetParams.parse(msg.params)
            let parsedUrl: URL
            try {
              parsedUrl = new URL(url)
            } catch {
              return reply({ dataUri: null })
            }
            if (parsedUrl.protocol !== 'https:') {
              log(`linkPreview image rejected non-https ${url}`)
              return reply({ dataUri: null })
            }
            log(`linkPreview image ${url}`)
            return reply({ dataUri: BRIGHT_CYAN_PNG_DATA_URL })
          }
          case 'linear.mcpListIssues': {
            const parsed = LinearMcpListIssues.parse(msg.params ?? {})
            const orderBy = parsed.orderBy ?? 'updatedAt'
            if (parsed.workspaceId === 'all' && parsed.cursor !== undefined) {
              return fail('linear_invalid_workspace', 'Cannot use cursor when workspaceId is "all"')
            }
            let offset = 0
            if (parsed.cursor !== undefined) {
              if (!/^\d+$/.test(parsed.cursor)) {
                return fail('invalid_argument', `Invalid cursor: ${parsed.cursor}`)
              }
              offset = Number(parsed.cursor)
            }
            const candidates = [
              ...linearExtraIssues.map((i: any) => {
                const ws = linearWorkspaces.find((w) => w.id === i.workspaceId) ?? linearWorkspaces[0]
                return {
                  ...i,
                  labels: [{ id: 'lbl-tax', name: 'tax', color: '#38bdf8' }],
                  createdAt: i.createdAt ?? i.updatedAt,
                  workspace: { id: ws.id, name: ws.organizationName }
                }
              }),
              {
                ...linearIssue142(),
                labels: [{ id: 'lbl-tax', name: 'tax', color: '#38bdf8' }],
                createdAt: new Date(STARTED - 86_400_000).toISOString(),
                workspace: { id: 'lw-1', name: 'Acme' }
              },
              {
                id: 'lin-150',
                workspaceId: 'lw-1',
                identifier: 'ENG-150',
                title: 'Mobile Safari viewport keyboard overlap',
                description: 'Keep the checkout submit bar visible when the mobile keyboard opens.',
                url: 'https://linear.app/acme/issue/ENG-150',
                state: { name: 'Todo', type: 'unstarted', color: '#e2e2e2' },
                team: { id: 't-eng', name: 'Engineering', key: 'ENG' },
                labels: [{ id: 'lbl-tax', name: 'tax', color: '#38bdf8' }],
                labelIds: ['l-3'],
                assignee: { id: 'u-2', displayName: 'Alice' },
                priority: 3,
                createdAt: new Date(STARTED - 172_800_000).toISOString(),
                updatedAt: new Date(STARTED - 60_000).toISOString(),
                workspace: { id: 'lw-1', name: 'Acme' }
              },
              {
                id: 'lin-201',
                workspaceId: 'lw-2',
                identifier: 'OPS-201',
                title: 'Rotate webhook signing secret',
                description: 'Quarterly signing secret rotation for Ops.',
                url: 'https://linear.app/ops/issue/OPS-201',
                state: { name: 'Todo', type: 'unstarted', color: '#e2e2e2' },
                team: { id: 't-ops', name: 'Operations', key: 'OPS' },
                labels: [{ id: 'lbl-tax', name: 'tax', color: '#38bdf8' }],
                labelIds: ['l-sec'],
                assignee: { id: 'u-1', displayName: 'Narun' },
                priority: 1,
                createdAt: new Date(STARTED - 3_600_000).toISOString(),
                updatedAt: new Date(STARTED - 120_000).toISOString(),
                workspace: { id: 'lw-2', name: 'Ops' }
              }
            ]
            const needle = parsed.query?.trim().toLowerCase() ?? ''
            const teamNeedle = parsed.team?.trim().toLowerCase() ?? ''
            const stateNeedle = parsed.state?.trim().toLowerCase() ?? ''
            const labelNeedle = parsed.label?.trim().toLowerCase() ?? ''
            const filtered = candidates
              .filter((issue) => {
                if (parsed.workspaceId && parsed.workspaceId !== 'all' && issue.workspaceId !== parsed.workspaceId) return false
                if (needle && !`${issue.identifier} ${issue.title} ${issue.description ?? ''}`.toLowerCase().includes(needle)) return false
                if (parsed.priority !== undefined && issue.priority !== parsed.priority) return false
                if (teamNeedle && ![issue.team?.id, issue.team?.key, issue.team?.name].some((v) => v?.toLowerCase() === teamNeedle)) return false
                if (stateNeedle && ![issue.state?.name, issue.state?.type].some((v) => v?.toLowerCase() === stateNeedle)) return false
                if (labelNeedle && !(issue.labels ?? []).some((l: any) => (typeof l === 'string' ? l : l?.name ?? '').toLowerCase() === labelNeedle)) return false
                return true
              })
              .sort((a, b) => Date.parse(b[orderBy]) - Date.parse(a[orderBy]))
            const limit = parsed.limit ?? null
            const issues = limit !== null ? filtered.slice(offset, offset + limit) : filtered.slice(offset)
            const hasMore = limit !== null ? offset + issues.length < filtered.length : false
            const nextCursor = hasMore && parsed.workspaceId !== 'all' ? String(offset + issues.length) : undefined
            log(`linear mcpListIssues (${issues.length}/${filtered.length}, orderBy=${orderBy})`)
            return reply({
              issues,
              truncated: hasMore,
              meta: {
                limit,
                returned: issues.length,
                hasMore,
                ...(nextCursor !== undefined ? { nextCursor } : {}),
                orderBy,
                ...(parsed.workspaceId ? { workspaceId: parsed.workspaceId } : {}),
                partial: false,
                workspaceErrors: []
              }
            })
          }
          case 'linear.selectWorkspace': {
            const { workspaceId } = LinearSelectWorkspace.parse(msg.params)
            const trimmed = workspaceId.trim()
            if (trimmed !== 'all' && !linearWorkspaces.some((w) => w.id === trimmed)) {
              return fail('linear_workspace_not_found', `Linear workspace not found: ${trimmed}`)
            }
            linearSelectedWorkspaceId = trimmed
            log(`linear selectWorkspace ${trimmed} (active=${linearActiveWorkspaceId})`)
            return reply(linearStatusSnapshot())
          }
          case 'linear.createProject': {
            const parsed = LinearCreateProject.parse(msg.params)
            const wsId = parsed.workspaceId && parsed.workspaceId !== 'all' ? parsed.workspaceId : linearActiveWorkspaceId
            const ws = linearWorkspaces.find((w) => w.id === wsId) ?? linearWorkspaces[0]
            const projectId = `proj-${linearExtraProjects.length + 2}`
            const name = parsed.name.trim()
            const teams = parsed.teamIds.map((tid: string) => {
              const found = linearTeams.find((t) => t.id === tid)
              return found ? { id: found.id, name: found.name, key: found.key } : { id: tid, name: tid, key: tid.toUpperCase() }
            })
            const slug = name.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || projectId
            const priority = parsed.priority ?? 0
            const priorityLabel = priority === 1 ? 'Urgent' : priority === 2 ? 'High' : priority === 3 ? 'Medium' : priority === 4 ? 'Low' : 'No priority'
            const project = {
              id: projectId,
              workspaceId: ws.id,
              workspaceName: ws.organizationName,
              name,
              url: `https://linear.app/${ws.organizationUrlKey}/project/${slug}`,
              ...(parsed.description?.trim() ? { description: parsed.description.trim() } : {}),
              ...(parsed.content?.trim() ? { content: parsed.content.trim() } : {}),
              status: { id: 'ps-planned', name: 'Planned', type: 'planned', color: '#bec2c8' },
              priority,
              priorityLabel,
              lead: parsed.leadId ? { id: parsed.leadId, displayName: 'Narun' } : null,
              teams,
              progress: 0,
              issueCount: 0,
              completedIssueCount: 0,
              updatedAt: new Date().toISOString(),
              milestones: [],
              resources: []
            }
            linearExtraProjects.push(project)
            log(`linear createProject ${projectId}: ${name}`)
            return reply({ ok: true, project })
          }
          case 'settings.get': {
            if (
              msg.params !== undefined &&
              msg.params !== null &&
              (typeof msg.params !== 'object' || Array.isArray(msg.params) || Object.keys(msg.params).length > 0)
            ) {
              throw new Error('settings.get expects no params')
            }
            log('settings get')
            return reply({
              settings: structuredClone(fakeGlobalSettings)
            })
          }
          case 'ui.setJiraQuickFilters': {
            const parsed = JiraQuickFilterStateParam.parse(msg.params)
            const next = normalizeJiraQuickFilterState(parsed)
            jiraQuickFilterStatuses = [...next.statuses]
            log(`ui setJiraQuickFilters (${jiraQuickFilterStatuses.join(', ')})`)
            return reply({ statuses: [...jiraQuickFilterStatuses] })
          }
          case 'ui.mutateJiraSavedFilters': {
            const parsed = JiraSavedFilterMutationParam.parse(msg.params)
            const next = normalizeJiraSavedFilterState(mutateJiraSavedFilterState(jiraSavedFilterState, parsed))
            jiraSavedFilterState = {
              filters: next.filters.map((f: any) => ({ ...f })),
              activeFilterId: next.activeFilterId
            }
            log(`ui mutateJiraSavedFilters kind=${parsed.kind} active=${jiraSavedFilterState.activeFilterId}`)
            return reply({
              filters: jiraSavedFilterState.filters.map((f) => ({ ...f })),
              activeFilterId: jiraSavedFilterState.activeFilterId
            })
          }
          case 'webhooks.sample': {
            const { hookId, operationId } = WebhookSample.parse(msg.params)
            const hook = fakeWebhooks.find((h) => h.hookId === hookId)
            if (!hook) return fail('webhook_not_found', `Webhook not found: ${hookId}`)
            const existing = fakeWebhookSampleCallByOp.get(`${hookId}:${operationId}`)
            if (existing) {
              log(`webhooks sample replay ${hookId} -> ${existing}`)
              return reply({ callId: existing })
            }
            fakeWebhookSampleSeq += 1
            const callId = `call_sample_${fakeWebhookSampleSeq}`
            const now = Date.now()
            fakeWebhookSampleCallByOp.set(`${hookId}:${operationId}`, callId)
            const list = (fakeWebhookCalls[hookId] ??= [])
            list.unshift({
              kind: 'call',
              callId,
              receivedAt: now,
              state: 'completed',
              sample: true,
              runId: `run-sample-${fakeWebhookSampleSeq}`,
              runNumber: 100 + fakeWebhookSampleSeq
            })
            hook.lastCall = { at: now, state: 'completed', signatureValid: true }
            log(`webhooks sample ${hookId} -> ${callId}`)
            return reply({ callId })
          }
          case 'github.prFileContents': {
            const parsed = PullRequestFileContents.parse(msg.params)
            if (parsed.repo !== 'r-shop') return fail('repo_not_found', `Repository not found: ${parsed.repo}`)
            const original = parsed.status === 'added'
              ? ''
              : 'export function calcTax(cents: number) {\n  return Math.floor(cents * 0.08)\n}\n'
            const modified = parsed.status === 'removed'
              ? ''
              : 'export function calcTax(cents: number) {\n  return Math.round(cents * 0.08)\n}\n'
            log(`github prFileContents ${parsed.repo}#${parsed.prNumber} ${parsed.path}`)
            return reply({
              original,
              modified,
              originalIsBinary: false,
              modifiedIsBinary: false
            })
          }
          case 'github.setPRFileViewed': {
            const parsed = PullRequestFileViewed.parse(msg.params)
            if (parsed.repo !== 'r-shop' || parsed.pullRequestId !== 'PR_kwDO42') {
              return reply(false)
            }
            pr42FileViewed = parsed.viewed
            log(`github setPRFileViewed ${parsed.pullRequestId} ${parsed.path}=${parsed.viewed}`)
            return reply(true)
          }
          case 'github.project.listAccessible': {
            const parsed = GithubProjectListAccessibleParams.parse(msg.params ?? {})
            log('github project.listAccessible')
            return reply({
              ok: true,
              projects: [
                {
                  id: 'PVT_kwDO1',
                  ...(parsed.host ? { host: parsed.host } : {}),
                  owner: 'dev',
                  ownerType: 'organization',
                  number: 1,
                  title: 'Shop Roadmap',
                  url: 'https://github.com/orgs/dev/projects/1',
                  source: 'org:dev'
                }
              ]
            })
          }
          case 'github.project.listViews': {
            const parsed = ProjectViews.parse(msg.params)
            log(`github project.listViews ${parsed.owner}#${parsed.projectNumber}`)
            return reply({
              ok: true,
              views: [
                {
                  id: 'PVTV_1',
                  number: 1,
                  name: 'All issues',
                  layout: 'TABLE_LAYOUT'
                }
              ]
            })
          }
          case 'github.project.viewTable': {
            const parsed = ProjectViewTable.parse(msg.params)
            log(`github project.viewTable ${parsed.owner}#${parsed.projectNumber}`)
            return reply({
              ok: true,
              data: {
                project: {
                  id: 'PVT_kwDO1',
                  ...(parsed.host ? { host: parsed.host } : {}),
                  owner: parsed.owner,
                  ownerType: parsed.ownerType,
                  number: parsed.projectNumber,
                  title: 'Shop Roadmap',
                  url: `https://github.com/${parsed.ownerType === 'organization' ? 'orgs/' : 'users/'}${parsed.owner}/projects/${parsed.projectNumber}`
                },
                selectedView: {
                  id: parsed.viewId ?? 'PVTV_1',
                  number: parsed.viewNumber ?? 1,
                  name: parsed.viewName ?? 'All issues',
                  layout: 'TABLE_LAYOUT',
                  filter: parsed.queryOverride ?? '',
                  fields: [
                    {
                      kind: 'single-select',
                      id: 'F_status',
                      name: 'Status',
                      dataType: 'SINGLE_SELECT',
                      options: PROJECT_STATUS_OPTIONS
                    }
                  ],
                  groupByFields: [],
                  sortByFields: []
                },
                rows: [
                  {
                    id: 'PVTI_1',
                    itemType: 'ISSUE',
                    content: {
                      number: 18,
                      title: 'Tax rounding off by 1 cent on discounts',
                      body: null,
                      url: 'https://github.com/dev/shop/issues/18',
                      state: 'OPEN',
                      stateReason: null,
                      isDraft: null,
                      repository: `${parsed.owner}/shop`,
                      assignees: [{ login: 'narun', name: 'Narun', avatarUrl: null }],
                      labels: [{ name: 'bug', color: 'd73a4a' }],
                      parentIssue: null,
                      issueType: null
                    },
                    fieldValuesByFieldId: { ...projectItem18FieldValues },
                    updatedAt: new Date(STARTED).toISOString(),
                    position: 0
                  }
                ],
                totalCount: 1,
                parentFieldDropped: false
              }
            })
          }
          case 'github.project.resolveRef': {
            const parsed = ProjectRef.parse(msg.params)
            const trimmed = parsed.input.trim()
            const urlMatch = trimmed.match(/^https?:\/\/(?:[^/]+)\/(orgs|users)\/([^/]+)\/projects\/(\d+)(?:\/views\/(\d+))?\/?$/i)
            const shortMatch = trimmed.match(/^([^/\s]+)\/(\d+)$/)
            if (urlMatch) {
              const ownerType = urlMatch[1].toLowerCase() === 'orgs' ? 'organization' : 'user'
              const owner = urlMatch[2]
              const number = Number(urlMatch[3])
              const viewNumber = urlMatch[4] !== undefined ? Number(urlMatch[4]) : undefined
              log(`github project.resolveRef url ${owner}#${number}`)
              return reply({
                ok: true,
                owner,
                ownerType,
                number,
                title: 'Shop Roadmap',
                ...(parsed.host ? { host: parsed.host } : {}),
                ...(viewNumber !== undefined ? { viewNumber } : {})
              })
            }
            if (shortMatch) {
              const owner = shortMatch[1]
              const number = Number(shortMatch[2])
              log(`github project.resolveRef short ${owner}#${number}`)
              return reply({
                ok: true,
                owner,
                ownerType: 'organization',
                number,
                title: 'Shop Roadmap',
                ...(parsed.host ? { host: parsed.host } : {})
              })
            }
            return reply({
              ok: false,
              error: { type: 'validation_error', message: `Could not parse project reference: ${trimmed}`, reason: 'input_unparseable' }
            })
          }
          case 'github.project.listLabelsBySlug': {
            const parsed = SlugRepo.parse(msg.params)
            if (parsed.owner !== 'dev' || parsed.repo !== 'shop') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Repository ${parsed.owner}/${parsed.repo} not found.`, reason: 'issue_not_found' }
              })
            }
            log(`github project.listLabelsBySlug ${parsed.owner}/${parsed.repo}`)
            return reply({
              ok: true,
              labels: Object.keys(fakeRepoLabelColors),
              labelColors: fakeRepoLabelColors
            })
          }
          case 'github.project.listAssignableUsersBySlug': {
            const parsed = SlugAssignableUsers.parse(msg.params)
            if (parsed.owner !== 'dev' || parsed.repo !== 'shop') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Repository ${parsed.owner}/${parsed.repo} not found.`, reason: 'issue_not_found' }
              })
            }
            const users = [...fakeAssignableUsers]
            for (const login of parsed.seedLogins ?? []) {
              if (!users.some((u) => u.login.toLowerCase() === login.toLowerCase())) {
                users.push({ login, name: null, avatarUrl: '' })
              }
            }
            log(`github project.listAssignableUsersBySlug ${parsed.owner}/${parsed.repo} (${users.length})`)
            return reply({ ok: true, users })
          }
          case 'github.project.updateItemField': {
            const parsed = ProjectItemField.parse(msg.params)
            if (parsed.projectId !== 'PVT_kwDO1' || parsed.itemId !== 'PVTI_1') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: 'Project item not found.', reason: 'item_not_found' }
              })
            }
            const val = parsed.value
            if (val?.kind === 'single-select' && typeof val.optionId === 'string') {
              const opt = parsed.fieldId === 'F_status'
                ? PROJECT_STATUS_OPTIONS.find((o) => o.id === val.optionId)
                : { id: val.optionId, name: val.optionId, color: 'GRAY', description: '' }
              if (!opt) {
                return reply({
                  ok: false,
                  error: { type: 'validation_error', message: `Unknown optionId: ${val.optionId}` }
                })
              }
              projectItem18FieldValues[parsed.fieldId] = {
                kind: 'single-select',
                fieldId: parsed.fieldId,
                optionId: opt.id,
                name: opt.name,
                color: opt.color
              }
            } else if (val?.kind === 'text' && typeof val.text === 'string') {
              projectItem18FieldValues[parsed.fieldId] = { kind: 'text', fieldId: parsed.fieldId, text: val.text }
            } else if (val?.kind === 'number' && typeof val.number === 'number') {
              projectItem18FieldValues[parsed.fieldId] = { kind: 'number', fieldId: parsed.fieldId, number: val.number }
            } else if (val?.kind === 'date' && typeof val.date === 'string') {
              projectItem18FieldValues[parsed.fieldId] = { kind: 'date', fieldId: parsed.fieldId, date: val.date }
            } else if (val?.kind === 'iteration' && typeof val.iterationId === 'string') {
              projectItem18FieldValues[parsed.fieldId] = {
                kind: 'iteration',
                fieldId: parsed.fieldId,
                iterationId: val.iterationId,
                title: val.iterationId,
                startDate: '2026-12-28',
                duration: 14
              }
            } else {
              return reply({
                ok: false,
                error: { type: 'validation_error', message: 'Invalid field mutation value.' }
              })
            }
            log(`github project.updateItemField ${parsed.itemId}.${parsed.fieldId}`)
            return reply({ ok: true })
          }
          case 'github.project.clearItemField': {
            const parsed = ClearProjectItemField.parse(msg.params)
            if (parsed.projectId !== 'PVT_kwDO1' || parsed.itemId !== 'PVTI_1') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: 'Project item not found.', reason: 'item_not_found' }
              })
            }
            delete projectItem18FieldValues[parsed.fieldId]
            log(`github project.clearItemField ${parsed.itemId}.${parsed.fieldId}`)
            return reply({ ok: true })
          }
          case 'github.project.updateIssueBySlug': {
            const parsed = SlugIssueUpdate.parse(msg.params)
            if (parsed.owner !== 'dev' || parsed.repo !== 'shop') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Repository ${parsed.owner}/${parsed.repo} not found.`, reason: 'issue_not_found' }
              })
            }
            const target: any = repoIssues.find((i) => i.number === parsed.number)
            if (!target) {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Issue #${parsed.number} not found.`, reason: 'issue_not_found' }
              })
            }
            const updates = parsed.updates
            if (updates.state) target.state = updates.state
            if (updates.title) target.title = updates.title
            if (updates.addLabels?.length) {
              const cur: string[] = target.labels ?? []
              target.labels = [...cur, ...updates.addLabels.filter((l: string) => !cur.some((c) => c.toLowerCase() === l.toLowerCase()))]
            }
            if (updates.removeLabels?.length) {
              const drop = new Set(updates.removeLabels.map((l: string) => l.toLowerCase()))
              target.labels = (target.labels ?? []).filter((l: string) => !drop.has(l.toLowerCase()))
            }
            if (updates.addAssignees?.length) {
              const cur: any[] = target.assignees ?? []
              for (const login of updates.addAssignees) {
                if (!cur.some((a) => (typeof a === 'string' ? a : a.login).toLowerCase() === login.toLowerCase())) {
                  const known = fakeAssignableUsers.find((u) => u.login.toLowerCase() === login.toLowerCase())
                  cur.push(known ?? { login, name: null, avatarUrl: '' })
                }
              }
              target.assignees = cur
            }
            if (updates.removeAssignees?.length) {
              const drop = new Set(updates.removeAssignees.map((a: string) => a.toLowerCase()))
              target.assignees = (target.assignees ?? []).filter((a: any) => !drop.has((typeof a === 'string' ? a : a.login).toLowerCase()))
            }
            log(`github project.updateIssueBySlug ${parsed.owner}/${parsed.repo}#${parsed.number}`)
            return reply({ ok: true })
          }
          case 'github.project.addIssueCommentBySlug': {
            const parsed = SlugIssueComment.parse(msg.params)
            if (parsed.owner !== 'dev' || parsed.repo !== 'shop') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Repository ${parsed.owner}/${parsed.repo} not found.`, reason: 'issue_not_found' }
              })
            }
            const isPr42 = parsed.number === 42
            if (!isPr42 && !repoIssues.some((i) => i.number === parsed.number)) {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Issue #${parsed.number} not found.`, reason: 'issue_not_found' }
              })
            }
            if (isPr42) {
              const id = 700 + prComments.length + 1
              const comment = {
                id,
                author: 'you',
                authorAvatarUrl: '',
                body: parsed.body,
                bodyImageUrls: [],
                createdAt: new Date().toISOString(),
                url: `https://github.com/${parsed.owner}/${parsed.repo}/pull/42#issuecomment-${id}`,
                isBot: false
              }
              prComments = [...prComments, comment]
              log(`github project.addIssueCommentBySlug ${parsed.owner}/${parsed.repo}#42 (PR)`)
              return reply({ ok: true, comment })
            }
            const id = 800 + issueComments.length + 1
            const comment = {
              id,
              author: 'you',
              authorAvatarUrl: '',
              body: parsed.body,
              bodyImageUrls: [],
              createdAt: new Date().toISOString(),
              url: `https://github.com/${parsed.owner}/${parsed.repo}/issues/${parsed.number}#c${id}`,
              isBot: false
            }
            if (parsed.number === 18) issueComments = [...issueComments, comment]
            log(`github project.addIssueCommentBySlug ${parsed.owner}/${parsed.repo}#${parsed.number}`)
            return reply({ ok: true, comment })
          }
          case 'github.project.listIssueTypesBySlug': {
            const parsed = SlugRepo.parse(msg.params)
            if (parsed.owner !== 'dev' || parsed.repo !== 'shop') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Repository ${parsed.owner}/${parsed.repo} not found.`, reason: 'issue_not_found' }
              })
            }
            log(`github project.listIssueTypesBySlug ${parsed.owner}/${parsed.repo}`)
            return reply({ ok: true, types: fakeIssueTypes })
          }
          case 'github.project.updateIssueTypeBySlug': {
            const parsed = SlugIssueTypeUpdate.parse(msg.params)
            if (parsed.owner !== 'dev' || parsed.repo !== 'shop') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Repository ${parsed.owner}/${parsed.repo} not found.`, reason: 'issue_not_found' }
              })
            }
            const target: any = repoIssues.find((i) => i.number === parsed.number)
            if (!target) {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Issue #${parsed.number} not found.`, reason: 'issue_not_found' }
              })
            }
            if (parsed.issueTypeId !== null) {
              const matched = fakeIssueTypes.find((t) => t.id === parsed.issueTypeId)
              if (!matched) {
                return reply({
                  ok: false,
                  error: { type: 'validation_error', message: `Unknown issueTypeId: ${parsed.issueTypeId}` }
                })
              }
              target.issueType = matched
            } else {
              target.issueType = null
            }
            log(`github project.updateIssueTypeBySlug ${parsed.owner}/${parsed.repo}#${parsed.number}=${parsed.issueTypeId ?? 'null'}`)
            return reply({ ok: true })
          }
          case 'github.project.updateIssueCommentBySlug': {
            const parsed = SlugIssueCommentEdit.parse(msg.params)
            if (parsed.owner !== 'dev' || parsed.repo !== 'shop') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Repository ${parsed.owner}/${parsed.repo} not found.`, reason: 'issue_not_found' }
              })
            }
            const issueTarget = issueComments.find((c) => c.id === parsed.commentId)
            if (issueTarget) {
              issueTarget.body = parsed.body
              log(`github project.updateIssueCommentBySlug #${parsed.commentId}`)
              return reply({ ok: true, comment: { ...issueTarget }, body: issueTarget.body })
            }
            const prTarget = prComments.find((c) => c.id === parsed.commentId)
            if (prTarget) {
              prTarget.body = parsed.body
              log(`github project.updateIssueCommentBySlug PR #${parsed.commentId}`)
              return reply({ ok: true, comment: { ...prTarget }, body: prTarget.body })
            }
            return reply({
              ok: false,
              error: { type: 'not_found', message: `Comment ${parsed.commentId} not found.`, reason: 'comment_not_found' }
            })
          }
          case 'github.updatePR': {
            const parsed = UpdatePr.parse(msg.params)
            if (parsed.prNumber !== 42) {
              return reply({ ok: false, error: `PR #${parsed.prNumber} not found.` })
            }
            if (parsed.updates.title !== undefined) {
              const trimmed = parsed.updates.title.trim()
              if (!trimmed) return reply({ ok: false, error: 'Title required.' })
              prTitle = trimmed
            }
            if (parsed.updates.body !== undefined) prBody = parsed.updates.body
            log(`github updatePR #${parsed.prNumber}`)
            return reply({ ok: true })
          }
          case 'github.addPRReviewComment': {
            const parsed = PRReviewComment.parse(msg.params)
            if (parsed.prNumber !== 42) {
              return reply({ ok: false, error: `PR #${parsed.prNumber} not found.` })
            }
            const id = 700 + prComments.length + 1
            const comment = {
              id,
              author: 'you',
              authorAvatarUrl: '',
              body: parsed.body,
              bodyImageUrls: [],
              createdAt: new Date().toISOString(),
              url: `https://github.com/dev/shop/pull/${parsed.prNumber}#discussion_r${id}`,
              isBot: false,
              path: parsed.path,
              line: parsed.line,
              ...(parsed.startLine !== undefined ? { startLine: parsed.startLine } : {}),
              threadId: `PRRT_${id}`
            }
            prComments = [...prComments, comment]
            log(`github addPRReviewComment #${parsed.prNumber} ${parsed.path}:${parsed.line}`)
            return reply({ ok: true, comment })
          }
          case 'github.project.updatePullRequestBySlug': {
            const parsed = SlugPullRequestUpdate.parse(msg.params)
            if (parsed.owner !== 'dev' || parsed.repo !== 'shop') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Repository ${parsed.owner}/${parsed.repo} not found.`, reason: 'item_not_found' }
              })
            }
            if (parsed.number !== 42) {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `PR #${parsed.number} not found.`, reason: 'item_not_found' }
              })
            }
            if (parsed.updates.state) prState = parsed.updates.state
            if (parsed.updates.title !== undefined) prTitle = parsed.updates.title
            log(`github project.updatePullRequestBySlug ${parsed.owner}/${parsed.repo}#${parsed.number}`)
            return reply({ ok: true })
          }
          case 'github.project.workItemDetailsBySlug': {
            const parsed = ProjectWorkItemDetailsBySlug.parse(msg.params)
            if (parsed.owner !== 'dev' || parsed.repo !== 'shop') {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Repository ${parsed.owner}/${parsed.repo} not found.`, reason: 'issue_not_found' }
              })
            }
            if (parsed.type === 'pr') {
              const pr = fakeRepoPrs().find((p) => p.number === parsed.number)
              if (!pr) {
                return reply({
                  ok: false,
                  error: { type: 'not_found', message: `PR #${parsed.number} not found.`, reason: 'item_not_found' }
                })
              }
              return reply({
                ok: true,
                details: {
                  item: { ...pr, ...(parsed.number === 42 ? { isCrossRepository: false } : {}) },
                  body: `Details for PR #${parsed.number}.`,
                  comments: parsed.number === 42 ? prComments : [],
                  ...(parsed.number === 42
                    ? {
                        baseSha: 'base0001',
                        headSha: 'head0042',
                        pullRequestId: 'PR_kwDO42',
                        isCrossRepository: false,
                        files: [
                          {
                            path: 'src/tax.ts',
                            status: 'modified',
                            additions: 12,
                            deletions: 3,
                            isBinary: false,
                            viewed: pr42FileViewed,
                            viewerViewedState: pr42FileViewed ? 'VIEWED' : 'UNVIEWED'
                          }
                        ]
                      }
                    : { headSha: pr.headSha })
                }
              })
            }
            const issue = repoIssues.find((i) => i.number === parsed.number)
            if (!issue) {
              return reply({
                ok: false,
                error: { type: 'not_found', message: `Issue #${parsed.number} not found.`, reason: 'issue_not_found' }
              })
            }
            const assignees = (issue.assignees ?? []).map((a: any) => (typeof a === 'string' ? a : a.login))
            return reply({
              ok: true,
              details: {
                item: issue,
                body: parsed.number === 18
                  ? 'When a 15% promo code is applied, tax should round half-up to the nearest cent.'
                  : '',
                comments: parsed.number === 18 ? issueComments : [],
                assignees
              }
            })
          }
          case 'repo.gitAvailable': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('repo.gitAvailable expects no params')
            }
            log('repo gitAvailable')
            return reply({ available: true })
          }
          case 'repo.defaultCreateParent': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('repo.defaultCreateParent expects no params')
            }
            log('repo defaultCreateParent')
            return reply({ parentPath: '/Users/dev/orca/projects' })
          }
          case 'repo.baseRefDefault': {
            const { repo } = RepoSelector.parse(msg.params)
            const repoKey = repo.replace(/^id:/, '')
            const isShop = repoKey === 'r-shop' || repoKey === 'shop'
            log(`repo baseRefDefault ${repo}`)
            return reply({
              defaultBaseRef: isShop ? 'origin/main' : null,
              remoteCount: isShop ? 1 : 0
            })
          }
          case 'repo.searchRefs': {
            const parsed = RepoSearchRefs.parse(msg.params)
            const allRefs = [
              { refName: 'refs/heads/main', localBranchName: 'main' },
              { refName: 'refs/heads/feat/tax', localBranchName: 'feat/tax' },
              { refName: 'refs/remotes/origin/main', localBranchName: 'main' },
              { refName: 'refs/remotes/origin/feat/shipping-table', localBranchName: 'feat/shipping-table' }
            ]
            const pool = parsed.namespace === 'remote'
              ? allRefs.filter((r) => r.refName.startsWith('refs/remotes/'))
              : allRefs
            const q = parsed.query.trim().toLowerCase()
            const matched = pool.filter((r) => !q || r.refName.toLowerCase().includes(q) || r.localBranchName.toLowerCase().includes(q))
            const cap = parsed.limit !== undefined ? Math.max(0, Math.floor(parsed.limit)) : matched.length
            const sliced = matched.slice(0, cap)
            log(`repo searchRefs ${parsed.repo} "${parsed.query}" (${sliced.length}/${matched.length})`)
            return reply({
              ...(parsed.namespace ? { namespace: parsed.namespace } : {}),
              refs: sliced.map((r) => r.refName),
              refDetails: sliced,
              truncated: matched.length > cap
            })
          }
          case 'repo.sparsePresets': {
            const { repo } = RepoSelector.parse(msg.params)
            const repoKey = repo.replace(/^id:/, '')
            const presets = repoKey === 'r-shop' || repoKey === 'shop'
              ? [
                  {
                    id: 'sp-frontend',
                    repoId: 'r-shop',
                    name: 'Frontend only',
                    directories: ['src/web', 'packages/ui'],
                    createdAt: STARTED - DAY,
                    updatedAt: STARTED
                  }
                ]
              : []
            log(`repo sparsePresets ${repo} (${presets.length})`)
            return reply({ presets })
          }
          case 'worktree.resolvePrBase': {
            const parsed = WorktreeResolvePrBase.parse(msg.params)
            const baseBranch = parsed.headRefName ?? 'feat/tax'
            const compareBaseRef = `origin/${parsed.baseRefName ?? 'main'}`
            log(`worktree resolvePrBase ${parsed.repo}#${parsed.prNumber}`)
            return reply({
              baseBranch,
              compareBaseRef,
              headSha: 'head0042',
              ...(parsed.isCrossRepository ? {} : { branchNameOverride: baseBranch }),
              maintainerCanModify: true
            })
          }
          case 'worktree.resolveMrBase': {
            const parsed = WorktreeResolveMrBase.parse(msg.params)
            const baseBranch = parsed.sourceBranch ?? 'feat/gitlab-mr'
            const compareBaseRef = `origin/${parsed.targetBranch ?? 'main'}`
            log(`worktree resolveMrBase ${parsed.repo}!${parsed.mrIid}`)
            return reply({ baseBranch, compareBaseRef })
          }
          case 'worktree.prefetchCreateBase': {
            const parsed = WorktreePrefetchCreateBase.parse(msg.params)
            log(`worktree prefetchCreateBase ${parsed.repo} base=${parsed.baseBranch ?? ''}`)
            return reply(null)
          }
          case 'mcpServers.list': {
            McpServersList.parse(msg.params ?? {})
            log('mcpServers list')
            return reply({
              servers: fakeMcpServers,
              agentFiles: { ...fakeMcpAgentFiles }
            })
          }
          case 'mcpServers.details': {
            const { id } = McpServerTarget.parse(msg.params)
            const found = fakeMcpServers.find((s) => s.id === id)
            if (!found) {
              return fail('mcp_server_gone', `MCP server not found: ${id}`)
            }
            log(`mcpServers details ${id}`)
            if (found.transport === 'command') {
              return reply({
                id: found.id,
                version: 'a'.repeat(64),
                server: {
                  name: found.name,
                  command: 'npx',
                  args: ['@modelcontextprotocol/server-filesystem', '/Users/dev/shop'],
                  env: [{ key: 'FS_READONLY', configured: true }]
                }
              })
            }
            return reply({
              id: found.id,
              version: 'a'.repeat(64),
              server: {
                name: found.name,
                url: found.detail,
                transport: found.transport,
                headers: [{ key: 'Authorization', configured: true }]
              }
            })
          }
          case 'mcpServers.problems': {
            const parsed = McpServerProblems.parse(msg.params ?? {})
            const only = parsed.ids ? new Set(parsed.ids) : null
            const problems: Record<string, any> = {}
            for (const s of fakeMcpServers) {
              if (only && !only.has(s.id)) continue
              if (parsed.scope === 'remote' && !s.remote) continue
              if (s.id === 'mcp-github-1') {
                problems[s.id] = { kind: 'sign-in', reason: 'lost-login', detail: 'Token expired' }
              }
            }
            log(`mcpServers problems (${Object.keys(problems).length}, scope=${parsed.scope ?? 'all'})`)
            return reply({ problems })
          }
          case 'mcpServers.cancelProblems': {
            const parsed = McpServerProblemsCancel.parse(msg.params ?? {})
            if (parsed.requestId) cancelledMcpProblemRequestIds.add(parsed.requestId)
            log(`mcpServers cancelProblems ${parsed.requestId ?? 'default'}`)
            return reply({ cancelled: true })
          }
          case 'mcpServers.setAgentEnabled': {
            const { id, agent, enabled } = McpServerSetAgentEnabled.parse(msg.params)
            const server = fakeMcpServers.find((s) => s.id === id)
            if (!server) {
              return fail('mcp_server_gone', `MCP server not found: ${id}`)
            }
            const nextOff = new Set<string>(server.agentsOff ?? [])
            if (enabled) nextOff.delete(agent)
            else nextOff.add(agent)
            server.agentsOff = [...nextOff]
            log(`mcpServers setAgentEnabled ${id}/${agent}=${enabled}`)
            return reply({ server })
          }
          case 'mcpServers.setSharedProcess': {
            const { id, enabled } = McpServerSetSharedProcess.parse(msg.params)
            const server = fakeMcpServers.find((s) => s.id === id)
            if (!server) {
              return fail('mcp_server_gone', `MCP server not found: ${id}`)
            }
            if (server.transport !== 'command') {
              return fail('mcp_server_not_command', 'Only a server Orca starts with a command can share one process.')
            }
            server.sharedProcess = enabled
            log(`mcpServers setSharedProcess ${id}=${enabled}`)
            return reply({ server })
          }
          case 'mcpServers.setWorkspaces': {
            const { id, workspaces, base } = McpServerSetWorkspaces.parse(msg.params)
            const server = fakeMcpServers.find((s) => s.id === id)
            if (!server) {
              return fail('mcp_server_gone', `MCP server not found: ${id}`)
            }
            server.workspaces = base ? mergeMcpWorkspaces(server.workspaces, base, workspaces) : workspaces
            log(`mcpServers setWorkspaces ${id}${base ? ' (3-way)' : ''}`)
            return reply({ server })
          }
          case 'mcpServers.discover': {
            McpServerDiscover.parse(msg.params ?? {})
            log('mcpServers discover')
            return reply({
              servers: [
                {
                  key: 'disc-linear-1',
                  name: 'linear',
                  detail: 'https://mcp.linear.app/mcp',
                  transport: 'http',
                  agents: ['claude'],
                  removesFrom: ['claude'],
                  files: ['/Users/dev/.claude.json'],
                  projectNames: [],
                  movable: true
                }
              ]
            })
          }
          case 'mcpServers.sessions.stale': {
            McpServerSessions.parse(msg.params ?? {})
            log('mcpServers sessions.stale')
            return reply({ count: fakeMcpStaleCount, restartable: fakeMcpStaleRestartable, busy: 0 })
          }
          case 'mcpServers.sessions.restart': {
            McpServerSessions.parse(msg.params ?? {})
            const restarted = fakeMcpStaleRestartable
            fakeMcpStaleCount = Math.max(0, fakeMcpStaleCount - restarted)
            fakeMcpStaleRestartable = 0
            log(`mcpServers sessions.restart restarted=${restarted}`)
            return reply({ restarted, skipped: 0 })
          }
          case 'mcpServers.agentFiles.allow': {
            const { agent, allowed } = McpServerAgentFilesAllow.parse(msg.params)
            fakeMcpAgentFiles[agent] = allowed
            log(`mcpServers agentFiles.allow ${agent}=${allowed}`)
            return reply({ agentFiles: { ...fakeMcpAgentFiles } })
          }
          case 'terminal.list': {
            const parsed = TerminalListParams.parse(msg.params ?? {})
            const includePreview = parsed.includePreview !== false
            const allTerminals = [
              {
                handle: 'term_1',
                ptyId: 'pty_1',
                incarnationId: 'inc_1',
                worktreeId: 'w1',
                worktreePath: '/Users/dev/shop/.worktrees/checkout',
                branch: 'feat/tax',
                tabId: 'tab-term-1',
                leafId: 'leaf-term-1',
                title: terminalTitles.get('term_1') ?? 'Terminal 1',
                connected: true,
                writable: true,
                lastOutputAt: STARTED,
                ...(includePreview ? { preview: 'Watching for file changes.' } : {}),
                agentIdentity: 'claude',
                executionHostId: 'local',
                verdict: 'alive',
                ...(parsed.includeAttention ? { attention: { shownRemotely: false, recentInput: false } } : {})
              }
            ]
            const wtFilter = parsed.worktree?.replace(/^id:/, '')
            const filtered = allTerminals.filter((t) => {
              if (wtFilter && t.worktreeId !== wtFilter && t.worktreePath !== wtFilter) return false
              if (parsed.handles && !parsed.handles.includes(t.handle)) return false
              return true
            })
            const cap = parsed.limit !== undefined ? Math.max(0, Math.floor(parsed.limit)) : filtered.length
            const sliced = filtered.slice(0, cap)
            log(`terminal list (${sliced.length}/${filtered.length})`)
            return reply({
              terminals: sliced,
              totalCount: filtered.length,
              truncated: sliced.length < filtered.length,
              hostScope: { hostIds: ['local'], omittedHostIds: [] }
            })
          }
          case 'terminal.isRunningAgent': {
            const { terminal } = TerminalHandle.parse(msg.params)
            const isRunningAgent = terminal === 'term_1'
            log(`terminal isRunningAgent ${terminal}=${isRunningAgent}`)
            return reply({ isRunningAgent })
          }
          case 'terminal.rename': {
            const { terminal, title } = TerminalRename.parse(msg.params)
            if (terminal !== 'term_1') {
              return fail('terminal_not_found', `Terminal not found: ${terminal}`)
            }
            const customTitle = title?.trim() || null
            terminalTitles.set(terminal, customTitle)
            sessionTabSnapshotVersion += 1
            log(`terminal rename ${terminal}=${customTitle ?? 'default'}`)
            return reply({ rename: { handle: terminal, tabId: 'tab-term-1', title } })
          }
          case 'terminal.getAutoRestoreFit': {
            TerminalGetAutoRestoreFitParams.parse(msg.params ?? {})
            log(`terminal getAutoRestoreFit -> ${mobileAutoRestoreFitMs}`)
            return reply({ ms: mobileAutoRestoreFitMs })
          }
          case 'terminal.setAutoRestoreFit': {
            const { ms } = TerminalSetAutoRestoreFit.parse(msg.params)
            mobileAutoRestoreFitMs = ms == null || !Number.isFinite(ms)
              ? null
              : Math.min(Math.max(ms, MOBILE_AUTO_RESTORE_FIT_MIN_MS), MOBILE_AUTO_RESTORE_FIT_MAX_MS)
            log(`terminal setAutoRestoreFit -> ${mobileAutoRestoreFitMs}`)
            return reply({ ms: mobileAutoRestoreFitMs })
          }
          case 'browser.profileList': {
            if (msg.params !== undefined && msg.params !== null) {
              throw new Error('browser.profileList expects no params')
            }
            log('browser profileList')
            return reply({
              profiles: [
                {
                  id: 'default',
                  scope: 'isolated',
                  partition: 'persist:browser-default',
                  label: 'Default',
                  source: null
                },
                {
                  id: 'prof-work',
                  scope: 'isolated',
                  partition: 'persist:browser-work',
                  label: 'Work',
                  source: null
                }
              ],
              defaultProfileId: 'default',
              executorRuntimeId: 'fake-runtime'
            })
          }
          case 'speech.models.list': {
            SpeechSetupRead.parse(msg.params ?? {})
            log('speech models.list')
            return reply(buildSpeechModelsListPayload())
          }
          case 'markdown.saveTab': {
            const parsed = SaveMarkdownTab.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            if (parsed.tabId !== 'tab-md-1' || removedSessionTabIds.has('tab-md-1')) {
              return fail('tab_not_found', `Tab not found: ${parsed.tabId}`)
            }
            if (parsed.baseVersion !== markdownTabVersion) {
              return fail('conflict', 'conflict')
            }
            markdownTabContent = parsed.content
            markdownTabVersion = hashMarkdownContent(parsed.content)
            sessionTabSnapshotVersion += 1
            notifySessionTabSubs()
            log(`markdown.saveTab ${parsed.tabId} -> ${markdownTabVersion}`)
            return reply({ tabId: parsed.tabId, version: markdownTabVersion, isDirty: false, content: markdownTabContent })
          }
          case 'orchestration.workerChatTouch': {
            OrchestrationWorkerSubjectParams.parse(msg.params)
            return reply({ changed: 0 })
          }
          case 'orchestration.workerTerminalUserInput': {
            OrchestrationWorkerSubjectParams.parse(msg.params)
            return reply({ changed: 0 })
          }
          case 'nativeChat.readSession': {
            const parsed = NativeChatSession.parse(msg.params)
            const all = nativeChatMessagesFixture()
            const lifecycle = { state: 'completed', turnId: 'turn-1', timestamp: STARTED - 30_000 }
            if (parsed.beforeOffset === 0) {
              return reply({ messages: [], hasMore: false, beforeOffset: 0, lifecycle })
            }
            const end = parsed.beforeOffset !== undefined ? Math.min(all.length, parsed.beforeOffset) : all.length
            const limit = parsed.limit ?? all.length
            const start = Math.max(0, end - limit)
            return reply({
              messages: all.slice(start, end),
              hasMore: start > 0,
              beforeOffset: start,
              lifecycle
            })
          }
          case 'nativeChat.subscribe': {
            const parsed = NativeChatSession.parse(msg.params)
            const subKey = parsed.subscriptionId ?? `${parsed.agent}:${parsed.sessionId}`
            const send = (frame: unknown) =>
              ws.readyState === 1 && seal({ id: msg.id, ok: true, streaming: true, result: frame })
            nativeChatSubs.set(subKey, { ws, send })
            send({
              type: 'snapshot',
              messages: nativeChatMessagesFixture(),
              hasMore: false,
              beforeOffset: 0,
              lifecycle: { state: 'completed', turnId: 'turn-1', timestamp: STARTED - 30_000 }
            })
            send({
              type: 'appended',
              messages: [
                {
                  id: 'nc-msg-3',
                  role: 'assistant',
                  blocks: [{ type: 'text', text: 'Streaming update received.' }],
                  timestamp: STARTED,
                  source: 'transcript',
                  transcriptOffset: 2,
                  transcriptOrder: 2
                }
              ],
              lifecycle: { state: 'completed', turnId: 'turn-2', timestamp: STARTED }
            })
            return
          }
          case 'nativeChat.unsubscribe': {
            const parsed = NativeChatUnsubscribe.parse(msg.params ?? {})
            if (parsed.subscriptionId) {
              const sub = nativeChatSubs.get(parsed.subscriptionId)
              if (sub && sub.ws === ws) {
                sub.send({ type: 'end' })
                nativeChatSubs.delete(parsed.subscriptionId)
              }
            }
            return reply({ unsubscribed: true })
          }
          case 'settings.update': {
            if (msg.params !== undefined && msg.params !== null && typeof msg.params === 'object' && !Array.isArray(msg.params)) {
              for (const key of Object.keys(msg.params as Record<string, unknown>)) {
                if (DESKTOP_ONLY_SETTING_KEYS.has(key)) {
                  return fail('invalid_argument', 'Change this setting from the Orca desktop app.')
                }
              }
            }
            const parsed = SettingsUpdate.parse(msg.params ?? {})
            const { hostNotifications, ...rest } = parsed
            fakeGlobalSettings = {
              ...fakeGlobalSettings,
              ...rest,
              ...(hostNotifications
                ? { hostNotifications: { ...(fakeGlobalSettings.hostNotifications ?? {}), ...hostNotifications } }
                : {})
            }
            log(`settings.update (${Object.keys(parsed).join(',')})`)
            return reply({ settings: structuredClone(fakeGlobalSettings) })
          }
          case 'settings.updateTerminalQuickCommands': {
            const parsed = TerminalQuickCommandsUpdate.parse(msg.params)
            if (parsed.mutation.type === 'upsert') {
              const cmd = parsed.mutation.command
              const idx = fakeTerminalQuickCommands.findIndex((c) => c.id === cmd.id)
              if (idx >= 0) fakeTerminalQuickCommands[idx] = cmd
              else fakeTerminalQuickCommands.push(cmd)
            } else {
              fakeTerminalQuickCommands = fakeTerminalQuickCommands.filter((c) => c.id !== parsed.mutation.id)
            }
            log(`settings.updateTerminalQuickCommands ${parsed.mutation.type}`)
            return reply({ terminalQuickCommands: fakeTerminalQuickCommands.map((c) => structuredClone(c)) })
          }
          case 'settings.mutateNativeChatSessionOptions': {
            NativeChatSessionOptionsMutation.parse(msg.params)
            return reply({ ok: true })
          }
          case 'ui.set': {
            const parsed = UiUpdate.parse(msg.params ?? {})
            const { notificationsMutedByWorktree, ...rest } = parsed
            fakeUiState = { ...fakeUiState, ...rest }
            if (notificationsMutedByWorktree) {
              for (const [id, muted] of Object.entries(notificationsMutedByWorktree)) {
                if (muted) mutedWorktrees.add(id)
                else mutedWorktrees.delete(id)
              }
            }
            log(`ui.set (${Object.keys(parsed).join(',')})`)
            return reply(uiPayload())
          }
          case 'ui.recordFeatureInteraction': {
            const id = FeatureInteractionIdParam.parse(msg.params)
            const prev = fakeFeatureInteractions[id]
            fakeFeatureInteractions[id] = prev
              ? { firstInteractedAt: prev.firstInteractedAt, interactionCount: prev.interactionCount + 1 }
              : { firstInteractedAt: Date.now(), interactionCount: 1 }
            log(`ui.recordFeatureInteraction ${id}`)
            return reply(uiPayload())
          }
          case 'ui.mutateOrcaHookTrust': {
            const parsed = UiMutateOrcaHookTrust.parse(msg.params)
            if (parsed.action === 'clear') {
              delete fakeTrustedOrcaHooks[parsed.repoId]
            } else if (parsed.action === 'alwaysTrust') {
              fakeTrustedOrcaHooks[parsed.repoId] = { alwaysTrust: true }
            } else {
              fakeTrustedOrcaHooks[parsed.repoId] = {
                ...(fakeTrustedOrcaHooks[parsed.repoId] ?? {}),
                [parsed.kind]: parsed.contentHash
              }
            }
            log(`ui.mutateOrcaHookTrust ${parsed.action} ${parsed.repoId}`)
            return reply(uiPayload())
          }
          case 'agentSession.hold': {
            HoldParams.parse(msg.params)
            return reply({ held: true })
          }
          case 'agentSession.release': {
            HoldParams.parse(msg.params)
            return reply({ released: true })
          }
          case 'agentSession.close': {
            OptionsParams.parse(msg.params)
            return reply({ ok: true })
          }
          case 'agentSession.create': {
            const parsed = CreateParams.parse(msg.params)
            if (parsed.envelope.expectedRuntimeFence !== null) {
              return fail('invalid_argument', 'agentSession.create requires expectedRuntimeFence: null')
            }
            const expected = 'location' in parsed
              ? fingerprint({
                  method: 'agentSession.attach',
                  sessionId: parsed.envelope.sessionId,
                  fields: {
                    location: parsed.location,
                    provider: parsed.provider,
                    agent: parsed.agent,
                    accountHome: parsed.accountHome,
                    runtimeKind: 'native',
                    providerHandle: parsed.providerHandle,
                    expectedRuntimeFence: parsed.envelope.expectedRuntimeFence
                  }
                })
              : structuredAgentSessionCreateFingerprint({
                  sessionId: parsed.envelope.sessionId,
                  worktree: parsed.worktree,
                  agent: parsed.agent,
                  forkFrom: parsed.forkFrom,
                  resumeFrom: parsed.resumeFrom,
                  tabId: parsed.tabId,
                  firstMessage: parsed.firstMessage,
                  optionsMode: parsed.optionsMode,
                  options: parsed.options
                })
            if (parsed.envelope.payloadFingerprint !== expected) {
              return fail('idempotency_conflict', `payloadFingerprint mismatch: expected ${expected}`)
            }
            return reply({
              ok: true,
              replayed: false,
              fence: 1,
              cursor: { epoch: 'ep-1', sequence: 1 },
              value: {
                sessionId: parsed.envelope.sessionId,
                fence: 1,
                page: { items: [], hasMore: false },
                unconfirmedClientMessageIds: [],
                tabId: 'tab-draft-1'
              }
            })
          }
          case 'agentSession.ensure': {
            const parsed = AttachParams.parse(msg.params)
            const expected = fingerprint({
              method: 'agentSession.attach',
              sessionId: parsed.envelope.sessionId,
              fields: {
                location: parsed.location,
                provider: parsed.provider,
                agent: parsed.agent,
                accountHome: parsed.accountHome,
                runtimeKind: 'native',
                providerHandle: parsed.providerHandle,
                expectedRuntimeFence: parsed.envelope.expectedRuntimeFence
              }
            })
            if (parsed.envelope.payloadFingerprint !== expected) {
              return fail('idempotency_conflict', `payloadFingerprint mismatch: expected ${expected}`)
            }
            return reply({
              ok: true,
              replayed: false,
              fence: 1,
              cursor: { epoch: 'ep-1', sequence: 1 },
              value: {
                sessionId: parsed.envelope.sessionId,
                fence: 1,
                page: { items: [], hasMore: false },
                unconfirmedClientMessageIds: []
              }
            })
          }
          case 'session.tabs.subscribe': {
            const parsed = SessionTabListRead.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            const send = (frame: unknown) =>
              ws.readyState === 1 && seal({ id: msg.id, ok: true, streaming: true, result: frame })
            sessionTabSubs.set(String(msg.id), { ws, worktree: 'w1', send })
            send({ type: 'snapshot', ...buildSessionTabsSnapshot() })
            return
          }
          case 'session.tabs.unsubscribe': {
            const parsed = SessionTabsUnsubscribe.parse(msg.params)
            if (parsed.subscriptionId) {
              const sub = sessionTabSubs.get(parsed.subscriptionId)
              if (sub && sub.ws === ws) {
                sub.send({ type: 'end' })
                sessionTabSubs.delete(parsed.subscriptionId)
              }
            } else {
              for (const [id, sub] of sessionTabSubs) {
                if (sub.ws === ws && (parsed.worktree === 'w1' || parsed.worktree === 'id:w1')) {
                  sub.send({ type: 'end' })
                  sessionTabSubs.delete(id)
                }
              }
            }
            return reply({ unsubscribed: true })
          }
          case 'session.tabs.subscribeAll': {
            SessionTabsSubscribeAllParams.parse(msg.params)
            const send = (frame: unknown) =>
              ws.readyState === 1 && seal({ id: msg.id, ok: true, streaming: true, result: frame })
            sessionTabAllSubs.set(String(msg.id), { ws, send })
            send({ type: 'snapshots', authoritative: true, snapshots: [buildSessionTabsSnapshot()] })
            return
          }
          case 'session.tabs.unsubscribeAll': {
            const parsed = SessionTabsUnsubscribeAllParams.parse(msg.params)
            if (parsed?.subscriptionId) {
              const sub = sessionTabAllSubs.get(parsed.subscriptionId)
              if (sub && sub.ws === ws) {
                sub.send({ type: 'end' })
                sessionTabAllSubs.delete(parsed.subscriptionId)
              }
            } else {
              for (const [id, sub] of sessionTabAllSubs) {
                if (sub.ws === ws) {
                  sub.send({ type: 'end' })
                  sessionTabAllSubs.delete(id)
                }
              }
            }
            return reply({ unsubscribed: true })
          }
          case 'session.tabs.terminalShellChoices': {
            const parsed = WorktreeTabSelector.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            return reply({ shells: ['powershell', 'git-bash'] })
          }
          case 'session.tabs.createTerminal': {
            const parsed = CreateTerminalTab.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            const seq = nextTerminalTabSeq++
            const tabId = `tab-term-${seq}`
            const handle = `term_${seq}`
            const tab = {
              type: 'terminal',
              id: tabId,
              title: `Terminal ${seq}`,
              parentTabId: tabId,
              leafId: `leaf-term-${seq}`,
              ptyId: handle,
              terminal: handle,
              isActive: parsed.activate !== false
            }
            extraSessionTabs.set(tabId, tab)
            if (parsed.afterTabId && sessionTabOrder.includes(parsed.afterTabId)) {
              const idx = sessionTabOrder.indexOf(parsed.afterTabId)
              sessionTabOrder = [
                ...sessionTabOrder.slice(0, idx + 1),
                tabId,
                ...sessionTabOrder.slice(idx + 1)
              ]
            } else {
              sessionTabOrder = [...sessionTabOrder, tabId]
            }
            if (parsed.activate !== false) activeSessionTabId = tabId
            sessionTabSnapshotVersion += 1
            notifySessionTabSubs()
            log(`session.tabs.createTerminal ${parsed.worktree} -> ${tabId}`)
            return reply({ tab: { ...tab }, publicationEpoch: 'epoch-1', snapshotVersion: sessionTabSnapshotVersion })
          }
          case 'session.tabs.close': {
            const parsed = CloseTab.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            if (!tabExists(parsed.tabId)) {
              return fail('tab_not_found', `Tab not found: ${parsed.tabId}`)
            }
            closeSessionTab(parsed.tabId)
            log(`session.tabs.close ${parsed.worktree} ${parsed.tabId}`)
            return reply({ closed: true, retirementConfirmed: true, snapshotRepublished: true })
          }
          case 'session.tabs.closeLifecycle': {
            const parsed = CloseLifecycleTab.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            if (parsed.publicationEpoch !== 'epoch-1') {
              return fail('stale_publication_epoch', 'stale_publication_epoch')
            }
            if (!tabExists(parsed.tabId)) {
              return fail('tab_not_found', `Tab not found: ${parsed.tabId}`)
            }
            const tab = buildSessionTabsSnapshot().tabs.find((t: any) => t.id === parsed.tabId)
            const expectedHandle = tab?.terminal ?? tab?.ptyId
            if (!expectedHandle || expectedHandle !== parsed.terminal) {
              return fail('terminal_mismatch', 'terminal_mismatch')
            }
            closeSessionTab(parsed.tabId)
            log(`session.tabs.closeLifecycle ${parsed.worktree} ${parsed.tabId} (${parsed.reason})`)
            return reply({ closed: true, retirementConfirmed: true, snapshotRepublished: true })
          }
          case 'session.readTerminalScrollback': {
            const parsed = SessionReadTerminalScrollbackParams.parse(msg.params)
            if (parsed.worktree !== 'id:w1' && parsed.worktree !== 'w1') {
              return fail('selector_not_found', `Worktree not found: ${parsed.worktree}`)
            }
            if (parsed.ref !== TERMINAL_SCROLLBACK_REF) {
              return fail('not_found', `Scrollback not found: ${parsed.ref}`)
            }
            return reply({ buffer: 'line 1\nline 2\nsaved scrollback output\n' })
          }
          case 'accounts.subscribe': {
            assertNoParams('accounts.subscribe', msg.params)
            const subscriptionId = `accounts-sub-${++accountsSubSeq}`
            const send = (frame: unknown) =>
              ws.readyState === 1 && seal({ id: msg.id, ok: true, streaming: true, result: frame })
            accountsSubs.set(subscriptionId, { ws, send })
            send({ type: 'ready', subscriptionId, snapshot: buildAccountsSnapshot() })
            return
          }
          case 'accounts.unsubscribe': {
            const parsed = AccountsUnsubscribeParams.parse(msg.params)
            const sub = accountsSubs.get(parsed.subscriptionId)
            if (sub && sub.ws === ws) {
              sub.send({ type: 'end' })
              accountsSubs.delete(parsed.subscriptionId)
            }
            return reply({ unsubscribed: true })
          }
          case 'orcaAccount.selectOrg': {
            const parsed = OrcaAccountSelectOrgParams.parse(msg.params)
            if (!ORCA_ACCOUNT_ORGS.some((o) => o.orgId === parsed.orgId)) {
              return fail('org_not_found', `Organization not found: ${parsed.orgId}`)
            }
            activeOrcaOrgId = parsed.orgId
            const status = buildOrcaAccountStatus()
            for (const sub of orcaAccountSubs.values()) {
              sub.send({ type: 'status', status })
            }
            log(`orcaAccount.selectOrg ${parsed.orgId}`)
            return reply(status)
          }
          case 'orcaAccount.subscribe': {
            assertNoParams('orcaAccount.subscribe', msg.params)
            const subscriptionId = `orca-account-sub-${++orcaAccountSubSeq}`
            const send = (frame: unknown) =>
              ws.readyState === 1 && seal({ id: msg.id, ok: true, streaming: true, result: frame })
            orcaAccountSubs.set(subscriptionId, { ws, send })
            send({ type: 'ready', subscriptionId, status: buildOrcaAccountStatus() })
            return
          }
          case 'orcaAccount.unsubscribe': {
            const parsed = OrcaAccountUnsubscribeParams.parse(msg.params)
            const sub = orcaAccountSubs.get(parsed.subscriptionId)
            if (sub && sub.ws === ws) {
              sub.send({ type: 'end' })
              orcaAccountSubs.delete(parsed.subscriptionId)
            }
            return reply({ unsubscribed: true })
          }
          case 'google.status': {
            GoogleStatusParams.parse(msg.params ?? {})
            return reply(buildGoogleStatus())
          }
          case 'google.default.set': {
            const parsed = GoogleDefaultSetParams.parse(msg.params)
            if (!GOOGLE_ACCOUNTS_FIXTURE.some((a) => a.email === parsed.account)) {
              return fail('account_not_found', `Google account not connected: ${parsed.account}`)
            }
            fakeGoogleDefaultAccount = parsed.account
            log(`google.default.set ${parsed.account}`)
            return reply({ defaultAccount: fakeGoogleDefaultAccount })
          }
          case 'google.bot.set': {
            const parsed = GoogleBotAccessSetParams.parse(msg.params)
            const bot = bots[''].find((b) => b.id === parsed.botId)
            if (!bot) {
              return fail('bot_not_found', `Bot not found: ${parsed.botId}`)
            }
            const current = fakeGoogleBotAccess[bot.id] ?? { google: false }
            let next: { google: boolean; accounts?: string[] }
            if (!parsed.on) {
              next = { google: false }
            } else if (parsed.accounts) {
              next = { google: true, accounts: [...new Set(parsed.accounts)] }
            } else if (parsed.allAccounts === true) {
              next = { google: true }
            } else {
              next = { google: true, ...(current.google && current.accounts ? { accounts: [...current.accounts] } : {}) }
            }
            fakeGoogleBotAccess[bot.id] = next
            log(`google.bot.set ${bot.id}=${next.google}`)
            return reply({
              bot: {
                id: bot.id,
                name: bot.name,
                google: next.google,
                ...(next.google && next.accounts ? { accounts: [...next.accounts] } : {})
              }
            })
          }
          case 'repo.hooks': {
            RepoHooksRead.parse(msg.params)
            return reply({
              hasHooksFile: true,
              hooks: { scripts: { setup: 'bun install', archive: 'echo done' } },
              setupRunPolicy: 'ask',
              source: 'orca.yaml',
              setupTrust: { contentHash: 'abc123' },
              archiveTrust: null
            })
          }
          case 'pairing.getDirectEndpoints': {
            PairingGetDirectEndpointsParamsSchema.parse(msg.params ?? {})
            return reply({ v: 1, endpoints: ['ws://127.0.0.1:41999'] })
          }
          case 'standin.resetRound99': {
            assertNoParams('standin.resetRound99', msg.params)
            markdownTabContent = INITIAL_MARKDOWN_CONTENT
            markdownTabVersion = INITIAL_MARKDOWN_VERSION
            activeSessionTabId = 'tab-md-1'
            activeSessionLeafId = null
            sessionTabSnapshotVersion = 1
            nextTerminalTabSeq = 2
            closedSessionTabIds = ['tab-closed-1']
            sessionTabOrder = ['tab-md-1', 'tab-term-1']
            extraSessionTabs.clear()
            removedSessionTabIds.clear()
            terminalTitles.clear()
            terminalTitles.set('term_1', 'Terminal 1')
            fakeGlobalSettings = initialGlobalSettings()
            fakeTerminalQuickCommands = initialTerminalQuickCommands()
            mutedWorktrees.clear()
            fakeUiState = initialUiState()
            fakeFeatureInteractions = {}
            fakeTrustedOrcaHooks = initialTrustedOrcaHooks()
            activeOrcaOrgId = 'org-acme'
            fakeGoogleDefaultAccount = 'alex@example.com'
            fakeGoogleBotAccess = initialGoogleBotAccess()
            issueComments = initialIssueComments()
            for (const sub of nativeChatSubs.values()) sub.send({ type: 'end' })
            for (const sub of sessionTabSubs.values()) sub.send({ type: 'end' })
            for (const sub of sessionTabAllSubs.values()) sub.send({ type: 'end' })
            for (const sub of accountsSubs.values()) sub.send({ type: 'end' })
            for (const sub of orcaAccountSubs.values()) sub.send({ type: 'end' })
            nativeChatSubs.clear()
            sessionTabSubs.clear()
            sessionTabAllSubs.clear()
            accountsSubs.clear()
            orcaAccountSubs.clear()
            sentAgainRunIds.clear()
            botOfferAnswersLog.length = 0
            stagedTargetSelectionBySession.clear()
            liveTextViewers.clear()
            clearSlowPush()
            return reply({})
          }
          // Round 100 handlers
          case 'bots.chats.unseen': {
            assertNoParams('bots.chats.unseen', msg.params)
            return reply({ unseen: { 'busy-bot': 2, 'watch-bot': 1 } })
          }
          case 'bots.github.state': {
            assertNoParams('bots.github.state', msg.params)
            return reply({
              ok: true,
              value: ConnectorGitHubState.parse({
                installUrl: 'https://github.com/apps/orca/installations/new',
                account: { userId: '1', login: 'narun' },
                accounts: [
                  {
                    userId: '1',
                    login: 'narun',
                    installations: ['100'],
                    defaultBotId: fakeGitHubDefaultBotId
                  }
                ],
                installations: [
                  {
                    installationId: '100',
                    accountLogin: 'acme',
                    repositories: [{ fullName: 'acme/shop' }]
                  }
                ],
                defaultBotId: fakeGitHubDefaultBotId,
                gh: 'signed-in'
              })
            })
          }
          case 'bots.github.users': {
            BotGitHubUsers.parse(msg.params)
            return reply({
              ok: true,
              value: ConnectorGitHubUsersResponse.parse({
                members: [
                  { id: '1', name: 'alice' },
                  { id: '2', name: 'bob' }
                ],
                complete: true
              })
            })
          }
          case 'bots.github.setDefaultBot': {
            const parsed = BotGitHubDefaultBot.parse(msg.params)
            fakeGitHubDefaultBotId = parsed.botId
            log(`bots.github.setDefaultBot ${parsed.botId ?? 'null'}`)
            return reply({ ok: true })
          }
          case 'bots.linear.state': {
            assertNoParams('bots.linear.state', msg.params)
            return reply({
              ok: true,
              value: ConnectorLinearState.parse({
                installUrl: 'https://linear.app/oauth/authorize',
                workspaces: [
                  {
                    workspaceId: 'ws-1',
                    name: 'Acme',
                    urlKey: 'acme',
                    installed: true,
                    userId: 'lin-1',
                    userName: 'Alice',
                    defaultBotId: fakeLinearWorkspaceDefaults['ws-1'] ?? null
                  }
                ]
              })
            })
          }
          case 'bots.linear.members': {
            BotLinearMembers.parse(msg.params)
            return reply({
              ok: true,
              value: ConnectorLinearMembersResponse.parse({
                members: [{ id: 'lin-1', name: 'Alice', handle: 'alice' }],
                complete: true
              })
            })
          }
          case 'bots.linear.setDefaultBot': {
            const parsed = BotLinearDefaultBot.parse(msg.params)
            if (parsed.workspaceId !== 'ws-1') {
              return reply({ ok: false, error: 'wrong_workspace' })
            }
            fakeLinearWorkspaceDefaults[parsed.workspaceId] = parsed.botId
            log(`bots.linear.setDefaultBot ${parsed.workspaceId}=${parsed.botId ?? 'null'}`)
            return reply({ ok: true })
          }
          case 'bots.slack.state': {
            BotSlackBot.parse(msg.params)
            const teamState = {
              state: 'installed' as const,
              teamId: 'T1',
              appId: 'A1',
              botUserId: 'U-BOT',
              installerUserId: 'U1',
              teamName: 'Acme Slack'
            }
            return reply({
              ok: true,
              value: ConnectorBotSlackStateResponse.parse({
                ...teamState,
                teams: [teamState]
              })
            })
          }
          case 'bots.slack.members': {
            BotSlackMembers.parse(msg.params)
            return reply({
              ok: true,
              value: ConnectorBotSlackMembersResponse.parse({
                members: [{ id: 'U1', name: 'Alice' }],
                complete: true
              })
            })
          }
          case 'bots.composio.status': {
            ComposioBot.parse(msg.params)
            return reply({ key: 'ok', limit: null, added: true })
          }
          case 'bots.composio.apps': {
            ComposioApps.parse(msg.params)
            return reply({
              apps: COMPOSIO_APPS_FIXTURE.map((a) => ({ ...a })),
              nextCursor: null
            })
          }
          case 'bots.composio.app': {
            const parsed = ComposioApp.parse(msg.params)
            const found = COMPOSIO_APPS_FIXTURE.find((a) => a.slug === parsed.app) ?? COMPOSIO_APPS_FIXTURE[0]
            return reply({ ...found })
          }
          case 'bots.composio.connections': {
            ComposioBot.parse(msg.params)
            return reply({
              connections: [
                {
                  id: 'conn-notion-1',
                  app: 'notion',
                  name: 'Notion',
                  status: 'active',
                  label: 'alex@acme.com'
                }
              ],
              pending: [
                {
                  app: 'slack',
                  url: 'https://secret-connect.example/oauth',
                  startedAt: STARTED
                }
              ]
            })
          }
          case 'bots.composio.eventsStatus': {
            const parsed = ComposioEventsStatus.parse(msg.params)
            return reply({
              target: 'ours',
              on: true,
              ingress: { hookId: parsed.hookId, signed: true }
            })
          }
          case 'bots.composio.checkLimit': {
            assertNoParams('bots.composio.checkLimit', msg.params)
            return reply({ limited: false })
          }
          case 'bots.googleSetup.read': {
            const parsed = GoogleSetupRead.parse(msg.params ?? {})
            const run = GoogleSetupRunSchema.parse({
              id: 'gsetup-r100',
              botId: parsed.botId ?? 'busy-bot',
              state: 'done',
              mode: 'guide-browser',
              steps: {
                account: { status: 'done', by: 'user', at: STARTED - 60_000 },
                project: { status: 'done', by: 'user', at: STARTED - 50_000 },
                apis: { status: 'done', by: 'user', at: STARTED - 40_000 },
                branding: { status: 'done', by: 'user', at: STARTED - 30_000 },
                links: { status: 'skipped', at: STARTED - 25_000 },
                publish: { status: 'done', by: 'user', at: STARTED - 20_000 },
                client: { status: 'done', by: 'user', at: STARTED - 10_000 },
                connect: { status: 'done', by: 'user', at: STARTED }
              },
              account: 'alex@example.com',
              kind: 'work',
              services: ['gmail', 'calendar'],
              projectId: 'orca-watch-demo',
              answers: {},
              startedAt: STARTED - 60_000,
              updatedAt: STARTED,
              revision: 8
            })
            return reply({ run, blocker: null, keyMissing: false })
          }
          case 'bots.share.view': {
            BotSharePartView.parse(msg.params)
            return reply({
              files: [{ path: 'SOUL.md', homePath: null, text: '# Shared bot', flags: [] }]
            })
          }
          case 'bots.share.review': {
            const parsed = BotShareReviewParams.parse(msg.params)
            return reply({
              review: {
                reviewId: 'rev-1',
                shareId: parsed.shareId,
                versionId: parsed.versionId ?? 'v1',
                publisher: 'alice',
                publishedAt: new Date(STARTED).toISOString(),
                bot: { name: 'Helper Bot' },
                files: [{ path: 'SOUL.md', text: '# Shared bot', flags: [] }],
                flags: [],
                leftOut: [],
                avatarDataUrl: null
              }
            })
          }
          case 'files.browseServerDir': {
            ServerDirectoryBrowse.parse(msg.params)
            return reply({
              resolvedPath: '/workspace',
              parentPath: '/',
              entries: [
                { name: 'shop', path: '/workspace/shop', isDirectory: true, isGitRepo: true },
                { name: 'notes', path: '/workspace/notes', isDirectory: true, isGitRepo: false }
              ]
            })
          }
          case 'files.resolveTerminalPath': {
            ResolveTerminalPath.parse(msg.params)
            return reply({
              worktree: 'w1',
              relativePath: 'src/app.ts',
              absolutePath: '/workspace/shop/src/app.ts',
              exists: true,
              isDirectory: false
            })
          }
          case 'files.statTerminalArtifact': {
            TerminalArtifactFile.parse(msg.params)
            return reply({
              size: 42,
              isDirectory: false,
              mtime: STARTED,
              ctime: STARTED
            })
          }
          case 'files.readTerminalArtifact': {
            TerminalArtifactFile.parse(msg.params)
            return reply({
              worktree: 'w1',
              relativePath: 'artifact.log',
              content: TERMINAL_ARTIFACT_CONTENT,
              truncated: false,
              byteLength: Buffer.byteLength(TERMINAL_ARTIFACT_CONTENT, 'utf8')
            })
          }
          case 'files.readTerminalArtifactPreview': {
            TerminalArtifactFile.parse(msg.params)
            return reply({
              content: TERMINAL_ARTIFACT_CONTENT,
              truncated: false,
              isBinary: false,
              byteLength: Buffer.byteLength(TERMINAL_ARTIFACT_CONTENT, 'utf8'),
              startLine: 1,
              totalLines: 2
            })
          }
          case 'files.readTerminalArtifactChunk': {
            const parsed = TerminalArtifactFileChunk.parse(msg.params)
            const buf = Buffer.from(TERMINAL_ARTIFACT_CONTENT, 'utf8')
            const start = Math.min(parsed.offset, buf.length)
            const slice = buf.subarray(start, Math.min(start + parsed.length, buf.length))
            return reply({
              contentBase64: slice.toString('base64'),
              offset: parsed.offset,
              bytesRead: slice.length,
              eof: start + slice.length >= buf.length
            })
          }
          case 'files.createDir': {
            const parsed = FileMutationOpen.parse(msg.params)
            const key = normalizeFsRelPath(parsed.relativePath)
            if (fakeRound100Fs.has(key)) {
              return fail('EEXIST', `EEXIST: directory already exists, mkdir '${key}'`)
            }
            fakeRound100Fs.set(key, 'dir')
            log(`files.createDir ${key}`)
            return reply({ ok: true })
          }
          case 'files.createFile': {
            const parsed = FileMutationOpen.parse(msg.params)
            const key = normalizeFsRelPath(parsed.relativePath)
            if (fakeRound100Fs.has(key)) {
              return fail('EEXIST', `EEXIST: file already exists, open '${key}'`)
            }
            fakeRound100Fs.set(key, 'file')
            log(`files.createFile ${key}`)
            return reply({ ok: true })
          }
          case 'files.rename': {
            const parsed = FileRename.parse(msg.params)
            const oldKey = normalizeFsRelPath(parsed.oldRelativePath)
            const newKey = normalizeFsRelPath(parsed.newRelativePath)
            const kind = fakeRound100Fs.get(oldKey)
            if (!kind) {
              return fail('ENOENT', `ENOENT: no such file or directory, rename '${oldKey}'`)
            }
            if (fakeRound100Fs.has(newKey)) {
              return fail('EEXIST', `EEXIST: destination already exists, rename '${newKey}'`)
            }
            fakeRound100Fs.delete(oldKey)
            fakeRound100Fs.set(newKey, kind)
            log(`files.rename ${oldKey} -> ${newKey}`)
            return reply({ ok: true })
          }
          case 'files.copy': {
            const parsed = FileCopy.parse(msg.params)
            const srcKey = normalizeFsRelPath(parsed.sourceRelativePath)
            const dstKey = normalizeFsRelPath(parsed.destinationRelativePath)
            const kind = fakeRound100Fs.get(srcKey)
            if (!kind) {
              return fail('ENOENT', `ENOENT: no such file or directory, copyfile '${srcKey}'`)
            }
            if (fakeRound100Fs.has(dstKey)) {
              return fail('EEXIST', `EEXIST: destination already exists, copyfile '${dstKey}'`)
            }
            fakeRound100Fs.set(dstKey, kind)
            log(`files.copy ${srcKey} -> ${dstKey}`)
            return reply({ ok: true })
          }
          case 'mcpServers.previewPaste': {
            McpServerPreviewPaste.parse(msg.params)
            return reply({
              servers: [
                {
                  name: 'sqlite',
                  transport: 'command',
                  detail: 'npx -y mcp-sqlite'
                }
              ]
            })
          }
          case 'mcpServers.copy': {
            McpServerImport.parse(msg.params)
            return reply({
              server: {
                id: 'mcp-copied-1',
                name: 'sqlite',
                detail: 'npx -y mcp-sqlite',
                transport: 'command',
                remote: false,
                agentsOff: [],
                workspaces: { later: true, on: [], off: [] },
                sharedProcess: false
              }
            })
          }
          case 'terminal.focus': {
            const parsed = TerminalFocus.parse(msg.params)
            return reply({
              focus: {
                handle: parsed.terminal,
                tabId: 'tab-term-1',
                worktreeId: 'w1',
                navigated: parsed.navigation === 'host'
              }
            })
          }
          case 'terminal.setDisplayMode': {
            const parsed = TerminalSetDisplayMode.parse(msg.params)
            fakeTerminalDisplayMode = parsed.mode
            log(`terminal.setDisplayMode ${parsed.terminal}=${parsed.mode}`)
            return reply({ mode: parsed.mode, seq: 1 })
          }
          case 'terminal.updateViewport': {
            TerminalUpdateViewport.parse(msg.params)
            return reply({ updated: true, applied: true, seq: 2 })
          }
          case 'repo.saveSparsePreset': {
            const parsed = RepoSparsePresetSave.parse(msg.params)
            const id = parsed.id ?? 'preset-r100'
            const preset = {
              id,
              repoId: 'r-shop',
              name: parsed.name,
              directories: [...parsed.directories],
              createdAt: STARTED,
              updatedAt: STARTED
            }
            fakeSparsePresets.set(id, preset)
            log(`repo.saveSparsePreset ${id}`)
            return reply({ preset: structuredClone(preset) })
          }
          case 'repo.update': {
            const parsed = RepoUpdate.parse(msg.params)
            const repoKey = parsed.repo.startsWith('id:') ? parsed.repo.slice(3) : parsed.repo
            const existing = fakeReposState[repoKey]
            if (!existing) {
              return fail('repo_not_found', `Repo not found: ${parsed.repo}`)
            }
            const next = { ...existing }
            for (const [key, value] of Object.entries(parsed.updates)) {
              if (value !== undefined) {
                next[key] = value
              }
            }
            fakeReposState[repoKey] = next
            log(`repo.update ${repoKey}`)
            return reply({ repo: structuredClone(next) })
          }
          case 'folderWorkspace.create': {
            const parsed = FolderWorkspaceCreate.parse(msg.params)
            return reply({
              folderWorkspace: {
                id: 'folder-r100',
                projectGroupId: parsed.projectGroupId,
                name: parsed.name ?? 'Notes',
                folderPath: parsed.folderPath ?? '/workspace/notes'
              }
            })
          }
          case 'standin.resetRound100': {
            assertNoParams('standin.resetRound100', msg.params)
            fakeGitHubDefaultBotId = 'busy-bot'
            fakeLinearWorkspaceDefaults = { 'ws-1': 'busy-bot' }
            fakeReposState = initialReposState()
            fakeSparsePresets.clear()
            fakeRound100Fs = initialRound100Fs()
            fakeTerminalDisplayMode = 'auto'
            return reply({})
          }
          case 'browser.tabCreate': {
            const parsed = BrowserTabCreateParams.parse(msg.params ?? {})
            const rawUrl = parsed.url ?? 'about:blank'
            const url = resolveSafeBrowserUrl(rawUrl, true)
            if (!url) return fail('invalid_argument', `Blocked browser URL: ${rawUrl}`)
            const browserPageId = parsed.page ?? `bpage-${fakeNextBrowserPageSeq++}`
            fakeRound101BrowserTabs.set(browserPageId, {
              browserPageId,
              history: [url],
              historyIndex: 0,
              title: 'New Tab'
            })
            log(`browser.tabCreate ${browserPageId} ${url}`)
            return reply({ browserPageId, frameSeq: 1 })
          }
          case 'browser.goto': {
            const parsed = Goto.parse(msg.params)
            const url = resolveSafeBrowserUrl(parsed.url, false)
            if (!url) return fail('invalid_argument', `Blocked browser URL: ${parsed.url}`)
            const tab = getOrCreateFakeBrowserTab(parsed.page)
            tab.history = [...tab.history.slice(0, tab.historyIndex + 1), url]
            tab.historyIndex = tab.history.length - 1
            tab.title = 'Example Page'
            log(`browser.goto ${tab.browserPageId} ${url}`)
            return reply({ url, title: tab.title })
          }
          case 'browser.back': {
            const parsed = ExpectUrlBrowserTarget.parse(msg.params ?? {})
            const tab = getOrCreateFakeBrowserTab(parsed.page)
            const mismatch = browserExpectUrlMismatch(tab, parsed.expectUrl)
            if (mismatch) {
              return failWithData('browser_expected_url_mismatch', 'browser_expected_url_mismatch', mismatch)
            }
            if (tab.historyIndex > 0) tab.historyIndex -= 1
            const url = tab.history[tab.historyIndex]
            log(`browser.back ${tab.browserPageId} -> ${url}`)
            return reply({ url, title: tab.title })
          }
          case 'browser.forward': {
            const parsed = ExpectUrlBrowserTarget.parse(msg.params ?? {})
            const tab = getOrCreateFakeBrowserTab(parsed.page)
            const mismatch = browserExpectUrlMismatch(tab, parsed.expectUrl)
            if (mismatch) {
              return failWithData('browser_expected_url_mismatch', 'browser_expected_url_mismatch', mismatch)
            }
            if (tab.historyIndex < tab.history.length - 1) tab.historyIndex += 1
            const url = tab.history[tab.historyIndex]
            log(`browser.forward ${tab.browserPageId} -> ${url}`)
            return reply({ url, title: tab.title })
          }
          case 'browser.reload': {
            const parsed = Reload.parse(msg.params ?? {})
            const tab = getOrCreateFakeBrowserTab(parsed.page)
            const mismatch = browserExpectUrlMismatch(tab, parsed.expectUrl)
            if (mismatch) {
              return failWithData('browser_expected_url_mismatch', 'browser_expected_url_mismatch', mismatch)
            }
            const url = tab.history[tab.historyIndex]
            log(`browser.reload ${tab.browserPageId} -> ${url}`)
            return reply({ url, title: tab.title })
          }
          case 'browser.stop': {
            const parsed = BrowserTarget.parse(msg.params ?? {})
            const tab = getOrCreateFakeBrowserTab(parsed.page)
            const url = tab.history[tab.historyIndex]
            log(`browser.stop ${tab.browserPageId} -> ${url}`)
            return reply({ url, title: tab.title })
          }
          case 'browser.dialogDismiss': {
            const parsed = ExpectUrlBrowserTarget.parse(msg.params ?? {})
            const tab = getOrCreateFakeBrowserTab(parsed.page)
            const mismatch = browserExpectUrlMismatch(tab, parsed.expectUrl)
            if (mismatch) {
              return failWithData('browser_expected_url_mismatch', 'browser_expected_url_mismatch', mismatch)
            }
            const checkedUrl = parsed.expectUrl ?? tab.history[tab.historyIndex]
            log(`browser.dialogDismiss ${tab.browserPageId}`)
            return reply({ accepted: false, browserPageId: tab.browserPageId, checkedUrl })
          }
          case 'browser.viewport': {
            const parsed = Viewport.parse(msg.params)
            if (parsed.reset) {
              log('browser.viewport reset')
              return reply({ reset: true })
            }
            log(`browser.viewport ${parsed.width}x${parsed.height}`)
            return reply({
              width: parsed.width,
              height: parsed.height,
              deviceScaleFactor: parsed.deviceScaleFactor ?? 1,
              mobile: Boolean(parsed.mobile)
            })
          }
          case 'repo.checkCloneTarget': {
            const parsed = RepoClone.parse(msg.params)
            const dest = parsed.destination.trim()
            if (!isAbsoluteCloneDestination(dest) || hasParentPathSegment(dest)) {
              return fail('invalid_params', `Invalid clone destination: ${parsed.destination}`)
            }
            const folderName = parsed.folderName ?? 'demo-repo'
            if (folderName === 'shop') {
              return reply({
                target: {
                  status: 'taken',
                  folderName,
                  reason: 'not-empty',
                  suggestedFolderName: 'shop-2'
                }
              })
            }
            return reply({ target: { status: 'free', folderName } })
          }
          case 'repo.add': {
            const parsed = RepoPath.parse(msg.params)
            return reply({
              repo: {
                id: 'r-added-1',
                displayName: parsed.displayName ?? 'Added',
                path: parsed.path,
                kind: parsed.kind ?? 'folder'
              }
            })
          }
          case 'repo.create': {
            const parsed = RepoCreate.parse(msg.params)
            if (parsed.name === 'exists') {
              return reply({ error: 'Directory is not empty', errorCode: 'targetNotEmpty' })
            }
            return reply({
              repo: {
                id: 'r-created-1',
                displayName: parsed.name,
                path: `${parsed.parentPath}/${parsed.name}`,
                kind: parsed.kind ?? 'git'
              }
            })
          }
          case 'files.writeIfUnchanged': {
            const parsed = FileWriteIfUnchanged.parse(msg.params)
            const key = normalizeFsRelPath(parsed.relativePath)
            const current = fakeRound101Files.get(key)
            if (current === undefined) {
              if (parsed.diskPrecondition.allowMissing === true) {
                fakeRound101Files.set(key, parsed.content)
                log(`files.writeIfUnchanged created ${key}`)
                return reply({ ok: true })
              }
              return reply({ ok: false, diskConflict: 'missing' })
            }
            const currentSig = getDiskBaselineSignature(current)
            if (currentSig !== parsed.diskPrecondition.expectedSignature) {
              log(`files.writeIfUnchanged conflict ${key}`)
              return reply({ ok: false, diskConflict: 'changed' })
            }
            if (current === parsed.content) {
              log(`files.writeIfUnchanged unchanged ${key}`)
              return reply({ ok: true, unchanged: true })
            }
            fakeRound101Files.set(key, parsed.content)
            log(`files.writeIfUnchanged updated ${key}`)
            return reply({ ok: true })
          }
          case 'bots.composio.key': {
            assertNoParams('bots.composio.key', msg.params)
            return reply({
              key: 'ok',
              hint: '9a7f',
              events: { project: 'orca-watch-demo', here: true, elsewhere: false }
            })
          }
          case 'terminal.wait': {
            const parsed = TerminalWait.parse(msg.params)
            if (parsed.expectedIncarnationId !== undefined && parsed.expectedIncarnationId !== 'inc_1') {
              return fail('terminal_handle_stale', 'terminal_handle_stale')
            }
            if (parsed.terminal === 'term_blocked') {
              return reply({
                wait: {
                  handle: parsed.terminal,
                  condition: parsed.for,
                  satisfied: false,
                  status: 'running',
                  exitCode: null,
                  blockedReason: 'agent-approval-prompt'
                }
              })
            }
            return reply({
              wait: {
                handle: parsed.terminal,
                condition: parsed.for,
                satisfied: true,
                status: 'running',
                exitCode: null
              }
            })
          }
          case 'speech.dictation.setup': {
            const parsed = DictationSetup.parse(msg.params ?? {})
            if (parsed.enabled !== undefined) fakeRound101SpeechSetup.enabled = parsed.enabled
            if (parsed.modelId !== undefined) fakeRound101SpeechSetup.selectedModelId = parsed.modelId
            if (parsed.dictationMode !== undefined) fakeRound101SpeechSetup.dictationMode = parsed.dictationMode
            if (parsed.dictationHoldToRecord !== undefined) {
              fakeRound101SpeechSetup.dictationHoldToRecord = parsed.dictationHoldToRecord
            }
            if (parsed.locale !== undefined) fakeRound101SpeechSetup.locale = parsed.locale
            log('speech.dictation.setup')
            return reply(buildSpeechModelsListPayload())
          }
          case 'standin.resetRound101': {
            assertNoParams('standin.resetRound101', msg.params)
            fakeRound101BrowserTabs = initialRound101BrowserTabs()
            fakeNextBrowserPageSeq = 1
            fakeRound101Files = initialRound101Files()
            fakeRound101SpeechSetup = initialRound101SpeechSetup()
            return reply({})
          }
          default:
            throw new Error(`unexpected ${msg.method}`)
        }
      } catch (error) {
        console.error(String(error))
        seal({ id: msg.id, ok: false, error: { code: 'invalid_argument', message: String(error) } })
      }
    }
}
const server = Bun.serve<any>({
  hostname: bind,
  port: 0,
  fetch: (req, s) => (s.upgrade(req, { data: {} }) ? undefined : new Response('no', { status: 400 })),
  websocket: host
})
// `kill -USR2` leaves only the relay, as when the watch goes out.
process.on('SIGUSR2', () => server.stop(true))
const offer = { v: 2, endpoint: `ws://${process.env.WAS ?? say}:${server.port}`, deviceToken: token, publicKeyB64: Buffer.from(keys.publicKey).toString('base64') }
console.log(`orca://pair?code=${Buffer.from(JSON.stringify(offer)).toString('base64url')}`)
