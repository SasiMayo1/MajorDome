# Go build errors
keywords: go, golang, go.mod, go.sum, go build, go test, missing go.sum entry, go mod tidy, go.mod requires go, toolchain, goproxy, goprivate, private module, cgo, gcc not found, cgo_enabled, gocache, gomodcache, test timed out, go: not found, errore go

- `missing go.sum entry for module providing package ...`: `go.sum` is not up to date: run `go mod tidy` and commit
  `go.mod` and `go.sum`.
- `go: go.mod requires go >= 1.22 (running go 1.20)`: the Go on the agent is older than the module needs: a Docker
  agent such as `golang:1.22`, or a newer Go installed on the agent.
- A private module fails through `proxy.golang.org` (`410 Gone`, `unknown revision`, `terminal prompts disabled`):
  set `GOPRIVATE=github.com/acme/*` so Go fetches it with Git directly, and give Git the credentials, e.g.
  `withCredentials([gitUsernamePassword(credentialsId: 'github-token')]) { sh 'go build ./...' }`.
- `dial tcp: lookup proxy.golang.org: no such host` / `i/o timeout`: no network or a proxy is needed: set
  `GOPROXY` to the company's module proxy, or vendor the modules (`go mod vendor`, then `-mod=vendor`).
- `cgo: C compiler "gcc" not found`: install gcc on the agent, or build without cgo: `CGO_ENABLED=0`.
- `go: not found` (exit code 127): Go is not on the agent: the Go plugin (`tools { go 'go-1.22' }`) or a Docker agent.
- `panic: test timed out after 10m0s`: a test hangs, or the suite needs more: `go test -timeout 20m ./...`.
- Caches: `GOCACHE` and `GOMODCACHE` in the workspace or on a shared volume; `permission denied` on them means two
  users (containers) share the same folder.
- Test results for Jenkins: `gotestsum --junitfile report.xml ./...`, then `junit 'report.xml'`.
