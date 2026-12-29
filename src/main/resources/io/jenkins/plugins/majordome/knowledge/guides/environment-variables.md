# Environment variables
keywords: environment, env, variable, variables, BUILD_NUMBER, BUILD_URL, JOB_NAME, WORKSPACE, BRANCH_NAME, GIT_COMMIT, variabile, variabili, ambiente, withEnv

Built-in variables (full list at `JENKINS_URL/env-vars.html` and in Pipeline Syntax → Global Variables Reference):
`BUILD_NUMBER`, `BUILD_ID`, `BUILD_URL`, `BUILD_TAG`, `JOB_NAME` (full name with folders), `JOB_BASE_NAME`,
`JOB_URL`, `JENKINS_URL`, `WORKSPACE`, `NODE_NAME`, `NODE_LABELS`, `EXECUTOR_NUMBER`.
Multibranch: `BRANCH_NAME`, `CHANGE_ID`, `CHANGE_TARGET`, `CHANGE_AUTHOR`, `TAG_NAME`.
Git plugin: `GIT_COMMIT`, `GIT_PREVIOUS_SUCCESSFUL_COMMIT`, `GIT_BRANCH`, `GIT_URL`.

```groovy
pipeline {
    agent any
    environment {
        VERSION = "1.${env.BUILD_NUMBER}"          // whole Pipeline
    }
    stages {
        stage('Build') {
            environment { MAVEN_OPTS = '-Xmx1g' }   // only this stage
            steps {
                sh 'echo $VERSION $MAVEN_OPTS'
                withEnv(['DEBUG=1']) { sh './run.sh' }
                script { env.RESULT_DIR = 'out' }     // set at run time, visible in later stages
            }
        }
    }
}
```
- In Groovy: `env.BUILD_NUMBER` (always a String). In `sh` with single quotes: `$BUILD_NUMBER`.
- `currentBuild` gives build data: `currentBuild.number`, `.result`, `.currentResult`, `.durationString`,
  `.previousBuild`, `.changeSets`, `currentBuild.displayName = "v${VERSION}"`, `currentBuild.description = '...'`.
- Capture command output: `def out = sh(script: 'git rev-parse --short HEAD', returnStdout: true).trim()`;
  exit code: `def rc = sh(script: './check.sh', returnStatus: true)`.
