# Artifacts, test reports, stash
keywords: artifact, artifacts, archiveArtifacts, junit, test report, test results, stash, unstash, fingerprint, coverage, artefatti, archiviare, risultati dei test, report

```groovy
steps {
    sh 'mvn -B package'
    archiveArtifacts artifacts: 'target/*.jar', fingerprint: true, allowEmptyArchive: false
    junit testResults: 'target/surefire-reports/*.xml', allowEmptyResults: true
    stash name: 'app', includes: 'target/*.jar'          // to use the files on another agent
}
...
stage('Deploy') { agent { label 'deploy' } steps { unstash 'app'; sh './deploy.sh target/*.jar' } }
```
- `junit` (plugin junit) reads JUnit-format XML; failed tests make the build UNSTABLE, not FAILURE. Test results,
  trends and "age" of each failure appear on the build and job pages.
- Archived artifacts are stored on the controller under the build directory (or in external storage with
  artifact-manager-s3); keep their number down with `buildDiscarder(logRotator(artifactNumToKeepStr: '5'))`.
- `stash` is for files needed later in the same build; stashes are deleted at the end of the build. Not for large
  files: use an artifact repository.
- Coverage: plugin coverage (`recordCoverage(tools: [[parser: 'JACOCO']])`); static analysis: warnings-ng
  (`recordIssues(tools: [java(), spotBugs()])`).
- Copy artifacts from another job: plugin copyartifact, `copyArtifacts(projectName: 'lib', selector: lastSuccessful())`.
