# Shared libraries
keywords: shared library, shared libraries, library, @Library, vars, reuse, common code, libreria condivisa, librerie, riusare, codice comune

A shared library is a Git repository with reusable Pipeline code:
```
(root)
├── vars/
│   └── buildMaven.groovy      // global step: buildMaven(...)
├── src/org/acme/Utils.groovy  // classes: import org.acme.Utils
└── resources/org/acme/x.json  // libraryResource 'org/acme/x.json'
```
`vars/buildMaven.groovy`:
```groovy
def call(Map args = [:]) {
    sh "mvn -B ${args.goals ?: 'verify'}"
}
```
Register it in Manage Jenkins → System → Global Trusted Pipeline Libraries (name, default version, SCM), or in a
folder's configuration (then it runs in the sandbox). Use it:
```groovy
@Library('acme-lib@main') _       // the underscore is needed when nothing is imported
pipeline {
    agent any
    stages { stage('Build') { steps { buildMaven(goals: 'package') } } }
}
```
- `@Library('acme-lib') import org.acme.Utils` for classes; `library 'acme-lib@v2'` loads it dynamically.
- "Load implicitly" makes it available to every Pipeline without `@Library`.
- Global (trusted) libraries run outside the Groovy sandbox: only administrators should be able to change their repository.
- A whole pipeline can live in `vars/` (`def call() { pipeline { ... } }`) so each Jenkinsfile is one line.
