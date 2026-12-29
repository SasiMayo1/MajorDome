# Configuring MajorDome

Everything on *Manage Jenkins → System → MajorDome* can also be set with
[Configuration as Code](https://plugins.jenkins.io/configuration-as-code/) (JCasC), under
`unclassified.majordome`. The examples below are loaded by a test of the plugin
(`ConfigurationAsCodeTest`), so they stay valid.

## A local model, on a VM without GPU

The simplest is *Manage Jenkins → MajorDome → Local model* → **Install**: MajorDome installs its local model
engine with the model on an agent and sets the provider itself (`http://127.0.0.1:11438/v1`, model
`qwen2.5-3b`, embedding model `granite-embedding-278m`). That part is not JCasC: it downloads and starts a
program, so an administrator does it once, on purpose.

The example below is for an Ollama installed by hand next to Jenkins, on CPU: `qwen2.5:3b-majordome` is the
variant MajorDome creates when it downloads `qwen2.5:3b` into it from the same page (16k context, shorter
replies).

```yaml
unclassified:
  majordome:
    enabled: true
    provider:
      openaiCompatible:
        baseUrl: "http://127.0.0.1:11434/v1"
        model: "qwen2.5:3b-majordome"
        timeoutSeconds: 300
        stream: true
    allowBuildLogs: true
    showFloatingWidget: true
    embeddingModel: "granite-embedding:278m"
    toolPolicies:
      # A pilot: the assistant reads and explains, nothing that changes Jenkins is offered.
      - tool: trigger_build
        mode: DISABLED
      - tool: abort_build
        mode: DISABLED
      - tool: rebuild_build
        mode: DISABLED
```

For a pilot, *Manage Jenkins → MajorDome → Changes* switches every tool that changes something to read only
with one click; the YAML above does it for three of them.

## A cloud provider, with four eyes for changes

The API key is a *Secret text* credential; MajorDome reads it only to call the provider.

```yaml
credentials:
  system:
    domainCredentials:
      - credentials:
          - string:
              id: "anthropic-api-key"
              scope: GLOBAL
              secret: "${ANTHROPIC_API_KEY}"
              description: "MajorDome"
unclassified:
  majordome:
    provider:
      anthropic:
        credentialsId: "anthropic-api-key"
        model: "claude-sonnet-5-5"
        effort: "medium"
    monthlyTokenBudget: 2000000
    inputCostPerMillionTokens: 3
    outputCostPerMillionTokens: 15
    maxToolIterations: 10
    proposalTtlMinutes: 10
    toolPolicies:
      - tool: set_node_offline
        mode: FOUR_EYES
      - tool: update_job_config
        mode: FOUR_EYES
      - tool: create_job
        mode: FOUR_EYES
      - tool: get_build_log
        mode: ENABLED
```

## Settings

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | The assistant is offered to users with MajorDome/Use |
| `provider` | none | `openaiCompatible` (Ollama, vLLM, LM Studio, OpenAI-compatible APIs) or `anthropic` |
| `allowBuildLogs` | `true` | Build logs (secrets redacted) may be sent to the model |
| `showFloatingWidget` | `true` | The chat button on every page |
| `embeddingModel` | empty | An embedding model for semantic search of the reference, served at the provider's `/v1/embeddings` (Ollama, llama-server); empty: words only |
| `monthlyTokenBudget` | `0` | Tokens per user and month; 0: no limit |
| `budgetOverrides` | empty | Lines `name = tokens`, a user id or a group, 0: no limit. A user's line wins; among groups the most generous one |
| `prepareDiagnoses` | `false` | A failed or unstable build gets its explanation in the background, one at a time, only while nobody is chatting, at most 20 a day |
| `fourEyesAfterUntrusted` | `false` | After the model read text written by others (logs, tests, commits), risky changes (scripts, job and Pipeline definitions, replay, plugins, quiet down, nodes offline) wait for a second administrator. Every proposal made after such a read carries a warning anyway |
| `conversationRetentionDays` | `0` | Saved conversations unused for longer are deleted, once a day; 0 keeps them. Those of users that no longer exist go anyway |
| `incidentJobs` | `3` | The same error in this many jobs, each failure within `incidentMinutes` of the one before, is an incident: shown on the health page, on the builds involved and to the model. 0 turns it off |
| `incidentMinutes` | `30` | See `incidentJobs` |
| `inputCostPerMillionTokens`, `outputCostPerMillionTokens` | `0` | Prices, to estimate costs on the admin page |
| `maxToolIterations` | `10` | Tool calls the model may make for one message |
| `proposalTtlMinutes` | `10` | How long a proposed change waits for the user's confirmation |
| `toolPolicies` | empty | Per tool: `ENABLED`, `DISABLED` (never offered, to anyone) or `FOUR_EYES` (a second administrator approves the change). Tools not listed are enabled, except `run_admin_script`, which stays off until it is listed |

### `openaiCompatible`

| Key | Meaning |
|---|---|
| `baseUrl` | The API root, ending in `/v1` (e.g. `http://127.0.0.1:11434/v1` for Ollama) |
| `model` | The model name the server knows |
| `credentialsId` | Optional *Secret text* sent as a bearer token |
| `maxTokens` | Longest reply |
| `timeoutSeconds` | How long to wait for the model: on CPU, a long first reply can take minutes |
| `stream` | Stream replies as they are written |

### `anthropic`

| Key | Meaning |
|---|---|
| `credentialsId` | *Secret text* with the API key |
| `model` | e.g. `claude-sonnet-5-5` |
| `effort` | `low`, `medium` or `high` |
| `baseUrl`, `maxTokens`, `serverFallbacks`, `stream` | Optional |

## Permissions

| Permission | Who | What |
|---|---|---|
| MajorDome/Use | users who may chat | Administrators have it implicitly |
| Overall/SystemRead | administrators | System information, plugins, system log, read-only scripts |
| Overall/Administer | administrators | Credentials metadata, quiet down, plugin updates, approvals, knowledge packs, the admin script |

Every tool runs as the user who chats, or who confirms or approves a change: the assistant never sees or
does more than that user could in Jenkins.
