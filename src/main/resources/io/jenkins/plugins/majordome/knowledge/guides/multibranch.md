# Multibranch Pipelines and organization folders
keywords: multibranch, branch, branches, pull request, merge request, organization folder, branch indexing, scan, github branch source, rami, ramo, scansione

- A Multibranch Pipeline job scans a repository and creates one Pipeline job per branch (and pull request, tag)
  that contains a `Jenkinsfile`. Branch jobs appear as `repo/branch-name` (branch names with `/` are encoded,
  e.g. `feature%2Flogin`).
- "Scan Multibranch Pipeline Now" (branch indexing) discovers new and deleted branches; webhooks trigger it
  automatically. Configure "Scan Multibranch Pipeline Triggers" → periodically, as a fallback.
- Branch sources: GitHub (plugin github-branch-source, with a GitHub App or token), Bitbucket, GitLab
  (gitlab-branch-source), plain Git. Behaviours choose what is discovered: branches, PRs from origin or forks, tags.
- Organization Folders (GitHub Organization, Bitbucket Team/Project) create a multibranch job per repository.
- In the Jenkinsfile: `env.BRANCH_NAME`, `env.CHANGE_ID` (PR number), `when { branch 'main' }`,
  `when { changeRequest() }`. `checkout scm` checks out exactly the revision being built.
- Orphaned Item Strategy controls how long jobs of deleted branches are kept.
- Branch jobs cannot be configured individually: everything comes from the Jenkinsfile (properties, triggers,
  parameters) and the multibranch configuration.
- "Jenkinsfile not found" in a branch means it is skipped; the script path can be changed ("Script Path").
