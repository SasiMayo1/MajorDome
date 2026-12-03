# Git and SCM checkout
keywords: git, checkout, scm, clone, repository, branch, submodule, shallow, tag, github, gitlab, bitbucket, repo, clonare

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
