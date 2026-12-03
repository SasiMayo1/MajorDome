# Manual approval: input
keywords: input, approval, approve, manual, confirm, gate, promotion, approvazione, approvare, manuale, conferma, prima del deploy

```groovy
stage('Approve') {
    agent none                                    // do not hold an executor while waiting
    steps {
        timeout(time: 1, unit: 'DAYS') {
            input message: 'Deploy to production?', ok: 'Deploy', submitter: 'release-managers'
        }
    }
}
```
Declarative stage-level `input` (asked before the agent is allocated):
```groovy
stage('Deploy') {
    input { message 'Deploy?'; ok 'Yes'; submitter 'alice,release-managers'; parameters { string(name: 'TICKET', defaultValue: '') } }
    steps { echo "Ticket ${TICKET}" }
}
```
- `submitter`: users or groups allowed to approve (comma separated); administrators can always.
- Without `timeout` the build waits forever; aborting the build answers "abort".
- Waiting inside `node`/an agent keeps the executor busy: wait with `agent none`.
- `milestone()` before and after an input lets newer builds cancel older ones waiting at the same point.
