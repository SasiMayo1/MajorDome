# Maven build errors
keywords: maven, mvn, pom, pom.xml, dependency, dependencies, artifact, could not resolve dependencies, could not find artifact, could not transfer artifact, non-resolvable parent pom, compilation failure, cannot find symbol, invalid target release, release version not supported, surefire, there are test failures, forked vm terminated, enforcer, settings.xml, mirror, nexus, artifactory, 401, not authorized, maven_opts, invalid loc header, errore maven, dipendenza, dipendenze, compilazione

- `Could not resolve dependencies for project ...` / `Could not find artifact g:a:v in central`: that version is
  not in the repositories Maven uses, or the company repository is not configured. Check the coordinates. For a
  private repository, keep a `settings.xml` with its `<mirror>`/`<repository>` in Jenkins (Config File Provider
  plugin) and pass it: `configFileProvider([configFile(fileId: 'maven-settings', variable: 'MVN_SETTINGS')]) {
  sh 'mvn -s "$MVN_SETTINGS" -B verify' }`.
- `Could not transfer artifact ... status code: 401` / `Not authorized`: the repository's credentials are missing
  or wrong. In `settings.xml` a `<server>` whose `<id>` is the repository's id, with the password from Jenkins
  credentials (`withCredentials`, then `${env.REPO_PASSWORD}` in the file), never written in the job.
- `Could not transfer artifact ... Connect timed out` / `PKIX path building failed`: network, proxy or company
  certificate, see "Network, proxy and certificate errors".
- `Non-resolvable parent POM`: the parent is in no reachable repository, or `<relativePath>` points to the wrong
  place: build and publish the parent first, or fix the path.
- `Compilation failure` then `cannot find symbol`: an error in the code, or a class from a dependency that is not
  declared. The `[ERROR]` lines name the file and the line.
- `invalid target release: 17` / `release version 21 not supported`: the JDK on the agent is older than the project
  needs. Use `tools { jdk 'jdk-21' }` (defined in Manage Jenkins > Tools) or a Docker agent with the right JDK;
  `mvn -v` in the log shows which Java runs.
- `There are test failures` / `Tests run: 40, Failures: 2`: tests failed; the reports are in
  `target/surefire-reports/`. Publish them with `junit '**/target/surefire-reports/*.xml'`; with
  `-Dmaven.test.failure.ignore=true` the build becomes UNSTABLE instead of FAILURE.
- `The forked VM terminated without properly saying goodbye`: the test JVM crashed, usually out of memory or killed
  (exit 137): raise `-Xmx` in surefire's `argLine`, or the container's memory.
- `java.lang.OutOfMemoryError: Java heap space` in Maven itself: `environment { MAVEN_OPTS = '-Xmx2g' }`.
- `Rule ... failed with message` (maven-enforcer-plugin): a rule of the project (Java or Maven version, banned
  dependency) is not met; the message says which.
- `mvn: not found` (exit code 127): Maven is not on the agent: `tools { maven 'maven-3' }` or a Docker agent such
  as `maven:3-eclipse-temurin-21`.
- `invalid LOC header` / `zip END header not found`: a corrupt download in `~/.m2/repository`; delete that
  artifact's folder and build again.
- In CI always `-B` (batch mode). `-U` forces new SNAPSHOTs; `-e` or `-X` show more details.
