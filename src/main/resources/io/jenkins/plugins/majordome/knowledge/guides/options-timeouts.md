# options: timeouts, retries, history, concurrency
keywords: options, timeout, retry, buildDiscarder, logRotator, disableConcurrentBuilds, timestamps, skipDefaultCheckout, keep builds, old builds, opzioni, tempo massimo, riprovare, vecchie build, conservare

```groovy
options {
    timeout(time: 1, unit: 'HOURS')                            // abort the build after 1 hour
    retry(2)                                                   // run the whole Pipeline up to 2 more times on failure
    buildDiscarder(logRotator(numToKeepStr: '20', artifactNumToKeepStr: '5'))   // keep 20 builds, artifacts of 5
    disableConcurrentBuilds(abortPrevious: true)               // one build at a time; a new one aborts the running one
    timestamps()                                               // time in front of each log line
    skipDefaultCheckout()                                      // no automatic `checkout scm` at the start
    skipStagesAfterUnstable()
    quietPeriod(30)
    preserveStashes(buildCount: 5)
    parallelsAlwaysFailFast()
}
```
Stage level: `stage('Deploy') { options { timeout(time: 10, unit: 'MINUTES'); retry(3) } ... }`.
Steps: `timeout(5) { input 'Go?' }` (minutes), `retry(3) { sh './flaky.sh' }`,
`waitUntil { sh(script: 'curl -sf http://svc/health', returnStatus: true) == 0 }`, `sleep 10`.
Old builds and their disk usage: `buildDiscarder` (or "Discard old builds" in the job configuration) is the main way
to keep JENKINS_HOME small.
