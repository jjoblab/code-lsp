package jo.codeide.lsp.java.completion

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.ToolsFixture
import jo.codeide.lsp.java.internal.NatureItem
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Fiche 044 — SubpackageGoldenRulesTest : les SIX RÈGLES D'OR du filtre
 * sous-paquetage (portage du `CandidateCollector.packageChildren` du projet
 * tiers de référence), vérifiées sur le contexte exact du bug device
 * (`import android.`) :
 *
 *  1. enfants DIRECTS uniquement (jamais les petits-fils `content.pm`) ;
 *  2. dédoublonnage par segment (« content » UNE fois) ;
 *  3. préfixe VIDE liste quand même l'avalanche (≥ 40 sous-paquets) ;
 *  4. types DIRECTEMENT dans le paquet — ni plus ni moins — sans
 *     auto-import ({Manifest, R} exactement, déterministe sur 20 rounds) ;
 *  5. insertion du SEGMENT simple (jamais de point), détail = FQN complet ;
 *  6. exclusions module JVM — N/A (CodeIDE exclusivement Android ;
 *     documentée, non testée).
 *
 * Éprouve aussi le matching gradué (préfixe insensible à la casse :
 * « Con » matche `content`) et l'application des mêmes règles au contexte
 * PACKAGE_REFERENCE hors import.
 *
 * Fixture du cahier : android.jar (API 34/35 selon disponibilité), racine
 * `src/com/example/e`, compliance « 17 » — GATE ENVIRONNEMENTALE : sans
 * android.jar, la classe entière est IGNORÉE (hypothèse visible —
 * requalification CI : la variable `ANDROID_JAR` suffit à l'ouvrir).
 */
class Fiche044SubpackageGoldenRulesTest {

    companion object {

        /** La source squelette du cahier : paquet + import + classe vide. */
        fun skeleton(importTape: String): String = """
            package com.example.e;

            $importTape

            public class Main {
            }
        """.trimIndent()

        /**
         * Complétion au caret marqué par « ¦ » (convention de la suite) :
         * la marque est REMPLACÉE par rien — le caret vit en fin de la tête
         * d'import déjà tapée.
         */
        fun completerA(source: String): ResponseCompletion {
            val marked = source.indexOf('¦')
            val text = source.replace("¦", "")
            return ENGINE.completer("/com/example/e/Main.java", text, if (marked >= 0) marked else text.length)
        }

        val ResponseCompletion.pkgs: List<String>
            get() = items.filter { it.nature == NatureItem.PKG }.map { it.label }
        val ResponseCompletion.types: List<String>
            get() = items.filter { it.nature != NatureItem.PKG }.map { it.label }

        lateinit var ROOT: Path
        lateinit var ANDROID: Path

        /** Le moteur partagé (paresseux — construit APRÈS la gate @BeforeAll). */
        val ENGINE: JavaEngine by lazy {
            JavaEngine(
                roots = listOf(ROOT),
                jars = listOf(ANDROID),
            )
        }

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            val jar = ToolsFixture.androidJar()
            assumeTrue(jar != null, "android.jar absent (plateformes 34/35 ou ANDROID_JAR) — règles d'or ignorées")
            ANDROID = jar!!
            val directory = Files.createTempDirectory("fiche044")
            ROOT = Files.createDirectories(directory.resolve("src/com/example/e"))
            ROOT.resolve("Main.java").writeText(skeleton("import android.os.Bundle;"))
        }
    }

    @Test
    fun rule1_directChildrenOnly_neverDeepPackages() {
        val response = completerA(skeleton("import android.¦"))
        val pkgs = response.pkgs
        assertTrue(pkgs.isNotEmpty(), "des sous-paquets sont rendus — items=${response.items.take(5).map { it.label }}")
        assertTrue(
            pkgs.none { it.contains('.') },
            "chaque label de PACKAGE est un SEGMENT simple (aucun point) — paquets=${pkgs.take(10)}",
        )
        for (attendu in listOf("content", "os", "view", "widget")) {
            assertTrue(attendu in pkgs, "l'enfant direct « $attendu » est présent")
        }
        assertTrue("content.pm" !in pkgs, "le petit-fils « content.pm » est ABSENT (enfants directs uniquement)")
        assertTrue("os.storage" !in pkgs, "le petit-fils « os.storage » est ABSENT")
    }

    @Test
    fun rule4_typesDirectlyInPackage_manifestAndR_deterministic() {
        // 20 appels consécutifs : les types directs sont EXACTEMENT
        // {Manifest, R} à CHAQUE round (index stabilisé — pas de cache
        // asynchrone qui fuiterait des types des sous-paquets).
        for (round in 1..20) {
            val response = completerA(skeleton("import android.¦"))
            assertEquals(
                setOf("Manifest", "R"),
                response.types.toSet(),
                "round $round : les types directs d'android sont exactement {Manifest, R}",
            )
        }
    }

    @Test
    fun rule4_typesDirect_neverAutoImport() {
        val response = completerA(skeleton("import android.¦"))
        assertTrue(
            response.items.none { it.autoImportFqn != null },
            "AUCUN item ne porte d'autoImportFqn (le chemin de paquet est déjà tapé avant le caret)",
        )
    }

    @Test
    fun rule2_dedupBySegment() {
        val response = completerA(skeleton("import android.¦"))
        assertEquals(
            1,
            response.pkgs.count { it == "content" },
            "« content » apparaît UNE seule fois (des dizaines de classes vivent dans android.content.*)",
        )
    }

    @Test
    fun rule3_emptyPrefixStillListsSubPackages() {
        val response = completerA(skeleton("import android.¦"))
        assertTrue(
            response.pkgs.size >= 40,
            "le préfixe VIDE ne coupe pas l'avalanche : ≥ 40 sous-paquets — trouvés=${response.pkgs.size}",
        )
    }

    @Test
    fun rule3_prefixFiltersSegments() {
        val withC = completerA(skeleton("import android.c¦"))
        for (attendu in listOf("companion", "content", "credentials")) {
            assertTrue(attendu in withC.pkgs, "avec « c » : le segment « $attendu » est proposé — ${withC.pkgs.take(10)}")
        }
        assertTrue(
            withC.pkgs.all { it.startsWith("c") || it.startsWith("C") },
            "TOUS les labels de paquet démarrent par « c »/« C » — ${withC.pkgs.take(10)}",
        )
        val withM = completerA(skeleton("import android.M¦"))
        assertTrue("Manifest" in withM.types, "avec « M » : le type direct Manifest est proposé")
        assertTrue("R" !in withM.types, "avec « M » : R ne l'est pas (filtrage par préfixe)")
    }

    @Test
    fun rule5_insertSimpleSegment() {
        val response = completerA(skeleton("import android.¦"))
        assertTrue(
            response.items.none { (it.textInsertion ?: it.label).contains('.') },
            "AUCUN texte d'insertion ne contient de point (le texte avant le caret contient déjà « android. »)",
        )
        val pkgItems = response.items.filter { it.nature == NatureItem.PKG }
        assertTrue(
            pkgItems.all { (it.detail ?: "").startsWith("android.") },
            "le DETAIL d'un item PACKAGE porte le FQN complet (démarre par « android. »)",
        )
    }

    @Test
    fun graduatedMatching_onSegments() {
        val response = completerA(skeleton("import android.Con¦"))
        assertTrue(
            "content" in response.pkgs,
            "le préfixe insensible à la casse : « Con » matche « content » — ${response.pkgs.take(10)}",
        )
    }

    @Test
    fun packageReferenceOutsideImport_sameGoldenRules() {
        // Contexte PACKAGE_REFERENCE hors import : `android.widget.` en
        // expression — mêmes règles d'or (types directs, segments simples).
        val source = """
            package com.example.e;

            public class Main {
                Object o = android.widget.¦
            }
        """.trimIndent()
        val response = completerA(source)
        val types = response.items.filter { it.nature != NatureItem.PKG }.map { it.label }
        assertTrue("TextView" in types, "le type direct TextView est proposé — ${types.take(10)}")
        assertTrue("Button" in types, "le type direct Button est proposé")
        assertTrue(
            response.items.none { (it.textInsertion ?: it.label).contains('.') },
            "les insertions restent des SEGMENTS simples (sans point)",
        )
        assertTrue(
            response.items.none { it.label == "content.pm" || it.label == "view" },
            "pas de paquet profond ni de paquet d'un AUTRE niveau que les enfants directs de widget",
        )
    }
}
