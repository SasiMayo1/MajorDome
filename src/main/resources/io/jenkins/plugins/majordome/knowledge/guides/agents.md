# Agents, nodes, labels and executors
keywords: agent, agents, node, nodes, label, labels, executor, executors, built-in, controller, slave, nodo, nodi, etichetta, esecutori, ssh agent, inbound, jnlp

- The controller runs Jenkins itself; builds should run on agents (nodes). Set the built-in node's executors to 0
  (Manage Jenkins → Nodes → Built-In Node → Configure) so builds never run on the controller.
- Each node has a number of executors (parallel builds) and labels. Pipelines choose nodes by label.
- Connection types: SSH (the controller connects to the agent; plugin ssh-slaves, "SSH Build Agents"), inbound
  (the agent connects to the controller over WebSocket or TCP: `java -jar agent.jar -url ... -secret ... -name ...`),
  or cloud agents created on demand (Docker, Kubernetes, EC2…).

Declarative:
```groovy
pipeline {
    agent none                                   // choose per stage
    stages {
        stage('Linux')   { agent { label 'linux && docker' } steps { sh 'uname -a' } }
        stage('Windows') { agent { label 'windows' }         steps { bat 'ver' } }
    }
}
```
`agent any` = any node; `agent { label 'x' }`; `agent { docker { image 'maven:3.9-eclipse-temurin-21' } }`;
`agent { node { label 'x'; customWorkspace '/data/ws' } }`.

Scripted: `node('linux') { ... }`.

A build "Waiting for next available executor" or "There are no nodes with the label 'x'" means no online node
with that label has a free executor: check the label spelling, that the node is online, and its executors.
Taking a node offline (Mark this node temporarily offline) lets running builds finish but starts no new ones.
