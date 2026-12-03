# Scripted Pipeline, and Declarative vs Scripted
keywords: scripted, node, groovy, declarative vs scripted, differenza, differenze, script, try catch

Scripted Pipeline is plain Groovy with Pipeline steps. It starts with `node`, which allocates an executor and
a workspace:

```groovy
node('linux') {
    stage('Checkout') { checkout scm }
    stage('Build') {
        try {
            sh 'make'
        } catch (err) {
            currentBuild.result = 'FAILURE'
            throw err
        } finally {
            junit allowEmptyResults: true, testResults: 'reports/*.xml'
        }
    }
}
```

Differences:
- Declarative (`pipeline { }`) has a fixed structure, is validated before it runs, has `post`, `when`,
  `options`, "Restart from Stage", and is easier to read. Recommended for most jobs.
- Scripted is more flexible (any Groovy control flow) but errors appear only while it runs.
- Declarative can contain Scripted code inside `script { }` blocks.
- Both run in the CPS engine: the script is persisted so it survives a controller restart. Local variables must
  be serializable; non-serializable objects (e.g. a `Matcher`) must be used inside a method annotated
  `@NonCPS` or not kept across steps (see the "common errors" guide, NotSerializableException).
- Groovy runs on the controller, not on the agent: heavy work belongs in `sh`/`bat` steps, which run on the agent.
