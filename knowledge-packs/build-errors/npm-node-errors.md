# npm, Node.js and Yarn errors
keywords: npm, node, nodejs, node.js, yarn, pnpm, package.json, package-lock.json, npm ci, npm install, eresolve, unable to resolve dependency tree, peer dependency, enoent, eacces, e404, e401, eneedauth, etimedout, self_signed_cert_in_chain, unable_to_get_issuer_cert_locally, node-gyp, gyp err, heap out of memory, node: not found, npmrc, registry, errore npm

- In CI prefer `npm ci`: it installs exactly what `package-lock.json` says. `npm ci can only install packages when
  your package.json and package-lock.json are in sync`: run `npm install` on a developer machine and commit the
  updated lock file.
- `ERESOLVE unable to resolve dependency tree`: two packages ask for incompatible versions of a peer dependency
  (npm 7 and later). Fix the versions; `--legacy-peer-deps` only as a stopgap.
- `npm ERR! 404 Not Found` for a scoped package (`@acme/lib`) / `E401` / `ENEEDAUTH`: the private registry is not
  configured or the token is missing or expired. An `.npmrc` with `@acme:registry=https://npm.acme.com/` and
  `//npm.acme.com/:_authToken=${NPM_TOKEN}`, and the token from a Secret text credential:
  `withCredentials([string(credentialsId: 'npm-token', variable: 'NPM_TOKEN')]) { sh 'npm ci' }`.
- `EACCES: permission denied` on `~/.npm` or `node_modules`: the files belong to another user (a container that ran
  as root, for instance). Wipe the workspace or run as the same user; never `sudo npm` in a build.
- `ENOENT: no such file or directory, open '.../package.json'`: the step runs in the wrong folder:
  `dir('frontend') { sh 'npm ci' }`.
- `node: not found` / `npm: not found` (exit code 127): Node is not on the agent: the NodeJS plugin
  (`tools { nodejs 'node-20' }`) or a Docker agent such as `node:20`.
- `JavaScript heap out of memory`: `environment { NODE_OPTIONS = '--max-old-space-size=4096' }`.
- `gyp ERR!`: a native module is compiled and the agent lacks `python3`, `make` or a C++ compiler, or the Node
  version is newer than the module supports.
- `ETIMEDOUT`, `SELF_SIGNED_CERT_IN_CHAIN`, `UNABLE_TO_GET_ISSUER_CERT_LOCALLY`: proxy or company certificate:
  `npm config set proxy ...` / `https-proxy`, and `NODE_EXTRA_CA_CERTS=/path/company-ca.pem`. Not `strict-ssl=false`.
- Faster installs: `npm ci --prefer-offline --cache .npm` keeps the cache in the workspace.
