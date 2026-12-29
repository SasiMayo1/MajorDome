# Gradle build errors
keywords: gradle, gradlew, gradle wrapper, build.gradle, build.gradle.kts, kotlin dsl, could not resolve all files, could not find, execution failed for task, unsupported class file major version, unsupported java, toolchain, gradlew permission denied, daemon disappeared, jvm heap space is exhausted, metaspace, timeout waiting to lock, gradle_user_home, errore gradle

- Use the wrapper of the project: `sh './gradlew build --no-daemon'` (Windows: `bat 'gradlew.bat build'`).
  `./gradlew: Permission denied`: the file lost its execute bit in Git: `git update-index --chmod=+x gradlew` and
  commit it (or `sh 'chmod +x gradlew'` before).
- `Could not resolve all files for configuration ...` / `Could not find com.acme:lib:1.2`: that version is in none
  of the `repositories { }` of the build, or the network or proxy blocks them (proxy: `systemProp.https.proxyHost`
  and `systemProp.https.proxyPort` in `gradle.properties`).
- `Received status code 401 from server`: the repository's credentials; give them with `withCredentials` as
  environment variables, e.g. `ORG_GRADLE_PROJECT_repoUser` / `ORG_GRADLE_PROJECT_repoPassword`, read as project
  properties by the build script.
- `Unsupported class file major version 65`: the build runs on Java 21 (major version 65 = Java 21, 61 = Java 17)
  and this Gradle is too old for Java 21, which needs Gradle 8.5 or later. Fix: update the wrapper
  (`./gradlew wrapper --gradle-version 8.10`, commit the changed files), or run the build on Java 17. Same cause:
  `Your build is currently configured to use Java 21 and Gradle 7.x`.
- `Execution failed for task ':app:compileJava'`: a compile error: read the lines under `* What went wrong:`.
- `Execution failed for task ':test'` / `There were failing tests`: the reports are in `build/test-results/`;
  `junit '**/build/test-results/**/*.xml'` publishes them.
- `Gradle build daemon disappeared unexpectedly` / `Expiring Daemon because JVM heap space is exhausted`: out of
  memory. `org.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=512m` in `gradle.properties`; in CI `--no-daemon`.
- `Timeout waiting to lock ... It is currently in use by another Gradle instance`: two builds on the same agent share
  one Gradle home; give each its own: `environment { GRADLE_USER_HOME = "${WORKSPACE}/.gradle" }`.
- `--stacktrace` or `--info` show more details.
