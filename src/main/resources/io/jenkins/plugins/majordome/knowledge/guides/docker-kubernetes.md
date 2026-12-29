# Docker and Kubernetes agents
keywords: docker, container, image, kubernetes, k8s, pod, podTemplate, dockerfile, docker build, cloud, contenitore, immagine

Docker Pipeline plugin (docker-workflow); the agent needs Docker installed:
```groovy
pipeline {
    agent { docker { image 'maven:3.9-eclipse-temurin-21'; args '-v $HOME/.m2:/root/.m2'; label 'docker' } }
    stages { stage('Build') { steps { sh 'mvn -B verify' } } }
}
```
- `agent { dockerfile { filename 'Dockerfile.ci'; dir 'ci' } }` builds the image from the repository.
- Build and push an image: `script { def img = docker.build("acme/app:${env.BUILD_NUMBER}"); docker.withRegistry('https://registry.example.com', 'registry-cred') { img.push(); img.push('latest') } }`.
- `docker.image('postgres:16').withRun('-e POSTGRES_PASSWORD=x') { c -> sh 'make it' }` runs a side container.

Kubernetes plugin: each build gets a pod as agent.
```groovy
pipeline {
    agent {
        kubernetes {
            yaml '''
apiVersion: v1
kind: Pod
spec:
  containers:
  - name: maven
    image: maven:3.9-eclipse-temurin-21
    command: ["sleep"]
    args: ["infinity"]
'''
            defaultContainer 'maven'
        }
    }
    stages { stage('Build') { steps { sh 'mvn -B verify' } } }
}
```
- The cloud (Kubernetes URL, namespace, Jenkins URL and tunnel) is configured in Manage Jenkins → Clouds.
- `container('name') { sh '...' }` runs steps in another container of the pod. The `jnlp` container is the agent.
- Building images inside Kubernetes without Docker: kaniko or buildah containers.
