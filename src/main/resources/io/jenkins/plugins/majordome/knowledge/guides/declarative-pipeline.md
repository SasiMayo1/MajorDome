# Declarative Pipeline: structure of a Jenkinsfile
keywords: jenkinsfile, declarative, pipeline, stage, stages, steps, syntax, example, sintassi, esempio, scrivere, struttura

A Declarative Pipeline lives in a file named `Jenkinsfile` at the root of the repository (or in the job
configuration). Everything is inside `pipeline { }`, which needs `agent` and `stages`:

```groovy
pipeline {
    agent any                       // where to run: any agent; see the "agents" guide
    options { timeout(time: 30, unit: 'MINUTES') }
    environment { APP_ENV = 'test' }
    stages {
        stage('Build') {
            steps {
                sh 'mvn -B clean package'    // on Windows agents: bat 'mvn -B clean package'
            }
        }
        stage('Test') {
            steps {
                sh 'mvn -B test'
            }
        }
        stage('Deploy') {
            when { branch 'main' }
            steps {
                echo "Deploying build ${env.BUILD_NUMBER}"
            }
        }
    }
    post {
        always { junit 'target/surefire-reports/*.xml' }
        failure { echo 'The build failed' }
    }
}
```

Rules:
- Sections in order inside `pipeline`: `agent`, `environment`, `options`, `parameters`, `triggers`, `tools`, `stages`, `post`.
- Every `stage` has one of `steps`, `stages` (sequential nested stages), `parallel` or `matrix`.
- Inside `steps` only steps are allowed. For Groovy logic (loops, variables, if/else) wrap it in `script { ... }`.
- `tools { maven 'M3'; jdk 'jdk21' }` uses tool installations named in Manage Jenkins → Tools.
- Strings: single quotes are literal; double quotes interpolate Groovy (`"${env.BUILD_NUMBER}"`). For shell
  variables inside `sh` prefer single quotes, so the shell expands them, not Groovy: `sh 'echo $HOME'`.
- Validate a Jenkinsfile without running it: the "Pipeline Syntax" link of a Pipeline job (Snippet Generator,
  Declarative Directive Generator), or the `declarative-linter` command of the Jenkins CLI.
- Restart a finished Declarative build from one stage: "Restart from Stage" on the build page.
