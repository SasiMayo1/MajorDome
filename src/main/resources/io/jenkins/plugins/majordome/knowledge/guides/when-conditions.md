# when: run a stage only in some cases
keywords: when, condition, conditional, branch, expression, skip stage, only on main, condizione, condizionale, saltare, solo su main, solo se

```groovy
stage('Deploy') {
    when {
        allOf {
            branch 'main'                                   // multibranch jobs: the branch being built
            not { changeRequest() }                         // not a pull request
            expression { return params.DEPLOY == true }
        }
        beforeAgent true                                    // evaluate before allocating the agent
    }
    steps { sh './deploy.sh' }
}
```
Conditions: `branch 'release/*'` (glob; `comparator: 'REGEXP'` for regular expressions), `buildingTag()`,
`tag 'v*'`, `changeRequest()` (pull/merge requests; `changeRequest target: 'main'`), `environment name: 'ENV', value: 'prod'`,
`expression { ... }` (any Groovy returning true/false), `changeset '**/*.js'` (files changed), `triggeredBy 'TimerTrigger'`,
`equals expected: 2, actual: currentBuild.number`, combined with `allOf`, `anyOf`, `not`.
`beforeInput true` and `beforeOptions true` exist too.
A skipped stage is shown as skipped ("Stage skipped due to when conditional").
`branch` works only in multibranch Pipelines, where `BRANCH_NAME` is set; in a plain Pipeline job use
`expression { env.GIT_BRANCH == 'origin/main' }`.
