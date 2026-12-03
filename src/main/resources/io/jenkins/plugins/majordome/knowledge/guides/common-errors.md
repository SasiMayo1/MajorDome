# Common error messages and what they mean
keywords: error, errors, exception, failed, failure, message, no such dsl method, notserializableexception, permission denied, publickey, no nodes with the label, out of memory, outofmemoryerror, cannot run program, command not found, exit code, script returned exit code, errore, errori, eccezione, significa, messaggio

- `No such DSL method 'xyz' found among steps [...]`: the step does not exist here. Either a typo, or the plugin
  that provides it is not installed (e.g. `sshagent` needs ssh-agent, `slackSend` needs slack, `docker` needs
  docker-workflow), or the syntax is wrong (e.g. a Declarative directive used in the wrong place).
- `script returned exit code 1` (or 127, 137…): the shell command failed; look at the lines just before in the log.
  127 = command not found (not installed on the agent or not in PATH); 137 = killed (often out of memory, OOMKilled
  in Kubernetes); 143 = terminated (timeout or abort).
- `Cannot run program "nohup"` / `sh: not found`: a `sh` step on a Windows agent; use `bat` or `powershell`.
- `java.io.NotSerializableException: java.util.regex.Matcher` (or another class): a non-serializable object is kept
  in a variable across a step in CPS Groovy. Use it inside a `@NonCPS` method, or don't store it.
- `Scripts not permitted to use method ...` / `RejectedAccessException`: the Groovy sandbox blocked a call. An
  administrator can approve it in Manage Jenkins → In-process Script Approval (only if it is safe), or move the code
  to a trusted shared library or a shell script.
- `Permission denied (publickey)` / `Host key verification failed`: SSH credential missing or wrong in the job or
  `sshagent`, or the host key is unknown (Git Host Key Verification setting).
- `There are no nodes with the label 'x'` / `Waiting for next available executor`: no online node with that label
  and a free executor.
- `java.lang.OutOfMemoryError` in the controller log: raise the heap (`-Xmx` in the service's JAVA_OPTS), reduce
  kept builds and huge console logs. In a build: the build tool's memory (MAVEN_OPTS, Gradle jvmargs).
- `ERROR: Couldn't find any revision to build`: the branch configured in the job does not exist in the repository.
- `java.nio.file.NoSuchFileException` / `No such file or directory` with workspace paths: the step runs in a
  different directory or agent than expected; use `dir('sub') { ... }`, `stash/unstash`, or `pwd()` to check.
- `Timeout has been exceeded` / `Cancelling nested steps due to timeout`: the `timeout` option or step fired.
- `HTTP ERROR 403 No valid crumb`: a POST without the CSRF crumb; API clients should use an API token (then no crumb
  is needed) or fetch `/crumbIssuer/api/json`.
- `java.lang.UnsupportedClassVersionError` on an agent: the agent's Java is older than the controller requires;
  agents need the same major Java version as Jenkins supports (17 or 21 for current releases).
