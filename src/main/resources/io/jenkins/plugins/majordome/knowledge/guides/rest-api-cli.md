# REST API and CLI
keywords: rest api, api, json, curl, cli, jenkins-cli, remote, trigger from script, automation, buildWithParameters, api json, tree, automatizzare, da script, chiamare jenkins

Every page has a machine-readable form: append `/api/json` (or `/api/xml`). Use `tree` to choose fields:
```bash
curl -u alice:API_TOKEN "https://jenkins.example.com/job/app/lastBuild/api/json?tree=result,number,duration"
curl -u alice:API_TOKEN "https://jenkins.example.com/api/json?tree=jobs[name,color]"
curl -u alice:API_TOKEN -X POST "https://jenkins.example.com/job/app/build"                       # start
curl -u alice:API_TOKEN -X POST "https://jenkins.example.com/job/app/buildWithParameters?VERSION=2.0"
curl -u alice:API_TOKEN "https://jenkins.example.com/job/app/42/consoleText"                     # log
curl -u alice:API_TOKEN -X POST "https://jenkins.example.com/job/app/42/stop"                    # abort
curl -u alice:API_TOKEN "https://jenkins.example.com/job/app/config.xml"                         # job XML
```
- Jobs in folders: `/job/folder/job/app/`. Queue: `/queue/api/json`; nodes: `/computer/api/json`.
- Starting a build answers 201 with a `Location` header pointing to the queue item; poll it to get the build number.
- Use an API token (user profile → Security), not the password; with a token no crumb is needed.
- CLI: `java -jar jenkins-cli.jar -s https://jenkins.example.com/ -auth alice:API_TOKEN help` (download the jar from
  `/jnlpJars/jenkins-cli.jar`). Useful commands: `build app -p VERSION=2.0 -s -v`, `console app 42`, `list-jobs`,
  `install-plugin git -restart`, `safe-restart`, `declarative-linter < Jenkinsfile`, `reload-jcasc-configuration`.
