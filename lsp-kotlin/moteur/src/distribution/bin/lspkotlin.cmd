@echo off
rem lspkotlin - script de lancement du serveur de langage Kotlin de CodeIDE.
rem
rem Vit dans bin\ du dossier de distribution ; les jars vivent dans le
rem repertoire lib\ voisin (le manifeste de lspkotlin.jar porte le Class-Path).
rem
rem Variables d'environnement :
rem   LSPKOTLIN_JAVA  executable java a utiliser (defaut : "java" du PATH) ;
rem   JAVA_OPTS       options JVM supplementaires (ex. -Xmx1g).
rem
rem Exemples :
rem   bin\lspkotlin.cmd --version
rem   bin\lspkotlin.cmd --port 2088 --journal C:\Temp\lspkotlin.log
setlocal
set "REP=%~dp0.."
if not defined LSPKOTLIN_JAVA set "LSPKOTLIN_JAVA=java"
"%LSPKOTLIN_JAVA%" %JAVA_OPTS% -jar "%REP%\lib\lspkotlin.jar" %*
endlocal
