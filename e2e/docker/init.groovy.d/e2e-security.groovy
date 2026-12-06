// Runs at every start of the e2e Jenkins: local user database with one user
// (JTM_E2E_USER / JTM_E2E_PASSWORD, default testtest/testtest like the tests),
// full control once logged in, no anonymous read access, CSRF protection on (default).
import hudson.security.FullControlOnceLoggedInAuthorizationStrategy
import hudson.security.HudsonPrivateSecurityRealm
import jenkins.model.Jenkins
import jenkins.model.JenkinsLocationConfiguration

def env = System.getenv()
def user = env['JTM_E2E_USER'] ?: 'testtest'
def password = env['JTM_E2E_PASSWORD'] ?: 'testtest'

def jenkins = Jenkins.get()
def realm = new HudsonPrivateSecurityRealm(false)
realm.createAccount(user, password)
jenkins.setSecurityRealm(realm)

def strategy = new FullControlOnceLoggedInAuthorizationStrategy()
strategy.setAllowAnonymousRead(false)
jenkins.setAuthorizationStrategy(strategy)
jenkins.save()

JenkinsLocationConfiguration.get().setUrl('http://127.0.0.1:8080/')
