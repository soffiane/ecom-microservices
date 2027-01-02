// Pipeline CI/CD : build -> tests -> SonarQube -> image Jib -> déploiement ecom-test (ArgoCD) -> tests Newman
// -> déploiement ecom (ArgoCD). Les deux déploiements sont des commits du tag dans Git (GitOps), jamais un kubectl.
def MODULES = ['config-server', 'eureka', 'gateway', 'product', 'user', 'order', 'notification']

// commit du tag dans le kustomization d'un environnement ; ArgoCD le déploie
def gitopsDeploy(String kustomization, String envName) {
    withEnv(["KFILE=${kustomization}", "ENV_NAME=${envName}"]) {
        withCredentials([usernamePassword(credentialsId: 'github', usernameVariable: 'GIT_USER', passwordVariable: 'GIT_TOKEN')]) {
            sh '''
                # guillemets : un sha comme 4500e39 serait lu par YAML comme un nombre (4500×10^39) et Kustomize le refuse
                sed -i "s/newTag: .*/newTag: \\"$SHORT_SHA\\"/" "$KFILE"
                git config user.name "jenkins"
                git config user.email "jenkins@ecom.local"
                git add "$KFILE"
                # rien à committer si ce tag est déjà déployé (build relancé sur le même commit)
                git diff --cached --quiet || git commit -m "ci: deploy $ENV_NAME $SHORT_SHA [skip ci]"
                # identifiants passés par un credential helper, jamais dans l'URL (un @ ou un : dans la valeur casserait l'URL)
                # rebase sur master : un commit poussé pendant le build ne fait plus échouer le push
                git -c credential.helper='!f() { echo "username=$GIT_USER"; echo "password=$GIT_TOKEN"; }; f' pull --rebase -q https://github.com/soffiane/ecom-microservices.git master
                git -c credential.helper='!f() { echo "username=$GIT_USER"; echo "password=$GIT_TOKEN"; }; f' push https://github.com/soffiane/ecom-microservices.git HEAD:master
            '''
        }
    }
}

// attend qu'ArgoCD ait synchronisé le nouveau commit et que tous les pods soient prêts
def argocdWait(String app) {
    withCredentials([string(credentialsId: 'argocd-token', variable: 'ARGOCD_AUTH_TOKEN')]) {
        withEnv(["APP=${app}", 'ARGOCD_SERVER=host.docker.internal:9443', 'ARGOCD_OPTS=--insecure --grpc-web']) {
            sh 'argocd app get "$APP" --hard-refresh > /dev/null && argocd app wait "$APP" --sync --health --timeout 900'
        }
    }
}

pipeline {
    agent any
    options {
        disableConcurrentBuilds()
        skipDefaultCheckout()
    }
    // un webhook GitHub ne peut pas joindre un Jenkins local : on interroge le dépôt toutes les 2 minutes
    triggers { pollSCM('H/2 * * * *') }

    stages {
        stage('1. Checkout') {
            steps {
                checkout scm
                // commit [skip ci] (déploiement poussé par ce pipeline, docs) : build arrêté et supprimé de l'historique (plugin SCM Skip)
                scmSkip(deleteBuild: true, skipPattern: '.*\\[skip ci\\].*')
                script {
                    env.SHORT_SHA = sh(returnStdout: true, script: 'git rev-parse --short=7 HEAD').trim()
                    // les commits de déploiement poussés par ce pipeline ne le relancent pas (boucle)
                    env.SKIP_CI = sh(returnStdout: true, script: 'git log -1 --pretty=%s').contains('[skip ci]') ? 'true' : 'false'
                }
            }
        }

        stage('2. Build') {
            when { environment name: 'SKIP_CI', value: 'false' }
            steps {
                script { MODULES.each { m -> dir(m) { sh 'sh ./mvnw -B compile' } } }
            }
        }

        // tests unitaires (JUnit 5 + Mockito) et d'intégration (Testcontainers) ; JaCoCo pour SonarQube
        stage('3. Tests') {
            when { environment name: 'SKIP_CI', value: 'false' }
            steps {
                script { MODULES.each { m -> dir(m) { sh 'sh ./mvnw -B verify' } } }
            }
            post {
                always { junit allowEmptyResults: true, testResults: '*/target/surefire-reports/*.xml' }
            }
        }

        stage('4. SonarQube') {
            when { environment name: 'SKIP_CI', value: 'false' }
            steps {
                script {
                    MODULES.each { m ->
                        withSonarQubeEnv('sonarqube') {
                            dir(m) { sh "sh ./mvnw -B org.sonarsource.scanner.maven:sonar-maven-plugin:sonar -Dsonar.projectKey=ecom-${m} -Dsonar.projectName=ecom-${m}" }
                        }
                        // attend le webhook SonarQube -> Jenkins ; quality gate rouge = pipeline en échec
                        timeout(time: 10, unit: 'MINUTES') { waitForQualityGate abortPipeline: true }
                    }
                }
            }
        }

        // livrable = l'image (Jib la construit depuis les classes, sans passer par le jar), taguée par commit
        stage('5. Image') {
            when { environment name: 'SKIP_CI', value: 'false' }
            steps {
                withCredentials([usernamePassword(credentialsId: 'dockerhub', usernameVariable: 'DOCKER_USER', passwordVariable: 'DOCKER_PASS')]) {
                    script {
                        // guillemets simples : les secrets sont lus par le shell, jamais interpolés par Groovy
                        MODULES.each { m -> dir(m) { sh 'sh ./mvnw -B -DskipTests compile jib:build -Djib.to.tags=$SHORT_SHA -Djib.to.auth.username=$DOCKER_USER -Djib.to.auth.password=$DOCKER_PASS' } }
                    }
                }
            }
        }

        stage('6. Déploiement de test') {
            when { environment name: 'SKIP_CI', value: 'false' }
            steps {
                gitopsDeploy('deploy/k8s/test/kustomization.yaml', 'test')
                argocdWait('ecom-test')
            }
        }

        stage("7. Tests d'acceptation") {
            when { environment name: 'SKIP_CI', value: 'false' }
            steps {
                withCredentials([string(credentialsId: 'acceptance-password', variable: 'ACCEPTANCE_PASSWORD')]) {
                    // Newman tourne sur le démon Docker de l'hôte : --volumes-from donne accès au workspace de Jenkins
                    // pods prêts ne veut pas dire routables : la gateway ne voit les nouvelles instances qu'après
                    // leur enregistrement Eureka et le rafraîchissement de son cache (~30 s) ; sinon 503
                    sh '''
                        for svc in product user order; do
                          timeout 180 sh -c "until curl -sf -o /dev/null http://host.docker.internal:18080/docs/$svc/v3/api-docs; do sleep 5; done"
                        done
                    '''
                    sh '''
                        docker run --rm --volumes-from jenkins -w "$WORKSPACE/acceptance" postman/newman:6-alpine \
                          run ecom.postman_collection.json \
                          --env-var gateway=http://host.docker.internal:18080 \
                          --env-var keycloak=http://host.docker.internal:18088 \
                          --env-var "password=$ACCEPTANCE_PASSWORD" \
                          --delay-request 1100 \
                          --reporters cli,junit --reporter-junit-export newman.xml
                    '''
                }
            }
            post {
                always { junit allowEmptyResults: true, testResults: 'acceptance/newman.xml' }
            }
        }

        stage('8. Déploiement en production') {
            when { environment name: 'SKIP_CI', value: 'false' }
            steps {
                gitopsDeploy('deploy/k8s/apps/kustomization.yaml', 'prod')
                argocdWait('ecom-apps')
            }
        }
    }

    post {
        always {
            script {
                if (env.SKIP_CI != 'true') {
                    emailext(
                        to: 'dev@ecom.local',
                        subject: "${currentBuild.currentResult} - ${env.JOB_NAME} #${env.BUILD_NUMBER} (${env.SHORT_SHA})",
                        body: "Résultat : ${currentBuild.currentResult}\nCommit : ${env.SHORT_SHA}\nDétails : ${env.BUILD_URL}",
                        attachLog: currentBuild.currentResult != 'SUCCESS',
                        // journal zippé : brut, il dépasse la limite de taille de Mailpit (50 Mo) à cause des logs de tests
                        compressLog: true
                    )
                }
            }
        }
    }
}
