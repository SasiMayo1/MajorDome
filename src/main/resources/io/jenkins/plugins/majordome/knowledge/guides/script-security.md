# Groovy sandbox and script approval
keywords: sandbox, script approval, in-process script approval, rejectedaccessexception, scripts not permitted, script security, groovy, script console, approvare script, approvazione script

- Pipelines defined by non-administrators run in the Groovy sandbox (plugin script-security): only whitelisted
  methods are allowed. A blocked call fails with `Scripts not permitted to use method ...` and appears in
  Manage Jenkins → In-process Script Approval, where an administrator can approve the signature.
- Approve only harmless signatures. Some are dangerous (e.g. `java.io.File`, `Runtime.exec`, `Jenkins.getInstance`,
  `getClass`, reflection): approving them lets any Pipeline author run arbitrary code on the controller.
- Better alternatives: do the work in `sh`/`bat` on the agent, use plugin steps (readJSON, readYaml from
  pipeline-utility-steps; httpRequest), or move privileged code into a Global Trusted Pipeline Library that only
  administrators can change.
- Unchecking "Use Groovy Sandbox" in a job requires an administrator to approve the whole script.
- The Script Console (Manage Jenkins → Script Console) runs arbitrary Groovy as SYSTEM: only for administrators,
  and anything done there is not audited by the job history. MajorDome never uses it.
