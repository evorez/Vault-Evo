#!/bin/sh
# Gradle wrapper bootstrap script (committed so CI and a local checkout can run
# ./gradlew without a pre-installed Gradle).
set -e
APP_HOME=$(cd "$(dirname "$0")" && pwd -P)
CLASSPATH="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"
exec java -Xmx64m -Xms64m -classpath "$CLASSPATH" org.gradle.wrapper.GradleWrapperMain "$@"
