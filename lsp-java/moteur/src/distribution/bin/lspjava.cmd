@echo off
rem lspjava - script de lancement du serveur de langage Java de CodeIDE.
rem
rem Vit dans bin\ du dossier de distribution ; les jars vivent dans le
rem repertoire lib\ voisin (le manifeste de lspjava.jar porte le Class-Path).
rem
rem Variables d'environnement :
rem   LSPJAVA_JAVA  executable java a utiliser (defaut : "java" du PATH) ;
rem   JAVA_OPTS     options JVM supplementaires (ex. -Xmx1g).
rem
rem Exemples :
rem   bin\lspjava.cmd --version
rem   bin\lspjava.cmd --port 2087 --journal C:\Temp\lspjava.log
setlocal
set "REP=%~dp0.."
if not defined LSPJAVA_JAVA set "LSPJAVA_JAVA=java"
"%LSPJAVA_JAVA%" %JAVA_OPTS% -jar "%REP%\lib\lspjava.jar" %*
endlocal
