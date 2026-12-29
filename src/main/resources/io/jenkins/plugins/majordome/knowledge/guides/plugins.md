# Plugins: installing, updating, recommended plugins
keywords: plugin, plugins, install, update, update center, dependencies, incompatible, recommended, which plugin, plugin installation manager, installare, aggiornare plugin, quale plugin, consigliati

- Manage Jenkins → Plugins: Available (install), Updates, Installed (disable/uninstall), Advanced (upload .hpi,
  update site). Most installs work without restart; updates take effect after a restart.
- Dependencies are installed automatically. A plugin may require a newer Jenkins core: update the core first.
- Security warnings for installed plugins are shown in Manage Jenkins and on the Updates tab.
- Offline/automated installs: `jenkins-plugin-cli --plugins git:latest workflow-aggregator` (plugin installation
  manager tool) with a `plugins.txt`, typically in the Docker image build.
- Disable before uninstalling a plugin you are unsure about; a plugin used by jobs leaves "old data" warnings.

Commonly used plugins (ids): workflow-aggregator (Pipeline), pipeline-model-definition (Declarative), git,
github-branch-source, gitlab-plugin, credentials-binding, ssh-agent, docker-workflow, kubernetes,
configuration-as-code (JCasC), matrix-auth or role-strategy (permissions), ldap / oic-auth / saml (login),
junit, coverage, warnings-ng, email-ext, slack, timestamper, ws-cleanup (`cleanWs()`), pipeline-utility-steps
(readJSON, readYaml, zip), http_request (httpRequest), copyartifact, parameterized-trigger, build-timeout,
pipeline-graph-view (stage view), thinBackup, prometheus (metrics), job-dsl.
