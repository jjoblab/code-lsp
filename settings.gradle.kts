// code-lsp — dépôt officiel des LSP de CodeIDE (vision propriétaire, ADR 0002).
// Périmètre : domaine moteur Java — modules :java (moteur réécrit), :index
// (CIDX), :model, :testing, :ecj-art (patcheur build-time, vague 1c)
// (ADR 0001/0002) ; domaine moteur Kotlin — module :kotlin (voie C hybride,
// ADR 0100 acceptée le 2026-10-30, étage 0 amorcé).
// MIGRATION du 13/11/2026 (décision propriétaire — codeide-lsp est archivé
// et rendu privé) : domaine moteur XML — module :xml (reprise intégrale de
// :lsp:xml) + domaine hôte — module :host (reprise intégrale de :lsp:host,
// AAR Android, orchestre les trois moteurs).
pluginManagement {
    repositories {
        gradlePluginPortal()
        // AGP (module :host — bibliothèque Android AAR, migration codeide-lsp).
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    // Les dépôts sont déclarés ICI uniquement (aucun bloc repositories() dans les modules).
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Le client Forge du protocole espace de travail (Q-FL4, arbitré par
        // la mission du 06/12) : publié par le dépôt Forge sur mavenLocal
        // (publishToMavenLocal, modules :client/:api/:json) — le pont
        // :forge-bridge en dépend (feuille de route Forge, 8.2).
        mavenLocal()
        // Q-FL5 (arbitré par la mission du 07/12 « termine ce qui reste ») :
        // la branche maven du dépôt Forge sert jo.forge:{api,json,client,setup}
        // en lecture ANONYME par raw.githubusercontent — le client 0.4.10 du
        // protocole espace de travail (chantier 8, protocole 15) y est publié.
        // La CI résout jo.forge:client ICI (le runner n'a pas de mavenLocal
        // peuplé) ; mavenLocal reste en tête pour le développement local
        // (republication fraîche prioritaire sur ce dépôt).
        maven(url = "https://raw.githubusercontent.com/jjoblab/forge/maven/") {
            content { includeGroup("jo.forge") }
        }
        mavenCentral()
        // ACTIVÉ au domaine Kotlin (vague 0, ADR 0100 accepté) : syntax-api
        // 0.3.340 (intellij-dependencies — épinglé par le tag amont v2.3.0 de
        // la grammaire vendorée, VENDOR.md). Conditions des BINAIRES à
        // confirmer par le propriétaire (P-K2) avant publication du pack.
        maven("https://cache-redirector.jetbrains.com/intellij-dependencies")
        // Module :host (migration codeide-lsp) : dépendances Android.
        google()
        // cel-lsp (l'AAR LSP4J du dépôt code-editor, consommé par :host) :
        // JitPack pour un build autonome sans jeton — même mécanique que
        // l'ancien dépôt codeide-lsp (settings.gradle.kts).
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "code-lsp"

plugins {
    // Auto-provisionnement des toolchains : télécharge le JDK 21 (Temurin)
    // si la machine n'en dispose pas. La CI fournit déjà le JDK (setup-java) ;
    // ce plugin sécurise les builds locaux (poste de travail, bac à sable).
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

// Socle partagé (réorganisation Phase 2 — docs/REORGANISATION.md §3) :
// les chemins de projets Gradle (:java, :kotlin, :index, :model, :testing,
// :ecj-art) NE CHANGENT PAS — seuls les répertoires sont remappés.
include(":java");     project(":java").projectDir     = file("lsp-java/moteur")
include(":ecj-art");   project(":ecj-art").projectDir   = file("socle/ecj-art")
// Moteur Kotlin LSP (voie C, ADR 0100 — étage 0 : grammaire vendorée par
// ré-obtention amont + suite de parité fiches 010–012 + descripteur de pack).
include(":kotlin");   project(":kotlin").projectDir   = file("lsp-kotlin/moteur")
// Module de mesure isolé de l'étude « moteur Kotlin » (Phase 2 du prompt de
// mission) — NON PUBLIÉ, tâches désactivées sans -PspikeKotlin (voir
// lsp-kotlin/spike/build.gradle.kts) : la CI du domaine Java n'est pas affectée.
// Moteur XML LSP (MIGRATION du 13/11/2026 — décision propriétaire : reprise
// intégrale du module :lsp:xml de codeide-lsp, registre
// lsp-xml/docs/PROVENANCE-REPRISE-XML.md ; le plan de réécriture d'origine
// est remplacé par la migration directe, codeide-lsp étant archivé).
include(":xml"); project(":xml").projectDir = file("lsp-xml/moteur")
// Pont fournisseur d'espace de travail (refonte du 05/12/2026 — ADR racine
// docs/adr/0001-fournisseur-espace-travail.md, demande d'interface Q-FL2,
// journal docs/REFONTE-FOURNISSEUR-ESPACE-TRAVAIL.md) : SEUL module du
// dépôt qui connaît un fournisseur (Forge, liste blanche Q-FL1). Lot 1 :
// le contrat de données « espace de travail », NEUTRE et versionné (JSON),
// testé par aller-retour de sérialisation sur les fichiers d'exemple.
include(":forge-bridge"); project(":forge-bridge").projectDir = file("pont/forge-bridge")
// Hôte LSP : RETIRÉ (04/12/2026) — l'orchestration applicative (AAR,
// cel-lsp, index de classpath fusionné, protocole tooling) vit dans
// l'application CodeIDE, qui sera réécrite autour des serveurs autonomes
// de CE dépôt. Voir README.md (« Ce que ce dépôt n'est plus »).

