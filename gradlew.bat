@rem Gradle wrapper bootstrap script for Windows.
@echo off
setlocal
set APP_HOME=%~dp0
java -Xmx64m -Xms64m -classpath "%APP_HOME%gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain %*
endlocal
