# Configuration as Code (JCasC) and Job DSL
keywords: jcasc, configuration as code, casc, yaml, job dsl, seed job, automate configuration, configurazione come codice, automatizzare, export configuration

- Plugin configuration-as-code reads YAML files from `CASC_JENKINS_CONFIG` (file, directory or URL) at startup and on
  "Reload existing configuration" (Manage Jenkins → Configuration as Code).
```yaml
jenkins:
  systemMessage: "Managed by JCasC"
  numExecutors: 0
  securityRealm:
    local:
      allowsSignup: false
      users:
        - id: admin
          password: ${ADMIN_PASSWORD}          # from an environment variable or a secret file
  authorizationStrategy:
    globalMatrix:
      entries:
        - user: { name: admin, permissions: [Overall/Administer] }
        - group: { name: authenticated, permissions: [Overall/Read, Job/Read, Job/Build] }
unclassified:
  location:
    url: https://jenkins.example.com/
credentials:
  system:
    domainCredentials:
      - credentials:
          - string: { scope: GLOBAL, id: api-token, secret: "${API_TOKEN}" }
```
- "View Configuration" on the JCasC page exports the current configuration as YAML (secrets are shown encrypted or
  replaced); use it as a starting point. The schema of each plugin is under "Documentation" on the same page.
- Never commit secrets in YAML: use `${VAR}` with environment variables, Docker/Kubernetes secrets or a vault.
- Jobs are not part of JCasC itself: create them with Job DSL (plugin job-dsl, `jobs:` section in JCasC or a seed
  job), e.g. `multibranchPipelineJob('app') { branchSources { git { id('app'); remote('https://...') } } }`.
