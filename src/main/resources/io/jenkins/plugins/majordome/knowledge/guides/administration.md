# Administration: JENKINS_HOME, backup, upgrades, restarts
keywords: admin, administration, backup, restore, upgrade, update, restart, safe restart, quiet down, jenkins_home, disk, java version, logs, system log, amministrazione, aggiornare, aggiornamento, riavviare, riavvio, spazio disco, salvataggio

- `JENKINS_HOME` holds everything: `config.xml` (global), `jobs/<name>/config.xml` and `jobs/<name>/builds/`,
  `plugins/`, `users/`, `nodes/`, `secrets/` (encryption keys: `secrets/master.key`, `secrets/hudson.util.Secret`),
  `credentials.xml`, `*.xml` of each plugin's global settings.
- Backup: copy JENKINS_HOME (or use the thinBackup plugin / filesystem snapshots). Always include `secrets/` with
  `credentials.xml`, otherwise stored credentials cannot be decrypted. Workspaces and `caches/` can be skipped.
  Restore = stop Jenkins, put the files back, start.
- Restart without killing builds: `JENKINS_URL/safeRestart` (waits for running builds) or `/restart`. Prepare for
  shutdown: Manage Jenkins → "Prepare for Shutdown" (quiet down: no new builds start, running ones finish);
  `/cancelQuietDown` undoes it.
- Upgrades: Jenkins has a weekly line and an LTS line (recommended for production, a new baseline every 12 weeks).
  Back up first, read the upgrade guide of the LTS, update plugins right after the core. Current releases need
  Java 17 or 21 on the controller and on agents.
- Logs: Manage Jenkins → System Log (add a recorder for a logger such as `hudson.plugins.git` at FINE); the service
  log is in journald (`journalctl -u jenkins`) or `/var/log/jenkins/jenkins.log`, or the container's stdout.
- Disk: old builds (buildDiscarder), big artifacts and workspaces of deleted jobs are the usual causes. Manage
  Jenkins shows a warning when free space is low.
- Memory: set heap with `JAVA_OPTS=-Xmx4g` (systemd: `systemctl edit jenkins`, Environment="JAVA_OPTS=...").
- Never run builds on the controller (built-in node executors = 0).
- Jenkins URL must be set in Manage Jenkins → System (used in links and emails).
