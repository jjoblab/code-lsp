package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 022 — PreuveAbsenceProjetTest : PREUVE D'ABSENCE SUR LES TYPES DU
 * PROJET (retour utilisateurs 25/10/2026, vague 3 — familles E U1 « collect »
 * et faux négatifs U3 « CalculatriceBudget.consulterInconnu ») : un sélecteur
 * dont le récepteur est un type DU PROJET sans héritage écrit porte un jeu de
 * membres COMPLET — les DÉCLARÉS du scan + les IMPLICITES de Any/Object.
 * L'absence y est PROUVÉE (miroir kotlinc : « Unresolved reference » rouge)
 * — le moteur ne se tait que là où la preuve manque (héritage écrit, enum,
 * extensions homonymes, scan non abouti).
 *
 * Le classpath porte le VRAI jar stdlib (une COPIE isolée — l'index doit
 * CONNAÎTRE des entrées pour prouver l'absence d'EXTENSION, ADR 0223) et
 * les racines sources nourrissent le scan projet (Kotlin ET Java — le volet
 * Java couvre les POJO de Marc, rapport U2). Le câblage suit le chemin de
 * production (D6 — miroir du patron de la fiche 042 : moteur nourricier +
 * session branchée + guichet attendu par sondage borné).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier lsp-kotlin/docs/cahier-specifications-kotlin/).
 */
class Fiche022PreuveAbsenceProjectTest {

    /** La racine temporaire des sources du projet. */
    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test. */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Session branchée : stdlib réel (copie) + racines données. */
    private fun session(roots: List<Path>): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val copie = Files.createTempFile(root, "stdlib-preuve", ".jar").toFile()
        copie.writeBytes(jarStdlib().readBytes())
        val classpath = ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, copie.path, "preuve:stdlib")),
            rootsSources = roots.map { it.toAbsolutePath().toString() },
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        attendreCouvert(session)
        return session
    }

    /** Attend (sondage borné) que le guichet serve le snapshot publié. */
    private fun attendreCouvert(
        session: SessionLanguageKotlinDocuments,
        seconds: Long = 90,
    ) {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    /** Les diagnostics « non résolue » du document, par message. */
    private fun nonResolved(
        session: SessionLanguageKotlinDocuments,
        uri: String,
    ): List<String> = session.diagnostics(uri)
        .filter { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED }
        .map { it.message }

    /** Sème les sources Kotlin du dossier com/ex/app (racine passée au scan). */
    private fun semerSourcesKotlin(directory: String = "src-kotlin"): Path {
        val rootSources = Files.createDirectories(root.resolve(directory).resolve("com/ex/app"))
        Files.writeString(
            rootSources.resolve("Depot.kt"),
            """
            package com.ex.app

            class Boite(var contenu: String) {
                fun ouvrir(): Int = contenu.length
            }

            object Calculatrice {
                fun somme(a: Int, b: Int): Int = a + b
            }

            class VueAvecHeritage : Boite("x") {
                fun special(): Int = 1
            }

            enum class Couleur { ROUGE, VERT }

            fun Boite.saluer(): String = "salut"

            data class Point(val x: Int, val y: Int = 0)
            """.trimIndent(),
        )
        return root.resolve(directory)
    }

    /** Sème les sources Java : POJO sans extends, bac AVEC extends, générique contraint. */
    private fun semerSourcesJava(): Path {
        val rootSources = Files.createDirectories(root.resolve("src-java").resolve("com/ex/app"))
        Files.writeString(
            rootSources.resolve("Vinyle.java"),
            """
            package com.ex.app;

            public class Vinyle {

                private String titre;

                public String getTitre() {
                    return titre;
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            rootSources.resolve("Bac.java"),
            """
            package com.ex.app;

            import java.util.ArrayList;

            public class Bac extends ArrayList<Vinyle> {

                public int taille() {
                    return size();
                }
            }
            """.trimIndent(),
        )
        Files.writeString(
            rootSources.resolve("BoiteGenerique.java"),
            """
            package com.ex.app;

            public class BoiteGenerique<T extends Comparable<T>> {

                public T valeur;
            }
            """.trimIndent(),
        )
        return root.resolve("src-java")
    }

    @Test
    fun `object-without-inheritance---the-member-inexistant-is-signale,-all-declares-and-implicites-muets`() {
        val session = session(listOf(semerSourcesKotlin()))
        val source =
            """
            package com.ex.app

            fun demo() {
                val s = Calculatrice.somme(1, 2)
                val t = Calculatrice.toString()
                val i = Calculatrice.consulterInconnu()
            }
            """.trimIndent()
        val uri = "file:///preuve-object.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(
            received.none { it.contains("somme") || it.contains("toString") },
            "somme (déclaré) et toString (implicite Any) muets : $received",
        )
        assertTrue(
            received.any { it.contains("consulterInconnu") },
            "consulterInconnu (membre inexistant d'un object sans héritage) doit être signalé : $received",
        )
    }

    @Test
    fun `class-without-inheritance---the-property-inexistante-is-signalee,-members-and-extensions-muets`() {
        val session = session(listOf(semerSourcesKotlin()))
        val source =
            """
            package com.ex.app

            fun demo(b: Boite) {
                val x = b.contenu
                val y = b.ouvrir()
                val z = b.saluer()
                val t = b.toString()
                val u = b.champInconnu
            }
            """.trimIndent()
        val uri = "file:///preuve-classe.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(
            received.none {
                it.contains("contenu") || it.contains("ouvrir") || it.contains("saluer") || it.contains("toString")
            },
            "contenu/ouvrir/saluer/toString muets (déclarés, extension projet, implicite) : $received",
        )
        assertTrue(
            received.any { it.contains("champInconnu") },
            "champInconnu (propriété inexistante d'une classe sans héritage) doit être signalé : $received",
        )
    }

    @Test
    fun `class-with-inheritance-ecrit---none-member-inherited-n-is-prouvable-absent`() {
        val session = session(listOf(semerSourcesKotlin()))
        val source =
            """
            package com.ex.app

            fun demo(vh: VueAvecHeritage) {
                val a = vh.special()
                val b = vh.ouvrir()
            }
            """.trimIndent()
        val uri = "file:///preuve-heritage.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(
            received.none { it.contains("special") || it.contains("ouvrir") },
            "special (déclaré) et ouvrir (HÉRITÉ de Boite — jamais prouvable absent, D3) muets : $received",
        )
    }

    @Test
    fun `data-class---copy-resolved-and-offer-(the-modifier-data-enfin-lu-of-MODIFIER_LIST)`() {
        val session = session(listOf(semerSourcesKotlin()))
        val source =
            """
            package com.ex.app

            fun demo(p: Point) {
                val q = p.copy(x = 1)
                val a = q.x
                val b = q.y
            }
            """.trimIndent()
        val uri = "file:///preuve-data.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(
            received.none { it.contains("« copy »") || it.contains("« x »") || it.contains("« y »") },
            "copy (membre synthétisé des data classes) et x/y (propriétés) muets : $received",
        )
        // Complétion membre : copy désormais OFFERT après le point (germe de
        // l'étage 2 requis par la fiche — le pipeline complet est l'étage 3).
        val session2 = session(listOf(semerSourcesKotlin("src-kotlin-bis")))
        val source2 =
            """
            package com.ex.app

            fun demo(p: Point) {
                p.
            }
            """.trimIndent()
        val uri2 = "file:///preuve-data-completion.kt"
        session2.open(uri2, source2)
        val proposals = session2.completion(uri2, source2.indexOf("p.") + 2)
        session2.close()
        assertTrue(
            proposals.any { it.label.startsWith("copy") },
            "copy devait être proposé après « p. » : ${proposals.map { it.label }}",
        )
    }

    @Test
    fun `enum---all-members-implicites-ne-are-never-prouvables-absents`() {
        val session = session(listOf(semerSourcesKotlin()))
        val source =
            """
            package com.ex.app

            fun demo() {
                val r = Couleur.ROUGE
                val i = Couleur.INEXISTANT
            }
            """.trimIndent()
        val uri = "file:///preuve-enum.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(
            received.none { it.contains("ROUGE") || it.contains("INEXISTANT") },
            "ROUGE (entrée déclarée) et INEXISTANT (enum : Comparable implicite, jamais prouvable) muets : $received",
        )
    }

    @Test
    fun `java-without-extends---the-member-inexistant-is-signale,-getters-and-implicites-muets`() {
        val session = session(listOf(semerSourcesJava()))
        val source =
            """
            package com.ex.app

            fun demo(v: Vinyle) {
                val t = v.getTitre()
                val p = v.titre
                val s = v.toString()
                val x = v.methodeInconnue()
            }
            """.trimIndent()
        val uri = "file:///preuve-java.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(
            received.none {
                it.contains("« getTitre »") || it.contains("« titre »") || it.contains("« toString »")
            },
            "getTitre (méthode), titre (propriété synthétique ADR 0219), toString (implicite Object) muets : $received",
        )
        assertTrue(
            received.any { it.contains("methodeInconnue") },
            "methodeInconnue (membre inexistant d'un POJO sans extends) doit être signalé : $received",
        )
    }

    @Test
    fun `java-with-extends---none-member-inherited-n-is-prouvable-absent`() {
        val session = session(listOf(semerSourcesJava()))
        val source =
            """
            package com.ex.app

            fun demo(b: Bac) {
                val t = b.taille()
                val x = b.methodeInconnue()
            }
            """.trimIndent()
        val uri = "file:///preuve-java-heritage.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(
            received.none { it.contains("taille") || it.contains("methodeInconnue") },
            "taille (déclarée) et methodeInconnue (héritage écrit ArrayList — jamais prouvable, D3) muets : $received",
        )
    }

    @Test
    fun `java-generique---the-contrainte-of-parameter-n-is-pas-un-inheritance`() {
        val session = session(listOf(semerSourcesJava()))
        val source =
            """
            package com.ex.app

            fun demo(bg: BoiteGenerique<Int>) {
                val v = bg.valeur
                val x = bg.methodeAbsente()
            }
            """.trimIndent()
        val uri = "file:///preuve-java-generique.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(
            received.none { it.contains("valeur") },
            "valeur (champ déclaré) muet : $received",
        )
        assertTrue(
            received.any { it.contains("methodeAbsente") },
            "methodeAbsente doit être signalé — la contrainte `T extends Comparable<T>`" +
                " du paramètre n'est PAS un supertype : $received",
        )
    }
}
