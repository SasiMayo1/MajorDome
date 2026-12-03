# Triggers: schedules, SCM polling, webhooks, upstream jobs
keywords: trigger, triggers, cron, schedule, scheduled, nightly, pollSCM, polling, webhook, upstream, periodic, pianificare, pianificazione, notturna, ogni notte, avvio automatico, orario, notti, notte, ogni giorno, giornaliera, settimanale, ogni ora, alle ore, a orari

Declarative:
```groovy
triggers {
    cron('H 2 * * 1-5')                 // around 02:00, Monday to Friday
    pollSCM('H/15 * * * *')             // check the repository every ~15 minutes
    upstream(upstreamProjects: 'lib-core', threshold: hudson.model.Result.SUCCESS)
}
```
Cron syntax: `MINUTE HOUR DAY-OF-MONTH MONTH DAY-OF-WEEK`. `H` spreads load: `H` picks a stable value per job
instead of every job starting at minute 0. Examples: `H * * * *` hourly, `H H(0-6) * * *` once between 00:00 and
06:59, `H/30 * * * *` every ~30 minutes, `@daily`, `@weekly`, `@midnight`. Time zone: add `TZ=Europe/Rome` as a first
line: `cron('TZ=Europe/Rome\nH 2 * * *')`.

Webhooks are better than polling: the SCM calls Jenkins on every push.
- GitHub: with the GitHub plugin set the repository webhook to `https://JENKINS_URL/github-webhook/`; in a
  Pipeline job enable "GitHub hook trigger for GITScm polling" (Declarative: `triggers { githubPush() }`).
  Multibranch jobs from GitHub Branch Source get webhooks automatically.
- GitLab: plugin gitlab-plugin, webhook `https://JENKINS_URL/project/<job path>`.
- Generic: plugin generic-webhook-trigger.

The `triggers` block, like `parameters`, is saved into the job configuration when the Pipeline runs: run the job
once by hand after adding it.
