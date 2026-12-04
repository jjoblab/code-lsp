package jo.codeide.lsp.kotlin.classpath

import java.io.File
import java.util.SortedSet
import java.util.zip.ZipFile
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fiche 003 — LecteurClassBrutDifferentielTest : TEST DIFFÉRENTIEL du
 * lecteur de classes contre la RÉFLEXION JDK sur DEUX corpus réels :
 * android.jar (AOSP API 16, Maven Central — le SDK Android est absent des
 * environnements de test JVM) et le jar kotlin-stdlib du classpath de
 * test. La réflexion sur classes CHARGÉES (jamais initialisées —
 * `Class.forName(…, initialize=false)`) sert de référence : aucune
 * dépendance ASM n'entre dans le module (entité indépendante D6).
 *
 * Normalisation du contrat (pas une tolérance de comparaison) :
 *  - le fichier de classe d'une INTERFACE porte super_class =
 *    java.lang.Object alors que la réflexion rend `getSuperclass()` null
 *    — l'attendu est normalisé côté référence ;
 *  - les classes INTERNES (`$`) et `module-info` sont hors périmètre (le
 *    lecteur les lit par ailleurs — fiche 004).
 *
 * Second volet : le DÉCODEUR — les appelables de premier niveau du
 * stdlib sont confrontés aux méthodes STATIQUES PUBLIQUES des façades
 * `*Kt` (réflexion). La comparaison par NOMS est structurellement bruitée
 * (extensions côté récepteur, propriétés en champs statiques, typealias
 * sans miroir bytecode, synthétiques `$annotations` privés) : le test
 * ARRÊTE les invariants forts (volume, appelables usuels présents,
 * extensions réputées) et IMPRIME les statistiques d'écart.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier lsp-kotlin/docs/cahier-specifications-kotlin/).
 */
@Suppress("LoopWithTooManyJumpStatements", "CyclomaticComplexMethod")
class Fiche003ReaderClassRawDifferentielTest {

    /** Le jar kotlin-stdlib du classpath de test. */
    private fun jarStdlib(): File =
        File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** android.jar réel (AOSP API 16, Maven Central) — ancre android.util.Log. */
    private fun jarAndroid(): File =
        File(
            android.util.Log::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /**
     * Les classes de premier niveau (`$` exclu) d'un préfixe, dans un jar.
     */
    private fun classesOf(
        jar: File,
        prefix: String,
    ): List<Pair<String, ByteArray>> {
        val bytes = mutableListOf<Pair<String, ByteArray>>()
        ZipFile(jar).use { zip ->
            for (entry in zip.entries().asSequence()) {
                if (!entry.name.endsWith(".class") || entry.name == "module-info.class") continue
                val fqcn = entry.name.removeSuffix(".class").replace('/', '.')
                if ('$' in fqcn || !fqcn.startsWith(prefix)) continue
                bytes += fqcn to zip.getInputStream(entry).use { it.readBytes() }
            }
        }
        return bytes
    }

    /** Le bilan d'un différentiel de structure. */
    private class Bilan(
        val total: Int,
        val illisibles: List<String>,
        val deviations: List<String>,
    )

    /** Différentiel structure (superclasse + interfaces) lecteur contre réflexion. */
    private fun differentielStructure(
        jar: File,
        prefix: String,
    ): Bilan {
        val illisibles = mutableListOf<String>()
        val deviations = mutableListOf<String>()
        var total = 0
        for ((fqcn, bytes) in classesOf(jar, prefix)) {
            val lue = ReaderClassRaw.lire(bytes)
            total++
            if (lue == null) {
                illisibles += fqcn
                continue
            }
            val reflechie = Class.forName(fqcn, false, javaClass.classLoader)
            // Normalisation : une INTERFACE porte super_class = Object dans
            // le fichier, null en réflexion.
            val attenduSuper = reflechie.superclass?.name ?: "java.lang.Object"
            if (lue.superFqcn != attenduSuper) {
                deviations += "$fqcn: super lu=${lue.superFqcn} attendu=$attenduSuper"
            }
            val attenduesInterfaces = reflechie.interfaces.map { it.name }.sorted()
            if (lue.interfaces.sorted() != attenduesInterfaces) {
                deviations += "$fqcn: interfaces lu=${lue.interfaces.sorted()} attendu=$attenduesInterfaces"
            }
        }
        return Bilan(total, illisibles, deviations)
    }

    @Test
    fun `android-jar---structure-identique-a-the-reflexion,-zero-class-illisible`() {
        val bilan = differentielStructure(jarAndroid(), "android.")
        println("=== DIFFERENTIEL STRUCTURE android.jar: ${bilan.total} classes")
        assertTrue(bilan.total >= 500, "corpus chargé (au moins 500 classes) : ${bilan.total}")
        assertTrue(bilan.illisibles.isEmpty(), "aucune classe illisible : ${bilan.illisibles.take(5)}")
        assertTrue(bilan.deviations.isEmpty(), "aucun écart super/interfaces : ${bilan.deviations.take(5)}")
    }

    @Test
    fun `kotlin-stdlib---structure-identique-a-the-reflexion,-zero-class-illisible`() {
        val bilan = differentielStructure(jarStdlib(), "kotlin.")
        println("=== DIFFERENTIEL STRUCTURE kotlin-stdlib: ${bilan.total} classes")
        assertTrue(bilan.total >= 500, "corpus chargé (au moins 500 classes) : ${bilan.total}")
        assertTrue(bilan.illisibles.isEmpty(), "aucune classe illisible : ${bilan.illisibles.take(5)}")
        assertTrue(bilan.deviations.isEmpty(), "aucun écart super/interfaces : ${bilan.deviations.take(5)}")
    }

    /**
     * Les méthodes STATIQUES PUBLIQUES des façades `*Kt` du stdlib — la
     * RÉFLEXION du volet métadonnées (initialisation jamais exécutée).
     */
    private fun staticSomeFacades(jar: File): SortedSet<String> {
        val facades =
            ZipFile(jar).use { zip ->
                zip.entries().asSequence()
                    .filter { it.name.endsWith("Kt.class") }
                    .map { it.name.removeSuffix(".class").replace('/', '.') }
                    .filter { '$' !in it }
                    .toList()
            }
        val static = sortedSetOf<String>()
        for (fqcn in facades) {
            Class.forName(fqcn, false, javaClass.classLoader).declaredMethods
                .filter { method ->
                    java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                        java.lang.reflect.Modifier.isPublic(method.modifiers)
                }
                .forEach { method -> static += method.name }
        }
        return static
    }

    @Test
    fun `metadonnees-stdlib---callables-usuels-presents,-extensions-reputees,-volume-rendered`() {
        val jar = jarStdlib()
        val callables = DecodeurMetadonnees.decoder(jar, KindEntryKotlin.JAR)
        val names = callables.map { it.name }.toSet()
        val receivers = callables.filter { it.receiver != null }.map { it.name }.toSet()
        // Volume : le stdlib porte des milliers d'appelables déclarés.
        assertTrue(callables.size >= 3000, "volume d'appelables lu (>= 3000) : ${callables.size}")
        // Fonctions de premier niveau USUELLES (aucune ne doit manquer).
        val usuelles =
            listOf(
                "println", "print", "error", "require", "check", "TODO", "repeat", "with",
                "runCatching", "lazy", "listOf", "mapOf", "setOf", "emptyList",
                "maxOf", "minOf", "abs", "buildList", "sortedSetOf",
            )
        val manquantes = usuelles.filterNot { it in names }
        assertTrue(manquantes.isEmpty(), "fonctions top-level usuelles lues (manquantes: $manquantes)")
        // Extensions RÉPUTÉES à récepteur CLASSE (récepteur non null côté métadonnées).
        val reputees = listOf("filter", "map", "forEach")
        val extensionsManquantes = reputees.filterNot { it in receivers }
        assertTrue(extensionsManquantes.isEmpty(), "extensions réputées lues (manquantes: $extensionsManquantes)")
        // Extensions à récepteur PARAMÈTRE DE TYPE (`fun <T> T.let(…)`) :
        // indexées comme appelables TOP-LEVEL du paquet `kotlin`
        // (récepteur non-classe — sous-rapport assumé K4 ; les diagnostics
        // les résolvent par la voie 6 + imports par défaut).
        val reputeesT = listOf("let", "also", "apply", "run", "takeIf", "takeUnless")
        val topManquantes = reputeesT.filterNot { it in names }
        assertTrue(
            topManquantes.isEmpty(),
            "extensions à récepteur T lues comme top-level (manquantes: $topManquantes)",
        )
        // Statistiques d'écart contre la référence (réflexion sur les
        // façades *Kt statiques publiques) — IMPRIMÉES pour le rapport,
        // la divergence par noms étant structurelle (propriétés → champs
        // statiques, typealias → aucun miroir, extensions → récepteur).
        val static = staticSomeFacades(jar)
        val tops = callables.filter { it.receiver == null }.map { it.name }.toSet()
        println(
            "=== DIFFERENTIEL METADONNEES stdlib: appelables=${callables.size} " +
                "topDistincts=${tops.size} extensionsDistinctes=${receivers.size} " +
                "statiquesFacade=${static.size} horsLecteur=${static - tops} " +
                "horsFacade=${tops - static}",
        )
    }
}
