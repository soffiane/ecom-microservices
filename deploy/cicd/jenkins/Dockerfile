# Jenkins avec JDK 21 (comme les modules) et le client Docker (Testcontainers parle au démon de l'hôte par le socket monté)
FROM jenkins/jenkins:lts-jdk21
USER root
COPY --from=docker:cli /usr/local/bin/docker /usr/local/bin/docker
# CLI ArgoCD (même version que le serveur) : attendre la synchro des Applications dans le pipeline
COPY --from=quay.io/argoproj/argocd:v3.6.7 /usr/local/bin/argocd /usr/local/bin/argocd
USER jenkins
COPY plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt
# configuration du pipeline au démarrage (serveur SonarQube, SMTP Mailpit, job ecom-microservices)
# suffixe .override : recopié à chaque démarrage (sinon la version déjà présente dans jenkins_home est gardée)
COPY init.groovy.d/ecom-setup.groovy /usr/share/jenkins/ref/init.groovy.d/ecom-setup.groovy.override
