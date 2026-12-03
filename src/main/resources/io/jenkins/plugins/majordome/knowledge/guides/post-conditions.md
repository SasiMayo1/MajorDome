# post: actions after a stage or the whole Pipeline
keywords: post, always, success, failure, unstable, aborted, changed, fixed, regression, cleanup, after build, dopo la build, in caso di errore, fallimento

```groovy
post {
    always   { junit 'reports/**/*.xml' }            // in every case
    success  { echo 'OK' }
    failure  { mail to: 'team@example.com', subject: "${env.JOB_NAME} #${env.BUILD_NUMBER} failed", body: "${env.BUILD_URL}" }
    unstable { echo 'tests failed' }                 // result UNSTABLE (e.g. failed tests reported by junit)
    aborted  { echo 'stopped' }
    changed  { echo 'result differs from the previous build' }
    fixed    { echo 'back to success after a failure or unstable build' }
    regression { echo 'failure/unstable/aborted after a success' }
    cleanup  { cleanWs() }                           // runs last, after all the others
}
```
- `post` can be at the end of `pipeline` or inside a `stage`.
- Order: always, changed, fixed, regression, aborted, failure, success, unstable, unsuccessful, cleanup.
- `unsuccessful` = anything other than SUCCESS.
- Results: SUCCESS, UNSTABLE (usually failed tests), FAILURE (a step failed), ABORTED (stopped by a user or a
  timeout), NOT_BUILT. Set it by hand with `currentBuild.result = 'UNSTABLE'` or `unstable('reason')`.
- `catchError(buildResult: 'SUCCESS', stageResult: 'FAILURE') { sh './flaky.sh' }` marks only the stage as failed
  and lets the Pipeline continue.
