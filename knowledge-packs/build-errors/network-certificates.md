# Network, proxy and certificate errors
keywords: network, proxy, dns, certificate, certificates, ssl, tls, https, pkix path building failed, unable to find valid certification path to requested target, sun.security.provider.certpath, sslhandshakeexception, x509, certificate signed by unknown authority, self signed, unable to get local issuer certificate, certificate has expired, connection refused, connection timed out, connect timed out, unknownhostexception, could not resolve host, no such host, no route to host, http_proxy, https_proxy, no_proxy, truststore, cacerts, keytool, rete, certificato, certificati

- `Could not resolve host` / `UnknownHostException` / `no such host`: DNS. The name is wrong, or that agent cannot
  resolve it (DNS inside a container, a VPN on some machines only). Check on the same agent: `getent hosts <host>`.
- `Connection refused`: the host answers but nothing listens on that port: the service is down, the port is wrong,
  or a firewall rejects it.
- `Connection timed out` / `connect timed out` / `No route to host`: packets are dropped: firewall, or a proxy is
  needed. With a company proxy, builds need `http_proxy`, `https_proxy` and `no_proxy` (some tools read only the
  upper-case names); Java tools `-Dhttps.proxyHost=... -Dhttps.proxyPort=...`; Maven `<proxies>` in settings.xml;
  Git `http.proxy`. The proxy in Manage Jenkins > Plugins > Advanced settings is only for the controller (plugin
  downloads, update center), not for builds.
- `PKIX path building failed: unable to find valid certification path to requested target` (Java, also Maven and
  Gradle): the server's certificate comes from a CA the JVM does not trust (a company CA, a proxy that inspects TLS).
  Import the CA into the JVM that runs: `keytool -importcert -cacerts -alias company-ca -file company-ca.crt`
  (Java 9+, default password `changeit`), or a separate truststore with `-Djavax.net.ssl.trustStore=...`. If the
  controller itself fails (plugin downloads, webhooks out), it is Jenkins' JVM, then restart it.
- `SSL certificate problem: unable to get local issuer certificate` (curl, Git) / `x509: certificate signed by
  unknown authority` (Go, Docker): add the CA to the system store (Debian/Ubuntu: copy it to
  `/usr/local/share/ca-certificates/` and run `update-ca-certificates`), or for Git only `http.sslCAInfo`.
- `certificate has expired`: the server's certificate is expired, or the agent's clock is wrong (check `date`).
- `No subject alternative names matching` / `hostname ... not verified`: the certificate is for another name; use
  the name it was issued for.
- Turning verification off (`curl -k`, `GIT_SSL_NO_VERIFY`, `strict-ssl=false`) is not a fix: it hides a
  man-in-the-middle. Trust the right CA instead.
