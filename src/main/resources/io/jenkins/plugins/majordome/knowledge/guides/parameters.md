# Build parameters
keywords: parameters, parameter, params, string parameter, choice, boolean, input value, parametri, parametro, scelta, build with parameters

Declarative:
```groovy
pipeline {
    agent any
    parameters {
        string(name: 'VERSION', defaultValue: '1.0.0', description: 'Version to release')
        choice(name: 'ENV', choices: ['dev', 'staging', 'prod'], description: 'Target')
        booleanParam(name: 'DRY_RUN', defaultValue: true, description: 'Only print what would happen')
        text(name: 'NOTES', defaultValue: '', description: 'Release notes')
        password(name: 'PIN', defaultValue: '', description: 'One-time PIN')
    }
    stages {
        stage('Release') {
            steps {
                echo "Releasing ${params.VERSION} to ${params.ENV}"
                script { if (params.DRY_RUN) { echo 'dry run' } }
            }
        }
    }
}
```
- Read values with `params.NAME` (typed: booleanParam gives a boolean). They are also environment variables
  (`$VERSION` in `sh`).
- The `parameters` block updates the job configuration when the Pipeline runs: after adding or changing
  parameters the next build still uses the old definition; the one after uses the new parameters.
- Scripted: `properties([parameters([string(name: 'VERSION', defaultValue: '1.0.0')])])`.
- Start with parameters: "Build with Parameters" in the UI, `build job: 'x', parameters: [string(name: 'VERSION', value: '2.0')]`
  from another Pipeline, or `POST /job/x/buildWithParameters?VERSION=2.0` from the REST API.
- Active Choices (plugin uno-choice) provides parameters whose choices depend on other parameters.
