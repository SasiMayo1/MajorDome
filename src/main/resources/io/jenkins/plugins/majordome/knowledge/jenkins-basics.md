Architecture: the controller schedules builds and stores config and history in JENKINS_HOME; builds run on agents (nodes) in executors, picked by label. Each job has a workspace directory on the agent that runs it. The built-in node should have 0 executors.
Job types: Freestyle (configured in the UI); Pipeline (a Jenkinsfile, inline in the job or "Pipeline script from SCM"); Multibranch Pipeline (one job per branch/PR, from the Jenkinsfile in each branch); Organization Folder; Folders group jobs, so names look like team/app.

Declarative Pipeline, in this order:
```groovy
pipeline {
    agent any                    // or: none, { label 'linux' }, { docker { image 'maven:3.9' } }
    options { timeout(time: 30, unit: 'MINUTES'); buildDiscarder(logRotator(numToKeepStr: '20')) }
    parameters { string(name: 'TARGET', defaultValue: 'dev', description: '') }
    triggers { cron('H 2 * * *') }   // H spreads the load; pollSCM('H/5 * * * *')
    environment { APP = 'shop'; TOKEN = credentials('token-id') }
    tools { maven 'maven-3' }    // names from Manage Jenkins > Tools
    stages {
        stage('Build') {
            when { branch 'main' }   // add beforeAgent true to skip before allocating the agent
            steps {
                sh 'mvn -B package'
                script { def v = readFile('VERSION').trim(); echo "version ${v}" }  // Groovy only in script {}
            }
        }
        stage('Tests') { parallel { stage('A') { steps { sh 'make a' } } stage('B') { steps { sh 'make b' } } } }
    }
    post { always { junit '**/target/*.xml' } failure { echo 'failed' } }   // also success, unstable, aborted, changed, cleanup
}
```
Rules: steps only inside steps { }; variables, if and loops only inside script { }; with agent none every stage needs its own agent; stages on different agents do not share files: use stash/unstash or archiveArtifacts. Use sh on Linux/macOS, bat or powershell on Windows.
Scripted Pipeline is plain Groovy: node('linux') { stage('Build') { sh 'make' } } with try/catch/finally. Do not mix the two styles in one Jenkinsfile, except script { } blocks inside Declarative.

Groovy strings: 'single' is literal; "double" interpolates ${...} in Groovy before the shell sees it; '''triple''' and """triple""" span lines. In sh "...", escape $ the shell must see as \$. Never interpolate secrets in Groovy: use sh 'curl -u "$USER:$PASS" ...' (single quotes, shell expands) inside withCredentials.
Credentials: stored in Manage Jenkins > Credentials (or a folder), used by id: withCredentials([usernamePassword(credentialsId: 'id', usernameVariable: 'USER', passwordVariable: 'PASS')]) { ... }, string(...) for secret text, sshUserPrivateKey(...) or sshagent(['id']) for SSH keys. Secrets are masked in the log.

Build results: SUCCESS; UNSTABLE (usually failing tests recorded by junit, or unstable step); FAILURE (a step failed, or error 'msg'); ABORTED (stopped by a user or a timeout); NOT_BUILT. catchError(buildResult: 'UNSTABLE') { ... } keeps going after a failure.
Useful environment: env.BUILD_NUMBER, env.JOB_NAME, env.WORKSPACE, env.BUILD_URL, env.BRANCH_NAME and env.CHANGE_ID (multibranch only), env.GIT_COMMIT (after checkout), params.NAME for parameters. currentBuild.result, currentBuild.currentResult.

Common errors and their cause:
- "No such DSL method 'x'": the plugin that provides step x is not installed (or the name is misspelled).
- "Scripts not permitted to use method ...": the Groovy sandbox blocked it; an admin approves it in Manage Jenkins > In-process Script Approval, or the code moves to a trusted shared library.
- "java.io.NotSerializableException": a non-serializable object (matcher, iterator, JSON object) kept in a variable across a step; use it in a @NonCPS method or drop it before the next step.
- "Required context class hudson.FilePath is missing": a step that needs a workspace ran outside node { } or with agent none at that level.
- "WorkflowScript: ... expected ..." / "Expected a step": Declarative syntax error, usually Groovy outside script { } or a missing brace.
- "Waiting for next available executor" / "There are no nodes with the label 'x'": no online agent has that label or all executors are busy.
- "Host key verification failed" / "Permission denied (publickey)": SSH credentials or known hosts of the Git server.
- An input step inside a stage with an agent holds that executor while waiting: put input in a stage with agent none, or use timeout.

Tips: Pipeline Syntax (the "Pipeline Syntax" link of a Pipeline job) generates the code of any installed step; Replay reruns a build with an edited script; the console log, test results and the stage view show where a build failed.
