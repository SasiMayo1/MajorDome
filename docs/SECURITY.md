# MajorDome security model

For reviewers and administrators: what the assistant can reach, what stops it, and where each guarantee is
enforced in the code. To report a vulnerability, follow the
[Jenkins security process](https://www.jenkins.io/security/reporting/).

## Assumptions

- The model is **not trusted**. It may be wrong, and it reads text written by others (build logs, test
  output, commit messages, job descriptions) that can contain instructions: prompt injection is expected.
- The user who chats is authenticated by Jenkins and trusted as far as their Jenkins permissions go, no
  further.
- The model provider is chosen by an administrator: a local model, in the engine MajorDome installs or in an Ollama (nothing leaves the network) or a cloud
  API with the organization's key.

## Guarantees

| Guarantee | How | Where |
|---|---|---|
| The assistant never sees or does more than the user could | Tools run in the user's security context; Jenkins' own permission checks and item visibility apply; tools the user may not use are not even offered to the model | `AgentTool`, `ToolRegistry`, each tool's `isAvailable` and `checkPermission` |
| Nothing changes without a human | A tool that changes something (`WriteTool`) can only create a proposal; `perform` is called from one place, after the user confirms the exact preview, as the confirming user, after checking the preview again | `ChatService.execute`, `PendingActionStore` |
| Changes the user did not ask for are not proposed | Each write tool declares the words users ask for it with; without them the proposal is not created | `WriteTool.requestWords`, `ChatService.invoke` |
| A second administrator, when required | Per-tool policy *four eyes*: the confirmed change waits until another administrator approves it, and runs as that administrator | `ApprovalStore`, `ToolPolicies` |
| Read only with one click | All write tools disabled: they are no longer offered | `ToolPolicies.setAllWriteTools` |
| The reply cannot claim an action that did not happen | Sentences such as "I started the build" are removed when nothing ran, and a note says so | `ChatService.withoutActionClaims` |
| Secrets do not reach the model | Logs, test output, configuration and script output pass through a redactor (keys, tokens, passwords, URLs with credentials, Jenkins' encrypted secrets); credentials are listed by id and kind only; sending build logs can be switched off | `Redactor`, `GetJobConfigTool.redact`, `ListCredentialsTool` |
| The Script Console is never free | `run_readonly_script`: Script Security sandbox with a read-only allowlist (getters of jobs, builds, nodes, queue; no secrets, files, logs, configuration, constructors, static calls), 10 s, output redacted. `run_admin_script`: off until an administrator enables it, administrators only, the card shows the whole script with the risks found in it by the plugin and a warning when the conversation read text written by others | `ReadOnlyWhitelist`, `RunReadOnlyScriptTool`, `RunAdminScriptTool`, `ScriptRisks` |
| Every action is accountable | Proposals, confirmations, approvals, rejections and results go to an append-only audit log with a hash chain, checked on the admin page | `AuditLog` |
| The reference cannot be poisoned by the model | Guides the model proposes wait for an administrator's approval; knowledge packs are installed by administrators and checked against their SHA-256 | `GuideProposals`, `KnowledgePacks` |
| The local model stays local | The engine MajorDome installs (llama-server) and each model file are verified against their SHA-256; the engine listens on 127.0.0.1 only, and is reached on an agent through the agent's channel, not the network | `LlamaOnNode`, `NodeProxy`, `ManagedLlama` |
| Requests are protected | POST endpoints require the crumb; the chat requires MajorDome/Use; the admin page requires Overall/SystemRead to read and Overall/Administer to act | `MajorDomeRootAction`, `MajorDomeManagementLink` |

## What is not protected

- A user who confirms a proposal without reading it. The card shows the exact change (a diff for
  configuration and scripts); four eyes and read-only mode exist for organizations that want more.
- Redaction is a safety net, not a guarantee: a secret in an unusual format can reach the model. Use a local
  model, or disable `allowBuildLogs`, when logs may hold secrets Jenkins does not mask.
- An administrator who enables `run_admin_script` can run anything, as in the Script Console.
