@echo off
rem lspxml - script de lancement du serveur de langage XML de CodeIDE.
rem
rem Vit dans bin\ du dossier de distribution ; les jars vivent dans le
rem repertoire lib\ voisin (le manifeste de lspxml.jar porte le Class-Path).
rem
rem Variables d'environnement :
rem   LSPXML_JAVA  executable java a utiliser (defaut : "java" du PATH) ;
rem   JAVA_OPTS    options JVM supplementaires (ex. -Xmx1g).
rem
rem Exemples :
rem   bin\lspxml.cmd --version
rem   bin\lspxml.cmd --racine C:\projets\monapp\app\src\main
setlocal
set "REP=%~dp0.."
if not defined LSPXML_JAVA set "LSPXML_JAVA=java"
"%LSPXML_JAVA%" %JAVA_OPTS% -jar "%REP%\lib\lspxml.jar" %*
endlocal
