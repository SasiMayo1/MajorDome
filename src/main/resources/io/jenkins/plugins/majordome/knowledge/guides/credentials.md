# Using credentials in a Pipeline
keywords: credentials, credential, secret, password, token, username, ssh key, withCredentials, credenziali, segreto, segreti, chiave, usare credenziali

Credentials are stored in Jenkins (Manage Jenkins → Credentials, or in a folder) and referenced by their ID.
Types: Username with password, Secret text, Secret file, SSH Username with private key, Certificate.

Binding with `withCredentials` (plugin credentials-binding):
```groovy
withCredentials([usernamePassword(credentialsId: 'nexus', usernameVariable: 'USER', passwordVariable: 'PASS')]) {
    sh 'curl -u "$USER:$PASS" https://nexus.example.com/...'      // single quotes: the shell expands, not Groovy
}
withCredentials([string(credentialsId: 'api-token', variable: 'TOKEN')]) {
    sh 'curl -H "Authorization: Bearer $TOKEN" https://api.example.com'
}
withCredentials([file(credentialsId: 'kubeconfig', variable: 'KUBECONFIG')]) {
    sh 'kubectl get pods'
}
withCredentials([sshUserPrivateKey(credentialsId: 'deploy-key', keyFileVariable: 'KEY', usernameVariable: 'SSH_USER')]) {
    sh 'ssh -i "$KEY" "$SSH_USER@host" uptime'
}
```

In Declarative, `credentials()` in `environment`:
```groovy
environment {
    NEXUS = credentials('nexus')      // username/password: also sets NEXUS_USR and NEXUS_PSW
    TOKEN = credentials('api-token')  // secret text
}
```

SSH agent forwarding for git/ssh: `sshagent(['deploy-key']) { sh 'git push origin main' }` (plugin ssh-agent).

Good practice:
- Never interpolate secrets with Groovy double quotes (`sh "echo ${PASS}"`): the secret ends up in the command
  line and Jenkins warns "A secret was passed to sh using Groovy String interpolation". Use single quotes.
- Jenkins masks bound secrets in the console log, but not transformed values (e.g. base64 of a secret).
- Scope credentials to a folder when only its jobs need them.
