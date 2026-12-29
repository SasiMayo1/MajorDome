# Slow Jenkins, stuck builds and queue
keywords: slow, performance, stuck, hung, queue, pending, waiting, blocked, thread dump, cpu, memory, lento, bloccato, bloccata, coda, in attesa, prestazioni, non parte

- A build stays in the queue: hover the queue item to see why: "Waiting for next available executor on 'label'"
  (no free executor with that label), "Blocked by ..." (disableConcurrentBuilds or an upstream/downstream
  block), "In the quiet period", "Jenkins is about to shut down" (quiet down active: Cancel Shutdown).
- A build looks stuck: check the last log lines; Pipeline steps waiting on `input`, a lock (`lock` step from
  lockable-resources), a `waitUntil`, or an agent that went offline ("Waiting to resume"). Abort it; a second abort
  offers "Terminate" and then "Kill" for a Pipeline that does not stop.
- Slow UI or controller: too many builds kept, huge console logs, plugins doing heavy work on the controller, builds
  running on the built-in node, too small heap. Look at Manage Jenkins → System Information, `/threadDump` (administrators), and
  `/monitoring` (plugin monitoring) or Prometheus metrics.
- Garbage collection pauses: give the controller enough heap (e.g. 4–8 GB for large instances) and use G1 (default).
- Many Pipelines: prefer `sh` scripts over large Groovy logic (Groovy runs on the controller), set
  "Pipeline speed/durability" to PERFORMANCE_OPTIMIZED for jobs that don't need to survive a restart mid-build.
