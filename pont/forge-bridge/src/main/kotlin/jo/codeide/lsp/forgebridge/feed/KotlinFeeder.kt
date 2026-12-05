// Comblement Kotlin (lot 2-bis de la refonte fournisseur) : le traducteur
// contrat → moteur Kotlin. Le moteur Kotlin est MONO-SESSION (le SPI n'a
// ni routeur fichier → module, ni contextes par module — l'inventaire
// lot 0.4) : le pont AGGRÈGE les modules du contrat en UN classpath
// neutre (racines + jars ordonnés), pushed sur le MOTEUR (index partagé)
// PUIS sur la SESSION (guichet) — les DEUX appels du rôle d'hôte du
// contrat ADR 0211 ancien, tel que le fait déjà le lanceur --jar.
package jo.codeide.lsp.forgebridge.feed

import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import jo.codeide.lsp.forgebridge.contract.WorkspaceModule
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageSession
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest

/**
 * Le traducteur contrat → moteur Kotlin : AGGRÈGE les racines sources et
 * le classpath de TOUS les modules du contrat en un classpath unique et
 * le pousse à CHAUD sur le moteur (index partagé) puis la session.
 *
 * Sémantiques (vérifiées par les tests du comblement) :
 *  - **À CHAUD** : la re-poussée redémarre la passe du moteur nourricier
 *    (re-lecture de l'index) et re-branche la session — aucune
 *    ré-initialisation de session, les documents ouverts RESTENT OUVERTS
 *    (le contrat ADR 0211 : definirClasspath est un BRANCHEMENT quand le
 *    moteur possède le nourrissage) ;
 *  - **ordre conservé** : les racines et jars gardent l'ordre du contrat
 *    (l'ordre fait la préséance — garde de couverture de l'index) ;
 *  - **empreintes sha-256 du CONTENU** calculées par le pont (rôle d'hôte :
 *    le moteur fait foi de l'empreinte déclarée, il ne la recalcule jamais) ;
 *  - **langage** : seuls les modules Kotlin ET les modules frères Java
 *    contribuent leurs racines (l'interop exige que le résolveur Kotlin
 *    voie les frères Java — miroir du multi-langage de Gradle) ; les jars
 *    sont pris de TOUS les modules (classpath unifié de l'espace de travail) ;
 *  - **modules Android** : le `android.jar` de la facette rejoint le
 *    classpath (nature jar), les racines `res` ne nourrissent pas le
 *    moteur Kotlin (pas de contrat Android côté Kotlin — inventaire 0.4).
 *
 * LIMITE HONNÊTE (consignée au journal du chantier) : la résolution des
 * symboles n'est PAS par module (le SPI est mono-session) — l'agrégation
 * est le comportement le plus utile atteignable SANS modification du
 * moteur ; la parité Java (contextes par module) attendra une évolution
 * du SPI Kotlin décidée par le propriétaire.
 *
 * @param engine le service moteur (possède l'index partagé) ;
 * @param session la session de langage (guichet du nourrissage).
 */
public class KotlinFeeder(
    private val engine: jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService,
    private val session: KotlinLanguageSession,
) {

    /**
     * Agrège et pousse le classpath Kotlin de l'espace de travail complet.
     *
     * @param contract le contrat d'espace de travail.
     * @return le rapport honnête (racines retenues, jars retenus, entrées
     *   ignorées).
     */
    public fun feedAll(contract: WorkspaceContract): FeedReport {
        val roots = contract.modules
            .flatMap { it.sourceRoots }
            .map(Paths::get)
            .filter { Files.isDirectory(it) }
            .map { it.toString() }
        val jars = (
            contract.modules.flatMap { it.classpathEntries }
                .filter { it.jar.isNotBlank() }
                .map { Paths.get(it.jar) }
                .filter { Files.isRegularFile(it) } +
                contract.modules
                    .mapNotNull { it.android?.androidJar }
                    .map(Paths::get)
                    .filter { Files.isRegularFile(it) }
            ).distinct()
        val entries = jars.map { path ->
            EntryClasspathKotlin(
                kind = if (path.toString().endsWith(".aar", ignoreCase = true)) {
                    KindEntryKotlin.AAR
                } else {
                    KindEntryKotlin.JAR
                },
                path = path.toString(),
                fingerprint = sha256Of(path),
            )
        }
        val classpath = ClasspathKotlin(entries = entries, rootsSources = roots)
        // LE RÔLE D'HÔTE (contrat ADR 0211) : moteur D'ABORD (sa passe
        // alimente l'index partagé), session ensuite (le guichet). Sans
        // le premier appel le moteur nourricier ne démarre JAMAIS sa
        // passe — le guichet serait muet (mesuré sur le banc projet réel).
        engine.definirClasspath(classpath)
        session.definirClasspath(classpath)

        val ignoredRoots = contract.modules.sumOf { module ->
            module.sourceRoots.count { !Files.isDirectory(Paths.get(it)) }
        }
        val ignoredJars = contract.modules.sumOf { module ->
            module.classpathEntries.count { entry ->
                entry.jar.isBlank() || !Files.isRegularFile(Paths.get(entry.jar))
            }
        }
        return FeedReport(
            module = "kotlin-agregé",
            roots = roots.size,
            jars = entries.size,
            ignoredRoots = ignoredRoots,
            ignoredJars = ignoredJars,
        )
    }

    /** Sha-256 hexadécimal du contenu du fichier (rôle d'hôte du contrat). */
    private fun sha256Of(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
