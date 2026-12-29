# Parallel stages and matrix
keywords: parallel, matrix, concurrent, axes, axis, failFast, in parallelo, parallelo, contemporaneamente, matrice

Parallel stages:
```groovy
stage('Tests') {
    failFast true                       // abort the other branches when one fails
    parallel {
        stage('Unit')        { steps { sh 'make unit' } }
        stage('Integration') { agent { label 'docker' } steps { sh 'make it' } }
    }
}
```
Matrix (every combination of the axes):
```groovy
stage('Build') {
    matrix {
        axes {
            axis { name 'OS';  values 'linux', 'windows' }
            axis { name 'JDK'; values '17', '21' }
        }
        excludes { exclude { axis { name 'OS'; values 'windows' }; axis { name 'JDK'; values '17' } } }
        agent { label "${OS}" }
        stages { stage('Compile') { steps { echo "OS=${OS} JDK=${JDK}" } } }
    }
}
```
Scripted: `parallel unit: { sh 'make unit' }, it: { sh 'make it' }`, or build a map of closures in a loop and
pass it to `parallel`.
Each parallel branch needs its own executor if it declares an agent; otherwise branches share the stage's workspace,
so avoid writing the same files.
