// Pipeline CI/CD : tests -> SonarQube (quality gate) -> images Jib taguées par commit -> manifests Kubernetes (ArgoCD déploie) -> mail
def MODULES = ['config-server', 'eureka', 'gateway', 'product', 'user', 'order', 'notification']

pipeline {
    agent any
    options { disableConcurrentBuilds() }
    // un webhook GitHub ne peut pas joindre un Jenkins local : on interroge le repo toutes les 2 minutes
    triggers { pollSCM('H/2 * * * *') }

    stages {
        stage('Init') {
            steps {
                script {
                    env.SHORT_SHA = sh(returnStdout: true, script: 'git rev-parse --short=7 HEAD').trim()
                    // le commit de déploiement poussé par ce pipeline ne doit pas relancer le pipeline (boucle)
                    env.SKIP_CI = sh(returnStdout: true, script: 'git log -1 --pretty=%s').contains('[skip ci]') ? 'true' : 'false'
                }
            }
        }

        stage('Build & tests') {
            when { environment name: 'SKIP_CI', value: 'false' }
            steps {
                script {
                    MODULES.each { m -> dir(m) { sh 'sh ./mvnw -B verify' } }
                }
            }
            post {
                always { junit allowEmptyResults: true, testResults: '*/target/surefire-reports/*.xml' }
            }
        }

        stage('SonarQube') {
            when { environment name: 'SKIP_CI', value: 'false' }
            steps {
                script {
                    MODULES.each { m ->
                        withSonarQubeEnv('sonarqube') {
                            dir(m) { sh "sh ./mvnw -B org.sonarsource.scanner.maven:sonar-maven-plugin:sonar -Dsonar.projectKey=ecom-${m} -Dsonar.projectName=ecom-${m}" }
                        }
                        // attend le webhook SonarQube -> Jenkins ; échec du quality gate = pipeline en échec
                        timeout(time: 10, unit: 'MINUTES') { waitForQualityGate abortPipeline: true }
                    }
                }
            }
        }

        stage('Images') {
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

        stage('Deploy (GitOps)') {
            when { environment name: 'SKIP_CI', value: 'false' }
            steps {
                withCredentials([usernamePassword(credentialsId: 'github', usernameVariable: 'GIT_USER', passwordVariable: 'GIT_TOKEN')]) {
                    sh '''
                        sed -i "s/newTag: .*/newTag: $SHORT_SHA/" deploy/k8s/apps/kustomization.yaml
                        git config user.name "jenkins"
                        git config user.email "jenkins@ecom.local"
                        git add deploy/k8s/apps/kustomization.yaml
                        git commit -m "ci: deploy $SHORT_SHA [skip ci]"
                        git push "https://$GIT_USER:$GIT_TOKEN@github.com/soffiane/ecom-microservices.git" HEAD:master
                    '''
                }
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
                        attachLog: currentBuild.currentResult != 'SUCCESS'
                    )
                }
            }
        }
    }
}
