# Notifications: email, Slack, Teams
keywords: email, mail, notify, notification, slack, teams, emailext, message, notifica, notifiche, avvisare, inviare una mail

- Email: configure the SMTP server in Manage Jenkins → System (E-mail Notification, or Extended E-mail Notification
  for the email-ext plugin).
```groovy
post {
    failure {
        mail to: 'team@example.com',
             subject: "FAILED: ${env.JOB_NAME} #${env.BUILD_NUMBER}",
             body: "See ${env.BUILD_URL}console"
    }
    fixed {
        emailext to: 'team@example.com', subject: "Fixed: ${env.JOB_NAME}",
                 body: '${SCRIPT, template="groovy-html.template"}', recipientProviders: [culprits(), requestor()]
    }
}
```
- Slack (plugin slack): configure workspace and credential in System, then
  `slackSend channel: '#ci', color: 'danger', message: "Failed: ${env.JOB_NAME} #${env.BUILD_NUMBER} (<${env.BUILD_URL}|open>)"`.
- Microsoft Teams: plugin office-365-connector (`office365ConnectorSend webhookUrl: ..., status: 'Failure'`), or
  a plain `httpRequest`/`curl` to an incoming webhook stored as a Secret text credential.
- Put notifications in `post` (`failure`, `fixed`, `regression`) to avoid a message for every green build.
