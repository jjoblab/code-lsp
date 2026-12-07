// Comblement XML (lot 2-ter de la refonte fournisseur) : le traducteur
// contrat → moteur XML. Le SPI XML possède DÉJÀ la reconfiguration à chaud
// (definirClasspath moteur = index partagé + re-scan ; session = guichet) —
// le « comblement » est la traduction : les racines res/ des facettes
// Android, les AAR explosés des entrées de classpath et la plateforme
// (parent de android.jar) deviennent un ClasspathXml neutre.
package jo.codeide.lsp.forgebridge.feed

import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Le traducteur contrat → moteur XML : AGGRÈGE les racines sources (les
 * racines `res/` des facettes Android y sont découvertes par le moteur —
 * une racine SANS `res/` est ignorée par lui, sans erreur), les AAR
 * explosés des entrées de classpath et le dossier de plateforme (le
 * PARENT de `android.jar`), et pousse le tout À CHAUD sur le moteur puis
 * la session (les DEUX guichets du contrat ADR 0211 ancien).
 *
 * Sémantiques (vérifiées par les tests du comblement) :
 *  - **À CHAUD** : re-poussée = nouvelle passe d'indexation incrémentale
 *    (mtime) — aucune ré-initialisation de session ;
 *  - **racines res** : les `resourceDirs` des facettes Android PLUS les
 *    racines sources des modules (le moteur y découvre `res/`) ;
 *  - **AAR** : les entrées `packaging=aar` dont l'`exploded` existe
 *    rejoignent `rootsAar` (le répertoire explosé porte les ressources de
 *    la bibliothèque) ;
 *  - **plateforme** : le PARENT du `android.jar` de la première facette
 *    qui en porte un (dossier `platforms/android-XX` — le catalogue XE2
 *    s'y pré-chauffe).
 */
public class XmlFeeder(
    private val engine: jo.lspxml.api.XmlLanguageEngine,
    private val session: jo.lspxml.api.XmlLanguageSession,
) {

    /**
     * Agrège et pousse le classpath XML de l'espace de travail complet.
     *
     * @param contract le contrat d'espace de travail.
     * @return le rapport honnête (racines retenues, AAR retenus,
     *   éléments ignorés).
     */
    public fun feedAll(contract: WorkspaceContract): FeedReport {
        // Racines sources : les racines des modules (res/ découvert par le
        // moteur) + les resourceDirs explicites des facettes Android.
        val rootsSources = (
            contract.modules.flatMap { it.sourceRoots } +
                contract.modules.mapNotNull { it.android?.resourceDirs?.firstOrNull() }
            )
            .map(Paths::get)
            .filter { Files.isDirectory(it) }
            .map { it.toFile() }
            .distinct()

        // AAR : les répertoires EXPLOSÉS des entrées aar (ressources des
        // bibliothèques) — null sinon.
        val rootsAar = contract.modules
            .flatMap { it.classpathEntries }
            .filter { it.packaging == "aar" }
            .mapNotNull { it.exploded }
            .map(Paths::get)
            .filter { Files.isDirectory(it) }
            .map { it.toFile() }

        // Plateforme : le PARENT du android.jar de la première facette.
        val platformDir = contract.modules
            .firstNotNullOfOrNull { it.android?.androidJar }
            ?.let(Paths::get)
            ?.takeIf { Files.isRegularFile(it) }
            ?.parent
            ?.let { it.toFile() }

        // Lot 4 : les R.txt des AAR EXPLOSÉS de la facette — les R
        // TRANSITIFS des bibliothèques (le fournisseur a déjà extrait le
        // R.txt de chaque AAR, le moteur ne re-dézippe RIEN).
        val filesRTxt = contract.modules
            .flatMap { it.android?.explodedAars ?: emptyList() }
            .map { it.rTxt }
            .filter { it.isNotBlank() }
            .map(Paths::get)
            .filter { Files.isRegularFile(it) }
            .map { it.toFile() }
            .distinct()

        val classpath = jo.lspxml.api.ClasspathXml(
            directoryPlateforme = platformDir,
            rootsSources = rootsSources,
            viewNames = null,
            rootsAar = rootsAar,
            filesRTxt = filesRTxt,
        )
        // LE RÔLE D'HÔTE (contrat ADR 0211) : moteur D'ABORD (sa passe
        // alimente l'index des ressources sur son fil de fond), session
        // ensuite (le guichet — no-op quand le moteur possède le
        // nourrissage).
        engine.definirClasspath(classpath)
        session.definirClasspath(classpath)

        val ignoredRoots = contract.modules.sumOf { module ->
            module.sourceRoots.count { !Files.isDirectory(Paths.get(it)) }
        }
        val ignoredJars = contract.modules.flatMap { it.classpathEntries }
            .count { entry -> entry.packaging == "aar" && (entry.exploded == null || !Files.isDirectory(Paths.get(entry.exploded!!))) }
        return FeedReport(
            module = "xml-agregé",
            roots = rootsSources.size,
            jars = rootsAar.size,
            ignoredRoots = ignoredRoots,
            ignoredJars = ignoredJars,
        )
    }
}
