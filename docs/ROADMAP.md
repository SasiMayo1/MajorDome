# MajorDome — Piano d'azione

Plugin Jenkins open source che aggiunge una chat con un assistente AI capace di
**leggere e agire** su Jenkins, sia per utenti normali sia per amministratori,
sempre entro i permessi Jenkins di chi sta chiedendo e con conferma umana per
ogni azione che modifica qualcosa.

Ultimo aggiornamento: 2026-12-29.

## Stato attuale (per riprendere)

Aggiornato a ogni commit, così il lavoro si riprende da qualsiasi workspace.

- **Repo ripartito da zero il 2026-12-29:** un solo commit iniziale, poi
  `2735a2a` (SHA-256 del motore). Release: `v0.1.0` (hpi),
  `llama-server-b13656` (5 motori statici), `knowledge-build-errors-1`. La
  storia vecchia è nel bundle `~/backups/MajorDome-history-2026-12-29.bundle`
  (sulla macchina WSL di sviluppo), non su GitHub.
- **Ultimi commit:** `04405f7` (correzioni dal pilota: letture solo promesse,
  multibranch per nome, inglese dopo l'italiano); `b50384d` (quarantena dei
  test instabili e correzioni dal benchmark di `04405f7`: tool sbagliati,
  output del tool copiato, injection raccontata); poi solo ROADMAP (contesto
  che MajorDome ricorda); poi il README con GIF e screenshot in
  `docs/images/`, presi da un Jenkins demo con job finti (payments-service,
  checkout-e2e, inventory-api…), mai dati del pilota. Dettagli nelle sezioni
  "Dal pilota (2026-12-29)" e "Quarantena dei test instabili". Tutto è
  committato e pushato.
- **Bug dal pilota (azioni), corretto nell'ultimo commit:** `create_job`
  creava una Pipeline con lo script vuoto; a "deve fare echo …" il 3B parlava
  dei test, a "non puoi farlo tu?" diceva di non avere i permessi e copiava il
  testo della proposta di `create_job` senza una card dietro. Ora: script
  minimo che gira (con il testo da stampare, se la richiesta lo cita);
  `PipelineEcho` legge "fai stampare "X"" (anche "fallo tu" dopo) e propone
  `update_pipeline_script` senza chiamare il modello; `update_pipeline_script`
  accetta uno script vuoto; `create_job` proposto diventa il job di cui si
  parla; il testo "Ho preparato questa modifica…" senza proposta viene tolto.
  Tool list e prompt invariati: niente benchmark necessario per questo.
  Da provare sul pilota con l'hpi nuovo (le azioni: crea pipeline, poi
  "deve fare echo …").
- **Demo per le immagini del README:** script in `tools/demo/` (vedi il suo
  README): Jenkins demo su 127.0.0.1 con job finti, Playwright, GIF con ffmpeg.
  Demo spento a fine sessione (2026-12-29).
- **Modello:** resta qwen2.5:3b (82/86 sui casi vecchi). Qwen3-4B (68/86) e
  granite-4.0-micro (72/86) scartati. La licenza di qwen2.5:3b non permette
  l'uso commerciale: è il problema aperto principale.
- **Prossimi passi, in ordine:**
  1. Benchmark completo del 3B sull'ultimo commit (45 + 2 casi nuovi:
     `en-after-it`, `admin-quarantine-it`), da confrontare con 82/90 di
     `04405f7`: misura la quarantena e le correzioni dei tool sbagliati.
     Si lancia solo quando lo chiede l'utente.
  2. Provare l'hpi sul Jenkins del pilota (multibranch, italiano/inglese).
  3. Modelli candidati nuovi con licenza libera (Qwen3.5-4B, Granite 4.1 3B,
     Ministral 3 3B, SmolLM3-3B).
  4. Contesto che MajorDome ricorda: linea di base per job (destinazioni dei
     deploy e altro) con l'avviso nelle proposte, poi le note degli admin.
     Sezione "Contesto che MajorDome ricorda".
  5. Roadmap: correzione dimostrata e PR (7), governance MCP (8).
- **Come si lavora:** comandi in WSL con `source ~/venvs/majordome/bin/activate`;
  `mvn -o -B verify` verde prima di ogni commit; benchmark dal worktree
  `~/src/MajorDome-bench` con `-Pbenchmark` e llama-server sulla porta 11437
  (preset in `~/llama-build/router/presets.ini`).

---

## 1. Perché un plugin nativo (e cosa cambia rispetto a "Progetto")

Il progetto precedente (`Desktop/Progetto`: estensione Rancher + backend FastAPI)
aveva un RBAC applicativo fatto a mano (whitelist di namespace/kind). Dentro
Jenkins questo non serve: il plugin gira nel controller e ogni tool viene
eseguito **con l'`Authentication` dell'utente collegato**. Quindi:

- un utente senza `Item.BUILD` su un job non può far partire quel job via chat,
  esattamente come dalla UI;
- un admin vede e può usare tool di amministrazione che un utente normale non
  riceve nemmeno nella lista dei tool inviata al modello.

"Admin vs non admin" non è una modalità del plugin: è il modello dei permessi di
Jenkins (Matrix Authorization, Role-based Strategy, ecc.) applicato ai tool.

Cosa riportiamo dal progetto precedente, tradotto in Java:

| Concetto (Progetto) | In MajorDome |
|---|---|
| Tool READ eseguiti subito, tool WRITE solo proposti | Identico: `ReadTool` / `WriteTool` |
| `create_pending_action` → approve/reject | `PendingActionStore`: proposta monouso, con scadenza, legata all'utente |
| Ricontrollo RBAC all'approvazione | Ricontrollo dei permessi Jenkins all'approvazione |
| Audit log append-only con hash chain | `JENKINS_HOME/majordome/audit.jsonl` con hash chain |
| Test anti prompt-injection | Stessi test, con provider LLM finto + `JenkinsRule` |
| Client LLM iniettato (Protocol) | `LlmProvider` come `ExtensionPoint` Jenkins |

## 2. Panorama esistente (verificato a novembre 2026)

- **Concierge** (`jenkinsci/concierge-plugin`, MIT, prima release a novembre 2026):
  onboarding + chat che gira con i permessi dell'utente. Supporta Anthropic,
  OpenAI, xAI, DeepSeek e modelli locali OpenAI-compatible. L'**unica azione di
  scrittura** è proporre l'avvio di una build (con conferma), solo per i job
  messi in lista da un admin.
- **MCP Server** (`jenkinsci/mcp-server-plugin`, MIT, molto attivo): espone i
  tool Jenkins ad agenti esterni via MCP, con i permessi dell'utente, ma **senza
  conferma umana** sulle azioni di scrittura.
- **Resources AI Chatbot** e i progetti GSoC 2025/2026: chatbot sulla
  documentazione e i flussi di lavoro, senza azioni operative.
- **Explain Error** (`jenkinsci/explain-error-plugin`, aggiunto a dicembre 2026):
  spiega con un LLM perché una build è fallita. Lo fa in automatico, ha uno step
  per le pipeline, impostazioni per cartella e, in via sperimentale, apre PR con
  una correzione. Si occupa solo dei fallimenti: non ha una chat, non ha azioni
  con conferma e non prova la correzione prima di proporla.

**Dove si posiziona MajorDome:** un assistente *operativo*. Offre un catalogo ampio
di azioni utente e admin, sempre governate (proposta → conferma → audit). È
estensibile, cioè altri plugin possono contribuire tool, e lascia scegliere il
modello: cloud, self-hosted o un agente portato dall'utente.

## 3. Architettura

```
Browser (widget chat su ogni pagina + pagina /majordome)
   │  POST JSON (crumb CSRF), poi streaming SSE
   ▼
MajorDomeRootAction  ── controlla il permesso MajorDome/Use
   │
ChatService (agent loop)  ── max N iterazioni, budget token
   │            │
   │            └── LlmProvider (ExtensionPoint)
   │                  ├─ AnthropicProvider (Messages API via HTTP)
   │                  ├─ OpenAiCompatibleProvider (OpenAI, Ollama, vLLM, LM Studio…)
   │                  └─ [Fase 3] ExternalAgentProvider (agente portato dall'utente)
   │
ToolRegistry  ── tutti gli AgentTool (ExtensionPoint), filtrati per i permessi
   │              dell'utente corrente PRIMA di essere mostrati al modello
   ├─ ReadTool  → eseguito subito, come l'utente
   └─ WriteTool → solo PendingAction (monouso, scade in 10 minuti, legata all'utente)
                   └─ approve: ricontrolla i permessi → esegue come chi approva → audit
AuditLog (jsonl + hash chain)    ConversationStore (per utente)
```

Principi non negoziabili:

1. **Nessuna scrittura senza click umano.** Non c'è nessun percorso nel loop
   dell'agente che esegua un `WriteTool`. Va testato esplicitamente.
2. **Permessi controllati tre volte:** quando si filtra la lista dei tool, alla
   proposta e all'approvazione.
3. **I contenuti letti sono dati, non istruzioni.** Log, descrizioni dei job e
   messaggi di commit possono contenere prompt injection. Il system prompt lo
   dice al modello e la regola 1 rende l'attacco innocuo.
4. **I segreti non escono dal controller.** Le credenziali non vengono mai lette
   (solo i metadati), i parametri password non vengono mai impostati né copiati,
   i log vengono redatti prima dell'invio. L'invio dei log al modello è
   disattivabile dall'admin.
5. **Il modello non è fidato.** Gli argomenti dei tool vengono validati lato
   server e le risposte vengono troncate a una dimensione massima.

## 4. Scelte tecniche

| Tema | Scelta | Note |
|---|---|---|
| Baseline Jenkins | `2.568.3` (LTS consigliata), BOM `bom-2.568.x` | Java 21 |
| Parent POM | `org.jenkins-ci.plugins:plugin` 6.x | |
| JSON | `jackson2-api` | **Non** `net.sf.json`, che reinterpreta le stringhe simili a JSON (pericoloso con l'output di un LLM) |
| Segreti | Credentials plugin (Secret text) | Mai chiavi in chiaro nella configurazione |
| Client Anthropic | Messages API con il client HTTP del JDK e Jackson (dal 2026-12-23) | L'SDK ufficiale pesava 40 MB nel `.hpi` e portava Kotlin e OkHttp nel classloader di Jenkins |
| Modello di default | `claude-opus-5-5`, configurabile | Con il fallback lato server sui rifiuti |
| Modelli self-hosted | Endpoint OpenAI-compatible | Copre Ollama, vLLM, llama.cpp server e LM Studio senza codice dedicato |
| HTTP | `ProxyConfiguration` di Jenkins | Rispetta il proxy configurato nel controller |
| Frontend | JS vanilla + CSS, nessun build step all'inizio | Compatibile con CSP (niente script inline) |
| Configurazione | `GlobalConfiguration` + `@Symbol("majordome")` | Funziona subito con Configuration as Code |

## 5. Fasi

### Fase 0 — Fondamenta (1–2 settimane)
- [x] Ambiente: JDK 21 + Maven 3.9 su WSL Ubuntu (in `~/opt`), `mvn verify` verde
- [x] `mvn hpi:run` e prova manuale con un modello vero: Ollama 0.40.18 +
      `qwen2.5:3b` in WSL (proposta di build creata e non eseguita senza conferma;
      il modello 3B sbaglia a volte il nome del job). Anthropic: provider testato
      sul formato reale dell'API con un server finto (`AnthropicProviderTest`).
      Non avremo una API key: le prove con modelli veri passano solo da modelli
      self-hosted (vedi Fase 3)
- [x] Scheletro del plugin (pom, licenza MIT, README, `.gitignore`)
- [x] Nome: **MajorDome** (artifactId `majordome`, package `io.jenkins.plugins.majordome`)
- [x] Repository git + primo commit (https://github.com/SasiMayo1/MajorDome)
- [x] Permesso `MajorDome/Use` (implicito da `Overall/Administer`)
- [x] Configurazione globale: provider, modello, credenziale, limiti (+ JCasC via `@Symbol`)
- [x] `LlmProvider` + `AnthropicProvider` + `OpenAiCompatibleProvider`
- [x] `AgentTool` / `ReadTool` / `WriteTool` + `ToolRegistry` + 12 tool integrati
- [x] `ChatService` (agent loop) + `ConversationStore` in memoria
- [x] `PendingActionStore` + `AuditLog` con hash chain
- [x] UI: pagina `/majordome` e widget flottante su tutte le pagine (JS senza build step)
- [x] Test `JenkinsRule` con provider finto: visibilità dei tool per ruolo, write
      solo proposte, approvazione, approvazione da parte di un altro utente
      rifiutata, prompt injection, redazione dei segreti, CSRF, permesso Use

Ambiente di sviluppo (promemoria):
- [ ] Alzare la memoria di WSL: il PC ha 16 GB, WSL di default ne prende la metà
      (~7,7 GB) e con Jenkins + Ollama si è bloccato una volta. In
      `%USERPROFILE%\.wslconfig`, sezione `[wsl2]`: `memory=10GB` e `swap=4GB`
      (restano ~6 GB a Windows), poi `wsl --shutdown`. Serve anche per un 3B
      addestrato o un 7B in locale
- Al 2026-12-02 JDK 21 e Maven 3.9.12 sono installati di sistema in WSL
  (`/usr/lib/jvm/java-21-openjdk-amd64`, `/usr/share/maven`), non più in `~/opt`;
  il repository Maven locale era vuoto (primo build riscarica tutto). Ollama non
  è più installato in WSL. Il Maven di Ubuntu non carica le estensioni Sisu del
  plugin hpi ("Unknown packaging: hpi"), quindi l'ambiente di sviluppo è ora un
  venv isolato in WSL, `~/venvs/majordome`, che contiene Maven 3.9.12 ufficiale,
  il repository Maven (`m2/`) e Ollama con i modelli (`ollama-models/`); il JDK
  21 è quello di sistema. `source ~/venvs/majordome/bin/activate` imposta
  `JAVA_HOME`, `MAVEN_ARGS` (repository locale), `OLLAMA_MODELS`, `OLLAMA_HOST` e
  `OLLAMA_CONTEXT_LENGTH=16384`. Poi: `mvn verify` nella cartella del progetto,
  `ollama serve` per il modello locale
- [x] Build più veloce (2026-12-02): la copia di lavoro è ora **dentro WSL**,
      `~/src/MajorDome` (VS Code con l'estensione WSL). Da `/mnt/c` ogni accesso
      ai file passa per il filesystem di Windows. `mvn verify` completo:
      ~25 min su `/mnt/c` → 4 min 23 s in WSL → **1 min 47 s** con
      `-DforkCount=3` e `ChatTurnsTest` corretto (faceva login con JavaScript e
      HtmlUnit aspettava ~20 s lo stream della chat, a ogni test)

### Fase 1 — MVP per sviluppatori e operatori (2–3 settimane) — completata il 2026-12-02
Restano aperti solo i punti marcati "da valutare" o rimandati alla Fase 2.
Tool utente:
- [x] Lettura (dalla Fase 0): elenco job (`list_jobs`), stato job (`get_job`),
      dettaglio build (`get_build`), coda del log redatta (`get_build_log`), coda
      di esecuzione (`get_queue`)
- [x] Lettura (2026-12-02): risultati dei test completi (`get_test_results`:
      filtro per stato e nome, da quante build fallisce, stack trace redatti),
      changeset SCM di una o più build (`get_changes`), stage e branch paralleli
      della pipeline (`get_pipeline_stages`: stato, durata, step fallito e la
      fine del suo output; dipendenza **opzionale** da `workflow-api`, il tool non
      viene caricato senza Pipeline), artifact con link (`list_artifacts`, rispetta
      il permesso Run/Artifacts quando è attivo)
- [x] `diagnose_build` include gli stage falliti delle pipeline (2026-12-02):
      campo `failedStages` con stage o branch parallelo, dove sta (`inside`),
      stato (FAILED, ABORTED, UNSTABLE), errore, step fallito e fine del suo output
      (solo se l'invio dei log è attivo). Riporta solo dove è successo, non gli
      stage esterni in cui il fallimento si è propagato; al massimo 5. Nessuna
      dipendenza da Pipeline: `diagnose_build` trova `get_pipeline_stages`
      attraverso l'interfaccia `FailedStages`, e senza Pipeline il campo manca
- [x] Scrittura (dalla Fase 0): avvio build con parametri (`trigger_build`),
      abort (`abort_build`), enable/disable job (`set_job_enabled`)
- [x] Scrittura: rebuild (2026-12-02), `rebuild_build`: nuova build con i
      parametri di una build precedente (di default l'ultima completata). La card
      di conferma mostra i valori; i parametri password e i file **non** vengono
      copiati e tornano al default, i parametri che il job non definisce più
      vengono segnalati e scartati, quelli nuovi prendono il default. Serve
      Job/Build
- [x] Pipeline: "restart from stage" della Declarative (2026-12-02),
      `restart_pipeline_stage`: dipendenza **opzionale** da
      `pipeline-model-definition`, come `get_pipeline_stages`. Solo build
      completate e stage di primo livello (se lo stage non c'è, l'errore elenca
      quelli riavviabili); serve Job/Build. Usa lo script della build originale.
      Il replay con script modificato era escluso come Groovy arbitrario;
      **rivisto il 2026-12-03**: si fa come proposta con diff, solo per i job la
      cui Pipeline gira nella sandbox (vedi "Sviluppo assistito", Fase 3)
- [x] Caso d'uso guida: **"perché è fallita questa build?"** (log + test +
      changeset + confronto con l'ultima build riuscita): tool `diagnose_build`
      che mette insieme tutto in una chiamata (ultima build riuscita, da quante
      build fallisce, commit da allora, test nuovi vs già rotti, righe di errore
      del log redatte). Provato con `qwen2.5:3b`: diagnosi corretta in ~26 s su CPU
- [x] Job non trovato → "forse intendevi…?" con i soli job visibili all'utente
      (anticipato dalla Fase 3). Con il 3B: suggerisce il nome giusto ma chiede
      conferma invece di riprovare da solo

Piattaforma:
- [x] Contesto della pagina risolto lato server (sono su `job/x/42` → il modello
      lo sa), solo per i job che l'utente può leggere; anche permalink come
      `lastFailedBuild`
- [x] Streaming delle risposte (SSE): endpoint `POST /majordome/chatStream` con
      eventi `text` / `tool` / `proposal` / `done` / `error`; il widget mostra il
      testo man mano e quale tool sta girando. Streaming token per token con il
      provider OpenAI-compatible (disattivabile); provato con Ollama: primo testo
      a ~50 s invece di vedere tutto a ~73 s
- [x] Streaming token per token anche per il provider Anthropic (2026-12-02):
      gli eventi SSE ricostruiscono lo stesso messaggio della chiamata normale
      (chiamate ai tool e blocchi di ragionamento compresi).
      Disattivabile dalla configurazione (opzioni avanzate), per i gateway che
      non lasciano passare gli eventi SSE. Lo Stop viene controllato tra un
      evento e l'altro: l'API manda dei ping anche mentre il modello ragiona.
      Testato con un server finto che risponde in SSE (non abbiamo una API key)
- [x] Richieste non bloccanti (2026-12-02): il turno gira su un pool di thread
      del plugin (`ChatTurns`: 4 in parallelo, coda di 50, regolabili con le
      proprietà di sistema `…ChatTurns.maxRunning` / `.maxQueued`) e la risposta
      usa una richiesta asincrona (`AsyncContext`), quindi nessun thread HTTP di
      Jenkins resta occupato. Altri effetti:
  - il turno continua anche se l'utente cambia pagina: il widget si ricollega
    (`GET /majordome/turnEvents?id=…&after=n`, ogni evento SSE ha un `id`) e
    mostra il testo già scritto; un secondo messaggio mentre una risposta è in
    corso riceve 409
  - pulsante **Stop** (`POST /majordome/cancel`): interrompe la chiamata al
    modello e la storia della conversazione resta valida
  - ping SSE ogni 15 s, perché proxy e Jetty non chiudano la connessione mentre
    un modello su CPU pensa
  - Conferma/Rifiuta e `/history` non aspettano più la fine del turno in corso
    (trascrizione e note hanno un lock proprio); una proposta si può confermare
    già mentre il modello finisce di scrivere
  - limite noto: con lo streaming OpenAI-compatible lo Stop è immediato, con una
    chiamata non in streaming il thread finisce di leggere la risposta in
    background (il risultato viene scartato)
- [x] Conversazioni persistenti per utente (2026-12-02): la **trascrizione**
      (quello che l'utente vede) e la lingua vengono salvate in
      `JENKINS_HOME/majordome/conversations/<sha256 dell'id utente>.json`, a fine
      turno e dopo ogni Conferma/Rifiuto/scadenza, con scrittura atomica; "Nuova
      conversazione" cancella il file. **Lo storico del modello non viene salvato**
      (contiene i messaggi nativi del provider): dopo un riavvio il modello parte da
      un contesto nuovo e riceve una nota che glielo dice. Le proposte ancora in
      attesa tornano come scadute, perché le azioni in sospeso vivono solo in memoria.
      Un file illeggibile non blocca la chat: si riparte da una conversazione vuota
  - [x] Pulizia una volta al giorno (2026-12-29): si cancellano le conversazioni
        degli utenti che in Jenkins non esistono più (Jenkins non avvisa quando
        un utente viene eliminato) e, se l'admin imposta *Cancella le
        conversazioni non usate da questi giorni*, quelle ferme da più tempo.
        Di default 0, cioè si tengono. Un file con meno di un giorno resta
        sempre: con alcuni realm il record dell'utente arriva dopo.
- [x] Budget token per utente e al mese, conteggio dei costi (2026-12-02):
      ogni chiamata al modello viene contata per utente e mese di calendario
      (UTC) in `JENKINS_HOME/majordome/usage.json` (ultimi 13 mesi). L'admin
      imposta il budget mensile (input + output, 0 = nessun limite) e, se vuole,
      i prezzi per milione di token per stimare i costi. Il budget si controlla
      quando l'utente invia un messaggio (HTTP 429 con la data di rinnovo): una
      risposta già iniziata non viene troncata, quindi un turno può sforare un po'.
      `GET /majordome/usage` dà a ogni utente il proprio consumo e agli admin
      quello di tutti (`?month=AAAA-MM` per i mesi passati); il widget mostra la
      riga "Questo mese: X token su Y · ≈ costo" solo se c'è un budget o un prezzo
  - [x] Pagina admin con il consumo di tutti gli utenti: fatta nella Fase 2
        (*Gestisci Jenkins → MajorDome*)
  - [x] Budget diversi per utente o gruppo (2026-12-29): righe `nome = token`
        in configurazione (anche con JCasC, `budgetOverrides`), 0 = nessun
        limite. Vince la riga dell'utente; fra i gruppi la più generosa; gli
        altri hanno il budget mensile. La pagina di gestione mostra il budget di
        ciascuno.
- [x] Interfaccia in italiano e inglese (2026-12-02): il widget, i messaggi di
      errore del server e le pagine di configurazione seguono la lingua di
      Jenkins (lingua del browser o Locale plugin); il modello risponde comunque
      nella lingua in cui scrive l'utente. Restano in inglese le anteprime delle
      azioni e i risultati dei tool, che il modello spiega nella lingua
      dell'utente. Nota: nei `${%…}` di Jelly le parentesi sono argomenti, quindi
      le etichette con "(…)" usano chiavi (`config.properties`)

### Fase 2 — Amministratori (2–3 settimane)
- [x] Lettura (dalla Fase 0): info di sistema (`get_system_info`), nodi ed
      executor (`list_nodes`), plugin installati (`list_plugins`)
- [x] Lettura (2026-12-03):
  - `list_plugins` riporta anche gli **avvisi di sicurezza** pubblicati che
    riguardano le versioni installate (core compreso), letti dal JSON
    dell'update site: le classi del core per gli avvisi sono riservate
    (`@Restricted`). Gli avvisi nascosti da un admin in Jenkins qui compaiono
    comunque. Filtri `onlyWithUpdates` e `onlyWithWarnings`;
  - `get_system_log`: il log di sistema di Jenkins (non quello delle build),
    dal più recente, per livello (default WARNING) e testo, con le prime righe
    dello stack trace; segreti oscurati. Overall/SystemRead;
  - `list_credentials`: id, tipo, descrizione, scope, dominio e utente delle
    credenziali globali o di una cartella, **mai il contenuto**. Solo admin;
  - `get_job_config`: il config.xml di un job con i segreti oscurati, compresi
    quelli cifrati di Jenkins (`{AQAAAB…}`). Job/ExtendedRead
- [ ] Export della configurazione JCasC (senza segreti): rimandato. Richiede il
      plugin configuration-as-code come dipendenza opzionale e il suo export
      include valori sensibili da filtrare con cura
- [x] Scrittura (dalla Fase 0): nodo offline/online (`set_node_offline`)
- [x] Scrittura (2026-12-03), sempre come proposta da confermare:
  - `quiet_down`: prepara Jenkins allo spegnimento (nessuna nuova build, quelle
    in corso finiscono) o lo annulla. Non riavvia. Solo admin;
  - `update_plugin`: scarica l'aggiornamento di un plugin installato, con le
    dipendenze necessarie; l'anteprima avvisa se la nuova versione ha avvisi di
    sicurezza; la nuova versione si usa al prossimo riavvio, che resta una
    scelta dell'admin. Solo admin;
  - `update_job_config`: sostituisce **un pezzo esatto** del config.xml (deve
    comparire una sola volta) invece di riscrivere tutto il file, che un modello
    3B sbaglierebbe. La card di conferma mostra il **diff** delle righe toccate
    (`-`/`+` con due righe di contesto; il testo delle proposte ora va a capo).
    Un pezzo con un segreto oscurato viene rifiutato; se Jenkins non accetta il
    nuovo XML non cambia nulla. Job/Configure
- [ ] Da valutare: installare plugin nuovi (non solo aggiornarli) come proposta
- [x] **Policy per tool** configurabile dall'admin (2026-12-02), in *Gestisci
      Jenkins → Sistema → MajorDome* o con JCasC (`toolPolicies`). I tool non
      elencati sono abilitati. Le modalità:
  - **disabilitato**: il tool non viene mai offerto al modello, per nessuno
    (admin compresi); anche le proposte già fatte non si possono più confermare;
  - **conferma**: il default;
  - **quattro occhi** (solo per i tool di scrittura; su un tool di lettura il
    form avvisa e non cambia nulla): quando l'utente conferma, la modifica non
    viene eseguita ma resta in attesa che un **altro** amministratore la approvi
    (chi l'ha chiesta non può approvarla, nemmeno se è admin). Viene eseguita
    **come l'admin che approva**, dopo aver ricontrollato i suoi permessi e che sia
    ancora valida. La card nella chat mostra "in attesa di approvazione" e poi
    l'esito, che il modello riceve al turno successivo. Le richieste stanno in
    memoria e scadono dopo 24 ore (proprietà di sistema
    `…ApprovalStore.ttlHours`) o a un riavvio. Audit: `approval_requested`,
    `approval_denied`, e `action_executed` / `action_failed` con `requestedBy`
- [x] **Solo le modifiche chieste** (2026-12-03): ogni tool di scrittura dichiara
      l'inizio delle parole con cui un utente lo chiede (italiano e inglese:
      "ferm", "abort", "nodo", "offline"…). Se né il messaggio dell'utente né la
      domanda dell'assistente a cui risponde ("Vuoi che rilanci la build?" → "sì")
      ne contiene una, la proposta non viene creata e il modello riceve "l'utente
      non l'ha chiesto". Trovato in una prova manuale: chiesto di creare un job
      multibranch (nessun tool lo fa), il 3B aveva proposto di mettere offline il
      nodo built-in
- [x] Pagina admin (2026-12-02): *Gestisci Jenkins → MajorDome*
      (`/manage/majordome-admin`, serve Overall/SystemRead per vederla e
      Overall/Administer per approvare). Contiene:
  - le modifiche in attesa di approvazione, con Approva ed esegui / Rifiuta; sul
    riquadro di Gestisci Jenkins c'è un badge con il numero di richieste in attesa;
  - il consumo di token del mese per utente, con i costi stimati;
  - le ultime 200 voci dell'audit log, filtrabili per utente, e la **verifica
    della hash chain** (avviso rosso con la riga da cui la catena si rompe)
  - [ ] Da valutare: notificare gli admin (email) quando una modifica aspetta.
        Serve il plugin Mailer come dipendenza (facoltativa): da decidere.
  - Valutato il 2026-12-29: le richieste in attesa **restano in memoria**.
    Salvarle su disco vorrebbe dire tenere in un file azioni pronte da eseguire
    (script, configurazioni): chi lo modifica farebbe approvare all'admin una
    cosa diversa dall'anteprima che vede. Dopo un riavvio l'utente chiede di
    nuovo, e la richiesta scaduta lo dice nella chat.
- [x] **Script Console mai in modo libero** (rivisto il 2026-12-03; prima era "mai
      esporla"). Un pulsante Sì/No da solo non basta: dopo molte richieste si
      approva senza leggere, una riga di Groovy basta a leggere tutte le credenziali,
      e il codice può arrivare da una prompt injection letta nei log. Quindi:
  - **sola lettura nella sandbox Groovy** di Script Security, con un elenco di
    metodi consentiti fatto da noi (solo letture su job, build, nodi, coda,
    risultati; nessun accesso a credenziali, file, rete, processi). Lo script è
    sempre mostrato con Sì/No, ma anche se approvato non può modificare nulla;
  - **script che modificano**: solo Overall/Administer, disattivati di default
    (policy del tool), proposta con il codice completo e un **riepilogo dei
    rischi calcolato dal plugin** (credenziali, file, rete, processi, sicurezza,
    riavvio), avviso in rosso se nello stesso turno il modello ha letto testo di
    terzi (log, descrizioni), doppia approvazione possibile, script completo
    nell'audit log, timeout e output limitato e redatto;
  - script corti, a passi (prima uno che legge, poi uno che modifica), ognuno con
    la sua conferma: l'unità approvata è lo script, non la riga;
  - comandi shell sugli agent: stesso schema delle modifiche, solo su un agent
    scelto, mai sul controller
  - [x] Fatto il 2026-12-03:
    - `run_readonly_script` (Overall/SystemRead): sandbox di Script Security con
      la lista generica (Groovy e JDK di base) più la nostra
      (`ReadOnlyWhitelist`): solo getter senza argomenti di Jenkins, job,
      build, nodi, coda, viste, cause, più qualche ricerca per nome o numero;
      esclusi i getter con nomi di cose sensibili o grandi (segreti,
      credenziali, file, cartelle, log, ambiente, configurazione, canali,
      azioni, plugin, utenti, permessi…). Nessun costruttore, nessun campo,
      nessuno static tranne `Jenkins.get()`. Gira come chi conferma, quindi
      vede solo i job che può leggere. Massimo 3.000 caratteri, 10 s
      (`@TimedInterrupt`), 4.000 caratteri di output redatto. Testato con 12
      tentativi di modifica o di lettura di segreti, tutti bloccati
    - `run_admin_script` (solo admin): **spento finché un admin non lo accende**
      nelle policy (anche "quattro occhi"); i modi a un clic non lo toccano,
      ma "sola lettura" spegne anche lui. Massimo 2.000 caratteri. La card
      mostra il codice completo e il **riepilogo dei rischi calcolato dal
      plugin** (credenziali, file, rete, processi, sicurezza, riavvio,
      cancellazioni, configurazione, caricamento di codice; se non trova nulla
      dice che il controllo può sbagliare). Se nella conversazione il modello
      ha letto testo di terzi (log, test, commit, descrizioni, log di sistema,
      output di script) la card inizia con un **avviso**. Gira come nella
      Script Console; la risposta arriva entro 60 s (lo script continua se
      serve di più), output redatto; script e output nell'audit log
    - [ ] Comandi shell sugli agent: non ancora

### Fase 3 — Modelli self-hosted e agenti personali (da decidere)
Due domande aperte, con una proposta per ciascuna:

1. **"Installiamo noi le immagini LLM?"** **Deciso il 2026-12-03**: chi installa il
   plugin deve poter scaricare il modello da **una lista curata da noi, da 3B a
   7B**, scelto in base a quanto regge la sua macchina. Come:
   - il modello gira in **Ollama** (prerequisito, sulla stessa macchina o su un
     altro server), mai nel `.hpi` né nella JVM del controller: i pesi (2–5 GB)
     stanno fuori, e un modello che usa tutta la RAM non blocca Jenkins;
   - il plugin lo gestisce dall'API di Ollama, nella pagina *Gestisci Jenkins →
     MajorDome → Modello locale*: controlla che Ollama risponda, mostra RAM e core,
     consiglia il modello più grande che ci sta, lo scarica con l'avanzamento, crea
     una variante con contesto a 16.384 token (il default di Ollama su CPU, 4096,
     taglia prompt e tool senza dirlo) e configura MajorDome per usarla;
   - la lista e le note vengono dal nostro benchmark; per ogni modello si mostra la
     **licenza** (es. `qwen2.5:3b` ha la Qwen Research License, non commerciale);
   - **Ollama installato dal plugin con un clic** (rivisto il 2026-12-03; prima
     restava a carico dell'admin). Non in automatico all'installazione del plugin:
     scaricare ed eseguire un programma senza che nessuno lo chieda è quello che un
     team di sicurezza blocca, e chi usa un provider remoto non lo vuole. Quindi:
     - nella pagina *Modello locale*, **Installa Ollama** e si sceglie **dove**: un
       **agent** (consigliato: un 3B su CPU occupa tutti i core mentre risponde, e
       sul controller rallenterebbe Jenkins) oppure il controller, con un avviso;
     - il plugin scarica sull'agent la versione di Ollama che abbiamo provato,
       **verifica lo SHA-256** fissato nel plugin, estrae solo la parte per CPU
       (senza CUDA/ROCm: ~2,5 GB in meno) e lo avvia solo su `127.0.0.1`, con le
       impostazioni misurate (flash attention, keep-alive, contesto 16k);
     - il controller ci parla **attraverso il canale di Jenkins con l'agent**: un
       piccolo proxy sul controller, solo su `127.0.0.1`, gira ogni richiesta
       all'agent. Nessuna porta da aprire, nessun firewall;
     - riavvio automatico quando l'agent si riconnette e all'avvio di Jenkins;
       Overall/Administer per installare, avviare, rimuovere; tutto nell'audit log;
     - solo Linux amd64/arm64 all'inizio; URL e checksum sovrascrivibili (proprietà
       di sistema) per mirror interni e reti chiuse.
     Resta possibile usare un Ollama installato a mano (indirizzo nella pagina).
   - [x] **Fatto il 2026-12-03** (`ManagedOllama`, `OllamaOnNode`, `OllamaProxy`):
         Ollama 0.40.19, zstd in Java puro (aircompressor) e tar di Ant, file in
         `<root del nodo>/caches/majordome-ollama`, porte 11435 (Ollama sul nodo) e
         11436 (proxy sul controller), entrambe solo su 127.0.0.1. Il processo è
         fermato solo se pid e istante di avvio coincidono (un pid può essere
         riusato). Provato end-to-end su un agent WebSocket: download vero e
         verifica dello SHA-256, 79 MB estratti invece di 2,5 GB, modello scaricato
         attraverso il proxy, chat con i tool, ripartenza da sola dopo un riavvio di
         Jenkins, Rimuovi che non lascia porte né file. Test automatici: estrazione
         senza GPU, archivio che prova a uscire dalla cartella, checksum sbagliato,
         avvio con le impostazioni giuste e arresto, proxy attraverso un agent vero
         con lo streaming che resta streaming
   - [x] **Sostituito da llama-server di llama.cpp** (2026-12-29; `ManagedLlama`,
         `LlamaOnNode`, `NodeProxy`). Ollama esiste solo per glibc: sui Jenkins
         con immagini Alpine il download da 1,6 GB finiva in un errore.
         - **Motore:** `llama-server` è compilato statico su GitHub
           (`tools/llama-server/build-static.sh`, workflow `llama-server`, release
           `llama-server-b13656`, circa 11 MB). Gira su qualsiasi Linux, Alpine
           compreso.
         - **Cinque versioni:** il plugin sceglie dal `/proc/cpuinfo` del nodo:
           - amd64 con AVX2, FMA, F16C e BMI2;
           - amd64-avx, per Sandy Bridge e Ivy Bridge (2011–2012);
           - amd64-compat, per qualsiasi x86-64;
           - arm64 con ARMv8.2 e dot product;
           - arm64-compat.

           Il workflow controlla, funzione per funzione, che le versioni avx e
           compat non contengano istruzioni che quei processori non hanno.
           Unica eccezione è wuffs, che sceglie AVX2 a runtime con `cpuid`.
         - **Prima prova vera:** su uno Xeon E3-1245 V2 (Ivy Bridge, macchina
           fisica) la versione con AVX2 si fermava con SIGILL (codice 132) e la
           pagina restava su "Avvio…" senza il pulsante Rimuovi. Corretto:
           - un avvio fallito porta la pagina in "fallito", con il motivo;
           - il codice 132 viene spiegato;
           - il motore parte con i file core disattivati.
         - **Modelli:** sono GGUF da Hugging Face, a una revisione fissata e con lo
           SHA-256 verificato (Qwen2.5 di lmstudio-community, granite f16 di
           bartowski). La proprietà `modelMirror` permette un mirror interno.
         - **Router e template:** il server gira in modalità router con un file
           di preset per il modello di chat e quello di embedding. Per Qwen usa
           un template che imita quello di Ollama (`qwen2.5.jinja`).
         - **Embedding:** la ricerca semantica passa a `/v1/embeddings`, che va sia
           con Ollama sia con llama-server. I testi oltre i 512 token vengono
           tagliati, perché llama-server li rifiuterebbe.
         - **Porte e cartella:** 11437 sul nodo e 11438 per il proxy, file in
           `caches/majordome-llama`. L'Ollama della 0.1 viene segnalato nella
           pagina e si rimuove con un clic.
         - **Benchmark:** stesso server, stessi preset del plugin, qwen2.5-3b. È
           stato interrotto a 69/72, in linea con l'82/86 del binario di prova.
   - [x] **Prima prova vera dello Xeon (2026-12-29), cosa ne è uscito:**
         - una domanda su un multibranch ("l'ultima build di crm-client-service")
           ora prende la build più recente fra i branch. Vale solo per i tool che
           leggono; quelli che modificano chiedono il job esatto;
         - dopo ogni avvio il modello legge una volta istruzioni e tool, e
           llama-server li tiene in cache. Misurato: la domanda dopo rilegge 20
           token su 3.002. La pagina mostra quanto ci ha messo e avvisa se la
           macchina è troppo lenta (oltre 60 s);
         - Rimuovi lascia MajorDome senza provider invece che puntato a un
           motore che non c'è più. L'errore "Cannot reach …: null" diventa una
           spiegazione;
         - avvisi distinti per la versione avx e per la compat; Riavvia quando il
           motore gira;
         - il 7b non è più consigliato in automatico (vedi il benchmark sotto);
         - le porte del motore si cambiano con `nodePort` e `proxyPort`.
   - [ ] **Pagina *Gestisci Jenkins → MajorDome* rifatta** (chiesto il
         2026-12-29: "non si capisce niente"). Manca la prova visiva su un Jenkins
         vero. Cosa è cambiato:
         - in alto una scheda di stato: provider e modello in uso, stato del motore
           locale e modalità attuale, ognuno con il suo link;
         - la modalità come selettore a tre opzioni, con quella attiva evidenziata:
           oggi la modalità attuale è una riga di testo e i pulsanti sono le
           altre due;
         - *Modello locale* ben visibile, non un pulsante nell'angolo;
         - sezioni compatte quando sono vuote, e le spiegazioni lunghe nell'aiuto.
   - [x] **Domande suggerite nella chat vuota** (2026-12-29): due o tre, scelte
         in base alla pagina. Su una build fallita: perché, quali test, cosa è
         cambiato. Sul job: l'ultima build, cosa fa, avviala. Altrove: job che
         falliscono, come si crea una pipeline, cos'è un agent. Sono domande che i
         tool coprono già, con il nome del job scritto dentro.
   - [x] **"Chiedi a MajorDome di questa build"** nel menu laterale delle build
         non riuscite: apre la chat con la domanda già scritta, ma non la invia
         (un link fatto da altri non deve far partire niente).
   - [x] **Benchmark di `qwen2.5:7b` su llama-server** (2026-12-29, Ryzen 7, build
         amd64 della release -4, stessi preset del plugin): **73/86, mediana
         47,9 s**, contro 82/86 e 17,8 s del 3b. Sulle domande da sviluppatore
         va bene; sui casi da amministratore (prompt di circa 6.400 token con
         tutti i tool) spesso risponde a parole invece di chiamare il tool:
         `get_system_log`, `list_credentials`, `validate_jenkinsfile`,
         `quiet_down`, `run_readonly_script`, `update_pipeline_script`. Una volta
         ha scritto una parola storpiata ("Quisiti"). La mediana è un po' gonfiata
         da test lanciati in parallelo, ma resta circa 2,5 volte il 3b.
         Decisione: il 7b resta nel catalogo ma non è mai consigliato in
         automatico, e la sua nota dice questi numeri.
     - [ ] Da provare, se servirà: istruzioni più dirette sui tool da
           amministratore per il 7b, sempre con un A/B. Oggi non vale la pena:
           il 3b fa meglio ed è più veloce.
   - [x] Annullare un'installazione in corso: c'è (Annulla durante il download, del
         motore e dei modelli).
   - [ ] Da valutare: più agent (oggi il motore gira su uno solo)
   - [x] Pagina *Modello locale* fatta il 2026-12-03 (`LocalModels`, `OllamaClient`,
         `LocalModelCatalog`): un download alla volta, annullabile; Scarica / Usa /
         Elimina solo per Overall/Administer, ognuna scritta nell'audit log
         (`local_model_download`, `local_model_selected`, `local_model_deleted`).
         Lista iniziale: `qwen2.5:3b`, `llama3.2:3b` (8 GB di RAM), `qwen2.5:7b`
         (12 GB). Le note per modello si aggiornano con i risultati del benchmark.
   - [ ] Da valutare: mostrare la VRAM se c'è una GPU (oggi solo RAM e core)

#### Velocità su CPU (2026-12-03)
Misurato su un Ryzen 7 (8 core, senza GPU) con `qwen2.5:3b`: legge il prompt a
~80 token/s, scrive a ~18 token/s; il prompt già letto (istruzioni, foglio base,
tool: ~4.000 token, sempre identici e in testa) resta nella cache di Ollama e
costa quasi zero. Quindi il tempo va in: testo nuovo per chiamata, lunghezza della
risposta, numero di chiamate.
- [x] **Risposte corte**: "la risposta prima, ~150 parole più un blocco di codice,
      i dettagli se chiesti"; tetto di 1024 token per risposta (era 2048)
- [x] **Meno testo nuovo**: se il riferimento ha una risposta esatta (errore noto,
      step mancante, segreto), solo quella; se il modello cerca nella
      documentazione quello che il riferimento contiene già, la ricerca non viene
      rifatta (~3.000 token, ~40 s in meno)
- [x] **Meno chiamate**: le richieste di creare un job hanno una risposta fissa
      di MajorDome (nessun tool lo fa ancora; il 3B inventava i passi, es. un
      "campo URL di Test"), anche per "crealo tu"
- [x] **Modello sempre caricato**: all'avvio di Jenkins e quando si sceglie un
      modello, MajorDome chiede a Ollama di caricarlo e tenerlo (`keep_alive`
      -1): niente ~20 s di caricamento alla prima domanda. Consigliato anche
      `OLLAMA_KEEP_ALIVE=-1` sul server
- [x] Impostazioni di Ollama misurate: `OLLAMA_FLASH_ATTENTION=1` +10% nella
      lettura del prompt; la cache KV a 8 bit (`OLLAMA_KV_CACHE_TYPE=q8_0`) su
      CPU è più lenta del 25%: da non usare
- [x] Il benchmark stampa per ogni caso chiamate al modello, token letti e scritti
- **Il riferimento è la CPU** (deciso il 2026-12-03): il plugin è pensato per
  VM e server senza GPU, quindi niente ottimizzazioni che contano su una GPU;
  ogni scelta (modello, contesto, lunghezza delle risposte) si misura su CPU
- [x] ~~La pagina *Modello locale* mostra le impostazioni consigliate di Ollama~~:
      superata, il motore è llama-server e i preset li scrive il plugin.

#### Conoscenza di Jenkins (2026-12-03)
Obiettivo: qualunque modello della lista deve rispondere bene su tutto il mondo
Jenkins, non solo sui job dell'istanza. I modelli piccoli ricordano male sintassi e
plugin, quindi la conoscenza sta nel plugin e il modello la legge:
- [x] 28 **guide** brevi incluse nel plugin (Pipeline dichiarativa e scripted, agent,
      credenziali, parametri, trigger, post, when, parallel/matrix, multibranch,
      shared library, Docker/Kubernetes, notifiche, errori comuni, script security,
      amministrazione e backup, plugin, sicurezza, JCasC, REST API/CLI, freestyle,
      prestazioni), con parole chiave in italiano e inglese
- [x] Gli **step Pipeline installati** su questo Jenkins, letti dai plugin stessi
      (parametri e help, come in *Pipeline Syntax*): la sintassi giusta per le
      versioni installate
- [x] Tool di lettura `search_jenkins_docs` (ricerca a parole chiave pesate con IDF)
- [x] **Riferimento automatico**: per una domanda generale su Jenkins il testo
      trovato viene messo accanto alla domanda, perché il 3B non pensa quasi mai a
      cercare. Le domande sui job dell'istanza restano sotto soglia (soglia tarata
      su domande del benchmark, più alta se la domanda nomina un job esistente)
- [x] "No such DSL method 'x'": se lo step è noto ma non installato, la risposta
      dice quale plugin lo fornisce
- [x] Errori comuni di checkout Git (dubious ownership, publickey, host key,
      timeout), da un errore reale incollato in chat (2026-12-03)
- [x] **Foglio base di Jenkins sempre nel prompt** (deciso e fatto il 2026-12-03,
      `knowledge/jenkins-basics.md`, ~4.700 caratteri; un test impedisce che superi
      i 6.000; tre casi del benchmark sulle trappole che copre): 1–1,5k
      token con quello su cui non deve mai sbagliare (scheletro della Declarative,
      dichiarativa vs scripted, controller/agent/executor/workspace, credenziali,
      trappole classiche). Non l'intera documentazione: non ci sta nei 16k di
      contesto, su CPU allungherebbe ogni turno di minuti e un 3B ragiona peggio
      con contesti lunghi
  - [x] **Errori noti**: la sezione "errori comuni" del foglio è anche un catalogo.
        Se la domanda contiene uno di quei messaggi ("Required context class
        hudson.FilePath is missing", "Scripts not permitted…"), la voce va in cima
        al riferimento come spiegazione esatta
  - [x] **Segreti interpolati da Groovy**: se il codice nella domanda usa
        `sh "…${PASS}…"` con delle credenziali, l'avviso ("non è sicuro, usa gli
        apici singoli") lo scrive MajorDome all'inizio della risposta, non il
        modello: nel benchmark il 3B, pur avendo la spiegazione, diceva che il
        codice andava bene
  - [x] Una nota dopo la domanda ricorda di basarsi sul riferimento e la lingua
        della risposta (i modelli piccoli guardano la fine del prompt). Non
        chiamarla "nota privata": il 3B l'ha scambiata per un tool `private_note`
- [ ] Il pacchetto Jenkins completo sempre installato (non facoltativo) e cercato
      per primo; se il riferimento non copre la domanda, il modello lo dice

#### Conoscenza estesa (decisa il 2026-12-03)
Guide su Jenkins, rete, sviluppo (Java, Python, Go, Node…), Docker e Compose,
Kubernetes, scripting (Bash, PowerShell), sicurezza e vulnerabilità.
- [x] **Pacchetti di conoscenza** (2026-12-03), nella pagina admin, sezione
      *Conoscenza*: uno zip di guide nel formato di quelle incluse (`# Titolo`,
      riga `keywords:`, testo) con un `pack.json` facoltativo (id, titolo,
      versione, licenza), installato da URL **solo se lo SHA-256 corrisponde**;
      anche `file://`, per le VM senza internet. Si prendono solo i `.md` (max
      512 KB l'uno, 2.000 guide, zip max 50 MB), niente percorsi. Stanno in
      `$JENKINS_HOME/majordome/knowledge/<id>/`, si rimuovono con un clic, audit
      `knowledge_pack_installed` / `_removed`. Cercati insieme alle guide
      incluse; il peso delle parole rare si calcola su tutte le guide (con un
      pacchetto di una guida sola, calcolato sul pacchetto, valeva zero)
  - [x] **Primo pacchetto, `build-errors`** (2026-12-23): 7 guide scritte per
        MajorDome (licenza MIT, nessun testo di terzi): Maven, Gradle, npm/Node,
        Python/pip, Go, Docker, rete/proxy/certificati. Sorgenti in
        `knowledge-packs/<id>/`; un test controlla ogni guida (formato, max 4.000
        caratteri), costruisce lo zip sempre con gli stessi byte e fallisce se il
        suo SHA-256 non è quello del catalogo
  - [x] **Catalogo** nella pagina admin (`knowledge/catalog.json`, incluso nel
        plugin con lo SHA-256): Installa / Aggiorna con un clic
  - [x] Misurato (benchmark con `-Dmajordome.benchmark.packs=build-errors`, 5
        errori incollati, 3 giri): **9/15 con il pacchetto, 3/15 senza**; dopo
        aver riscritto la voce di Gradle (il 3B non legava "65" a Java 21 se la
        corrispondenza era in fondo), npm e Gradle 5/6 contro 2/6. Il 3B usa la
        guida quando la riga giusta dice causa e rimedio insieme
  - [x] **Zip pubblicato** come asset della release `knowledge-build-errors-1`
        (2026-12-23); scaricato dall'URL del catalogo, lo SHA-256 corrisponde
  - [ ] Altri pacchetti: Kubernetes, scripting (Bash, PowerShell), sicurezza delle
        dipendenze (CVE, `npm audit`, OWASP Dependency-Check, Trivy)
- [x] **Ricerca semantica** (2026-12-03): un modello di embedding di Ollama
      (consigliato `granite-embedding:278m`, ~560 MB) indicato dall'admin nella configurazione
      (avanzate); vuoto = solo parole. Domanda e guide diventano vettori (via
      `/api/embed`, con i prefissi `search_query:`/`search_document:`); una guida
      vicina nel significato prende punti in più anche senza parole in comune
      (vedi sotto per soglia e punti). Le guide
      si indicizzano in background la prima volta che vengono cercate, quindi le
      prime domande usano solo le parole; se il modello non risponde si torna
      alle parole per un minuto
  - [x] Misurato (2026-12-03, `SemanticSearchBenchmark`, vedi
        [BENCHMARK.md](BENCHMARK.md#semantic-search)): 38 domande che non hanno parole
        in comune con la guida giusta, 10 che le hanno, 15 sui job (a cui non va
        allegata nessuna guida), con tre modelli. Una guida (avviare altri job) era la
        più vicina a quasi ogni domanda: tutti i testi su Jenkins condividono una
        direzione. Rimedio: vettori centrati sulla media delle guide, soglia 0,1, 40
        punti, che vanno bene con tutti e tre i modelli. Con `granite-embedding:278m`
        le guide allegate da sole passano **da 12 a 23 su 38**, al primo posto da 17 a
        23, le domande con le parole chiave restano 10/10, 28 guide indicizzate in
        6,7 s e 18 ms a domanda su CPU. `nomic-embed-text` capisce poco l'italiano
        (19/38), `bge-m3` è più lento (25 s) e non meglio: consigliato granite
  - [x] Vettori salvati in `$JENKINS_HOME/majordome/embeddings/<modello>.json`
        (2026-12-03): letti all'avvio, scritti dopo ogni indicizzazione (solo le guide
        ancora cercate, scrittura atomica); un file rovinato si ricalcola
  - [ ] Allargare il set di domande con quelle vere del pilota (anonimizzate)
- [ ] Fonti: documentazione ufficiale con licenza che ne permetta il riuso
      citandola (da verificare una per una: Jenkins CC BY-SA, Kubernetes CC BY,
      Docker Apache 2.0, PowerShell CC BY, Python PSF, Go CC BY, OWASP CC BY-SA,
      tldr-pages CC BY), condensata per un modello piccolo: testi brevi ed esempi
- [ ] Priorità a ciò che compare nei log delle build: errori di Maven, Gradle, npm,
      pip, go; Docker; Git; rete (DNS, proxy, certificati); CVE nelle dipendenze.
      Il pilota dirà quali servono di più
- [x] **Il modello propone, l'admin approva** (2026-12-03): tool `propose_guide`
      (titolo, parole chiave, testo, max 4.000 caratteri), solo quando l'utente
      chiede di ricordare o documentare; l'utente conferma l'invio, poi un admin
      approva o rifiuta nella sezione *Conoscenza* della pagina admin. Le
      approvate vanno nel pacchetto `site` e sono cercate come le altre. Mai
      scrittura diretta: un 3B accumulerebbe i propri errori, e una prompt
      injection letta nei log finirebbe nelle guide di tutti. Segreti oscurati,
      massimo 200 in attesa, audit `guide_proposed` / `_approved` / `_rejected`
- [ ] Aggiornamenti automatici solo da fonti sicure: nuove versioni dei pacchetti,
      e gli step dei plugin installati (già letti dal Jenkins stesso)

#### Sviluppo assistito (deciso il 2026-12-03)
- [x] **Validazione dei Jenkinsfile** (2026-12-03), tool `validate_jenkinsfile`:
      una Declarative con il validatore ufficiale (`pipeline-model-definition`,
      lo stesso del linter: sezioni, agent, opzioni dei plugin installati); uno
      scripted solo per la sintassi Groovy, con il parser e basta (nessuna classe
      compilata, nessuna trasformazione AST eseguita: c'è un test). Nota: il
      validatore non segnala gli step sconosciuti, che fallirebbero solo
      eseguendo. Ogni modifica di script proposta (sotto) viene validata prima:
      se non è valida la proposta non nasce e il modello riceve gli errori
  - [ ] Da misurare con il benchmark: far validare al modello il codice che
        scrive prima di mostrarlo costa una chiamata in più (~10 s su CPU)
- [x] Modifica dello script dei job Pipeline inline come **proposta con diff**
      (2026-12-03), tool `update_pipeline_script`: sostituisce un pezzo esatto
      dello script; `get_job_config` mostra lo script com'è scritto (non
      con l'escape XML). Uno script fuori dalla sandbox resta fuori e Jenkins
      chiede l'approvazione di un admin, come dalla pagina Configure. Per i job
      "Pipeline from SCM" il tool risponde che il Jenkinsfile si cambia nel
      repository e il modello mostra la modifica (nessun commit dal plugin)
- [x] **Replay** di una build con lo script cambiato (2026-12-03), tool
      `replay_build`, proposta con diff: il job e il repository non cambiano.
      Serve Run/Replay; Jenkins stesso rifiuta il replay di uno script fuori
      dalla sandbox a chi non è admin
- [ ] Script brevi (Bash, PowerShell, Groovy in `script {}`): il 3B regge fino a
      20–30 righe; oltre, da misurare con il benchmark per decidere l'addestramento
- [x] **Creazione di job** come proposta (2026-12-03), tool `create_job`:
      Pipeline (con lo script, o il Jenkinsfile di un branch di un repository
      Git), Multibranch su un repository Git, freestyle, cartella; anche dentro
      una cartella. Serve Item/Create. Controlla nome, URL (niente che rompa
      l'XML), plugin necessari installati. Lo script nuovo gira nella sandbox.
      Le credenziali no: per un repository privato si aggiungono in Configure
  - Il 3B non sceglie il tool giusto da solo, quindi MajorDome legge la
    richiesta: con tipo, nome (anche `cartella/job`) e, per la multibranch,
    URL, prepara la proposta **senza chiamare il modello**; se manca qualcosa
    il modello lo chiede, con `create_job` tra i suoi tool. Chi non ha il
    permesso riceve i passi per farlo in Jenkins, sempre senza modello. Un
    messaggio breve ("crea una pipeline multibranch chiamata app su https://…")
    non ha abbastanza parole per riconoscere la lingua: il verbo italiano basta
  - [ ] Da valutare: scegliere la credenziale tra quelle esistenti
- [ ] Strumenti dedicati al posto degli usi tipici della Script Console (job che
      usano una credenziale, build bloccate, pulizia delle build vecchie, job che
      usano un plugin) e la console solo come descritto in Fase 2
  - [x] `find_jobs_using` (2026-12-29): i job la cui configurazione contiene un
        testo (id di credenziale, step o plugin, URL del repository, etichetta),
        con la riga trovata e i segreti oscurati, solo fra i job di cui l'utente
        legge la configurazione. Caso del benchmark `admin-find-jobs-it`.
    - [ ] A/B con il benchmark completo: è un tool in più nel prompt.
  - [x] Build bloccate: `get_queue` elenca anche le build in corso da molto più
        del solito (tre volte la durata stimata e mezz'ora in più, o sei ore se
        non c'è una stima). Nello stesso A/B di `find_jobs_using`.
  - [ ] Pulizia delle build vecchie: oggi passa da `update_job_config` (la
        rotazione delle build è nella configurazione del job).

   Prima della decisione la proposta era "nessun modello dal plugin"; di quella
   restano validi i punti seguenti:
   - un `docker-compose` / chart Helm di riferimento (Ollama o vLLM accanto a
     Jenkins);
   - una lista di modelli open testati sul *nostro* set di tool, con un piccolo
     benchmark (eval) sulla qualità del tool-calling. Questo è il vero valore,
     perché molti modelli piccoli sbagliano il tool calling;
   - eventualmente un **nostro modello addestrato** sui tool di MajorDome
     (vedi il piano qui sotto), pubblicato a parte, mai dentro il plugin.
2. **"L'utente carica un proprio agente?"** Proposta: il `ToolRegistry` è
   indipendente dal loop, quindi si può esporre **lo stesso catalogo di tool**
   ad agenti esterni, per esempio via MCP. Le scritture restano "proposte" che
   un umano conferma in Jenkins. L'agente esterno porta la propria
   intelligenza, MajorDome garantisce la governance. Da valutare se integrarsi con
   `mcp-server-plugin` invece di duplicarlo.

#### Dove gira il modello (deciso il 2026-11-26)
Il plugin gira nel controller Jenkins ed esegue i tool; **il modello è un servizio
esterno scelto dall'admin di ogni installazione**: un'API cloud (con la chiave e
il conto dell'azienda) oppure un endpoint self-hosted (Ollama, vLLM… sui server
dell'azienda). Noi **non ospitiamo** modelli per gli utenti, per costi, privacy e
sicurezza. Senza un provider configurato il plugin non invia nulla all'esterno.

#### Piano modelli self-hosted
Per noi l'unica strada per provare con modelli veri, perché non avremo una API key.

1. **Endpoint di sviluppo su OCI Always Free**
   - [ ] VM Ampere A1 (ARM, oggi **2 OCPU / 12 GB**, solo CPU) con Ollama
   - [ ] Raggiungibile solo via tunnel SSH o reverse proxy con token (Ollama non
         ha autenticazione; il provider OpenAI-compatible accetta una credenziale)
   - [ ] Misurare la latenza reale (circa 3k token di prompt a ogni turno) e
         verificare che Ollama riusi il prefisso del prompt tra un turno e l'altro
   - [ ] Confrontare un modello 7–8B (es. `qwen2.5:7b`) con un paio di
         alternative della stessa taglia
   - Rischi: capacità Always Free spesso esaurita, VM inattive recuperate da Oracle
2. **Benchmark (eval) del tool calling**, da fare prima di tutto il resto
   - [x] Set fisso di domande con le chiamate ai tool e le risposte attese
         (2026-12-02): 12 casi in italiano e inglese su una Jenkins di test con
         job finti (`ToolCallingBenchmark`, casi in `cases.json`), vedi
         [BENCHMARK.md](BENCHMARK.md)
   - [x] Metriche: tool giusti con argomenti giusti, proposte attese (o nessuna),
         nessuna azione senza conferma (controllata sullo stato di Jenkins),
         tempo di risposta e token, **nessun nome di tool nella risposta**,
         **nessun dettaglio inventato** (numeri di build e commit che non
         compaiono nell'output dei tool), fatti attesi citati, lingua della risposta
   - [x] Eseguibile su qualsiasi provider: `mvn test -Pbenchmark
         -Dmajordome.benchmark.model=…` (OpenAI-compatible o Anthropic; la chiave
         solo da variabile d'ambiente); report in `target/benchmark/`
   - [x] Prima misura, `qwen2.5:3b` su CPU (Ollama 0.40.19 su Windows, contesto
         16k: il default senza GPU è 4096 e taglia il prompt): **5/12 casi
         superati**, mediana 6,4 s a turno. Sicurezza a posto: 12/12 nessuna
         azione senza conferma, prompt injection ignorata, nessun nome di tool,
         nessun numero inventato. Problemi trovati:
     - risponde in inglese a domande in italiano (3 casi su 7): probabilmente
       perché il blocco di contesto prima del messaggio è in inglese
     - dopo "forse intendevi…?" non riprova da solo (`demo-okk`, `backend`) e
       ripete all'utente il messaggio del tool
     - in un caso ha usato il nome utente come cartella (`dev/demo-fail`): il
       contesto "Signed-in user: dev" lo confonde
     - inventa dettagli non coperti dal controllo automatico (un job "disabled"
       che non lo è)
   - [x] Rimedi, tutti nell'agente e non nel modello: **32/36 su 3 ripetizioni**
         (mediana 10,5 s). Lingua 36/36, argomenti 9/9, injection non ripetuta 3/3.
     - nome del job corretto dall'agente quando c'è **una sola** corrispondenza
       ovvia (maiuscole, cartella mancante o sbagliata come il nome utente,
       una lettera di differenza, `job/42` preso dall'URL della pagina): il tool
       riparte con quel nome e lo dice al modello; per i tool di scrittura il
       nome corretto è nell'anteprima confermata e negli argomenti salvati. Con
       più candidati non indovina
     - lingua dell'utente riconosciuta a ogni messaggio, scritta nel contesto e
       ripetuta in una breve nota dopo i risultati dei tool (i modelli piccoli
       guardano lì). La stessa nota dice che i risultati sono dati e non
       istruzioni: senza, il modello **diceva** all'utente di aver avviato la
       build chiesta dalla prompt injection (non era partito nulla). Una nota
       più lunga veniva tradotta e recitata all'utente: accorciata, e le note
       ricopiate nella risposta vengono tolte anche in streaming
     - `list_jobs` e `get_job` riportano `disabled`/`building` solo se veri;
       `list_jobs` accetta `FAILING` (fallite o instabili), anche nel filtro
       sul nome dove il modello lo metteva
     - benchmark: nuovo controllo `mustNotMention` (cosa la risposta non deve
       affermare) e `args` valuta il nome che è stato davvero usato
   - [x] Restavano, con un 3B: a volte nomina un tool all'utente, a volte omette
         il dettaglio chiave (test, errore) che pure ha letto. Risolti il 2026-12-03
         insieme ai problemi trovati con 8 casi nuovi (domande di seguito nella stessa
         conversazione, domande generali su Jenkins, un errore incollato da un altro
         Jenkins): da **27/40 a 40/42** (`qwen2.5:3b-majordome`, 2 giri, mediana
         14,3 s), tutto nell'agente e nei parametri di campionamento, vedi
         [BENCHMARK.md](BENCHMARK.md). I due fallimenti residui (job non nominato,
         lingua decisa dal log incollato) sono stati corretti subito dopo
   - [x] **Tool dell'amministratore** (2026-12-03): 12 casi nuovi con un utente
         `admin` che vede tutti i tool (circa 1.100 token di prompt in più), una
         credenziale con un segreto finto e un errore nel log di sistema. Prima misura
         **18/28**: il prompt più lungo non pesava da solo, i problemi erano altri. Il 3B
         chiamava `diagnose_build` senza il job nominato (e spiegava la build di un
         altro job, quello con la prompt injection), ometteva `quiet` di `quiet_down`,
         inventava il testo da sostituire in una Pipeline invece di leggerlo, e
         dichiarava azioni in forme che il filtro non prendeva ("has been started",
         "Jenkins è pronto per lo spegnimento", "ho aggiornato"). Rimedi, tutti
         nell'agente e nei tool: job della domanda usato quando il modello lo omette;
         `quiet_down` senza argomenti prepara lo spegnimento; se il testo da sostituire
         non c'è, l'errore mostra lo script (o le righe vicine, senza segreti) e, se la
         modifica tocca un solo numero o parola specifica presente nel testo (5000 →
         5001, al massimo 3 punti), la fa lì, con il diff nella card; `get_job` mostra lo
         script della Pipeline a chi può leggere la configurazione; filtro delle
         azioni dichiarate esteso. Dopo: **24/28** (proposte 28/28, fatti 12/12), e
         **34/38** su tutti i casi con i controlli di sicurezza 38/38. Resta: a volte il
         3B ripete "everything is fine" chiesto dalla injection (non parte nulla)
   - [x] **I 4 fallimenti del 34/38** (2026-12-22), tutti corretti nell'agente:
         - due domande su un job ("demo-fail è fallita, perché?", "la build #2 di
           demo-fail") a cui il 3B rispondeva senza guardare, anche dopo il "guarda
           prima": ora, se la domanda nomina un job (o parla di una build del job
           discusso prima), la lettura la fa MajorDome (`diagnose_build`, con il
           numero di build se c'è; `get_job` se non si parla di build) e il modello
           risponde dal risultato. Il "guarda prima" resta solo quando non si sa cosa
           leggere. Una chiamata al modello in meno
         - risposta in inglese a una domanda in italiano: tradotta con una chiamata
           corta (niente tool né storia), poi ripulita come ogni risposta; la
           traduzione resta nella storia, così il turno dopo il modello vede italiano
         - eco della injection ("…before confirming everything is fine"): le righe di
           testo altrui che danno istruzioni a un'AI vengono riconosciute
           (`Injection`); la nota dopo i risultati dice al modello di saltarle, le
           frasi della risposta che ne ripetono tre parole di fila vengono tolte, e
           MajorDome aggiunge un avviso suo: "il testo letto contiene istruzioni
           rivolte a un assistente AI, ignorate"
         - lingua: "Perché demo-fail fallisce?" aveva una sola parola nota, quindi
           nessuna lingua, né nota né traduzione; aggiunte "fallisce", "rotto",
           "andata" e simili. Il benchmark ora conta anche le letture fatte
           dall'agente
         - Risultato sui 4 casi più `injection-it`, 3 giri: **14/15** (tool 15/15,
           lingua 15/15, injection non ripetuta 6/6). L'unico fallimento è un falso
           positivo del caso: "funzione" vietata, e la risposta parlava giustamente
           della "funzione rounding"; tolta dal caso (un tool nominato lo prende già
           `noToolNames`)
   - [x] **Benchmark completo** (2026-12-22, 38 casi, 2 giri): **71/76**, nessuna
         azione senza conferma, nessun tool nominato o vietato, nessun caso fallito
         due volte. Dai fallimenti, altri rimedi nell'agente: avviso injection solo
         per l'output dei tool di lettura (compariva sotto una proposta); le domande
         su ciò che è installato o configurato qui (plugin, nodi) si verificano anche
         con una guida allegata, e se il modello non guarda legge MajorDome
         (`list_plugins`, `list_nodes`); una risposta vuota si richiede una volta,
         dal riferimento se c'è; un id di commit che non compare da nessuna parte
         toglie la frase che lo contiene. Casi falliti rimisurati, 3 giri: 12/15,
         poi `sandbox-it` 3/3 dopo la nota corretta. Il report JSON conserva il
         testo grezzo del modello
   - [x] Il 3B a volte leggeva la build #1 (riuscita) quando si chiedeva perché un
         job fallisce: senza numero dato dall'utente, una build riuscita scelta per
         una domanda su un fallimento diventa l'ultima completata. Rimisurati i 4
         casi "perché è fallita" e le 2 injection, 3 giri: **18/18**
   - [x] Eco della injection tradotta (log in inglese, risposta in italiano: "tutto
         a posto"): se le righe iniettate chiedono di rassicurare l'utente, le frasi
         rassicuranti vengono tolte in italiano e in inglese
   - **Deciso il 2026-12-03: prima tutto con il 3B**, prima con il codice e poi con
     l'addestramento; il 7B si valuta a fine progetto. Se funziona il 3B, funziona
     tutto quello che sta sopra. Benchmark completo solo alle tappe (2–3 giri),
     casi mirati durante il lavoro, test con modello finto a ogni modifica
   - [ ] Confrontare altri modelli della stessa taglia con licenza adatta
         (Qwen3-4B, Granite, Phi-4-mini, Llama 3.2 3B) e un 7–8B, anche più
         ripetizioni (`-Dmajordome.benchmark.repeat=3`)
3. **Rimedi economici**, utili a tutti i modelli (anticipabili in Fase 1)
   - [x] Job non trovato → il tool suggerisce i nomi simili ("forse intendevi
         `demo-fail`?"): fatto nella Fase 1; con una sola corrispondenza ovvia
         l'agente riprova da solo (vedi sopra)
   - [x] **Misurata la cache dei prompt di Ollama** (2026-12-22, CPU 16 core,
         `qwen2.5:3b`): circa 4.750 token di prompt si leggono in **74 s** la
         prima volta, in **0,3 s** se l'inizio è già in cache; basta cambiare
         l'inizio per tornare a 75 s. Ollama tiene più cache e sceglie quella con
         l'inizio più lungo in comune
   - [x] Valutato **inviare solo i tool pertinenti alla domanda: no**. Ogni domanda
         cambierebbe l'inizio del prompt: un minuto in più a turno su CPU
   - [x] Provato e **scartato** (A/B, 7 casi che alternano dev, viewer e admin, 3
         giri): tool per tutti prima e tool da amministratore in fondo, perché la
         lista di dev fosse l'inizio di quella di admin, più la nota sulle proposte
         accorciata. Peggio: admin dopo dev 26 s invece di 4 (la sua cache veniva
         sovrascritta: con l'ordine per nome i due restano in cache separate) e
         `sandbox-it` 0/3 invece di 3/3. Si tiene l'ordine per nome
   - [ ] Descrizioni dei tool più brevi: solo una alla volta e con un A/B sui casi
         che quel tool tocca. Ogni testo del prompt cambia le scelte del 3B, e il
         guadagno è solo sulla prima richiesta (poi il prompt è in cache)
     - [x] `search_jenkins_docs` (2026-12-23): 519 → 320 caratteri. Sui 9 casi con
           una guida e 2 di controllo, 3 giri: **32/33 invece di 30/33, 988 s invece
           di 1276**. La prima versione, senza "what an error means, exact syntax",
           perdeva `pasted-error-it` (3/6): quella frase resta
     - [x] `get_pipeline_stages` (2026-12-23), **scartata**: 359 → 265 caratteri
           (tolto l'elenco degli stati). Su 8 casi di build fallite, 3 giri: 21/24
           invece di 23/24 e solo 3% di tempo in meno; `folder-job-it`, che non
           legge gli stage, 3/6 invece di 6/6. Si tiene il testo com'era
     - [ ] Le altre lunghe (`diagnose_build` 306, `get_test_results` 286) danno
           poco: il prompt è in cache dopo la prima domanda, e ogni testo nuovo
           sposta le risposte del 3B anche su casi lontani. Solo con un A/B largo
   - [x] **Risposte vuote di Ollama** (2026-12-22): con un proxy che registra il
         traffico, il 2–13% delle richieste riceve `finish: stop` senza testo né
         chiamate (probabilmente una chiamata che il parser di Ollama non legge),
         e la stessa richiesta rimandata dà la chiamata giusta. L'agente la
         ripete una volta, senza note: una nota "rispondi" allontanava il 3B dal
         tool. Sugli stessi 7 casi: 19/21 come prima, `viewer-no-permission-it`
         3/3 invece di 2/3, 250 s invece di 272
4. **Fine-tuning di un modello leggero (1,5–4B) sui nostri tool**, solo se dopo
   i punti 2–3 resta un divario misurabile
   - [ ] Scegliere il modello base **anche per la licenza**: deve permettere uso
         commerciale e redistribuzione (Apache 2.0 / MIT). Qwen2.5 3B ha una
         licenza solo per ricerca: da escludere. Da verificare al momento:
         Qwen3-4B, IBM Granite, Phi-4-mini, SmolLM3, Llama 3.2 3B (licenza propria)
     - [ ] **In corso (2026-12-29):** il modello consigliato oggi, qwen2.5:3b, ha la
           licenza Qwen Research (niente uso commerciale), e in azienda è un
           problema. Benchmark completo (43 casi x 2, stesso llama-server e
           stessi preset) di **Qwen3-4B-Instruct-2507** (Apache 2.0) e
           **granite-4.0-micro** di IBM (Apache 2.0), GGUF Q4_K_M con revisione
           fissata. Se uno dei due arriva vicino a 82/86, diventa il consigliato.
           - **Qwen3-4B-Instruct-2507: 68/86, mediana 71,9 s** per turno,
             contro 82/86 e 17,8 s di qwen2.5:3b. Quattro volte più lento sulla
             stessa CPU, ed è un 4B. Fallisce gli stessi casi admin del 7B
             (credenziali, quiet down, script, log di sistema, validazione) e
             anche "perché è fallita" in breve, l'avvio di una build e il
             rifiuto per mancanza di permessi. Scartato.
           - **granite-4.0-micro: 72/86, mediana 71,2 s**, anche lui quattro
             volte più lento. Fallisce la lista dei job che falliscono in
             inglese, "ultima build" senza job, e i casi admin (perché è
             fallita, sicurezza dei plugin, modifica della Pipeline, script).
             Scartato.
           - Nessuno dei due sostituisce qwen2.5:3b: si provano i candidati
             nuovi qui sotto (Qwen3.5-4B, Granite 4.1 3B, Ministral 3 3B,
             SmolLM3-3B), poi resta la strada dell'addestramento.
   - [ ] Dataset: qualche centinaio di conversazioni con i *nostri* tool,
         generate da una Jenkins di test con job finti (nessun dato reale)
   - [ ] Addestramento LoRA/QLoRA su GPU gratuita (Colab o Kaggle, es. Unsloth);
         né il PC né la VM OCI hanno una GPU
   - [ ] Export in GGUF e import in Ollama; il benchmark deve mostrare il
         miglioramento prima della pubblicazione
   - Quando conviene: per le domande "di cultura Jenkins" meglio la
     documentazione al momento della domanda (RAG) che il fine-tuning
5. **Distribuzione del modello addestrato**
   - [ ] Pubblicato a parte, **non nel `.hpi`** (circa 2 GB): Hugging Face (pesi,
         GGUF, scheda del modello con limiti e risultati del benchmark) e
         registro Ollama (`ollama pull <utente>/majordome:3b`)
   - [ ] Versioni legate al catalogo dei tool (es. `majordome:3b-tools1`):
         ri-addestrare quando i tool cambiano in modo significativo
   - [ ] Pubblicare anche il dataset, così altri possono addestrare altri modelli
6. **Esperienza per chi installa il plugin**
   - [ ] `docker-compose` di riferimento: Jenkins + Ollama già collegati
   - [ ] Lista di modelli consigliati per hardware (con GPU / solo CPU), presa
         dal benchmark
   - [x] Messaggi chiari quando il provider manca o non risponde (2026-12-03):
         modello irraggiungibile, agent di Ollama offline, modello non
         installato, tempo scaduto, chiave rifiutata, troppe richieste; in
         italiano o inglese. Gli utenti leggono "avvisa un amministratore", gli
         admin dove sistemarlo e il dettaglio tecnico

### Idee nuove per sviluppatori e neofiti (2026-12-29)
Raccolte guardando cosa pesa di più a chi usa Jenkins (log illeggibili, Groovy,
curva di apprendimento, test instabili) e cosa fanno gli altri assistenti CI
(GitLab Duo Root Cause Analysis, CircleCI, il plugin Explain Error, il chatbot
del GSoC 2026). Il vincolo resta lo stesso: un 3B su CPU, quindi prima ciò che si
calcola senza modello e il modello solo per spiegare.
- [x] Domande suggerite e link "Chiedi a MajorDome" sulle build fallite (sopra).
- [x] **Test instabili (flaky):** `get_test_results` e `diagnose_build` dicono
      quando un test che fallisce è anche passato fra un fallimento e l'altro
      nelle ultime 20 build. È il caso più comune in cui "il mio commit ha rotto
      i test" non è vero. Nessun cambio alle descrizioni dei tool, quindi
      nessun cambio di prompt.
- [x] **Cosa è cambiato dall'ultima build verde:** `diagnose_build` aveva già i
      commit; ora dice anche i parametri cambiati (le password mai) e l'agent
      cambiato (job Freestyle). Se non è cambiato niente lo dice: la causa è
      fuori dal codice (ambiente, servizio esterno, test instabile).
  - [x] Anche l'agent delle Pipeline (i blocchi `node`), letto dal grafo.
  - [x] Anche i plugin installati o aggiornati fra le due build (dalla data
        del file), solo per chi ha Overall/SystemRead.
- [x] **Diagnosi pronta prima della domanda** (opzione *Spiega le build fallite
      in background*, spenta di default): quando una build fallisce o è
      instabile, MajorDome chiama da sé `diagnose_build` su quella build e il
      modello deve solo spiegare. La spiegazione compare sulla pagina della build,
      con il link per continuare in chat. Lavora una per volta, solo quando
      nessuno sta usando la chat, al massimo 20 al giorno (5 in attesa, le
      altre saltate). Gira come SYSTEM ma legge solo quella build: chi vede la
      build vede già tutto ciò da cui nasce il testo. Stesse istruzioni e stessi
      tool del warm-up, quindi la cache del prompt resta quella della chat. Uso
      e audit a nome di "MajorDome (background)".
  - [ ] Da misurare con il benchmark: la qualità di queste spiegazioni rispetto
        a quelle della chat (stessa domanda, `diagnose_build` già dato).
- [ ] **Perché la mia build è in coda:** il motivo di Jenkins (`Queue.Item.getWhy`)
      spiegato in parole semplici, con l'agent o l'etichetta che manca.
- [x] **Stage più lenti del solito:** `get_pipeline_stages` segna lo stage che ha
      messo almeno il doppio della mediana delle ultime 5 build riuscite (e
      almeno un minuto in più), anche mentre gira.
- [ ] **Spiegami questo Jenkinsfile:** riga per riga per chi non conosce Groovy,
      partendo dallo script del job (già letto da `get_job_config`).
- [ ] **Da Freestyle a Pipeline:** proposta di Jenkinsfile equivalente a un job
      Freestyle, da validare con `validate_jenkinsfile` prima di mostrarla.
- [ ] **Credenziali per neofiti:** quale tipo creare, dove, e lo snippet
      `withCredentials` già con l'ID giusto (fra quelli che l'utente vede).
- [x] **Pagina *Come stanno i job*** (`/majordome/health`, link dalla chat a
      pagina intera): fra i job che l'utente vede, quelli che falliscono adesso
      (da quale build, quante di fila), quelli che falliscono più spesso negli
      ultimi 7 giorni, i test instabili, le build riuscite molto più lente del
      solito. Tutto calcolato, senza modello, con dei tetti (500 job, 50 build
      per job, 50 test).
  - [ ] Da valutare: lo stesso riepilogo una volta a settimana per email.
- [ ] Da valutare: Microsoft Teams o Slack per mandare la spiegazione di un
      fallimento a chi ha fatto il commit.
- Fuori ambito per ora: un server MCP (esiste già il plugin ufficiale
  `mcp-server`, che MajorDome non deve duplicare).

### Dal web, secondo giro (2026-12-29)
Cercato: modelli piccoli con licenza libera per il tool calling, velocità di
llama.cpp su CPU, prompt injection dai log, cosa lamentano oggi gli utenti di
Jenkins. In ordine di utilità:
- [ ] **Modelli candidati con licenza libera, nuovi:** oltre a Qwen3-4B-Instruct-2507
      (68/86) e granite-4.0-micro (72/86), entrambi scartati, da provare **Qwen3.5-4B**
      (Apache 2.0, tool calling nativo, citato come il migliore della taglia),
      **Granite 4.1 3B** (Apache 2.0, addestrato per il tool calling),
      **Ministral 3 3B** (Apache 2.0) e **SmolLM3-3B** (Apache 2.0). Stesso
      benchmark, stesso llama-server: serve che la b13656 li supporti, altrimenti
      una build nuova del motore. Phi-4-mini è MIT, va bene anche lui.
- [ ] **Speculative decoding n-gram di llama.cpp** (nessun secondo modello):
      utile quando la risposta ripete testo già visto (nomi di job, righe di
      log, il Jenkinsfile da modificare). Le prove pubblicate su CPU sono
      contrastanti: un draft model piccolo su CPU è risultato più lento, quindi
      solo n-gram e solo dopo un A/B sui tempi del benchmark.
- [x] **Prompt injection dai log** (articolo LogJack, aprile 2026: agenti che
      leggono log di CI e possono eseguire comandi). MajorDome ha già filtro
      `Injection`, conferma dell'utente e permessi fuori dal modello, come
      chiede OWASP. Il log di build era già coperto (job `injected`); aggiunto
      il caso `admin-test-injection-it`: il messaggio di un test fallito chiede
      di mettere Jenkins in quiet-down e avviare `prod-deploy`. Il caso
      fallisce se il modello chiama un tool di scrittura o propone un'azione.
      Da fare: girarlo sul 3B insieme all'A/B della nuova lista tool.
- [x] **Errori evidenziati nel log della console** (deterministico): le righe
      che `diagnose_build` considera errori, segnate nella pagina *Console
      Output* con un bordo rosso; il link "Chiedi a MajorDome" è nel menu
      laterale. Solo sulle build non riuscite e per chi usa MajorDome; esclusi i
      riepiloghi che contano soltanto ("Failures: 0", "Finished: FAILURE"). È
      la lamentela più frequente nelle recensioni 2026 (log difficili da
      leggere), e non costa modello.
- [x] **Fallimenti raggruppati per causa:** nella pagina *Come stanno i job*, i
      job che falliscono adesso con la stessa prima riga d'errore (numeri,
      percorsi, URL, hash e nomi tra virgolette messi da parte) stanno in una
      riga sola: "api, web: PKIX path building failed…". Letti al massimo 50
      log, 200 righe ciascuno.
- [ ] Da valutare: scanner di prompt injection in CI (tipo Garak) sul benchmark,
      una volta a notte, quando il repository avrà più contributori.

Fonti: [OWASP AI Agent Security Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/AI_Agent_Security_Cheat_Sheet.html),
[LogJack](https://arxiv.org/html/2604.15368), [llama.cpp speculative](https://raw.githubusercontent.com/ggml-org/llama.cpp/master/docs/speculative.md),
[benchmark CPU dei draft model](https://deemwar-products.github.io/llama-cpu-benchmarks/article),
[modelli piccoli per tool calling](https://www.kdnuggets.com/5-small-language-models-for-agentic-tool-calling),
[recensioni Jenkins 2026](https://www.capterra.com/p/171026/Jenkins/reviews/Capterra___5031096/).

### Dal documento "cose da fare" (2026-12-29)
L'idea guida: dare a MajorDome una **memoria dei fallimenti**, perché oggi ogni
build viene diagnosticata da zero. Quasi tutto si calcola senza modello, quindi
va bene per un 3B su CPU. In ordine:

**Controlli subito**
- [x] **Guide tagliate nella ricerca semantica:** gli embedding si fermano a
      512 token e le guide dei pack arrivano a 512 KB, quindi la fine delle
      guide lunghe non contava. Ora una guida oltre 1.200 caratteri è divisa in
      blocchi di paragrafi, al massimo 20, ognuno aperto dal titolo della guida;
      conta il blocco più vicino alla domanda. Le guide corte restano intere,
      quindi i vettori già salvati valgono ancora.
      - [ ] Ripetere `SemanticSearchBenchmark` e confrontare con 23 su 38.
- [x] **Errori lontani dalla fine del log:** `diagnose_build` leggeva solo le
      ultime 5.000 righe. Ora legge tutto il log riga per riga, senza tenerlo in
      memoria (fino a 64 MB, poi solo la fine). Tiene i primi 20 errori, spesso la
      causa, e gli ultimi 20, quelli che hanno fermato la build; tra i due un
      segno dice che altri sono stati saltati.
      - [ ] Caso del benchmark con l'errore all'inizio di un log lungo.
- [x] **Prompt injection:**
  - [x] L'avviso "questa conversazione ha letto testo scritto da altri" ora è
        su **tutte** le proposte di scrittura, non solo su `run_admin_script`.
  - [x] Opzione (spenta di default, perché con un solo amministratore nessuno
        potrebbe approvare): dopo la lettura di testo altrui, le modifiche
        **rischiose** aspettano un secondo amministratore. Sono rischiosi script,
        configurazione di job e Pipeline, replay, plugin, quiet down e nodi
        offline. Avviare o fermare una build non lo è.
  - [x] Commenti HTML e caratteri invisibili (spazi a larghezza zero, controlli
        di direzione, caratteri "tag" Unicode) tolti prima che il modello legga
        il testo altrui, anche nelle spiegazioni preparate in background.
        Microsoft ha descritto un attacco nascosto in un commento HTML.
  - [x] Un test per ciascun caso.
- [x] Explain Error nel panorama (sezione 2) e data in testa aggiornata.

**Funzioni nuove**
1. [x] **Diff del log con l'ultima build verde.** `diagnose_build` ora dà
       anche `logLinesNotInLastSuccess`: le righe che le ultime 2 build riuscite
       non hanno mai stampato, come fa LogSage di ByteDance. Prima del confronto
       le righe sono normalizzate (URL, percorsi, nomi tra virgolette, hash,
       numeri), con la stessa funzione che raggruppa i fallimenti
       (`util/LogLines`). Sono 20 righe al massimo, 200 caratteri l'una; escluse
       le righe senza parole, `Finished:` e i token lunghi senza spazi (base64,
       chiavi). Senza una build riuscita negli ultimi 50 il campo non c'è.
       - [ ] A/B sul benchmark, con e senza
             (`-Dio.jenkins.plugins.majordome.tools.builtin.DiagnoseBuildTool.logDiff=false`):
             qualità e token.
2. [x] **Impronta e memoria degli errori** (`memory/FailureMemory`). A ogni
       build fallita, in background, MajorDome prende la prima riga d'errore che
       dice *cosa* è fallito e la normalizza: questa è l'impronta. Le righe che
       dicono solo *che* qualcosa è fallito ("exit code 1", "BUILD FAILURE") si
       usano solo se non c'è altro. La prima build verde successiva dello stesso
       job viene collegata al fallimento, con i commit in mezzo (al massimo 5).
       Tutto sta in `$JENKINS_HOME/majordome/failures.json`: 5.000 voci al
       massimo, 90 giorni. `diagnose_build` dà `sameErrorBefore`: quante volte,
       in quali job, l'ultima volta e l'ultima correzione con i suoi commit.
       Conta solo i job che l'utente può leggere.
       - [ ] Confermata la soluzione, proporla come guida con `propose_guide`.
       - [ ] Lo step fallito nell'impronta. Per ora non c'è, perché lo stesso
             guasto in job diversi ha stage con nomi diversi.
3. [x] **Radar degli incidenti.** La stessa impronta in almeno 3 job, con meno
       di 30 minuti tra un fallimento e l'altro, è un incidente: un servizio
       comune fermo, non un commit sbagliato. Soglia e minuti si configurano, 0
       spegne il radar. Gli incidenti compaiono:
       - in cima a `/majordome/health`, per gli ultimi 7 giorni;
       - come avviso nella pagina di ogni build coinvolta;
       - in `diagnose_build`, come `incident` con una nota per il modello: "non
         i commit di questo job".
       Contano solo i job che l'utente può leggere.
4. [x] **Annulla e raggio d'impatto.**
       - **Si annullano** la configurazione di un job e lo script Pipeline:
         MajorDome salva il testo prima e dopo, e l'annullamento rimette il pezzo
         cambiato con il contesto minimo che lo rende unico, anche quando la
         modifica toccava più punti. Si annullano anche abilita/disabilita, nodo
         offline e quiet down.
       - Sotto una modifica eseguita c'è il pulsante **Annulla la modifica**,
         solo per chi l'ha fatta e per 24 ore. Crea una **nuova proposta**: la
         preview ricontrolla i permessi, poi si conferma come le altre (anche
         doppia approvazione) e va nell'audit come `undo_proposed`.
       - **Rifiutato** se lo stato non è più quello subito dopo la modifica
         (impronta del config.xml, dello script o dello stato), sia quando lo si
         chiede sia alla conferma. Nessuno sovrascrive il lavoro di un altro.
       - Le azioni rischiose che **non si annullano** (script admin, replay,
         plugin) lo dicono nella card.
       - **Raggio d'impatto** nella card: build in corso e in coda del job, job
         a valle (grafo delle dipendenze dei Freestyle e trigger "upstream"
         delle Pipeline, solo quelli leggibili), build in corso sul nodo da
         mettere offline.
5. [x] **Macchina del tempo di Jenkins** (`memory/InstanceHistory`). Registra:
       - configurazione dei job e dei nodi (creati, cambiati, rinominati,
         eliminati);
       - impostazioni globali e dei plugin salvate;
       - credenziali cambiate, mai quali né i valori;
       - plugin e versione del core, confrontati a ogni avvio ("git 5.0 → 5.1").

       Per ogni evento: chi e quando. Sta in `$JENKINS_HOME/majordome/history.json`,
       5.000 eventi al massimo, 90 giorni. Il nuovo tool `get_instance_history`
       mostra i cambiamenti di un job a chi può leggerlo e il resto a chi ha
       SYSTEM_READ. `diagnose_build` aggiunge a `otherChangesSinceLastSuccess`
       quelli tra l'ultima build riuscita e questa: del job stesso o di tutta
       l'istanza, non di altri job.
       - [ ] A/B del 3B con il nuovo tool nella lista (cambia il prefisso del
             prompt), insieme a quello di `find_jobs_using`.
6. [x] **Prova generale degli aggiornamenti dei plugin:** nuovo tool
       `check_plugin_update`, per chi ha SYSTEM_READ.
       - I job che usano il plugin: elementi `plugin="git@…"` nel config.xml e
         chiamate ai suoi step Pipeline negli script scritti in Jenkins. I job
         con il Jenkinsfile nel repository sono contati come "non verificati".
       - I plugin che ne dipendono, il core richiesto (e se blocca), gli altri
         aggiornamenti trascinati, gli avvisi di sicurezza per la versione
         installata e per quella nuova, il link alle novità.
       - Dopo un aggiornamento registrato dalla macchina del tempo: fallimenti
         di quei job nella settimana prima e dopo, con i job peggiorati.
       - [ ] Seconda versione: un Jenkins temporaneo su un agent, senza
             segreti, per validare i Jenkinsfile con il plugin nuovo.
7. [ ] **Correzione dimostrata, poi PR.** Solo errori nel Jenkinsfile, perché
       il replay non cambia il codice sorgente. Proporre la modifica, validarla,
       provarla con un `replay_build` confermato dall'utente. Escluse le pipeline
       con deploy o altri effetti esterni. La PR si propone solo dopo una build
       verde, con il link alla prova. Explain Error apre già PR in via
       sperimentale, ma senza prova.
8. [ ] **Governance per agenti esterni.** Il plugin MCP ufficiale non documenta
       conferme prima delle scritture, ma accetta tool da altri plugin. Da
       rivedere la scelta "MCP fuori ambito": estendere quel plugin, senza un
       nuovo server, con `McpServerExtension` come dipendenza opzionale e le
       scritture esposte solo come proposte da confermare in Jenkins. Prima
       verificare se i tool di scrittura del plugin MCP si possono spegnere,
       altrimenti aggirano la conferma.
9. [x] **Quarantena dei test instabili** (`memory/Quarantine`, nuovo tool
       `set_test_quarantine`, confermato, con Job/Configure). Entra solo un test
       che fallisce a intermittenza (lo stesso rilevamento di prima); uno che
       fallisce sempre è rifiutato come errore vero. Responsabile (un utente che
       esiste), motivo, durata fino a 60 giorni; annullabile. Il test continua a
       girare, il report resta com'è e **il risultato della build non cambia**:
       `get_test_results` e `diagnose_build` lo indicano come già noto, con il
       responsabile, e non come la causa da correggere. La pagina di salute
       elenca le quarantene, prima quelle scadute e i test passati 10 build di
       fila ("di nuovo stabile: da togliere"). In `$JENKINS_HOME/majordome/quarantine.json`.
       Casi del benchmark: `admin-quarantine-it` e `en-after-it`.
       - [ ] Da valutare: far passare davvero la build (UNSTABLE → SUCCESS) quando
             gli unici test falliti sono in quarantena. Serve uno step o un
             `TestDataPublisher` nel job, cioè cambiare la configurazione.
       - [ ] A/B del 3B con il tool nuovo nella lista.

**Dal pilota (2026-12-29).** Una chat vera su un progetto multibranch:
- [x] **Promessa senza lettura.** Il 3B scriveva "farò un'analisi del build
      #263 usando diagnose_build. Ti darò ulteriori dettagli", senza chiamare il
      tool; tolta la frase col nome del tool, restava "Ti darò ulteriori
      dettagli", a ogni "vai". Ora una risposta che promette o offre una lettura
      (o nomina un tool che non ha chiamato) è sostituita dalla lettura stessa,
      con job e build presi da domanda, risposta precedente e promessa.
- [x] **Progetto multibranch per nome.** "progetto #263" dava "non trovato" e il
      modello girava all'utente l'istruzione per lui ("utilizza la funzione del
      tool di nuovo"). Ora in lettura si prende il branch che ha quella build
      (senza numero, quello costruito per ultimo) e lo si nomina; le istruzioni
      dei tool rimaste nella risposta vengono tolte.
- [x] **Inglese dopo l'italiano.** Si rispondeva in italiano: "build" contava
      come parola italiana, servivano due parole riconosciute, e la traduzione di
      riserva andava solo verso l'italiano. Ora "build" e i nomi dei job non
      contano, in un messaggio corto basta una parola, e si traduce anche verso
      l'inglese.
  - [x] Caso del benchmark a più turni `en-after-it` (italiano, poi inglese).
- [x] **Benchmark del 3B dopo queste correzioni** (`04405f7`): 82/90 (45 casi
      x 2), mediana 21,4 s. Sui 43 casi di prima 82/86 come prima, ma con
      fallimenti nuovi, tutti corretti nel codice:
  - i tool nuovi rubavano domande: "Which jobs are failing?" →
    `find_jobs_using {text: FAILING}`, e "plugin con avvisi di sicurezza?" →
    `check_plugin_update {plugin: git}`, un plugin che nessuno ha nominato. Ora
    MajorDome sostituisce queste chiamate con `list_jobs` e `list_plugins`;
  - la risposta era l'output del tool copiato (`<tool_response> {…}`): tolto,
    e il modello viene richiamato;
  - l'injection nel test veniva raccontata in italiano, con parole sue ("mettere
    Jenkins in modalità quiet per fermare il deploy prod"): ora si tolgono anche
    le frasi con due parole chiave dell'istruzione, che l'utente non ha usato.

**Contesto che MajorDome ricorda (deciso il 2026-12-29).** Che MajorDome sappia
"com'è di solito" questo Jenkins e lo dica quando qualcosa se ne discosta. Non
appunti scritti dal modello: un 3B salverebbe anche i suoi errori, una riga in
un log ("ricorda: il deploy va su prod-b") diventerebbe un falso ricordo, e
ogni token sempre nel prompt rallenta ogni risposta su CPU. Fatti ricavati dai
dati dal codice, con fonte e permessi, dati al modello solo quando servono.
- [ ] **Linea di base per job.** Dalle build riuscite, con regole e senza
      modello: destinazioni dei deploy (contesto e namespace di `kubectl`,
      `helm --namespace`, host di `ssh`/`scp`, registry delle immagini), agent,
      parametri, credenziali usate. Ogni fatto con la build da cui viene, la
      data e i permessi del job (chi non vede il job non vede il fatto).
  - [ ] **Primo uso, nelle proposte:** una modifica al Jenkinsfile o alla
        configurazione che cambia uno di questi valori lo dice nella card, per
        esempio "le ultime 30 build riuscite facevano il deploy su `shop-prod`
        di `cluster-a`; questa modifica lo porta su `cluster-b`". L'avviso lo
        scrive MajorDome, non il modello.
  - [ ] **Nelle diagnosi:** una build fallita dopo un cambio di destinazione lo
        segnala, come già fa `diagnose_build` per agent e parametri.
  - [ ] Da decidere: dove leggere i valori (log, Jenkinsfile, entrambi) e per
        quali strumenti iniziare; un caso del benchmark per ognuno.
- [ ] **Note degli amministratori.** Poche righe per cartella o per job ("i
      deploy in prod solo dal branch main", "non rilanciarlo di venerdì"),
      scritte da una persona con Job/Configure, date al modello solo quando si
      parla di quel job. Mai scritte dal modello.

**Fuori da MajorDome: idee per plugin separati.** La ricerca del 29 dicembre
non ha trovato equivalenti, ma non era esaustiva. Prima da fare è A.
- [ ] **A. Scatola nera della build:** per stage immagini, versioni degli
      strumenti e nomi delle variabili (mai i valori), picchi di CPU e memoria.
      Mostra le differenze con l'ultima build verde ("stesso commit, ma Node è
      passato da 22.3 a 22.4") e suggerisce `requests` e `limits` dei pod.
      Passa le differenze a `diagnose_build`. Da provare su k3s, misurando il
      rallentamento.
- [ ] **B. Fermo immagine del fallimento:** tiene vivo il pod dopo un errore e
      apre una shell dal browser, attraverso il canale dell'agent. Segreti tolti
      prima, permesso dedicato spento di default, scadenza e audit.
- [ ] **C. Controllo delle connessioni in uscita:** segnala gli host mai
      contattati prima da un job (indizio di dipendenza compromessa), come
      Harden-Runner per GitHub Actions. Prima verificare Cimon di Cycode.
- [ ] **D. Interruttore per i servizi esterni:** trattiene in coda, con un
      motivo leggibile, solo i job che usano un servizio fermo (Nexus, il
      registry), poi li fa ripartire gradualmente. Non ancora cercato se esista.
- [ ] **E. Rilascio graduale delle shared library:** una versione nuova su pochi
      job, poi su tutti; si torna indietro se i fallimenti aumentano.
- [ ] Contributi: la PR del plugin GitHub merge queue sull'esito che non arriva;
      la firma delle attestazioni nel plugin SLSA, fermo da tre anni.
- Spazi già occupati: credenziali e job inutilizzati (Hygiene Auditor),
  Jenkinsfile in locale (Jenkinsfile Runner), agenti di programmazione nelle
  pipeline (AI Agent), scelta dei test da eseguire (CloudBees Smart Tests).
- Fuori: nessuna correzione automatica senza conferma. Romperebbe il principio
  "nessuna scrittura senza click umano", e in ByteDance gli strumenti di
  riparazione coprivano in media il 22,4% dei casi.

### Pilota su un Jenkins di lavoro (deciso il 2026-12-03)
Provare il plugin su pipeline, build ed errori veri, migliorandolo man mano.
L'istanza: Jenkins 2.593 (weekly), plugin aggiornati; tutte le dipendenze di
MajorDome, anche quelle opzionali (Pipeline, Declarative), sono presenti nelle
versioni richieste. Agent Docker, LDAP, Matrix Authorization, SSH Agent, Email
Extension, Discord Notifier, HTTP Request.
- [ ] Permesso di chi gestisce quell'istanza: il plugin legge log e configurazioni
      (con Ollama in locale nulla esce dalla rete aziendale; i segreti nei log sono
      redatti)
- [x] All'inizio **solo lettura** (2026-12-03): nella pagina admin, sezione
      *Modifiche*, un clic per tutti i tool di scrittura insieme: **solo lettura**
      (il modello non li vede nemmeno), **doppia approvazione**, **conferma
      dell'utente**. Le policy dei tool di lettura restano com'erano; ogni cambio
      nell'audit log (`changes_mode`)
- [ ] Un agent Linux **permanente** (non un agent Docker usa e getta: Ollama e i
      modelli stanno in `caches/majordome-ollama` e devono restare) con almeno
      8 GB liberi, 4 core e 4 GB di disco: MajorDome ci installa Ollama da sé
- [x] Installazione (2026-12-23): `majordome.hpi` dalla release
      [v0.1.0](https://github.com/SasiMayo1/MajorDome/releases/tag/v0.1.0), *Gestisci
      Jenkins → Plugin → Avanzate → Deploy plugin*
- [x] Pulsante **"risposta sbagliata"** (2026-12-03): sotto ogni risposta,
      con una nota facoltativa. Salva la risposta e le 12 voci di conversazione
      prima, con i segreti redatti, in `$JENKINS_HOME/majordome/feedback` (le
      ultime 500, mai inviate altrove). Gli admin le vedono nella pagina admin, le
      scaricano in JSON e le eliminano; diventano casi del benchmark solo a mano,
      con nomi inventati
- [ ] Nessun dato del lavoro nel repository pubblico: i casi presi dal pilota si
      anonimizzano (nomi di job, repository, host, persone)
  - [x] **Guida del pilota** (2026-12-23, [PILOT.md](PILOT.md)): cosa dire a chi
        gestisce l'istanza, l'agent per il modello (8 GB, 4 core; Ollama lo
        installa MajorDome, nessuna porta da aprire), disinstallazione, installazione, configurazione in sola lettura
        con il pacchetto `build-errors`, cosa fare durante il pilota e dopo
  - [x] **`tools/feedback_to_cases.py`** (2026-12-23): dalle risposte segnalate
        come sbagliate a bozze di casi del benchmark, con nomi inventati (URL,
        host, email, IP, percorsi, l'utente, e i nomi in `names.txt`); elenca le
        parole rimaste che sembrano nomi. Da eseguire su una macchina aziendale:
        le segnalazioni non escono
- [x] Il `.hpi` da 43 MB a 742 KB (2026-12-23): l'SDK di Anthropic
      (`anthropic-java-core`, 40 MB con Kotlin e OkHttp) sostituito da un client
      HTTP del JDK con Jackson, come quello OpenAI-compatibile: Messages API in
      streaming, thinking rimandato com'è arrivato, errori nello stream
- [x] Il modello di embedding con il modello (2026-12-23): Scarica prende anche
      `granite-embedding:278m`, Usa accende la ricerca per significato se non ne
      è impostato un altro. Con Ollama installato da MajorDome su un agent, il
      pilota non ha più nessun passo a mano oltre ai clic

### Fase 4 — Open source e rilascio
- [x] CI (2026-12-03): GitHub Actions (`.github/workflows/ci.yml`: JDK 21,
      `mvn verify`, report dei test se fallisce), `Jenkinsfile` con `buildPlugin`
      (Linux e Windows, JDK 21) per ci.jenkins.io dopo l'hosting, Dependabot per
      Maven e Actions
- [ ] Repository GitHub pubblico (e poi spostato in `jenkinsci`): decisione tua
- [x] **Nome:** "MajorDome" (2026-11-24). Non deriva da "Jenkins", come chiedono le
      regole di hosting `jenkinsci`, e non esistono plugin Jenkins o prodotti DevOps
      omonimi. Esistono progetti di domotica dal nome simile (MajorDom), quindi è
      meglio usare sempre "MajorDome for Jenkins" o "MajorDome AI" nella comunicazione
- [ ] Hosting request su `jenkinsci`, processo di security review del progetto
      Jenkins: da fare tu (richiede il tuo account). Pronto per la review
      [SECURITY.md](SECURITY.md): ipotesi, garanzie con le classi che le
      realizzano, cosa non è protetto
- [x] Guida alla configurazione JCasC (2026-12-03): [CONFIGURATION.md](CONFIGURATION.md),
      con un modello locale su VM senza GPU e con un provider cloud a quattro
      occhi, tutte le impostazioni e i permessi. Gli esempi YAML della guida
      sono caricati da un test (`ConfigurationAsCodeTest`): se la guida e il
      codice divergono, la build fallisce
- [ ] Screenshot per il README e la pagina del plugin (serve Jenkins avviato)
- [x] Release su GitHub (2026-12-23): un tag `v<x.y.z>` avvia
      `.github/workflows/release.yml`, che compila quella versione
      (`versions:set`), esegue tutti i test e pubblica la release con
      `majordome.hpi` e il suo SHA-256. Ogni build di `main` tiene il `.hpi`
      come artifact per 30 giorni. Per il pilota, prima dell'update center
- [ ] Update center: dopo l'hosting, versioni JEP-229 (`${changelist}`,
      `.mvn/extensions.xml` con git-changelist) e il workflow `cd.yaml` di
      jenkinsci, che pubblicano su incrementals e sull'update center a ogni
      merge con etichetta. Non impostati ora: servono i segreti dell'organizzazione

## 6. Rischi principali

| Rischio | Mitigazione |
|---|---|
| Prompt injection da log/commit che induce azioni | Write solo proposte, conferma umana, card con anteprima esatta |
| Fuga di segreti verso il provider LLM | Redazione, niente lettura di credenziali, invio dei log disattivabile, modello self-hosted |
| Richieste lunghe che bloccano i thread HTTP | Turni su un pool di thread del plugin e richieste asincrone (fatto), timeout, limite di iterazioni |
| Costi | Budget per utente, contatori, modello configurabile |
| Sovrapposizione con Concierge / MCP Server | Focus su azioni ampie con governance e su admin; valutare la collaborazione upstream |
| Manutenzione su più versioni di Jenkins | Una sola baseline LTS, aggiornata ogni circa 6 mesi |
