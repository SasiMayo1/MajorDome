# Starting other jobs; upstream and downstream
keywords: build step, downstream, upstream, trigger another job, chain, call job, propagate, wait, avviare un altro job, lanciare, a valle, a monte, catena

```groovy
def r = build job: 'deploy-app',
              parameters: [string(name: 'VERSION', value: env.VERSION), booleanParam(name: 'DRY_RUN', value: false)],
              wait: true,         // wait for the end (default)
              propagate: true     // fail this build if the downstream build fails (default)
echo "deploy-app finished: ${r.result} (#${r.number})"
```
- Jobs in folders: `build job: 'team/backend/main'` (relative names work too: `'../other'`).
- `wait: false` starts it and continues; `propagate: false` keeps going even if it fails (check `r.result`).
- Freestyle: "Build other projects" post-build action, or "Trigger parameterized build" (plugin parameterized-trigger).
- Triggered by another job: `triggers { upstream(upstreamProjects: 'lib-core,lib-api', threshold: hudson.model.Result.SUCCESS) }`.
- Use artifacts of the upstream job with copyArtifacts (plugin copyartifact).
- The build cause ("Started by upstream project …") is shown on the build page and in `currentBuild.getBuildCauses()`.
