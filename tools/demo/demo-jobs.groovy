// Demo jobs for the README screenshots: made-up names and failures, no real data.
import hudson.model.FreeStyleProject
import hudson.tasks.Shell
import hudson.tasks.junit.JUnitResultArchiver
import jenkins.model.Jenkins

def j = Jenkins.get()

// One user, who signs in: proposals name her, builds are started by her.
if (!(j.securityRealm instanceof hudson.security.HudsonPrivateSecurityRealm)) {
    def realm = new hudson.security.HudsonPrivateSecurityRealm(false)
    j.securityRealm = realm
    def strategy = new hudson.security.FullControlOnceLoggedInAuthorizationStrategy()
    strategy.allowAnonymousRead = false
    j.authorizationStrategy = strategy
}
if (hudson.model.User.getById('alice', false) == null) {
    j.securityRealm.createAccount('alice', 'demo-only-password')
    hudson.model.User.getById('alice', false).fullName = 'Alice'
}
j.save()

def job = { String name, String description, String script, boolean junit ->
    FreeStyleProject p = j.getItem(name) ?: j.createProject(FreeStyleProject, name)
    p.description = description
    p.buildersList.clear()
    p.buildersList.add(new Shell(script))
    p.publishersList.clear()
    if (junit) {
        def a = new JUnitResultArchiver('report.xml')
        a.allowEmptyResults = true
        p.publishersList.add(a)
    }
    p.save()
    p
}

def report = { String suite, List<String> cases ->
    "cat > report.xml <<'XML'\n<testsuite name=\"${suite}\" tests=\"${cases.size()}\">\n" + cases.join('\n') + "\n</testsuite>\nXML\n"
}

// Fails since build 3: a test broken by the change in that build.
def payments = job('payments-service', 'Payments REST service (Maven).', '''
echo "[INFO] Scanning for projects..."
echo "[INFO] Building payments-service 2.4.${BUILD_NUMBER}"
echo "[INFO] --- surefire:3.2.5:test (default-test) @ payments-service ---"
if [ "$BUILD_NUMBER" -ge 3 ]; then
  echo "[ERROR] Tests run: 42, Failures: 1, Errors: 0, Skipped: 0"
  echo "[ERROR] Failures:"
  echo "[ERROR]   RefundServiceTest.refundsPartialAmount:57 expected:<50.00> but was:<0.00>"
  echo "[ERROR] BUILD FAILURE"
''' + report('payments', [
        '<testcase classname="com.example.payments.RefundServiceTest" name="refundsPartialAmount"><failure message="expected:&lt;50.00&gt; but was:&lt;0.00&gt;">org.opentest4j.AssertionFailedError: expected: &lt;50.00&gt; but was: &lt;0.00&gt;\n\tat com.example.payments.RefundServiceTest.refundsPartialAmount(RefundServiceTest.java:57)</failure></testcase>',
        '<testcase classname="com.example.payments.RefundServiceTest" name="refundsFullAmount"/>',
        '<testcase classname="com.example.payments.ChargeServiceTest" name="chargesCard"/>']) + '''
  exit 1
fi
echo "[INFO] Tests run: 42, Failures: 0, Errors: 0, Skipped: 0"
''' + report('payments', [
        '<testcase classname="com.example.payments.RefundServiceTest" name="refundsPartialAmount"/>',
        '<testcase classname="com.example.payments.RefundServiceTest" name="refundsFullAmount"/>',
        '<testcase classname="com.example.payments.ChargeServiceTest" name="chargesCard"/>']) + '''
echo "[INFO] BUILD SUCCESS"
''', true)

// A test that fails on and off: for the flaky list and the quarantine.
def e2e = job('checkout-e2e', 'End-to-end tests of the checkout, every night.', '''
echo "Running 12 end-to-end tests against staging"
if [ $((BUILD_NUMBER % 2)) -eq 1 ]; then
''' + report('e2e', [
        '<testcase classname="e2e.CheckoutTest" name="paysWithCard"><failure message="Timed out after 30s waiting for #pay-button">TimeoutError: Timed out after 30s waiting for #pay-button</failure></testcase>',
        '<testcase classname="e2e.CheckoutTest" name="appliesCoupon"/>']) + '''
else
''' + report('e2e', [
        '<testcase classname="e2e.CheckoutTest" name="paysWithCard"/>',
        '<testcase classname="e2e.CheckoutTest" name="appliesCoupon"/>']) + '''
fi
''', true)

// Fails on a certificate error: an error the knowledge pack knows.
def api = job('inventory-api', 'Inventory API (Maven), deployed by deploy-staging.', '''
echo "[INFO] Building inventory-api 1.9.${BUILD_NUMBER}"
if [ "$BUILD_NUMBER" -ge 2 ]; then
  echo "[ERROR] Failed to execute goal on project inventory-api: Could not resolve dependencies for project com.example:inventory-api:jar:1.9.${BUILD_NUMBER}: Could not transfer artifact com.example:common:jar:3.1 from/to nexus (https://nexus.example.com/repository/maven-public/): PKIX path building failed: sun.security.provider.certpath.SunCertPathBuilderException: unable to find valid certification path to requested target"
  echo "[ERROR] BUILD FAILURE"
  exit 1
fi
echo "[INFO] BUILD SUCCESS"
''', false)

def web = job('web-frontend', 'Storefront web app (npm).', '''
echo "> storefront@3.2.0 build"
echo "> vite build"
echo "dist/index.html   0.46 kB"
echo "built in 4.21s"
''', false)

def deploy = job('deploy-staging', 'Deploys the services to the staging cluster.', '''
echo "kubectl --context staging apply -f k8s/"
echo "deployment.apps/payments-service configured"
echo "deployment.apps/inventory-api configured"
''', false)

// Builds once, after start, in order: the numbers and results the screenshots need.
Thread.start('demo-builds') {
    while (j.initLevel != hudson.init.InitMilestone.COMPLETED) {
        sleep 1000
    }
    sleep 5000
    [[web, 3], [deploy, 2], [payments, 4], [e2e, 5], [api, 3]].each { p, n ->
        while (p.builds.size() < n) {
            p.scheduleBuild2(0, new hudson.model.Cause.UserIdCause('alice')).get()
        }
    }
}
