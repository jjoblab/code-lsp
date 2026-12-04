package jo.codeide.lsp.kotlin.preview

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import jo.codeide.lsp.kotlin.api.CallFunctionKotlin
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.ExpressionNonInterpreteeKotlin
import jo.codeide.lsp.kotlin.api.KindArgumentCallKotlin
import jo.codeide.lsp.kotlin.api.KindInlineKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService

/**
 * Fiche 050 — SessionLangageKotlinPreviewsTest : le contrat de session
 * C1 (preview Compose — `previews(uri)`, PREVIEW.md §4.4) du cahier —
 * 16 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/, par le SPI (chemin de production
 * D6), moteur RÉEL (la REPRISE voie C R3, manifeste
 * lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md §3).
 *
 * Le cœur éprouvé : la preuve FQCN des annotations PAR LES IMPORTS, les
 * paramètres `@Preview` tranchés dans la source, la réduction du corps
 * en ARBRE D'APPELS (littéraux distingués, lambda final = contenu,
 * expressions honnêtes), l'INLINING des composables du projet (cycles,
 * budgets, paramétrés) — jamais un faux rendu.
 *
 * Chaque comportement porte le nom exact du test source (identifiant
 * de traçabilité du cahier).
 */
class Fiche050SessionLanguageKotlinPreviewsTest {

    /** La racine temporaire du projet de test. */
    @TempDir
    lateinit var root: Path

    /** En-tête commun des fichiers à previews : les DEUX imports réels. */
    private val imports =
        """
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.tooling.preview.Preview
        """.trimIndent()

    private fun session() = KotlinLanguageEngineService.unique.createSession()

    /**
     * Session projet avec racines sources — les fichiers DISQUE passés
     * en carte sont écrits AVANT `definirClasspath` : le scan WARM
     * amorcé par la définition est alors GARANTI de les voir dans sa
     * marche (ADR 0212). Les écrire APRÈS serait une course avec le
     * WARM sans événement externe pour les rafraîchir.
     */
    private fun sessionProject(
        filesDisk: Map<String, String> = emptyMap(),
    ): Pair<jo.codeide.lsp.kotlin.api.KotlinLanguageSession, Path> {
        for ((name, contenu) in filesDisk) {
            Files.writeString(root.resolve(name), contenu)
        }
        val session = session()
        session.definirClasspath(
            ClasspathKotlin(
                entries = emptyList(),
                rootsSources = listOf(root.toAbsolutePath().toString()),
            ),
        )
        return session to root
    }

    private fun uriOf(file: Path): String = file.toUri().toString()

    // ── Découverte : preuve FQCN par les imports ──────────────────────

    @Test
    fun `preview-simple---body-reduced-en-tree-d-calls`() {
        val session = session()
        val source =
            """
            $imports

            @Preview
            @Composable
            fun ApercuAccueil() {
                Text("Bonjour")
            }
            """.trimIndent()
        session.open("file:///apercu.kt", source)
        val previews = session.previews("file:///apercu.kt")
        assertEquals(1, previews.size)
        val preview = previews.single()
        assertEquals("ApercuAccueil", preview.name)
        assertTrue(preview.parameters.isEmpty())
        val call = preview.body.single() as CallFunctionKotlin
        assertEquals("Text", call.name)
        assertEquals(1, call.arguments.size)
        assertEquals(KindArgumentCallKotlin.LITERAL, call.arguments.single().kind)
        assertEquals("\"Bonjour\"", call.arguments.single().text)
        assertTrue(call.contenu.isEmpty())
        assertEquals(KindInlineKotlin.NONE, call.kindInline)
        session.close()
    }

    @Test
    fun `parameters-d-annotation---values-tranchees-in-the-source`() {
        val session = session()
        val source =
            """
            $imports

            @Preview(widthDp = 320, heightDp = 640, showBackground = true, device = "spec:shape=Normal")
            @Composable
            fun ApercuEcran() {
            }
            """.trimIndent()
        session.open("file:///apercu.kt", source)
        val preview = session.previews("file:///apercu.kt").single()
        assertEquals(
            listOf("widthDp", "heightDp", "showBackground", "device"),
            preview.parameters.map { it.name },
        )
        assertEquals("320", preview.parameters[0].valueText)
        assertEquals("640", preview.parameters[1].valueText)
        assertEquals("true", preview.parameters[2].valueText)
        assertEquals("\"spec:shape=Normal\"", preview.parameters[3].valueText)
        assertTrue(preview.body.isEmpty())
        session.close()
    }

    @Test
    fun `without-Composable,-without-Preview,-homonyme-d-un-other-pkg---absents`() {
        val session = session()
        val source =
            """
            import androidx.compose.runtime.Composable
            import com.ex.autre.Preview

            @Preview
            fun SansComposable() {}

            @Composable
            fun SansPreview() {}

            @Preview
            @Composable
            fun Homonyme() {}
            """.trimIndent()
        // Le SEUL import de « Preview » pointe vers un AUTRE paquet :
        // l'annotation ne résout JAMAIS à ui-tooling-preview (D3).
        session.open("file:///apercu.kt", source)
        assertEquals(0, session.previews("file:///apercu.kt").size)
        session.close()
    }

    @Test
    fun `import-joker-and-forme-qualifiee---preuve-FQCN-tenue`() {
        val session = session()
        val source =
            """
            import androidx.compose.runtime.*
            import androidx.compose.ui.tooling.preview.Preview

            @Preview
            @Composable
            fun JokerRuntime() {
                Texte("x")
            }

            @androidx.compose.ui.tooling.preview.Preview
            @androidx.compose.runtime.Composable
            fun FormeQualifiee() {
            }
            """.trimIndent()
        session.open("file:///apercu.kt", source)
        val previews = session.previews("file:///apercu.kt")
        // Le joker runtime NE résout PAS Composable sans vue de
        // classpath — conservateur : JokerRuntime est SOUS-RAPPORTÉ ;
        // les formes qualifiées, elles, sont TOUJOURS prouvées.
        assertEquals(listOf("FormeQualifiee"), previews.map { it.name })
        session.close()
    }

    @Test
    fun `several-previews-and-member-of-class---order-of-document`() {
        val session = session()
        val source =
            """
            $imports

            @Preview
            @Composable
            fun Premiere() {
            }

            class Ecran {
                @Preview
                @Composable
                fun Membre() {
                }
            }

            @Preview
            @Composable
            fun Seconde() {
            }
            """.trimIndent()
        session.open("file:///apercu.kt", source)
        assertEquals(
            listOf("Premiere", "Membre", "Seconde"),
            session.previews("file:///apercu.kt").map { it.name },
        )
        session.close()
    }

    @Test
    fun `document-unknown---list-vide`() {
        assertEquals(0, session().previews("file:///inconnu.kt").size)
    }

    // ── Réduction du corps : appels, littéraux, expressions ───────────

    @Test
    fun `lambda-final---contenu-nested,-arguments-distingués`() {
        val session = session()
        val source =
            """
            $imports

            @Preview
            @Composable
            fun ApercuColonne() {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(texte = "Titre", color = Color.Blue)
                    Spacer(gap = 8.dp)
                    val locale = 1
                    Button(onClick = {}) {
                        Text("Clique")
                    }
                }
            }
            """.trimIndent()
        session.open("file:///apercu.kt", source)
        val column =
            session.previews("file:///apercu.kt").single().body.single() as CallFunctionKotlin
        assertEquals("Column", column.name)
        // modifier = Modifier.fillMaxWidth() : appel imbriqué = AUTRE.
        assertEquals(
            listOf(KindArgumentCallKotlin.OTHER),
            column.arguments.map { it.kind },
        )
        assertEquals(4, column.contenu.size)
        val title = column.contenu[0] as CallFunctionKotlin
        assertEquals("Text", title.name)
        assertEquals(
            listOf("texte", "color"),
            title.arguments.map { it.name },
        )
        assertEquals(
            listOf(KindArgumentCallKotlin.LITERAL, KindArgumentCallKotlin.REFERENCE),
            title.arguments.map { it.kind },
        )
        // 8.dp : expression qualifiée = REFERENCE (le rendu parse le dp).
        val space = column.contenu[1] as CallFunctionKotlin
        assertEquals(KindArgumentCallKotlin.REFERENCE, space.arguments.single().kind)
        // Une LOCALE est une expression non interprétée HONNÊTE (D3).
        assertTrue(column.contenu[2] is ExpressionNonInterpreteeKotlin)
        val bouton = column.contenu[3] as CallFunctionKotlin
        assertEquals("Button", bouton.name)
        // onClick = {} : AUTRE ; le lambda FINAL est le CONTENU.
        assertEquals(KindArgumentCallKotlin.OTHER, bouton.arguments.single().kind)
        assertEquals("Text", (bouton.contenu.single() as CallFunctionKotlin).name)
        session.close()
    }

    // ── Inlining des composables du projet ────────────────────────────

    @Test
    fun `composable-of-project---body-inline-since-the-disk`() {
        // CarteProfil.kt est un fichier DISQUE NON OUVERT : il passe par
        // le scan — écrit AVANT la définition (cf. sessionProjet), la
        // course avec le WARM est fermée par construction.
        val (session, rootProject) = sessionProject(
            mapOf(
                "CarteProfil.kt" to
                    """
                    package com.ex.app

                    import androidx.compose.runtime.Composable

                    @Composable
                    fun CarteProfil() {
                        Texte("Nom")
                    }
                    """.trimIndent(),
            ),
        )
        val source =
            """
            package com.ex.app

            $imports

            @Preview
            @Composable
            fun ApercuProfil() {
                CarteProfil()
            }
            """.trimIndent()
        val file = rootProject.resolve("ApercuProfil.kt")
        Files.writeString(file, source)
        val uri = uriOf(file)
        session.open(uri, source)
        val call = session.previews(uri).single().body.single() as CallFunctionKotlin
        // La candidate vit sur le DISQUE (scan) — l'inline passe par le
        // port (disque), la preuve @Composable par SES imports.
        assertEquals(KindInlineKotlin.PROJECT_INLINE, call.kindInline)
        assertEquals(1, call.contenu.size)
        assertEquals("Texte", (call.contenu.single() as CallFunctionKotlin).name)
        session.close()
    }

    @Test
    fun `cycle-of-composables---kind-cycle,-never-of-recursion`() {
        val (session, rootProject) = sessionProject()
        val source =
            """
            package com.ex.app

            $imports

            @Preview
            @Composable
            fun Alpha() {
                Beta()
            }

            @Composable
            fun Beta() {
                Alpha()
            }
            """.trimIndent()
        val file = rootProject.resolve("Cycle.kt")
        Files.writeString(file, source)
        val uri = uriOf(file)
        session.open(uri, source)
        // Le corps de la preview Alpha : l'appel `Beta()` — INLINÉ, son
        // contenu est le corps marché de Beta.
        val callBeta =
            session.previews(uri).single().body.single() as CallFunctionKotlin
        assertEquals("Beta", callBeta.name)
        assertEquals(KindInlineKotlin.PROJECT_INLINE, callBeta.kindInline)
        // Le corps inliné de Beta contient l'appel `Alpha()` — la
        // racine Alpha est DÉJÀ en visite : CYCLE typé, jamais de
        // récursion infinie.
        val callbackAlpha = callBeta.contenu.single() as CallFunctionKotlin
        assertEquals("Alpha", callbackAlpha.name)
        assertEquals(KindInlineKotlin.PROJECT_CYCLE, callbackAlpha.kindInline)
        assertTrue(callbackAlpha.contenu.isEmpty())
        session.close()
    }

    @Test
    fun `composable-parameter---kind-parameters-(C1-n-inlinie-pas)`() {
        val (session, rootProject) = sessionProject()
        val source =
            """
            package com.ex.app

            $imports

            @Preview
            @Composable
            fun ApercuTitre() {
                Titre("Bonjour")
            }

            @Composable
            fun Titre(texte: String) {
                Texte(texte)
            }
            """.trimIndent()
        val file = rootProject.resolve("Titre.kt")
        Files.writeString(file, source)
        val uri = uriOf(file)
        session.open(uri, source)
        val call = session.previews(uri).single().body.single() as CallFunctionKotlin
        assertEquals(KindInlineKotlin.PROJECT_PARAMETERS, call.kindInline)
        assertTrue(call.contenu.isEmpty())
        session.close()
    }

    @Test
    fun `chain-d-inline-profonde---kind-BUDGET-au-dela-of-the-bound`() {
        val (session, rootProject) = sessionProject()
        val lines = mutableListOf<String>()
        lines.add("package com.ex.app")
        lines.add(imports)
        lines.add("")
        lines.add("@Preview")
        lines.add("@Composable")
        lines.add("fun Palier0() {")
        lines.add("    Palier1()")
        lines.add("}")
        // 10 paliers : au-delà de PROFONDEUR_INLINE (6), le 7e inline
        // est coupé — genre BUDGET typé, jamais une récursion infinie.
        for (step in 1..9) {
            lines.add("")
            lines.add("@Composable")
            lines.add("fun Palier$step() {")
            lines.add("    Palier${step + 1}()")
            lines.add("}")
        }
        lines.add("")
        lines.add("@Composable")
        lines.add("fun Palier10() {")
        lines.add("    Texte(\"fin\")")
        lines.add("}")
        val source = lines.joinToString("\n")
        val file = rootProject.resolve("Paliers.kt")
        Files.writeString(file, source)
        val uri = uriOf(file)
        session.open(uri, source)
        var node: CallFunctionKotlin =
            session.previews(uri).single().body.single() as CallFunctionKotlin
        // Palier1..Palier5 : cinq inlines réussis (la racine Palier0
        // occupe DÉJÀ une place dans la pile — borne 6 en visite).
        var step = 0
        while (step < 5) {
            assertEquals(KindInlineKotlin.PROJECT_INLINE, node.kindInline)
            node = node.contenu.single() as CallFunctionKotlin
            step++
        }
        // L'inline suivant dépasse la borne : genre BUDGET, contenu vide.
        assertEquals(KindInlineKotlin.PROJECT_BUDGET, node.kindInline)
        assertTrue(node.contenu.isEmpty())
        session.close()
    }

    @Test
    fun `call-a-a-function-of-project-NON-composable---pas-d-inline`() {
        val (session, rootProject) = sessionProject()
        val source =
            """
            package com.ex.app

            $imports

            @Preview
            @Composable
            fun ApercuAvecAide() {
                aide()
                Text("Texte")
            }

            fun aide() {}
            """.trimIndent()
        val file = rootProject.resolve("Aide.kt")
        Files.writeString(file, source)
        val uri = uriOf(file)
        session.open(uri, source)
        val body = session.previews(uri).single().body
        // `aide` existe au projet MAIS sans @Composable prouvé : PAS un
        // composable — l'appel reste AUCUN (simple appel inconnu).
        assertEquals(KindInlineKotlin.NONE, (body[0] as CallFunctionKotlin).kindInline)
        assertEquals(KindInlineKotlin.NONE, (body[1] as CallFunctionKotlin).kindInline)
        session.close()
    }

    // ── Ligne d'annotation (marqueur de gouttière, écho picker AS) ───

    @Test
    fun `line-annotation---the-preview-gate-the-line-of-son-arobase-Preview`() {
        val session = session()
        val source =
            """
            $imports

            @Preview
            @Composable
            fun ApercuAccueil() {
                Text("Bonjour")
            }
            """.trimIndent()
        session.open("file:///apercu.kt", source)
        val preview = session.previews("file:///apercu.kt").single()
        // L'annotation vit ligne 4 (imports 1-2, blanc 3) — PAS la ligne
        // du `fun` (6) : le marqueur de gouttière suit le @Preview.
        assertEquals(4, preview.lineAnnotation)
        session.close()
    }

    @Test
    fun `line-annotation-multi-lines---the-line-reste-that-of-arobase`() {
        val session = session()
        val source =
            """
            $imports

            @Preview(
                widthDp = 320,
                heightDp = 640,
            )
            @Composable
            fun ApercuEcran() {
            }
            """.trimIndent()
        session.open("file:///apercu.kt", source)
        val preview = session.previews("file:///apercu.kt").single()
        // Les arguments s'étalent sur 3 lignes : l'entrée d'annotation
        // COMMENCE ligne 4 — c'est elle qui porte le marqueur.
        assertEquals(4, preview.lineAnnotation)
        session.close()
    }

    @Test
    fun `several-previews---lines-distinctes-in-l-order-of-document`() {
        val session = session()
        val source =
            """
            $imports

            @Preview
            @Composable
            fun A() {
            }

            @Preview
            @Composable
            fun B() {
            }
            """.trimIndent()
        session.open("file:///apercu.kt", source)
        val previews = session.previews("file:///apercu.kt")
        assertEquals(listOf("A", "B"), previews.map { it.name })
        // UN marqueur PAR @Preview, aux lignes de LEURS annotations.
        assertEquals(listOf(4, 9), previews.map { it.lineAnnotation })
        session.close()
    }

    // ── Tolérance de fin de vie du SPI ────────────────────────────────

    @Test
    fun `closing-of-session---previews-vides-without-never-lever`() {
        val session = session()
        session.open(
            "file:///apercu.kt",
            "$imports\n\n@Preview\n@Composable\nfun A() {\n}",
        )
        assertTrue(session.previews("file:///apercu.kt").isNotEmpty())
        session.close()
        assertEquals(0, session.previews("file:///apercu.kt").size)
    }
}
