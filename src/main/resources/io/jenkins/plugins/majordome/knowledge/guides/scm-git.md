# Git and SCM checkout
keywords: git, checkout, scm, clone, repository, branch, submodule, shallow, tag, github, gitlab, bitbucket, repo, clonare, fetch, safe.directory, dubious ownership, status code 128, publickey, host key, errore clone, checkout fallito

- In a Pipeline from SCM or multibranch: `checkout scm` (automatic at the start of Declarative unless
  `skipDefaultCheckout()`).
- Explicit:
```groovy
git url: 'https://github.com/acme/app.git', branch: 'main', credentialsId: 'github-token'
// full control:
checkout scmGit(branches: [[name: '*/main']],
                extensions: [cloneOption(shallow: true, depth: 1, noTags: true), submodule(recursiveSubmodules: true)],
                userRemoteConfigs: [[url: 'git@github.com:acme/app.git', credentialsId: 'deploy-key']])
```
- Credentials: HTTPS → Username with password (password = personal access token); SSH → SSH Username with private key.
  "Host key verification failed": configure Manage Jenkins → Security → Git Host Key Verification Configuration
  (known hosts file, or "Accept first connection").
- Push from a Pipeline: `sshagent(['deploy-key']) { sh 'git push origin HEAD:main' }`, or for HTTPS
  `withCredentials([gitUsernamePassword(credentialsId: 'github-token')]) { sh 'git push origin HEAD:main' }`.
- Commit info: `env.GIT_COMMIT`, `sh(script: 'git log -1 --pretty=%s', returnStdout: true)`, `currentBuild.changeSets`.
- Large repositories: shallow clone, reference repositories, or sparse checkout (`sparseCheckout(...)` extension).

## Common checkout errors
- `Error cloning remote repo 'origin'` / `returned status code 128`: the real cause is in the `stderr:` lines
  just below it; read those.
- `fatal: detected dubious ownership in repository at '<workspace>'`: the workspace directory belongs to a
  different OS user than the one running git (a container or service running as another user, a workspace
  created by root, a shared volume). Fixes, best first: run git as the owner of the workspace (or `chown -R`
  the workspace to the user that runs it); or wipe the workspace (job page → Workspace → Wipe Out Current
  Workspace, or `cleanWs()`) so it is created again by the right user; or, on that machine, as the user that
  runs git: `git config --global --add safe.directory '<workspace path>'` (`'*'` trusts every directory: only
  on a machine dedicated to builds). For build images, put that `git config` in the image.
- `Permission denied (publickey)`: the SSH credential is not the deploy key the repository accepts, or the
  key is not authorized on the Git server; check the credentials id and the key's access to the repository.
- `Host key verification failed` / `No ED25519 host key is known`: see Git Host Key Verification above.
- `Selected Git installation does not exist. Using Default`: harmless; the job names a Git tool not defined in
  Manage Jenkins → Tools, so the `git` on the PATH is used.
- `timeout=10` on fetch with large repositories: raise it with the `checkoutOption(timeout: 30)` and
  `cloneOption(timeout: 30)` extensions, or use a shallow clone.
- `Couldn't find any revision to build`: the branch spec does not match any branch (e.g. `*/master` on a
  repository whose default branch is `main`).
