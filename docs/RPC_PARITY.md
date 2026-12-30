# Mobile RPC Parity & Safety Frontier

Generated directly from Orca's `MOBILE_RPC_METHOD_ALLOWLIST` against `wear/src/main/`.

| Metric | Value |
| --- | --- |
| Total mobile allowlist RPCs | **650** |
| Covered by Orca Watch | **498 (76.62%)** |
| Complete namespaces | **33 / 57** |
| Intentionally excluded RPCs | **152** |

## Namespace Summary (57 namespaces)

| Namespace | Covered | Total | Status |
| --- | ---: | ---: | --- |
| `accounts` | 10 | 17 | Partial |
| `agent` | 4 | 7 | Partial |
| `agentActivity` | 2 | 2 | Complete |
| `agentCliUpdate` | 2 | 2 | Complete |
| `agentSession` | 53 | 53 | Complete |
| `agentSessionAttachment` | 2 | 6 | Partial |
| `agentTeams` | 0 | 2 | Excluded |
| `aiVault` | 6 | 6 | Complete |
| `artifacts` | 2 | 2 | Complete |
| `automation` | 7 | 7 | Complete |
| `bots` | 80 | 123 | Partial |
| `browser` | 9 | 22 | Partial |
| `clipboard` | 0 | 5 | Excluded |
| `connector` | 3 | 3 | Complete |
| `diagnostics` | 1 | 1 | Complete |
| `files` | 24 | 30 | Partial |
| `folderWorkspace` | 2 | 3 | Partial |
| `git` | 36 | 36 | Complete |
| `github` | 46 | 48 | Partial |
| `gitlab` | 16 | 16 | Complete |
| `google` | 3 | 10 | Partial |
| `host` | 5 | 5 | Complete |
| `hostedReview` | 5 | 5 | Complete |
| `jira` | 5 | 7 | Partial |
| `linear` | 25 | 26 | Partial |
| `linkPreview` | 1 | 1 | Complete |
| `managedServer` | 2 | 2 | Complete |
| `markdown` | 2 | 2 | Complete |
| `mcpServers` | 13 | 22 | Partial |
| `mobileRelay` | 4 | 4 | Complete |
| `mobileWeb` | 0 | 5 | Excluded |
| `nativeChat` | 3 | 3 | Complete |
| `notifications` | 3 | 6 | Partial |
| `orcaAccount` | 4 | 9 | Partial |
| `orchestration` | 11 | 11 | Complete |
| `pairedServerAsks` | 3 | 3 | Complete |
| `pairing` | 3 | 6 | Partial |
| `preflight` | 5 | 5 | Complete |
| `project` | 1 | 1 | Complete |
| `projectGroup` | 1 | 1 | Complete |
| `projectHostSetup` | 1 | 1 | Complete |
| `repo` | 12 | 15 | Partial |
| `runtime` | 3 | 3 | Complete |
| `session` | 15 | 15 | Complete |
| `settings` | 6 | 6 | Complete |
| `sharedBots` | 3 | 4 | Partial |
| `sidebarInputs` | 1 | 1 | Complete |
| `skills` | 1 | 1 | Complete |
| `speech` | 2 | 8 | Partial |
| `ssh` | 5 | 5 | Complete |
| `stats` | 1 | 1 | Complete |
| `status` | 1 | 1 | Complete |
| `terminal` | 12 | 26 | Partial |
| `ui` | 9 | 9 | Complete |
| `updater` | 5 | 5 | Complete |
| `webhooks` | 5 | 9 | Partial |
| `worktree` | 12 | 15 | Partial |

## Intentionally Excluded RPCs (152)

Destructive host administration, desktop-only UI/window controls, credential exports, or operations intentionally left off a wrist device:

<details>
<summary><code>accounts</code> (7 excluded)</summary>

- `accounts.antigravitySelect`
- `accounts.consumeCodexResetCredit`
- `accounts.hostSignInCancel`
- `accounts.hostSignInStart`
- `accounts.hostSignInSubmitCode`
- `accounts.hostSignInWait`
- `accounts.useClaudeResetGrant`

</details>

<details>
<summary><code>agent</code> (3 excluded)</summary>

- `agent.launch`
- `agent.send`
- `agent.wait`

</details>

<details>
<summary><code>agentSessionAttachment</code> (4 excluded)</summary>

- `agentSessionAttachment.uploadAbort`
- `agentSessionAttachment.uploadAppend`
- `agentSessionAttachment.uploadCommit`
- `agentSessionAttachment.uploadStart`

</details>

<details>
<summary><code>agentTeams</code> (2 excluded)</summary>

- `agentTeams.prepareLaunch`
- `agentTeams.tmuxCompat`

</details>

<details>
<summary><code>bots</code> (43 excluded)</summary>

- `bots.access.redeem`
- `bots.avatar.upload`
- `bots.composio.add`
- `bots.composio.cancelConnect`
- `bots.composio.connect`
- `bots.composio.declineKey`
- `bots.composio.disconnect`
- `bots.composio.eventsByHand`
- `bots.composio.remove`
- `bots.composio.removeKey`
- `bots.composio.setKey`
- `bots.composio.setUpEvents`
- `bots.composio.startSetup`
- `bots.connect.cancel`
- `bots.connect.redeem`
- `bots.connect.start`
- `bots.connect.wait`
- `bots.create`
- `bots.delete`
- `bots.github.unlink`
- `bots.googleSetup.answer`
- `bots.googleSetup.start`
- `bots.linear.unlink`
- `bots.share.prepare`
- `bots.share.publish`
- `bots.share.stop`
- `bots.slack.adoptApp`
- `bots.slack.forgetGrant`
- `bots.slack.handOff`
- `bots.slack.remove`
- `bots.slack.saveGrant`
- `bots.slack.setPostAs`
- `bots.slack.setUpApp`
- `bots.takeOver`
- `bots.tools.add`
- `bots.tools.connect`
- `bots.tools.finishSignIn`
- `bots.tools.remove`
- `bots.tools.signIn.cancel`
- `bots.tools.signIn.finish`
- `bots.tools.signIn.start`
- `bots.tools.signIn.wait`
- `bots.tools.update`

</details>

<details>
<summary><code>browser</code> (13 excluded)</summary>

- `browser.certificate.proceed`
- `browser.dialogAccept`
- `browser.keyboardInsertText`
- `browser.keypress`
- `browser.mouseClick`
- `browser.mouseDown`
- `browser.mouseMove`
- `browser.mouseUp`
- `browser.mouseWheel`
- `browser.pagePromptAnswer`
- `browser.screencast`
- `browser.screencast.ack`
- `browser.screencast.unsubscribe`

</details>

<details>
<summary><code>clipboard</code> (5 excluded)</summary>

- `clipboard.abortImageUpload`
- `clipboard.appendImageUploadChunk`
- `clipboard.commitImageUpload`
- `clipboard.saveImageAsTempFile`
- `clipboard.startImageUpload`

</details>

<details>
<summary><code>files</code> (6 excluded)</summary>

- `files.delete`
- `files.saveAbort`
- `files.saveChunk`
- `files.uploadBegin`
- `files.uploadCommit`
- `files.writeTerminalArtifact`

</details>

<details>
<summary><code>folderWorkspace</code> (1 excluded)</summary>

- `folderWorkspace.delete`

</details>

<details>
<summary><code>github</code> (2 excluded)</summary>

- `github.project.deleteIssueCommentBySlug`
- `github.uploadAttachment`

</details>

<details>
<summary><code>google</code> (7 excluded)</summary>

- `google.client.export`
- `google.client.import`
- `google.disconnect`
- `google.finishSignIn`
- `google.signIn.cancel`
- `google.signIn.start`
- `google.signIn.wait`

</details>

<details>
<summary><code>jira</code> (2 excluded)</summary>

- `jira.attachmentImage`
- `jira.connect`

</details>

<details>
<summary><code>linear</code> (1 excluded)</summary>

- `linear.connect`

</details>

<details>
<summary><code>mcpServers</code> (9 excluded)</summary>

- `mcpServers.add`
- `mcpServers.move`
- `mcpServers.remove`
- `mcpServers.signIn.cancel`
- `mcpServers.signIn.finish`
- `mcpServers.signIn.start`
- `mcpServers.signIn.wait`
- `mcpServers.signOut`
- `mcpServers.update`

</details>

<details>
<summary><code>mobileWeb</code> (5 excluded)</summary>

- `mobileWeb.bundle.brotliRange`
- `mobileWeb.bundle.chunk`
- `mobileWeb.bundle.localeCatalog`
- `mobileWeb.bundle.manifest`
- `mobileWeb.bundle.range`

</details>

<details>
<summary><code>notifications</code> (3 excluded)</summary>

- `notifications.registerPush`
- `notifications.testPush`
- `notifications.unregisterPush`

</details>

<details>
<summary><code>orcaAccount</code> (5 excluded)</summary>

- `orcaAccount.signIn.cancel`
- `orcaAccount.signIn.complete`
- `orcaAccount.signIn.start`
- `orcaAccount.signIn.wait`
- `orcaAccount.signOut`

</details>

<details>
<summary><code>pairing</code> (3 excluded)</summary>

- `pairing.delegatedMobileDevice.createOffer`
- `pairing.exchangeTicket`
- `pairing.registerDeviceKey`

</details>

<details>
<summary><code>repo</code> (3 excluded)</summary>

- `repo.clone`
- `repo.cloneCancel`
- `repo.cloneCancellable`

</details>

<details>
<summary><code>sharedBots</code> (1 excluded)</summary>

- `sharedBots.phone.provision`

</details>

<details>
<summary><code>speech</code> (6 excluded)</summary>

- `speech.dictation.cancel`
- `speech.dictation.chunk`
- `speech.dictation.finish`
- `speech.dictation.start`
- `speech.models.delete`
- `speech.models.download`

</details>

<details>
<summary><code>terminal</code> (14 excluded)</summary>

- `terminal.ackOutput`
- `terminal.adoptOrphans`
- `terminal.clearBuffer`
- `terminal.close`
- `terminal.closeAll`
- `terminal.closeTab`
- `terminal.create`
- `terminal.createAgentSession`
- `terminal.ensureAgentSession`
- `terminal.multiplex`
- `terminal.openInputSession`
- `terminal.send`
- `terminal.subscribe`
- `terminal.unsubscribe`

</details>

<details>
<summary><code>webhooks</code> (4 excluded)</summary>

- `webhooks.delete`
- `webhooks.reveal`
- `webhooks.rotate`
- `webhooks.secret`

</details>

<details>
<summary><code>worktree</code> (3 excluded)</summary>

- `worktree.forceDeleteBranch`
- `worktree.rm`
- `worktree.runApprovedSetup`

</details>

## Covered RPCs (498)

<details>
<summary><code>accounts</code> (10 / 17 covered)</summary>

- `accounts.antigravityList`
- `accounts.list`
- `accounts.renameClaude`
- `accounts.renameCodex`
- `accounts.selectClaude`
- `accounts.selectCodex`
- `accounts.selectCodexForTarget`
- `accounts.selectData`
- `accounts.subscribe`
- `accounts.unsubscribe`

</details>

<details>
<summary><code>agent</code> (4 / 7 covered)</summary>

- `agent.launchReplay`
- `agent.list`
- `agent.read`
- `agent.show`

</details>

<details>
<summary><code>agentActivity</code> (2 / 2 covered)</summary>

- `agentActivity.clear`
- `agentActivity.setRead`

</details>

<details>
<summary><code>agentCliUpdate</code> (2 / 2 covered)</summary>

- `agentCliUpdate.check`
- `agentCliUpdate.run`

</details>

<details>
<summary><code>agentSession</code> (53 / 53 covered)</summary>

- `agentSession.accountUsage`
- `agentSession.agents`
- `agentSession.cancel`
- `agentSession.cancelUsageLimitContinue`
- `agentSession.close`
- `agentSession.commands`
- `agentSession.continueInterrupted`
- `agentSession.conversationCommand`
- `agentSession.create`
- `agentSession.createSupport`
- `agentSession.currentRequests`
- `agentSession.delete`
- `agentSession.earlierOperations`
- `agentSession.ensure`
- `agentSession.handoffStatus`
- `agentSession.history`
- `agentSession.hold`
- `agentSession.item`
- `agentSession.liveTextShown`
- `agentSession.mcp`
- `agentSession.modelCatalog`
- `agentSession.options`
- `agentSession.queuedMessageDelete`
- `agentSession.queuedMessageEditHold`
- `agentSession.queuedMessageMove`
- `agentSession.queuedMessageSend`
- `agentSession.queuedMessageUpdate`
- `agentSession.queuedMessagesResume`
- `agentSession.queuedMessagesSendAll`
- `agentSession.readVisual`
- `agentSession.readVisualImage`
- `agentSession.release`
- `agentSession.rename`
- `agentSession.respondToApproval`
- `agentSession.respondToQuestion`
- `agentSession.restartContinue`
- `agentSession.restartLaunchSettled`
- `agentSession.restartResumable`
- `agentSession.restartResumableDismiss`
- `agentSession.resumeUsageLimitContinue`
- `agentSession.reveal`
- `agentSession.rewind`
- `agentSession.rewindCheckpoint`
- `agentSession.send`
- `agentSession.sendRecorded`
- `agentSession.setOption`
- `agentSession.setTargetSelection`
- `agentSession.skipAsyncQuestions`
- `agentSession.subscribe`
- `agentSession.subscribeAvailability`
- `agentSession.subscribeStatus`
- `agentSession.threadGoal`
- `agentSession.unsubscribe`

</details>

<details>
<summary><code>agentSessionAttachment</code> (2 / 6 covered)</summary>

- `agentSessionAttachment.read`
- `agentSessionAttachment.readTextChunk`

</details>

<details>
<summary><code>aiVault</code> (6 / 6 covered)</summary>

- `aiVault.listSessions`
- `aiVault.prepareSessionHandoffPrompt`
- `aiVault.prepareSessionResume`
- `aiVault.resolveSessionTitles`
- `aiVault.searchSessions`
- `aiVault.searchStatus`

</details>

<details>
<summary><code>artifacts</code> (2 / 2 covered)</summary>

- `artifacts.mobileAvailability`
- `artifacts.mobileList`

</details>

<details>
<summary><code>automation</code> (7 / 7 covered)</summary>

- `automation.create`
- `automation.delete`
- `automation.list`
- `automation.runNow`
- `automation.runs`
- `automation.show`
- `automation.update`

</details>

<details>
<summary><code>bots</code> (80 / 123 covered)</summary>

- `bots.access.decide`
- `bots.access.list`
- `bots.activity`
- `bots.agentChoices`
- `bots.avatar.read`
- `bots.chat.open`
- `bots.chat.reset`
- `bots.chatTree`
- `bots.chats`
- `bots.chats.own`
- `bots.chats.search`
- `bots.chats.seen`
- `bots.chats.unseen`
- `bots.composio.app`
- `bots.composio.apps`
- `bots.composio.checkLimit`
- `bots.composio.connections`
- `bots.composio.eventsStatus`
- `bots.composio.key`
- `bots.composio.status`
- `bots.github.setDefaultBot`
- `bots.github.state`
- `bots.github.users`
- `bots.googleSetup.read`
- `bots.groups.create`
- `bots.groups.delete`
- `bots.groups.list`
- `bots.groups.newThread`
- `bots.groups.read`
- `bots.groups.renameThread`
- `bots.groups.reorder`
- `bots.groups.send`
- `bots.groups.stop`
- `bots.groups.turnRows`
- `bots.groups.update`
- `bots.import.sources`
- `bots.items.owner.comment`
- `bots.items.owner.list`
- `bots.items.owner.mark`
- `bots.items.owner.opened`
- `bots.items.owner.show`
- `bots.items.owner.snooze`
- `bots.items.owner.status`
- `bots.kickoff.retry`
- `bots.linear.members`
- `bots.linear.setDefaultBot`
- `bots.linear.state`
- `bots.list`
- `bots.lookAround.lookNow`
- `bots.lookAround.set`
- `bots.memory.edit`
- `bots.memory.forget`
- `bots.memory.history`
- `bots.memory.undo`
- `bots.offer.answer`
- `bots.request.outcome`
- `bots.roster`
- `bots.sendRunAgain`
- `bots.session.start`
- `bots.share.review`
- `bots.share.status`
- `bots.share.view`
- `bots.skillProjects.scan`
- `bots.slack.members`
- `bots.slack.state`
- `bots.suggestions.dismiss`
- `bots.suggestions.start`
- `bots.tidyUp.get`
- `bots.tidyUp.now`
- `bots.tidyUp.undo`
- `bots.tools.cancelProblems`
- `bots.tools.context`
- `bots.tools.details`
- `bots.tools.list`
- `bots.tools.problems`
- `bots.tools.setHostMcpServers`
- `bots.tools.signInStatus`
- `bots.upNext.seen`
- `bots.upNext.unseen`
- `bots.update`

</details>

<details>
<summary><code>browser</code> (9 / 22 covered)</summary>

- `browser.back`
- `browser.dialogDismiss`
- `browser.forward`
- `browser.goto`
- `browser.profileList`
- `browser.reload`
- `browser.stop`
- `browser.tabCreate`
- `browser.viewport`

</details>

<details>
<summary><code>connector</code> (3 / 3 covered)</summary>

- `connector.slackMirror.post`
- `connector.slackMirror.set`
- `connector.slackMirror.status`

</details>

<details>
<summary><code>diagnostics</code> (1 / 1 covered)</summary>

- `diagnostics.memory`

</details>

<details>
<summary><code>files</code> (24 / 30 covered)</summary>

- `files.browseServerDir`
- `files.copy`
- `files.createDir`
- `files.createFile`
- `files.list`
- `files.open`
- `files.openDiff`
- `files.pathsExist`
- `files.read`
- `files.readChatImage`
- `files.readChunk`
- `files.readDir`
- `files.readDocPreview`
- `files.readPreview`
- `files.readTerminalArtifact`
- `files.readTerminalArtifactChunk`
- `files.readTerminalArtifactPreview`
- `files.rename`
- `files.resolveTerminalPath`
- `files.search`
- `files.searchPaths`
- `files.stat`
- `files.statTerminalArtifact`
- `files.writeIfUnchanged`

</details>

<details>
<summary><code>folderWorkspace</code> (2 / 3 covered)</summary>

- `folderWorkspace.create`
- `folderWorkspace.list`

</details>

<details>
<summary><code>git</code> (36 / 36 covered)</summary>

- `git.abortMerge`
- `git.abortRebase`
- `git.atRiskLocalFiles`
- `git.branchCompare`
- `git.branchDiff`
- `git.bulkStage`
- `git.bulkUnstage`
- `git.cancelGenerateCommitMessage`
- `git.cancelGeneratePullRequestFields`
- `git.checkIgnored`
- `git.checkout`
- `git.commit`
- `git.commitCompare`
- `git.commitDiff`
- `git.completeMerge`
- `git.diff`
- `git.discard`
- `git.discoverCommitMessageModels`
- `git.fastForward`
- `git.fetch`
- `git.forkSync`
- `git.generateCommitMessage`
- `git.generatePullRequestFields`
- `git.history`
- `git.localBranches`
- `git.pull`
- `git.push`
- `git.rebaseFromBase`
- `git.remoteCommitUrl`
- `git.resolveConflict`
- `git.stage`
- `git.status`
- `git.taskFolderMemberDiff`
- `git.taskFolderStatus`
- `git.unstage`
- `git.upstreamStatus`

</details>

<details>
<summary><code>github</code> (46 / 48 covered)</summary>

- `github.addIssueComment`
- `github.addPRReviewComment`
- `github.addPRReviewCommentReply`
- `github.countWorkItems`
- `github.createIssue`
- `github.listAssignableUsers`
- `github.listLabels`
- `github.listWorkItems`
- `github.markPRDraft`
- `github.markPRReadyForReview`
- `github.mergePR`
- `github.prCheckDetails`
- `github.prChecks`
- `github.prComments`
- `github.prFileContents`
- `github.prForBranch`
- `github.project.addIssueCommentBySlug`
- `github.project.clearItemField`
- `github.project.listAccessible`
- `github.project.listAssignableUsersBySlug`
- `github.project.listIssueTypesBySlug`
- `github.project.listLabelsBySlug`
- `github.project.listViews`
- `github.project.resolveRef`
- `github.project.updateIssueBySlug`
- `github.project.updateIssueCommentBySlug`
- `github.project.updateIssueTypeBySlug`
- `github.project.updateItemField`
- `github.project.updatePullRequestBySlug`
- `github.project.viewTable`
- `github.project.workItemDetailsBySlug`
- `github.removePRReviewers`
- `github.repoIssueSource`
- `github.repoSlug`
- `github.requestPRReviewers`
- `github.rerunPRChecks`
- `github.resolveReviewThread`
- `github.setPRAutoMerge`
- `github.setPRFileViewed`
- `github.updateIssue`
- `github.updatePR`
- `github.updatePRState`
- `github.updatePRTitle`
- `github.workItem`
- `github.workItemByOwnerRepo`
- `github.workItemDetails`

</details>

<details>
<summary><code>gitlab</code> (16 / 16 covered)</summary>

- `gitlab.addIssueComment`
- `gitlab.addMRComment`
- `gitlab.createIssue`
- `gitlab.jobTrace`
- `gitlab.listAssignableUsers`
- `gitlab.listWorkItems`
- `gitlab.mergeMR`
- `gitlab.resolveMRDiscussion`
- `gitlab.retryJob`
- `gitlab.todos`
- `gitlab.updateIssue`
- `gitlab.updateMR`
- `gitlab.updateMRReviewers`
- `gitlab.updateMRState`
- `gitlab.workItemByPath`
- `gitlab.workItemDetails`

</details>

<details>
<summary><code>google</code> (3 / 10 covered)</summary>

- `google.bot.set`
- `google.default.set`
- `google.status`

</details>

<details>
<summary><code>host</code> (5 / 5 covered)</summary>

- `host.gitBash.isAvailable`
- `host.platform`
- `host.pwsh.isAvailable`
- `host.wsl.isAvailable`
- `host.wsl.listDistros`

</details>

<details>
<summary><code>hostedReview</code> (5 / 5 covered)</summary>

- `hostedReview.create`
- `hostedReview.createStacked`
- `hostedReview.detectProvider`
- `hostedReview.forBranch`
- `hostedReview.getCreationEligibility`

</details>

<details>
<summary><code>jira</code> (5 / 7 covered)</summary>

- `jira.getIssue`
- `jira.issueComments`
- `jira.listIssues`
- `jira.searchIssues`
- `jira.status`

</details>

<details>
<summary><code>linear</code> (25 / 26 covered)</summary>

- `linear.addIssueComment`
- `linear.agentSearchIssues`
- `linear.createIssue`
- `linear.createProject`
- `linear.getCustomView`
- `linear.getIssue`
- `linear.getProject`
- `linear.issueComments`
- `linear.issueContext`
- `linear.listCustomViewIssues`
- `linear.listCustomViewProjects`
- `linear.listCustomViews`
- `linear.listIssues`
- `linear.listProjectIssues`
- `linear.listProjects`
- `linear.listTeams`
- `linear.mcpListIssues`
- `linear.resolveCurrentIssue`
- `linear.searchIssues`
- `linear.selectWorkspace`
- `linear.status`
- `linear.teamLabels`
- `linear.teamMembers`
- `linear.teamStates`
- `linear.updateIssue`

</details>

<details>
<summary><code>linkPreview</code> (1 / 1 covered)</summary>

- `linkPreview.image`

</details>

<details>
<summary><code>managedServer</code> (2 / 2 covered)</summary>

- `managedServer.status`
- `managedServer.update`

</details>

<details>
<summary><code>markdown</code> (2 / 2 covered)</summary>

- `markdown.readTab`
- `markdown.saveTab`

</details>

<details>
<summary><code>mcpServers</code> (13 / 22 covered)</summary>

- `mcpServers.agentFiles.allow`
- `mcpServers.cancelProblems`
- `mcpServers.copy`
- `mcpServers.details`
- `mcpServers.discover`
- `mcpServers.list`
- `mcpServers.previewPaste`
- `mcpServers.problems`
- `mcpServers.sessions.restart`
- `mcpServers.sessions.stale`
- `mcpServers.setAgentEnabled`
- `mcpServers.setSharedProcess`
- `mcpServers.setWorkspaces`

</details>

<details>
<summary><code>mobileRelay</code> (4 / 4 covered)</summary>

- `mobileRelay.hosts.list`
- `mobileRelay.hosts.unwatchRows`
- `mobileRelay.hosts.worktrees`
- `mobileRelay.projectSections`

</details>

<details>
<summary><code>nativeChat</code> (3 / 3 covered)</summary>

- `nativeChat.readSession`
- `nativeChat.subscribe`
- `nativeChat.unsubscribe`

</details>

<details>
<summary><code>notifications</code> (3 / 6 covered)</summary>

- `notifications.getMissedSince`
- `notifications.subscribe`
- `notifications.unsubscribe`

</details>

<details>
<summary><code>orcaAccount</code> (4 / 9 covered)</summary>

- `orcaAccount.selectOrg`
- `orcaAccount.status`
- `orcaAccount.subscribe`
- `orcaAccount.unsubscribe`

</details>

<details>
<summary><code>orchestration</code> (11 / 11 covered)</summary>

- `orchestration.approvalAnswer`
- `orchestration.partyLocation`
- `orchestration.partyOpen`
- `orchestration.workerApprovalsSubscribe`
- `orchestration.workerApprovalsUnsubscribe`
- `orchestration.workerAutoClose`
- `orchestration.workerChatTouch`
- `orchestration.workerDockRead`
- `orchestration.workerDockSubscribe`
- `orchestration.workerKeepOpen`
- `orchestration.workerTerminalUserInput`

</details>

<details>
<summary><code>pairedServerAsks</code> (3 / 3 covered)</summary>

- `pairedServerAsks.decide`
- `pairedServerAsks.list`
- `pairedServerAsks.servers`

</details>

<details>
<summary><code>pairing</code> (3 / 6 covered)</summary>

- `pairing.getDirectEndpoints`
- `pairing.getEndpoints`
- `pairing.provisionRelay`

</details>

<details>
<summary><code>preflight</code> (5 / 5 covered)</summary>

- `preflight.check`
- `preflight.detectAgents`
- `preflight.detectRemoteAgents`
- `preflight.installedAgents`
- `preflight.refreshAgents`

</details>

<details>
<summary><code>project</code> (1 / 1 covered)</summary>

- `project.list`

</details>

<details>
<summary><code>projectGroup</code> (1 / 1 covered)</summary>

- `projectGroup.list`

</details>

<details>
<summary><code>projectHostSetup</code> (1 / 1 covered)</summary>

- `projectHostSetup.list`

</details>

<details>
<summary><code>repo</code> (12 / 15 covered)</summary>

- `repo.add`
- `repo.baseRefDefault`
- `repo.checkCloneTarget`
- `repo.create`
- `repo.defaultCreateParent`
- `repo.gitAvailable`
- `repo.hooks`
- `repo.list`
- `repo.saveSparsePreset`
- `repo.searchRefs`
- `repo.sparsePresets`
- `repo.update`

</details>

<details>
<summary><code>runtime</code> (3 / 3 covered)</summary>

- `runtime.clientCapabilities.update`
- `runtime.clientEvents.subscribe`
- `runtime.clientEvents.unsubscribe`

</details>

<details>
<summary><code>session</code> (15 / 15 covered)</summary>

- `session.readTerminalScrollback`
- `session.tabs.activate`
- `session.tabs.close`
- `session.tabs.closeLifecycle`
- `session.tabs.createTerminal`
- `session.tabs.list`
- `session.tabs.listAll`
- `session.tabs.move`
- `session.tabs.openFile`
- `session.tabs.reopenClosed`
- `session.tabs.subscribe`
- `session.tabs.subscribeAll`
- `session.tabs.terminalShellChoices`
- `session.tabs.unsubscribe`
- `session.tabs.unsubscribeAll`

</details>

<details>
<summary><code>settings</code> (6 / 6 covered)</summary>

- `settings.get`
- `settings.getAgentLaunch`
- `settings.getTerminalQuickCommands`
- `settings.mutateNativeChatSessionOptions`
- `settings.update`
- `settings.updateTerminalQuickCommands`

</details>

<details>
<summary><code>sharedBots</code> (3 / 4 covered)</summary>

- `sharedBots.phone.accept`
- `sharedBots.phone.decline`
- `sharedBots.phone.list`

</details>

<details>
<summary><code>sidebarInputs</code> (1 / 1 covered)</summary>

- `sidebarInputs.repoIcons`

</details>

<details>
<summary><code>skills</code> (1 / 1 covered)</summary>

- `skills.discover`

</details>

<details>
<summary><code>speech</code> (2 / 8 covered)</summary>

- `speech.dictation.setup`
- `speech.models.list`

</details>

<details>
<summary><code>ssh</code> (5 / 5 covered)</summary>

- `ssh.connect`
- `ssh.getState`
- `ssh.listRemovedTargetLabels`
- `ssh.listTargetSummaries`
- `ssh.listTargets`

</details>

<details>
<summary><code>stats</code> (1 / 1 covered)</summary>

- `stats.summary`

</details>

<details>
<summary><code>status</code> (1 / 1 covered)</summary>

- `status.get`

</details>

<details>
<summary><code>terminal</code> (12 / 26 covered)</summary>

- `terminal.agentStatus`
- `terminal.focus`
- `terminal.getAutoRestoreFit`
- `terminal.inspectProcess`
- `terminal.isRunningAgent`
- `terminal.list`
- `terminal.read`
- `terminal.rename`
- `terminal.setAutoRestoreFit`
- `terminal.setDisplayMode`
- `terminal.updateViewport`
- `terminal.wait`

</details>

<details>
<summary><code>ui</code> (9 / 9 covered)</summary>

- `ui.get`
- `ui.getJiraQuickFilters`
- `ui.getJiraSavedFilters`
- `ui.mutateJiraSavedFilters`
- `ui.mutateOrcaHookTrust`
- `ui.recordFeatureInteraction`
- `ui.set`
- `ui.setJiraQuickFilters`
- `ui.setWorkspaceNotificationMuted`

</details>

<details>
<summary><code>updater</code> (5 / 5 covered)</summary>

- `updater.check`
- `updater.download`
- `updater.getStatus`
- `updater.install`
- `updater.restartImpact`

</details>

<details>
<summary><code>webhooks</code> (5 / 9 covered)</summary>

- `webhooks.calls`
- `webhooks.card`
- `webhooks.list`
- `webhooks.pause`
- `webhooks.sample`

</details>

<details>
<summary><code>worktree</code> (12 / 15 covered)</summary>

- `worktree.activate`
- `worktree.create`
- `worktree.lineageList`
- `worktree.list`
- `worktree.listRetiredNames`
- `worktree.prefetchCreateBase`
- `worktree.ps`
- `worktree.resolveMrBase`
- `worktree.resolvePrBase`
- `worktree.set`
- `worktree.show`
- `worktree.sleep`

</details>

