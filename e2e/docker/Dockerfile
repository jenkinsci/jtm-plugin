# Throw-away Jenkins for the e2e tests (scripts/e2e-docker.sh). Same core version as the
# manual test Jenkins (192.168.188.29:8080), the plugin's dependencies preinstalled, the
# setup wizard skipped and one admin user created at start (init.groovy.d). The jtm plugin
# itself is not part of the image: the script copies each pipeline's HPI into the container.
ARG JENKINS_IMAGE=jenkins/jenkins:2.568.3-lts-jdk21
FROM ${JENKINS_IMAGE}

ENV JAVA_OPTS="-Djenkins.install.runSetupWizard=false -Xmx1g"

COPY plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt
COPY init.groovy.d/ /usr/share/jenkins/ref/init.groovy.d/
