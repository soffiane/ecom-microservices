// Pipeline CI/CD : build -> tests -> SonarQube -> image Jib -> déploiement ecom-test (ArgoCD) -> tests Newman
// -> déploiement ecom (ArgoCD). Les deux déploiements sont des commits du tag sur la branche deploy (GitOps), jamais un kubectl.
def MODULES = ['config-server', 'eureka', 'gateway', 'product', 'user', 'order', 'notification']

// GitOps sur la branche deploy (suivie par ArgoCD, jamais par Jenkins : ces commits ne relancent pas le pipeline) :
// y fusionne le commit construit, réécrit le tag de l'environnement et pousse ; ArgoCD le déploie
def gitopsDeploy(String kustomization, String envName) {
    withEnv(["KFILE=${kustomization}", "ENV_NAME=${envName}"]) {
        // jeton fourni à git par la liaison gitUsernamePassword (GIT_ASKPASS), jamais dans l'URL ni dans la commande
        withCredentials([gitUsernamePassword(credentialsId: 'github', gitToolName: 'Default')]) {
            sh '''
                git config user.name "jenkins"
                git config user.email "jenkins@ecom.local"
                git fetch -q https://github.com/soffiane/ecom-microservices.git deploy
                git checkout -q -B deploy FETCH_HEAD
                # apporte les changements de master (code, manifests) ; no-op au 2e appel (prod)
                git merge -q --no-edit -m "ci: merge master $SHORT_SHA" "$GIT_SHA"
                # guillemets : un sha comme 4500e39 serait lu par YAML comme un nombre (4500×10^39) et Kustomize le refuse
                sed -i "s/newTag: .*/newTag: \\"$SHORT_SHA\\"/" "$KFILE"
                git add "$KFILE"
                # rien à committer si ce tag est déjà déployé (build relancé sur le même commit)
                git diff --cached --quiet || git commit -q -m "ci: deploy $ENV_NAME $SHORT_SHA"
                git push -q https://github.com/soffiane/ecom-microservices.git HEAD:deploy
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
                script {
                    env.GIT_SHA = sh(returnStdout: true, script: 'git rev-parse HEAD').trim()
                    env.SHORT_SHA = env.GIT_SHA.take(7)
                    // commit [skip ci] sur master (ex. documentation) : aucun stage n'est exécuté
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
