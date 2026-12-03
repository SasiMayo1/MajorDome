/*
 * ci.jenkins.io, once the plugin is hosted in the jenkinsci organization.
 * See https://github.com/jenkins-infra/pipeline-library/
 */
buildPlugin(
  forkCount: '1C',
  useContainerAgent: true,
  configurations: [
    [platform: 'linux', jdk: 21],
    [platform: 'windows', jdk: 21],
  ])
