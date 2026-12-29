/*
 * MajorDome chat UI. No build step, no inline scripts (CSP-friendly).
 * Mounts either as the full page (/majordome) or as a floating panel on every other page.
 */
(function () {
  "use strict";

  if (window.__majordomeLoaded) {
    return;
  }
  window.__majordomeLoaded = true;

  const pageRoot = document.getElementById("majordome-page-root");
  const root = pageRoot || document.getElementById("majordome-floating-root");
  if (!root) {
    return;
  }
  const floatingRoot = document.getElementById("majordome-floating-root");
  if (pageRoot && floatingRoot) {
    floatingRoot.remove(); // the full-page chat replaces the floating one
  }
  const endpoint = root.dataset.endpoint;
  const floating = root.dataset.mode === "floating";
  const OPEN_KEY = "majordome.open";

  // ---------- texts ----------
  // The language comes from the Jenkins locale (data-lang). The model answers in the user's own language.

  const STRINGS = {
    en: {
      newChat: "New chat",
      newChatTitle: "Start a new conversation",
      close: "Close",
      placeholder: "Ask about jobs, builds, failures… (Enter to send, Shift+Enter for a new line)",
      send: "Send",
      stop: "Stop",
      stopTitle: "Stop writing this reply",
      open: "Open MajorDome, the AI assistant",
      pending: "Waiting for your confirmation",
      awaiting: "Confirmed. Waiting for a second administrator to approve it (Manage Jenkins → MajorDome)",
      executed: "Executed",
      failed: "Failed",
      rejected: "Rejected",
      expired: "Expired",
      proposed: "Proposed action",
      confirm: "Confirm",
      reject: "Reject",
      undo: "Undo",
      undoTitle: "Propose to undo this change: you confirm it like any other",
      thinking: "Thinking…",
      queued: "Waiting for a free slot…",
      writing: "Writing…",
      working: "Working… ({0})",
      cutOff: "The connection ended before the reply was complete. Reload the page to see the conversation.",
      notConfigured: "The assistant is not configured yet. An administrator can set it up in Manage Jenkins → System → MajorDome.",
      unexpected: "Unexpected response (HTTP {0})",
      usage: "This month: {0} tokens",
      usageOf: "This month: {0} of {1} tokens",
      cost: "≈ {0}",
      wrong: "Wrong answer",
      wrongTitle: "Report this reply to the administrators, with the conversation that led to it",
      wrongPrompt: "What is wrong with this reply? (optional)",
      wrongThanks: "Reported. Thank you: it helps make the assistant better.",
      suggest: "Try asking:",
    },
    it: {
      newChat: "Nuova chat",
      newChatTitle: "Inizia una nuova conversazione",
      close: "Chiudi",
      placeholder: "Chiedi di job, build, errori… (Invio per inviare, Maiusc+Invio per andare a capo)",
      send: "Invia",
      stop: "Ferma",
      stopTitle: "Interrompi questa risposta",
      open: "Apri MajorDome, l'assistente AI",
      pending: "In attesa della tua conferma",
      awaiting: "Confermata. In attesa dell’approvazione di un secondo amministratore (Gestisci Jenkins → MajorDome)",
      executed: "Eseguita",
      failed: "Non riuscita",
      rejected: "Rifiutata",
      expired: "Scaduta",
      proposed: "Azione proposta",
      confirm: "Conferma",
      reject: "Rifiuta",
      undo: "Annulla la modifica",
      undoTitle: "Propone di annullare questa modifica: la confermi come le altre",
      thinking: "Sto pensando…",
      queued: "In attesa di un posto libero…",
      writing: "Sto scrivendo…",
      working: "Al lavoro… ({0})",
      cutOff: "La connessione si è chiusa prima della fine della risposta. Ricarica la pagina per vedere la conversazione.",
      notConfigured: "L'assistente non è ancora configurato. Un amministratore può farlo da Gestisci Jenkins → Sistema → MajorDome.",
      unexpected: "Risposta inattesa (HTTP {0})",
      usage: "Questo mese: {0} token",
      usageOf: "Questo mese: {0} token su {1}",
      cost: "≈ {0}",
      wrong: "Risposta sbagliata",
      wrongTitle: "Segnala questa risposta agli amministratori, con la conversazione che l'ha preceduta",
      wrongPrompt: "Cosa c'è di sbagliato in questa risposta? (facoltativo)",
      wrongThanks: "Segnalata. Grazie: serve a migliorare l'assistente.",
      suggest: "Prova a chiedere:",
    },
  };
  const lang = STRINGS[root.dataset.lang] ? root.dataset.lang : "en";

  function t(key) {
    const args = Array.prototype.slice.call(arguments, 1);
    return (STRINGS[lang][key] || STRINGS.en[key] || key).replace(/\{(\d)\}/g, function (m, i) {
      return args[i] !== undefined ? args[i] : m;
    });
  }

  function number(n) {
    try {
      return Number(n).toLocaleString(lang);
    } catch (e) {
      return String(n);
    }
  }

  // ---------- helpers ----------

  function el(tag, cls, text) {
    const e = document.createElement(tag);
    if (cls) {
      e.className = cls;
    }
    if (text !== undefined && text !== null) {
      e.textContent = text;
    }
    return e;
  }

  // Plain ES2015 + Promises (no async/await): HtmlUnit, used by Jenkins tests, must parse this file.

  function crumbHeaders() {
    const headers = {};
    const h = document.head ? document.head.dataset : {};
    if (h.crumbHeader && h.crumbValue) {
      headers[h.crumbHeader] = h.crumbValue;
    } else if (window.crumb && window.crumb.fieldName) {
      headers[window.crumb.fieldName] = window.crumb.value;
    }
    return headers;
  }

  function call(path, body) {
    const opts = body === undefined
      ? { method: "GET", credentials: "same-origin" }
      : {
          method: "POST",
          credentials: "same-origin",
          headers: Object.assign({ "Content-Type": "application/json" }, crumbHeaders()),
          body: JSON.stringify(body),
        };
    return fetch(endpoint + "/" + path, opts).then(function (rsp) {
      return rsp.json()
        .catch(function () {
          return { error: t("unexpected", rsp.status) };
        })
        .then(function (data) {
          if (!rsp.ok) {
            throw new Error(data.error || "HTTP " + rsp.status);
          }
          return data;
        });
    });
  }

  /**
   * Reads a reply as Server-Sent Events (POST with a JSON body, or GET when body is undefined),
   * calling onEvent(name, data, index) for each event. Resolves when the stream ends. Non-stream
   * replies (HTTP errors) reject with their message.
   */
  function stream(path, body, onEvent) {
    const opts = body === undefined
      ? { method: "GET", credentials: "same-origin" }
      : {
          method: "POST",
          credentials: "same-origin",
          headers: Object.assign({ "Content-Type": "application/json" }, crumbHeaders()),
          body: JSON.stringify(body),
        };
    return fetch(endpoint + "/" + path, opts).then(function (rsp) {
      const type = rsp.headers.get("Content-Type") || "";
      if (!rsp.ok || type.indexOf("text/event-stream") !== 0) {
        return rsp.json()
          .catch(function () {
            return { error: t("unexpected", rsp.status) };
          })
          .then(function (data) {
            throw new Error(data.error || "HTTP " + rsp.status);
          });
      }
      if (!rsp.body || !rsp.body.getReader || typeof TextDecoder === "undefined") {
        // No streaming support: same events, all at the end.
        return rsp.text().then(function (all) {
          parseEvents(all + "\n\n", onEvent);
        });
      }
      const reader = rsp.body.getReader();
      const decoder = new TextDecoder();
      let buffer = "";
      function pump() {
        return reader.read().then(function (chunk) {
          if (chunk.done) {
            parseEvents(buffer + decoder.decode() + "\n\n", onEvent);
            return undefined;
          }
          buffer = parseEvents(buffer + decoder.decode(chunk.value, { stream: true }), onEvent);
          return pump();
        });
      }
      return pump();
    });
  }

  /** Dispatches every complete event in buf and returns the incomplete remainder. */
  function parseEvents(buf, onEvent) {
    let sep = buf.indexOf("\n\n");
    while (sep >= 0) {
      const frame = buf.slice(0, sep);
      buf = buf.slice(sep + 2);
      let name = "message";
      let data = "";
      let index = -1;
      frame.split("\n").forEach(function (line) {
        if (line.indexOf("event:") === 0) {
          name = line.slice(6).trim();
        } else if (line.indexOf("data:") === 0) {
          data += line.slice(5).trim();
        } else if (line.indexOf("id:") === 0) {
          index = parseInt(line.slice(3).trim(), 10);
        }
        // lines starting with ":" are keep-alive comments
      });
      if (data) {
        let parsed = null;
        try {
          parsed = JSON.parse(data);
        } catch (e) {
          parsed = null;
        }
        if (parsed) {
          onEvent(name, parsed, index);
        }
      }
      sep = buf.indexOf("\n\n");
    }
    return buf;
  }

  function storageGet(key) {
    try {
      return window.sessionStorage.getItem(key);
    } catch (e) {
      return null;
    }
  }

  function storageSet(key, value) {
    try {
      window.sessionStorage.setItem(key, value);
    } catch (e) {
      // storage unavailable: the panel just starts closed
    }
  }

  /** Minimal, safe Markdown: everything is escaped first, then a few constructs are formatted. */
  function renderMarkdown(text) {
    const escape = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
    const parts = String(text).split(/```/);
    let html = "";
    parts.forEach((part, i) => {
      if (i % 2 === 1) {
        const code = part.replace(/^[a-zA-Z0-9_-]*\n/, "");
        html += "<pre><code>" + escape(code) + "</code></pre>";
        return;
      }
      let s = escape(part);
      s = s.replace(/`([^`\n]+)`/g, "<code>$1</code>");
      s = s.replace(/\*\*([^*\n]+)\*\*/g, "<strong>$1</strong>");
      s = s.replace(/(^|[\s(])_([^_\n]+)_(?=[\s).,!?]|$)/g, "$1<em>$2</em>");
      s = s.replace(/^#{1,6} (.*)$/gm, "<strong>$1</strong>");
      s = s.replace(/^\s*[-*] (.*)$/gm, "• $1");
      s = s.replace(/\n/g, "<br>");
      html += s;
    });
    return html;
  }

  // ---------- layout ----------

  const panel = el("div", "majordome-panel" + (floating ? " majordome-panel--floating" : ""));
  const header = el("div", "majordome-header");
  header.appendChild(el("span", "majordome-title", "MajorDome"));
  const resetBtn = el("button", "majordome-icon-btn", t("newChat"));
  resetBtn.type = "button";
  resetBtn.title = t("newChatTitle");
  header.appendChild(resetBtn);
  if (floating) {
    const closeBtn = el("button", "majordome-icon-btn", "✕");
    closeBtn.type = "button";
    closeBtn.title = t("close");
    closeBtn.setAttribute("aria-label", t("close"));
    closeBtn.addEventListener("click", () => setOpen(false));
    header.appendChild(closeBtn);
  }
  const log = el("div", "majordome-log");
  log.setAttribute("aria-live", "polite");
  const form = el("form", "majordome-form");
  const input = el("textarea", "majordome-input");
  input.rows = 2;
  input.placeholder = t("placeholder");
  const sendBtn = el("button", "jenkins-button jenkins-button--primary majordome-send", t("send"));
  sendBtn.type = "submit";
  form.appendChild(input);
  form.appendChild(sendBtn);
  panel.appendChild(header);
  panel.appendChild(log);
  panel.appendChild(form);
  // Tokens used this month: shown only when the administrator set a budget or prices.
  const usageLine = el("div", "majordome-usage");
  usageLine.hidden = true;
  panel.appendChild(usageLine);

  let launcher = null;
  if (floating) {
    launcher = el("button", "majordome-launcher", "AI");
    launcher.type = "button";
    launcher.title = t("open");
    launcher.setAttribute("aria-label", t("open"));
    launcher.addEventListener("click", () => setOpen(true));
    root.appendChild(launcher);
  }
  root.appendChild(panel);

  function setOpen(open) {
    if (!floating) {
      return;
    }
    panel.hidden = !open;
    launcher.hidden = open;
    storageSet(OPEN_KEY, open ? "1" : "0");
    if (open) {
      input.focus();
      log.scrollTop = log.scrollHeight;
    }
  }

  // ---------- rendering ----------

  function scroll() {
    log.scrollTop = log.scrollHeight;
  }

  function addMessage(kind, text) {
    const m = el("div", "majordome-msg majordome-msg--" + kind);
    if (kind === "assistant") {
      m.innerHTML = renderMarkdown(text); // escaped inside renderMarkdown
    } else {
      m.textContent = text;
    }
    log.appendChild(m);
    scroll();
    return m;
  }

  // "Wrong answer" under a finished reply. The server counts the replies of the conversation the same way.
  function addFeedback(bubble) {
    if (!bubble || !bubble.isConnected || (bubble.nextSibling && bubble.nextSibling.classList &&
        bubble.nextSibling.classList.contains("majordome-feedback"))) {
      return;
    }
    const box = el("div", "majordome-feedback");
    const btn = el("button", "majordome-feedback-button", "👎 " + t("wrong"));
    btn.type = "button";
    btn.title = t("wrongTitle");
    btn.addEventListener("click", function () {
      const note = window.prompt(t("wrongPrompt"), "");
      if (note === null) {
        return;
      }
      const ordinal = Array.prototype.indexOf.call(log.querySelectorAll(".majordome-msg--assistant"), bubble);
      btn.disabled = true;
      call("feedback", { ordinal: ordinal, note: note })
        .then(function () {
          box.textContent = t("wrongThanks");
        })
        .catch(function (e) {
          btn.disabled = false;
          box.appendChild(el("span", "majordome-feedback-error", " " + e.message));
        });
    });
    box.appendChild(btn);
    bubble.after(box);
  }

  const STATUS_LABEL = {
    PENDING: t("pending"),
    AWAITING_APPROVAL: t("awaiting"),
    EXECUTED: t("executed"),
    FAILED: t("failed"),
    REJECTED: t("rejected"),
    EXPIRED: t("expired"),
  };

  function addProposal(p) {
    const card = el("div", "majordome-proposal");
    card.appendChild(el("div", "majordome-proposal-label", t("proposed") + " · " + p.tool));
    card.appendChild(el("div", "majordome-proposal-text", p.text));
    const status = el("div", "majordome-proposal-status");
    const buttons = el("div", "majordome-proposal-buttons");
    const confirmBtn = el("button", "jenkins-button jenkins-button--primary", t("confirm"));
    const rejectBtn = el("button", "jenkins-button", t("reject"));
    confirmBtn.type = "button";
    rejectBtn.type = "button";
    buttons.appendChild(confirmBtn);
    buttons.appendChild(rejectBtn);
    card.appendChild(buttons);
    card.appendChild(status);

    // Under a change that can be undone: a new proposal that undoes it, confirmed like any other.
    const undoBtn = el("button", "jenkins-button majordome-proposal-undo", t("undo"));
    undoBtn.type = "button";
    undoBtn.title = t("undoTitle");
    undoBtn.hidden = true;
    card.appendChild(undoBtn);
    undoBtn.addEventListener("click", function () {
      undoBtn.disabled = true;
      call("undo", { id: p.id })
        .then(function (r) {
          undoBtn.hidden = true;
          addProposal(r);
        })
        .catch(function (e) {
          undoBtn.hidden = true;
          status.textContent += " · " + e.message;
        });
    });

    function show(state, result, undoable) {
      card.dataset.status = state;
      status.textContent = STATUS_LABEL[state] + (result ? ": " + result : "");
      buttons.hidden = state !== "PENDING";
      undoBtn.hidden = !(state === "EXECUTED" && undoable);
    }
    show(p.status || "PENDING", p.result, p.undoable);

    function decide(path) {
      confirmBtn.disabled = true;
      rejectBtn.disabled = true;
      call(path, { id: p.id })
        .then(function (r) {
          show(r.status, r.message, r.undoable);
        })
        .catch(function (e) {
          show(/expired/i.test(e.message) ? "EXPIRED" : "FAILED", e.message);
        });
    }
    confirmBtn.addEventListener("click", () => decide("confirm"));
    rejectBtn.addEventListener("click", () => decide("reject"));

    log.appendChild(card);
    scroll();
  }

  function renderEntry(e) {
    switch (e.kind) {
      case "USER":
        addMessage("user", e.text);
        break;
      case "ASSISTANT":
        addFeedback(addMessage("assistant", e.text));
        break;
      case "ERROR":
        addMessage("error", e.text);
        break;
      case "PROPOSAL":
        addProposal({ id: e.id, tool: e.tool, text: e.text, status: e.status, result: e.result, undoable: e.undoable });
        break;
      default:
        break;
    }
  }

  // ---------- behaviour ----------

  let busy = false;
  let turnId = null; // the reply being written, so Stop can name it

  function setBusy(value) {
    busy = value;
    sendBtn.textContent = value ? t("stop") : t("send");
    sendBtn.title = value ? t("stopTitle") : "";
    sendBtn.classList.toggle("jenkins-button--primary", !value);
    if (!value) {
      turnId = null;
    }
  }

  // Questions an empty conversation starts from, chosen by the server for the page the user is on.
  function addSuggestions(list) {
    if (!list || !list.length) {
      return;
    }
    const box = el("div", "majordome-suggestions");
    box.appendChild(el("div", "majordome-suggestions-label", t("suggest")));
    list.forEach(function (q) {
      const b = el("button", "majordome-suggestion", q);
      b.type = "button";
      b.addEventListener("click", function () {
        if (busy) {
          return;
        }
        input.value = q;
        send();
      });
      box.appendChild(b);
    });
    log.appendChild(box);
    scroll();
  }

  function send() {
    const text = input.value.trim();
    if (!text || busy) {
      return;
    }
    input.value = "";
    log.querySelectorAll(".majordome-suggestions").forEach(function (s) {
      s.remove();
    });
    addMessage("user", text);
    follow(function (onEvent) {
      return stream("chatStream", { message: text, page: window.location.pathname }, onEvent);
    });
  }

  function stop() {
    sendBtn.disabled = true;
    call("cancel", {})
      .catch(function () {
        // the reply may have just ended
      })
      .then(function () {
        sendBtn.disabled = false;
      });
  }

  /**
   * Shows a reply as it is written. open(onEvent) starts the stream: a new message, or attaching
   * again to a reply that was already being written when the page loaded.
   */
  function follow(open) {
    setBusy(true);
    // The status line stays below everything the turn adds.
    const thinking = addMessage("thinking", t("thinking"));
    let bubble = null;
    let streamed = "";
    let finished = false;
    let last = -1;
    const shown = {};

    function keepStatusLast() {
      log.appendChild(thinking);
      scroll();
    }
    function done() {
      setBusy(false);
      input.focus();
      refreshUsage();
    }
    function showProposal(p) {
      if (!shown[p.id]) {
        shown[p.id] = true;
        addProposal({ id: p.id, tool: p.tool, text: p.preview, status: "PENDING" });
      }
    }

    let retries = 0;
    function onEvent(event, data, index) {
      if (index >= 0) {
        if (index <= last) {
          return; // already shown
        }
        last = index;
      }
      switch (event) {
        case "turn":
          turnId = data.id;
          break;
        case "status":
          if (data.state === "queued") {
            thinking.textContent = t("queued");
            keepStatusLast();
          }
          break;
        case "text":
          streamed += data.delta;
          if (!bubble) {
            bubble = addMessage("assistant", "");
          }
          bubble.innerHTML = renderMarkdown(streamed); // escaped inside renderMarkdown
          thinking.textContent = t("writing");
          keepStatusLast();
          break;
        case "retract":
          streamed = "";
          if (bubble) {
            bubble.remove();
            bubble = null;
          }
          thinking.textContent = t("thinking");
          keepStatusLast();
          break;
        case "tool":
          thinking.textContent = t("working", data.name);
          keepStatusLast();
          break;
        case "proposal":
          showProposal(data);
          keepStatusLast();
          break;
        case "done":
          finished = true;
          thinking.remove();
          // The final reply is authoritative (it also carries notes that were not streamed).
          if (data.reply) {
            if (!bubble) {
              bubble = addMessage("assistant", "");
            }
            bubble.innerHTML = renderMarkdown(data.reply);
          }
          addFeedback(bubble);
          (data.proposals || []).forEach(showProposal);
          scroll();
          break;
        case "error":
          finished = true;
          thinking.remove();
          addMessage("error", data.error);
          break;
        default:
          break;
      }
    }

    function ended() {
      if (finished) {
        done();
        return undefined;
      }
      // The reply goes on on the server: attach again, from the last event we saw.
      if (turnId && retries < 3) {
        retries++;
        return stream("turnEvents?id=" + encodeURIComponent(turnId) + "&after=" + last, undefined, onEvent)
          .then(ended, failed);
      }
      thinking.remove();
      addMessage("error", t("cutOff"));
      done();
      return undefined;
    }
    function failed(e) {
      thinking.remove();
      addMessage("error", e.message);
      done();
    }

    open(onEvent).then(ended, failed);
  }

  form.addEventListener("submit", (ev) => {
    ev.preventDefault();
    if (busy) {
      stop();
    } else {
      send();
    }
  });
  input.addEventListener("keydown", (ev) => {
    if (ev.key === "Enter" && !ev.shiftKey && !ev.isComposing) {
      ev.preventDefault();
      if (!busy) {
        send();
      }
    }
  });
  function clearLog() {
    while (log.firstChild) {
      log.removeChild(log.firstChild);
    }
  }

  resetBtn.addEventListener("click", function () {
    call("reset", {})
      .then(loadHistory)
      .catch(function (e) {
        addMessage("error", e.message);
      });
  });

  function loadHistory() {
    call("history?page=" + encodeURIComponent(window.location.pathname))
      .then(function (h) {
        clearLog();
        if (!h.ready) {
          addMessage("error", t("notConfigured"));
        }
        (h.entries || []).forEach(renderEntry);
        addSuggestions(h.suggestions);
        if (h.turn && !busy) {
          // A reply was being written when this page loaded (e.g. after navigating): follow it.
          follow(function (onEvent) {
            return stream("turnEvents?id=" + encodeURIComponent(h.turn) + "&after=-1", undefined, onEvent);
          });
        }
      })
      .catch(function (e) {
        addMessage("error", e.message);
      });
  }

  function refreshUsage() {
    call("usage")
      .then(function (u) {
        const hasBudget = u.budget > 0;
        if (!hasBudget && u.cost === undefined) {
          usageLine.hidden = true;
          return;
        }
        let text = hasBudget ? t("usageOf", number(u.tokens), number(u.budget)) : t("usage", number(u.tokens));
        if (u.cost !== undefined) {
          text += " · " + t("cost", number(u.cost));
        }
        usageLine.textContent = text;
        usageLine.classList.toggle("majordome-usage--exhausted", hasBudget && u.remaining === 0);
        usageLine.hidden = false;
      })
      .catch(function () {
        usageLine.hidden = true; // informative only
      });
  }

  if (floating) {
    setOpen(storageGet(OPEN_KEY) === "1");
  }
  loadHistory();
  refreshUsage();

  // "Ask MajorDome about this build" opens this page with the question written, not sent.
  if (!floating) {
    try {
      const ask = new URLSearchParams(window.location.search).get("ask");
      if (ask) {
        input.value = ask.slice(0, 500);
        input.focus();
      }
    } catch (e) {
      // no URLSearchParams: the user writes the question
    }
  }
})();
