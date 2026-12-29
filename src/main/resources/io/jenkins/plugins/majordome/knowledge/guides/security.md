# Security: users, permissions, tokens
keywords: security, permission, permissions, authorization, matrix, role, roles, rbac, ldap, sso, user, users, api token, csrf, crumb, sicurezza, permessi, ruoli, utenti, accesso

- Security realm = who you are (Jenkins' own user database, LDAP, Active Directory, OpenID Connect/SAML SSO,
  GitHub OAuth). Authorization strategy = what you may do: "Matrix-based security" and "Project-based Matrix"
  (plugin matrix-auth), "Role-Based Strategy" (plugin role-strategy, roles by job name pattern), or
  "Logged-in users can do anything" (not for production). Configure both in Manage Jenkins → Security.
- Key permissions: Overall/Administer (everything), Overall/Read (see Jenkins at all), Job/Read, Job/Build,
  Job/Cancel, Job/Configure, Job/Workspace, Credentials/View, Agent/Connect, Run/Replay (replay = run modified
  Pipeline code: grant carefully), Overall/SystemRead and Overall/Manage (limited admin, behind system properties).
- Folders can restrict who sees their jobs (Project-based Matrix on the folder; "inherit" can be blocked).
- API access: users create API tokens in their profile (Security → API Token); use `user:token` with Basic auth.
  With a token no CSRF crumb is needed.
- CSRF protection (crumbs) is always on for browser sessions.
- Agents: agent-to-controller access control is always on; don't run builds on the controller; agents should not
  hold credentials they don't need.
- Keep core and plugins updated; read security advisories (jenkins.io/security/advisories), shown in Manage Jenkins.
- Audit: plugin audit-trail logs configuration changes and who started what; job config history: jobConfigHistory.
