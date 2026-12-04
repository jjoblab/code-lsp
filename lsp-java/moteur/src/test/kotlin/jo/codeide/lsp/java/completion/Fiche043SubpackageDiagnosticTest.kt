package jo.codeide.lsp.java.completion

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.ToolsFixture
import jo.codeide.lsp.java.completion.MappingKindsLsp
import jo.codeide.lsp.java.internal.NatureItem
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertTrue

/**
 * Fiche 043 — SubpackageDiagnosticTest : diagnostic (caractérisation) du
 * filtre sous-paquetage « ni plus ni moins » — dump EXACT de ce que
 * propose le moteur pour des contextes import typés (`import android.`,
 * `import android.c`, `import j`, `import java.util.f`,
 * `import java.util.`).
 *
 * Banc d'exploration du cahier : chaque test IMPRIME les items (kind, label,
 * insertText, detail, relevance, autoImportFqn) — la valeur contractuelle
 * vit dans [Fiche044SubpackageGoldenRulesTest] ; celui-ci reste le harnais
 * d'inspection manuelle. Les SEULES assertions portent sur le plafond
 * honnête : l'affichage est plafonné à 120 items (fiche 043), le total
 * RÉEL voyage avec la réponse.
 *
 * Fixture du cahier : android.jar (API 34/35), racine `src/com/example/e`,
 * compliance « 17 » — GATE ENVIRONNEMENTALE visible (`assumeTrue`).
 */
class Fiche043SubpackageDiagnosticTest {

    private companion object {

        lateinit var ENGINE: JavaEngine

        /** Le squelette minimal du cahier : paquet + import + classe vide. */
        fun skeleton(importTape: String): String = """
            package com.example.e;

            $importTape

            public class Main {
            }
        """.trimIndent()

        /** Dump d'une réponse (≤ 120 lignes) + trace du plafond honnête. */
        fun dumper(name: String, response: ResponseCompletion) {
            println("fiche043 $name : ${response.items.size} items affichés / ${response.totalAvailable} disponibles (genre ${response.kind})")
            for (item in response.items.take(ArrangementList.LIMIT_DISPLAY)) {
                val kind = MappingKindsLsp.kindOf(item.nature)
                println(
                    "  kind=${kind.name} label=${item.label} insert=${item.textInsertion ?: item.label}" +
                        " detail=${item.detail} autoImport=${item.autoImportFqn}",
                )
            }
        }

        /** Complétion au caret marqué « ¦ » (remplacé par rien). */
        fun completer(importTape: String): ResponseCompletion {
            val source = skeleton(importTape)
            val marked = source.indexOf('¦')
            val text = source.replace("¦", "")
            return ENGINE.completer("/com/example/e/Main.java", text, if (marked >= 0) marked else text.length)
        }

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            val jar = ToolsFixture.androidJar()
            assumeTrue(jar != null, "android.jar absent (plateformes 34/35 ou ANDROID_JAR) — diagnostic ignoré")
            val directory = Files.createTempDirectory("fiche043")
            val root = Files.createDirectories(directory.resolve("src/com/example/e"))
            root.resolve("Main.java").writeText(skeleton("import android.os.Bundle;"))
            ENGINE = JavaEngine(roots = listOf(root), jars = listOf(jar!!))
        }
    }

    @Test
    fun dumpImportAndroid() {
        val response = completer("import android.¦")
        dumper("import android.", response)
        assertTrue(
            response.items.size <= ArrangementList.LIMIT_DISPLAY,
            "l'affichage est plafonné à ${ArrangementList.LIMIT_DISPLAY} items",
        )
    }

    @Test
    fun dumpImportAndroidC() {
        val response = completer("import android.c¦")
        dumper("import android.c", response)
        assertTrue(response.items.isNotEmpty(), "des items sont rendus pour le préfixe « c »")
    }

    @Test
    fun dumpImportJ() {
        val response = completer("import j¦")
        dumper("import j", response)
        assertTrue(
            response.items.any { it.label == "java" },
            "les racines du classpath commençant par « j » — java/javax — remontent",
        )
    }

    @Test
    fun dumpImportJavaUtilF() {
        val response = completer("import java.util.f¦")
        dumper("import java.util.f", response)
        assertTrue(
            response.items.any { it.label == "function" },
            "les enfants de java.util filtrés par « f » — p. ex. function — remontent",
        )
    }

    @Test
    fun dumpImportJavaUtilDot() {
        val response = completer("import java.util.¦")
        dumper("import java.util.", response)
        assertTrue(
            response.items.size <= ArrangementList.LIMIT_DISPLAY,
            "l'avalanche du paquet profond reste plafonnée à l'affichage",
        )
        assertTrue(
            response.items.any { it.nature == NatureItem.PKG },
            "les enfants directs de java.util sont des sous-paquets",
        )
    }
}
