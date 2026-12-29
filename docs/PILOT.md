# Running a pilot on a Jenkins at work

A pilot puts MajorDome in front of real pipelines, builds and errors for a few weeks, read only, with a small group
of users, and turns what goes wrong into benchmark cases. This page is the checklist, for whoever runs the pilot and
for whoever manages the Jenkins instance.

## 1. Ask first

The person who manages the instance decides. What to tell them:

- **What MajorDome reads**: what the user asking could read anyway (it acts with their permissions): jobs, builds,
  console logs, test reports, changes, job configurations. Administrators also get the system log, plugins, nodes
  and credential *metadata* (never secrets). Likely secrets in logs and configurations are redacted before the model
  sees them.
- **Where the data goes**: to the local model engine MajorDome installs on an agent (or to the model server named
  in the configuration), and nowhere else. With the model on a machine inside the company network, nothing leaves
  it. Conversations and "wrong answer" reports stay in
  `$JENKINS_HOME/majordome/`.
- **What it cannot do in the pilot**: change anything. In read-only mode the model does not even see the tools that
  change Jenkins (start, stop, configure). Outside the pilot, a change is only ever a proposal that a person confirms.
- **How to stop it**: switch MajorDome off on *Manage Jenkins → System → MajorDome*, or uninstall it (section 7).
  Every admin action is in an audit log with a hash chain (*Manage Jenkins → MajorDome → Audit log*).
- **What it needs**: Jenkins 2.568 or later, Java 17 or 21 (the controller's), and an agent for the model below.

## 2. An agent for the model

MajorDome installs and runs the model by itself (section 4): it needs a **Linux agent** (amd64 or arm64, any
distribution, Alpine included) connected to the controller, not the controller itself (while a model answers it
takes every core). A VM is fine, CPU only.

- **At least 8 GB of free memory and 4 cores** for `qwen2.5:3b` with a 16k context and the embedding model; 8 cores
  make every reply faster. On a CPU, the first question takes about a minute (the prompt is read once), the next
  ones 10 to 40 seconds.
- About **3 GB of disk** under the agent's root directory (`caches/majordome-llama`: the engine and the models).
- A **permanent** agent (a VM connected by SSH or inbound), not one that a cloud such as Docker starts for a build
  and throws away: the models must stay, and the engine must keep running between builds.
- The agent downloads the engine (about 11 MB, from GitHub) and the models (about 2.5 GB, from Hugging Face) once.
  Without internet access, see the internal mirror in the [README](../README.md).
- No port to open: the engine listens on the agent's 127.0.0.1 and the controller reaches it through the agent's
  Jenkins connection.

An Ollama the company already runs works too: on the same page, under *Use an Ollama you installed yourself
instead*, enter its URL instead of installing the engine.

## 3. Install the plugin

Download `majordome.hpi` from the [latest release](https://github.com/SasiMayo1/MajorDome/releases/latest)
(and check it against `majordome.hpi.sha256`: `sha256sum -c majordome.hpi.sha256`), then *Manage Jenkins →
Plugins → Advanced settings → Deploy plugin*, choose `majordome.hpi`, and restart Jenkins.

## 4. Configure it

1. *Manage Jenkins → MajorDome → Local model*: under *Local model engine* choose the agent of section 2 and the
   model `qwen2.5:3b`, and press **Install**. It downloads the engine, the model and `granite-embedding:278m` (for
   the search in the guides), starts them, and switches MajorDome to them: that is the whole configuration of the
   model.
2. *Manage Jenkins → MajorDome → Changes*: **Read only**.
3. *Manage Jenkins → MajorDome → Knowledge*: install the **Build tool errors** pack (one click; without internet
   access, copy `build-errors.zip` from the release and use a `file://` URL with the same SHA-256).
4. *Manage Jenkins → Security*: give **MajorDome/Use** to the pilot's users or group (administrators have it
   already). The others do not see the assistant.

## 5. During the pilot

- Ask what you would ask a colleague: why a build failed, which tests broke and since when, what an error in a
  log means, how to write a step of a Jenkinsfile. In Italian or in English.
- When a reply is wrong, press **Wrong answer** under it and say in a few words what was wrong. It saves the
  reply and the conversation before it (secrets redacted) on the controller, nowhere else.
- Note how long the replies take, and the questions you would have liked to ask but did not.

## 6. From reports to benchmark cases

Reports hold the names of jobs, repositories, hosts and people: **they never go into the public repository**, and
they should not leave the company unless it allows it. Every week or two:

1. *Manage Jenkins → MajorDome → Replies marked as wrong*: download the reports (JSON).
2. **On a company machine**, write `names.txt` with the pilot's names to replace, one per line (jobs, folders,
   repositories, people; `real = fake` to choose the fake one), and run:
   ```bash
   python3 tools/feedback_to_cases.py --names names.txt majordome-feedback-*.json > draft-cases.json
   ```
   URLs, host names, e-mail and IP addresses, home and workspace paths and the reporting user are replaced too.
   The script lists on stderr the words it left that look like names: add the pilot's to `names.txt` and run it
   again. **It does not recognise names of people that have no hyphen: put them in `names.txt`.**
3. Read every draft. Then, for each one worth keeping: point it at a job of the benchmark's fixture (or add a
   similar fake job to it), fill in `language`, `anyOfTools` and `mustMention` with what a right reply contains,
   and move it into `cases.json`.
4. Delete the reports from the controller once they are cases or not useful.

The pilot also says which knowledge packs to write next: the errors that come back in the reports.

## 7. Uninstalling it

In this order: the model engine first, while the plugin is still there to stop it.

1. *Manage Jenkins → MajorDome → Local model*, under *Local model engine*: **Remove (models included)**. It stops
   the engine on the agent and deletes `<agent root>/caches/majordome-llama` (the engine and the models, about
   3 GB).
2. *Manage Jenkins → Plugins → Installed plugins*: **Uninstall** MajorDome, then restart Jenkins.
3. Jenkins keeps a removed plugin's data. To delete it, in `$JENKINS_HOME`:
   - the `majordome/` folder: conversations, "wrong answer" reports, audit log, knowledge packs, embeddings,
     usage statistics (keep a copy of `majordome/audit.jsonl` if the company wants the record);
   - `io.jenkins.plugins.majordome.MajorDomeConfiguration.xml` and
     `io.jenkins.plugins.majordome.local.ManagedLlama.xml`.
4. If they were used: the *Secret text* credential with a cloud provider's API key (*Manage Jenkins → Credentials*),
   and the `majordome:` section of the JCasC file, which would otherwise fail at the next start.

The **MajorDome/Use** permission goes with the plugin; a matrix authorization strategy may keep a harmless
leftover line in its configuration.

If the plugin was uninstalled before the engine was removed, the engine keeps running on the agent until it
reboots (nothing starts it again). On the agent, in its root directory:

```bash
pkill -P "$(cut -d' ' -f1 caches/majordome-llama/llama-server.pid)"; kill "$(cut -d' ' -f1 caches/majordome-llama/llama-server.pid)"
rm -rf caches/majordome-llama
```

MajorDome 0.1 installed Ollama instead, in `caches/majordome-ollama`: the *Local model* page offers to remove it,
or by hand: `kill $(cut -d' ' -f1 caches/majordome-ollama/ollama.pid); rm -rf caches/majordome-ollama`.
