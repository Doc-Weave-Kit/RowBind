@echo off
setlocal EnableExtensions DisableDelayedExpansion
if defined MSSQL_JDBC_JAR for %%F in ("%MSSQL_JDBC_JAR%") do set "MSSQL_JDBC_JAR=%%~fF"
pushd "%~dp0" || exit /b 1
if defined JAVA_HOME if not exist "%JAVA_HOME%\bin\javac.exe" goto badjdk
if defined JAVA_HOME if not exist "%JAVA_HOME%\bin\java.exe" goto badjdk
if defined JAVA_HOME set "PATH=%JAVA_HOME%\bin;%PATH%"
if not defined GITHUB_SHA if exist .git for /f %%H in ('git rev-parse --verify HEAD 2^>nul') do set "GITHUB_SHA=%%H"
if not exist target\launcher mkdir target\launcher
javac -proc:none -encoding UTF-8 -d target\launcher tools\Build.java
if errorlevel 1 goto failed
java -cp target\launcher Build %*
if errorlevel 1 goto failed
popd
exit /b 0
:badjdk
echo JAVA_HOME must point to a full JDK with java and javac 1>&2
:failed
popd
exit /b 1
