# Freestyle jobs and job types
keywords: freestyle, job type, job types, folder, view, maven project, convert to pipeline, migrate, tipi di job, cartella, vista, migrare a pipeline

- Freestyle: configured in the UI (SCM, triggers, build steps such as "Execute shell"/"Execute Windows batch
  command", post-build actions such as "Archive the artifacts", "Publish JUnit test result report"). Simple, but
  not versioned with the code and hard to review.
- Pipeline: the build is code (`Jenkinsfile`), versioned, reviewable, with stages, parallelism and restarts.
  Recommended for new jobs. Multibranch Pipeline: one Pipeline per branch/PR, see the "multibranch" guide.
- Folders group jobs, with their own credentials, libraries and permissions. Views are just lists of jobs.
- Converting Freestyle to Pipeline: each build step becomes a step (`sh`, `bat`), "Archive the artifacts" →
  `archiveArtifacts`, JUnit report → `junit`, "Build periodically" → `triggers { cron(...) }`, "This project is
  parameterized" → `parameters { }`, "Discard old builds" → `options { buildDiscarder(...) }`, "Build other projects"
  → `build job:`. The Snippet Generator (Pipeline Syntax) shows the step for most post-build actions.
- Copying a job: New Item → "Copy from"; renaming keeps its history.
