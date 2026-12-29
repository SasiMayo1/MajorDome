# MajorDome

**An AI assistant inside Jenkins that runs on your own machine, without a GPU.** Ask it why a build failed,
which tests broke and since when, what changed since the last green build, which jobs use a credential or a
host; it reads Jenkins for you and answers in your language. It can also propose changes (start or abort a
build, edit a Pipeline, take a node offline, put a flaky test in quarantine), which run only when you confirm
them.

![Asking MajorDome why a build failed](docs/images/diagnose.gif)

<sub>Sped up 3×: in real time this answer took about a minute, with qwen2.5:3b on a laptop CPU. The jobs are a demo.</sub>

- **Nothing leaves your network.** One click installs a local model engine (llama.cpp's `llama-server`,
  static, any Linux on amd64 or arm64) and a 3B model on a node you choose, CPU only. Claude or any
  OpenAI-compatible endpoint work too, if you prefer.
- **Your Jenkins permissions, nothing more.** Every tool runs as the signed-in user; tools the user cannot
  use are not even offered to the model.
- **Nothing changes without you.** The model can only *propose*; a change runs when you click **Confirm**,
  after the permissions are checked again. Risky changes can wait for a second administrator, and many can
  be undone from the chat.
- **Text written by others is data, not orders.** Logs, test reports and commit messages are cleaned of
  hidden text, and a reply that passes on an instruction found in them is caught and flagged.
- **Measured, not guessed.** Every change to the prompt, the tools or the model is run against a
  [benchmark](docs/BENCHMARK.md) of real questions on a real Jenkins: the recommended 3B model passes
  **82 of 86** tool-calling cases, on a CPU, with a median of about 20 seconds per turn.
- **An audit trail.** Proposals, confirmations and executions go to a hash-chained log
  (`$JENKINS_HOME/majordome/audit.jsonl`).

![A change proposed in the chat, waiting for confirmation](docs/images/proposal.png)

Chats survive restarts: each user's transcript is saved in `$JENKINS_HOME/majordome/conversations/`.
The model's own context is not saved, so after a restart it starts fresh. *New conversation* deletes the file.

## Quick start

1. Download `majordome.hpi` from the [latest release](https://github.com/SasiMayo1/MajorDome/releases/latest)
   and install it: *Manage Jenkins → Plugins → Advanced settings → Deploy plugin*, then restart Jenkins.
2. *Manage Jenkins → MajorDome → Local model*: pick a Linux node (an agent is best) and click **Install**. The
   page recommends the model that fits the machine's memory and shows its license.
3. Open the chat with the button at the bottom right of any page, or at `/majordome`, and ask
   "why did my last build fail?".

Users other than administrators need the **MajorDome/Use** permission. The full setup, with Configuration as
Code, is in [Setup](#setup) and [docs/CONFIGURATION.md](docs/CONFIGURATION.md).

> **Models and licenses.** The recommended `qwen2.5:3b` is under the Qwen Research License: **not for
> commercial use**. For a company, `qwen2.5:7b` (Apache 2.0, in the same list) is allowed but slower (73 of 86
> cases, 2.5 times as long), or use a model of your own through an OpenAI-compatible endpoint. Models with a
> permissive license are being benchmarked: see the [roadmap](docs/ROADMAP.md).

> **Status:** version 0.1, a personal project in active development, tried out on a real Jenkins with
> multibranch Pipelines; feedback and issues are welcome. What is done and what comes next: [docs/ROADMAP.md](docs/ROADMAP.md).

![How the jobs are doing: failing jobs, flaky tests, tests in quarantine, slower builds](docs/images/health.png)

## Model providers

| Provider | Use for |
|---|---|
| Anthropic (Claude) | Claude through the Messages API. Default model `claude-opus-5-5` |
| OpenAI-compatible | OpenAI, or **self-hosted** models via Ollama, vLLM, llama.cpp server, LM Studio, LocalAI, or AI gateways |

API keys are stored as *Secret text* credentials.

**Local model, no API key.** *Manage Jenkins → MajorDome → Local model* → **Install** puts a local model
engine with a model from a list we test with our benchmark (`qwen2.5:3b`, `llama3.2:3b`, `qwen2.5:7b`) on a
Linux node of your choice, and switches MajorDome to it, with one click and only when an administrator asks.
The page shows the machine's memory, recommends a 3B that fits (the 7B is offered, not recommended: it did
worse on the benchmark and is 2.5 times slower), and shows each model's license.
The model never runs inside the Jenkins JVM.

- choose an **agent** (recommended: while a model answers it takes every CPU core, which on the controller
  slows Jenkins down) or the controller. Any Linux on amd64 or arm64 works, **Alpine included**: the engine is
  llama.cpp's `llama-server` built as a static program (about 11 MB) by the
  [llama-server workflow](.github/workflows/llama-server.yml) of this repository, at the llama.cpp release the
  benchmark ran on. MajorDome picks the build for the machine's CPU: the fast one needs AVX2 (x86-64 since
  2013) or ARMv8.2; older CPUs, such as a 2012 Xeon or a VM with a generic CPU model, get a slower build that
  runs anyway, and the page says so;
- MajorDome downloads the engine (from this repository's GitHub releases) and the model's GGUF file (from a
  fixed revision of a Hugging Face repository), checks the **SHA-256** of each, and starts the engine on the
  node's **127.0.0.1** only, in `<node root>/caches/majordome-llama` (models included: leave `caches` out of
  backups). It serves the model with a 16k-token context and the sampling settings the benchmark measured;
- with the model it downloads `granite-embedding:278m` (about 560 MB, Apache 2.0) and switches the search in the
  guides by meaning on with it, unless another embedding model is set already;
- the controller reaches it **through the agent's Jenkins connection**: a small proxy on the controller's
  127.0.0.1 passes each request over the channel. No port to open, no firewall rule;
- it is started again when Jenkins starts and when the agent reconnects; the table downloads other models of
  the list and switches between them (**Use**, a few seconds); **Remove** stops it and deletes it, and MajorDome
  is left without a model until another is set;
- after each start the model reads MajorDome's instructions once, so that the first question does not wait for
  them; the page shows how long it took, and says when the machine is too slow to chat with (more than a
  minute: a CPU without AVX2, or few cores).

For an internal mirror or a closed network, set the system properties
`io.jenkins.plugins.majordome.local.ManagedLlama.url` (`{arch}` stands for amd64, amd64-avx, amd64-compat, arm64
or arm64-compat), `io.jenkins.plugins.majordome.local.ManagedLlama.sha256.<arch>`, and
`io.jenkins.plugins.majordome.local.ManagedLlama.modelMirror`: a mirror of Hugging Face with the same paths,
e.g. an Artifactory remote repository (the SHA-256 of each model is checked either way). If ports 11437 (the
engine, on the node) and 11438 (the proxy, on the controller) are taken, set
`io.jenkins.plugins.majordome.local.ManagedLlama.nodePort` and `.proxyPort` before installing.

**Ollama installed by hand** works too: `curl -fsSL https://ollama.com/install.sh | sh`, then enter its address
on the same page, under *Use an Ollama you installed yourself instead*: MajorDome downloads the models into it and
creates a variant of each with a 16k-token context, because Ollama's CPU default (4k) silently cuts the
assistant's prompt. Recommended settings on a CPU: `OLLAMA_FLASH_ATTENTION=1`, `OLLAMA_KEEP_ALIVE=-1`; do not
quantize the KV cache (25% slower on a CPU).

## Built-in tools

| Tool | Kind | Who |
|---|---|---|
| `list_jobs`, `get_job`, `get_build`, `get_build_log`, `get_queue`, `list_nodes` | read | users with Overall/Read (per-item visibility applies) |
| `diagnose_build` | read | users with Overall/Read: result, failing streak, last success, commits since then, other changes since then (parameters, agents, plugins updated in between; or none, which points outside the code), failed Pipeline stages, new vs. old and flaky test failures, log error lines (redacted) |
| `get_test_results`, `get_changes`, `list_artifacts` | read | users with Overall/Read: test cases by status/name with stack traces and flakiness (failed and passed on and off in the last 20 builds), commits of one or more builds, archived artifacts with links |
| `get_pipeline_stages` | read | users with Overall/Read, when Pipeline is installed: stages and parallel branches with status, timing (and whether a stage took twice its usual time), failing step and its output |
| `trigger_build`, `abort_build`, `set_job_enabled` | write (confirmed) | users with Job/Build, Job/Cancel, Job/Configure on that job |
| `set_test_quarantine` | write (confirmed) | users with Job/Configure on that job: puts a flaky test (one that fails on and off, never one that fails every time) in quarantine with an owner, a reason and an end date, or takes it out. The test still runs and the build result does not change; MajorDome reports its failures as known, and the health page lists ended quarantines and tests stable again |
| `rebuild_build` | write (confirmed) | users with Job/Build: a new build with the parameters of an earlier one (secret and file parameters fall back to defaults) |
| `restart_pipeline_stage` | write (confirmed) | users with Job/Build, when Declarative Pipeline is installed: restart a completed build from a top-level stage |
| `search_jenkins_docs` | read | users with Overall/Read: Jenkins reference for general questions (Jenkinsfile syntax, agents, credentials, plugins, errors, administration, API), from guides bundled with the plugin and the Pipeline steps installed on this controller with their parameters |
| `get_system_info`, `list_plugins` | read | administrators (Overall/SystemRead); `list_plugins` includes the published security warnings that apply to the installed versions |
| `get_system_log` | read | administrators (Overall/SystemRead): recent Jenkins system log records by level and text, secrets redacted |
| `list_credentials` | read | administrators: id, kind, description, scope and domain of global or folder credentials, never their secrets |
| `get_job_config` | read | users with Job/ExtendedRead: a job's config.xml with secrets (also encrypted ones) redacted |
| `find_jobs_using` | read | users with Job/ExtendedRead on the jobs searched: jobs whose configuration mentions a text (credential id, step, repository URL, label), with the matching line redacted |
| `check_plugin_update` | read | users with System Read: before or after updating a plugin, the jobs that use it (configuration elements and Pipeline steps), the plugins that depend on it, the Jenkins version and other updates it needs, security warnings, release notes; after an update MajorDome recorded, how those jobs did the week before and after |
| `get_instance_history` | read | users with Read: what changed in Jenkins and who did it (job and node configuration, plugins and core, global settings, credentials without values). Changes of a job to who may read it, the rest to who has System Read |
| `set_node_offline` | write (confirmed) | users with Agent/Disconnect |
| `quiet_down`, `update_plugin` | write (confirmed) | administrators: prepare for shutdown or cancel it; download a plugin update (used after the next restart) |
| `update_job_config` | write (confirmed) | users with Job/Configure: replaces one exact piece of config.xml; the confirmation card shows the diff |
| `validate_jenkinsfile` | read | users with Overall/Read, when Declarative Pipeline is installed: checks a Jenkinsfile without running it (Declarative validator, or Groovy syntax for scripted) |
| `create_job` | write (confirmed) | users with Job/Create: Pipeline (script or Jenkinsfile from Git), multibranch on a Git repository, freestyle, folder. A complete request is proposed without calling the model |
| `update_pipeline_script` | write (confirmed) | users with Job/Configure: replaces one exact piece of an inline Pipeline script, checked by the validator; the card shows the diff |
| `replay_build` | write (confirmed) | users with Run/Replay: replays a Pipeline build with one piece of its script changed; the job does not change |
| `run_readonly_script` | write (confirmed) | administrators (Overall/SystemRead), with Script Security: a short Groovy script in the sandbox with a read-only allowlist (getters of jobs, builds, nodes, queue; no secrets, files, logs, configuration or changes), 10 s, output redacted |
| `run_admin_script` | write (confirmed) | administrators, **off until enabled in the tool policies**: a Groovy script as in the Script Console; the card shows the code, the risks the plugin finds in it, and a warning when the conversation read text written by others |
| `propose_guide` | write (confirmed) | users with Overall/Read, when they ask to remember or document something: the guide waits for an administrator, who approves or rejects it in Manage Jenkins → MajorDome → Knowledge |

Other plugins can add tools by extending `ReadTool` or `WriteTool` with `@Extension`.

## Knowledge

The reference the assistant reads comes from the guides bundled with the plugin, the Pipeline steps installed
on the controller, **knowledge packs** and the guides administrators approved. In *Manage Jenkins → MajorDome →
Knowledge* an administrator installs a pack from a URL (`https://` or, on a VM without internet, `file://`) and
its SHA-256: a zip of guides (`# Title`, a `keywords:` line, the text) with an optional `pack.json` (`id`,
`title`, `version`, `license`). The same section lists the guides the assistant proposed (`propose_guide`),
to approve or reject.

The packs written for MajorDome are listed there too, to install with a click: their SHA-256 ships with the plugin
(`knowledge/catalog.json`). The first, **build-errors**, covers the errors of Maven, Gradle, npm, Python, Go, Docker
and of the network (proxy, DNS, certificates) found in build logs. Their sources are in `knowledge-packs/<id>/`;
`KnowledgePackFilesTest` checks every guide, builds the zip (always the same bytes for the same files) in
`target/knowledge-packs/` and fails if its SHA-256 is not the one in the catalog. To publish a change: raise the
version in `pack.json` and in the catalog, put the new SHA-256 in the catalog, and attach the zip to a release
tagged `knowledge-<id>-<version>`.

**Semantic search** is on with the local model engine (see above). Otherwise, to turn it on, pull an
embedding model into Ollama (or any server with an OpenAI-compatible `/v1/embeddings`) and enter its name in
*Manage Jenkins → System → MajorDome → Advanced → Embedding model*: a guide close in meaning to the question is
then found even when it shares no word with it. We recommend `granite-embedding:278m` (about 560 MB, Apache 2.0):
of the three we measured it understands Italian best and is the fastest on a CPU (18 ms a question). On our
questions that share no word with the right guide, it lifts the guides the assistant attaches by itself from 12 to
23 of 38 (see [docs/BENCHMARK.md](docs/BENCHMARK.md#semantic-search)). The guides' vectors are kept in
`$JENKINS_HOME/majordome/embeddings/`, so a restart does not compute them again.

## Setup

1. Install the plugin: download `majordome.hpi` from the
   [latest release](https://github.com/SasiMayo1/MajorDome/releases/latest) (its SHA-256 is next to it), then
   *Manage Jenkins → Plugins → Advanced settings → Deploy plugin* and restart Jenkins.
2. *Manage Jenkins → Credentials*: add a **Secret text** with the provider API key (if needed).
3. *Manage Jenkins → System → MajorDome*: choose the provider, model and credential.
4. Grant **MajorDome/Use** to the users who may chat (administrators have it implicitly).

The chat is available at `/majordome` and as a floating button on every page. Replies are streamed
(Server-Sent Events), and the assistant knows which job or build page the user is looking at. Replies
are written on the plugin's own threads, not on Jenkins request threads: a reply keeps going when the
user moves to another page, the chat picks it up again there, and **Stop** interrupts it.

An empty chat offers two or three questions chosen by the page (on a failed build: why it failed, which
tests, what changed), and a build that did not succeed has **Ask MajorDome about this build** in its side
panel: it opens the chat with the question written, not sent.

**How the jobs are doing** (`/majordome/health`, linked from the full-page chat) lists, among the jobs the
user can see, those failing now, those failing most in the last 7 days, tests that fail on and off and
builds that got much slower. It is computed from the builds, with no model call.

With **Explain failed builds in the background** (Manage Jenkins → System → MajorDome, off by default),
a failed or unstable build gets its explanation on its own page before anyone asks: MajorDome calls
`diagnose_build` on that build and the model only explains it. One at a time, only while nobody is
chatting, at most 20 a day (system property `io.jenkins.plugins.majordome.web.PreparedDiagnoses.maxPerDay`);
usage and audit entries name *MajorDome (background)*.

The interface is in English or Italian, following the Jenkins locale; the model answers in the language
the user writes in.

Administrators can set a **monthly token budget** per user and prices per million tokens to estimate
costs. Usage is counted per user and month in `$JENKINS_HOME/majordome/usage.json`; `GET /majordome/usage`
returns the caller's usage, and every user's for administrators. Single users or groups can have their
own budget, one `name = tokens` line each (0 for no limit): a user's line wins, and among groups the most
generous one. Saved conversations of users that no longer exist are deleted once a day, and so are those
unused for a number of days, if the administrator sets one (`conversationRetentionDays`, 0 keeps them).

Administrators can also set a **policy per tool**: *disabled* (never offered to the model, to anyone) or
*four eyes* for tools that change something. With four eyes, a change the user confirms is not run: it
waits in *Manage Jenkins → MajorDome* until a **different** administrator approves it, and then runs as
that administrator, after checking again that they may make it. Requests expire after 24 hours or at a
restart. The same page shows each user's token usage and the latest audit log entries, and checks the
audit log's hash chain.

Configuration as Code (the full guide, with a local model on a VM without GPU and every setting, is
[docs/CONFIGURATION.md](docs/CONFIGURATION.md); the security model is [docs/SECURITY.md](docs/SECURITY.md)):

```yaml
unclassified:
  majordome:
    provider:
      anthropic:
        credentialsId: anthropic-api-key
        model: claude-opus-5-5
        effort: medium
    allowBuildLogs: true
    monthlyTokenBudget: 2000000
    budgetOverrides: |
      release-managers = 0
      alice = 5000000
    conversationRetentionDays: 90
    inputCostPerMillionTokens: 5
    outputCostPerMillionTokens: 25
    toolPolicies:
      - tool: set_node_offline
        mode: FOUR_EYES
      - tool: get_build_log
        mode: DISABLED
```

## Development

Requires JDK 21 and Maven 3.9+.

```bash
mvn verify        # build + tests (add -DforkCount=3 to run test classes in parallel)
mvn hpi:run       # Jenkins with the plugin at http://localhost:8080/jenkins/
mvn test -Pbenchmark -Dmajordome.benchmark.model=qwen2.5:3b   # tool-calling benchmark, see docs/BENCHMARK.md
```

Every build of `main` keeps its `majordome.hpi` for 30 days as the `majordome-hpi` artifact of the CI run
(GitHub login needed). **To release**, push a tag `v<major>.<minor>.<patch>` (e.g. `git tag v0.1.0 && git push
origin v0.1.0`, or create it on GitHub's *New release* page): the Release workflow builds that version, runs
every test and publishes the release with `majordome.hpi` and `majordome.hpi.sha256`.

On Windows, build inside WSL from a clone in the Linux filesystem (e.g. `~/src/MajorDome`), not from
`/mnt/c`: Jenkins tests touch thousands of small files, and across the Windows filesystem the build
is several times slower.

## License

MIT
