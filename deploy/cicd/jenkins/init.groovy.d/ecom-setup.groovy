// Exécuté à chaque démarrage de Jenkins : configuration du pipeline ecom (idempotent).
// Les identifiants dockerhub et github restent à saisir dans l'interface (jetons personnels).
import com.cloudbees.plugins.credentials.CredentialsScope
import com.cloudbees.plugins.credentials.SystemCredentialsProvider
import com.cloudbees.plugins.credentials.domains.Domain
import hudson.plugins.git.BranchSpec
import hudson.plugins.git.GitSCM
import hudson.plugins.git.extensions.impl.MessageExclusion
import hudson.plugins.sonar.SonarGlobalConfiguration
import hudson.plugins.sonar.SonarInstallation
import hudson.tasks.Mailer
import hudson.util.Secret
import jenkins.install.InstallState
import jenkins.model.Jenkins
import jenkins.model.JenkinsLocationConfiguration
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl
import org.jenkinsci.plugins.workflow.cps.CpsScmFlowDefinition
import org.jenkinsci.plugins.workflow.job.WorkflowJob

def jenkins = Jenkins.get()
// plugins déjà dans l'image : pas d'assistant d'installation (compte admin = mot de passe initial)
jenkins.setInstallState(InstallState.INITIAL_SETUP_COMPLETED)

def location = JenkinsLocationConfiguration.get()
location.setUrl('http://localhost:8090/')
location.setAdminAddress('jenkins@ecom.local')
location.save()

// secrets déposés une seule fois dans $JENKINS_HOME/.secrets/<id> (jeton SonarQube, jeton ArgoCD, mot de passe du compte
// acceptance) : chacun devient un credential « Secret text » d'identifiant <id>, puis le fichier est supprimé
def secretsDir = new File(jenkins.rootDir, '.secrets')
secretsDir.listFiles()?.each { file ->
    def store = SystemCredentialsProvider.getInstance().getStore()
    store.getCredentials(Domain.global()).findAll { it.id == file.name }.each { store.removeCredentials(Domain.global(), it) }
    store.addCredentials(Domain.global(), new StringCredentialsImpl(CredentialsScope.GLOBAL, file.name, file.name, Secret.fromString(file.text.trim())))
    file.delete()
}

// serveur « sonarqube » utilisé par withSonarQubeEnv('sonarqube') dans le Jenkinsfile
def sonar = jenkins.getDescriptorByType(SonarGlobalConfiguration)
sonar.setBuildWrapperEnabled(true)
sonar.setInstallations(new SonarInstallation('sonarqube', 'http://sonarqube:9000', 'sonar-token', null, null, null, null, null, null))
sonar.save()

// mails vers Mailpit (SMTP sans authentification)
def mailer = jenkins.getDescriptorByType(Mailer.DescriptorImpl)
mailer.setSmtpHost('mailpit')
mailer.setSmtpPort('1025')
mailer.save()
def emailExt = jenkins.getDescriptorByType(hudson.plugins.emailext.ExtendedEmailPublisherDescriptor)
emailExt.getMailAccount().setSmtpHost('mailpit')
emailExt.getMailAccount().setSmtpPort('1025')
emailExt.save()

// job Pipeline lu depuis le Jenkinsfile du dépôt (public : pas d'identifiant pour le checkout) ; redéfini à chaque démarrage
// MessageExclusion : le Poll SCM ignore les commits [skip ci] (aucun build créé) ; scmSkip dans le Jenkinsfile en filet de sécurité
def scm = new GitSCM(GitSCM.createRepoList('https://github.com/soffiane/ecom-microservices.git', null), [new BranchSpec('*/master')], null, null,
        [new MessageExclusion('(?s).*\\[skip ci\\].*')])
def job = jenkins.getItem('ecom-microservices') ?: jenkins.createProject(WorkflowJob, 'ecom-microservices')
job.setDefinition(new CpsScmFlowDefinition(scm, 'Jenkinsfile'))
job.save()
jenkins.save()
