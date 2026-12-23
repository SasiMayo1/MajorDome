# Docker errors in builds
keywords: docker, dockerfile, docker build, docker push, docker pull, docker login, image, container, registry, docker.sock, permission denied while trying to connect to the docker daemon socket, cannot connect to the docker daemon, no space left on device, toomanyrequests, pull rate limit, manifest unknown, no matching manifest, unauthorized, authentication required, requested access to the resource is denied, copy failed, build context, dockerignore, oomkilled, exit code 137, x509, errore docker, immagine

- `permission denied while trying to connect to the Docker daemon socket at unix:///var/run/docker.sock`: the user
  that runs the agent (often `jenkins`) is not in the `docker` group. `sudo usermod -aG docker jenkins`, then restart
  the agent (groups are read at login). Being in that group is the same as being root on that machine.
- `Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?`: no Docker on
  that agent, or the build runs inside a container without the socket. Use an agent that has Docker (by label), or
  in Kubernetes a tool that needs no daemon (kaniko, buildah).
- `toomanyrequests: You have reached your pull rate limit`: Docker Hub's limit for anonymous pulls. Log in with a
  credential (`docker.withRegistry('https://index.docker.io/v1/', 'dockerhub-creds') { ... }`) or use a registry
  mirror.
- `unauthorized: authentication required` / `denied: requested access to the resource is denied` on push: not
  logged in to that registry, or the image name lacks the registry and namespace
  (`registry.acme.com/team/app:1.0`).
- `manifest unknown` / `not found`: that tag does not exist. `no matching manifest for linux/arm64`: the image has no
  build for the agent's platform: `--platform linux/amd64` or a multi-architecture image.
- `no space left on device`: images and build cache fill the agent's disk: `docker system prune -af --filter
  until=72h` and `docker builder prune` on a schedule.
- `COPY failed: file not found in build context` / `failed to compute cache key`: paths in the Dockerfile are
  relative to the build context (the folder given to `docker build`), and `.dockerignore` may exclude the file.
- `exit code 137` / `OOMKilled`: the container hit its memory limit.
- `x509: certificate signed by unknown authority` from a company registry: its CA goes in
  `/etc/docker/certs.d/<registry host>/ca.crt` on the agent.
- `agent { docker { image 'maven:3-eclipse-temurin-21' } }` needs the Docker Pipeline plugin and Docker on the agent;
  the workspace is mounted at the same path inside the container.
