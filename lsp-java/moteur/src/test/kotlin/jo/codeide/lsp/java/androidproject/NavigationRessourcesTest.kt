package jo.codeide.lsp.java.androidproject

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.navigation.KindTarget

/**
 * Navigation RESSOURCE de la vague V-B2 (ADR 0028 §navigation + ADR 0020
 * référentiel) : `R.layout.x` / `R.id.x` / `R.string.x` / les champs de
 * styleable → le fichier XML déclarant, plage EXACTE du nom.
 *
 * Critère de sortie de la vague : « navigation `R.id.x` → layout : 100 %
 * cibles exactes » — chaque cas ci-dessous vérifie le FICHIER visé ET que
 * la plage couvre EXACTEMENT le nom de la ressource dans le XML.
 */
class NavigationRessourcesTest {

    private companion object {
        val MINI: Path = Path.of("src/test/resources/projetandroid/mini/app/src/main/java")
    }

    /** Le moteur mini (contrat dérivé, classes light actives). */
    private fun engineMini(): JavaEngine {
        val contract = ModelAndroidDerived.derive(listOf(MINI))!!
        return JavaEngine(listOf(MINI), emptyList(), null, "17", null, null, contract)
    }

    @Test
    fun `r point layout vise the xml of layout a the range exact`() {
        val engine = engineMini()
        val source = """
            package com.exemple.mini;

            public class Nav {
                int naviguer() {
                    return R.layout.ecran_principal;
                }
            }
        """.trimIndent()
        val offset = source.indexOf("ecran_principal")

        val targets = engine.definition("/com/exemple/mini/Nav.java", source, offset)

        assertEquals(1, targets.size, "exactement une cible")
        val target = targets.single()
        assertEquals(KindTarget.SOURCE_PROJECT, target.kind, "le XML est une cible PROJET (pas un stub)")
        assertTrue(target.path!!.endsWith("res/layout/ecran_principal.xml"), "le dossier principal d'abord : ${target.path}")
        // Ressource FICHIER : le nom n'est pas dans le XML — plage VIDE,
        // le client ouvre le layout (comportement de la référence).
        assertEquals(0, target.range.startOffset)
        assertEquals(0, target.range.endOffset)
    }

    @Test
    fun `r point id vise the declaration at plus id in the layout principal`() {
        val engine = engineMini()
        // vue_perso n'existe QUE dans le layout principal (pas de
        // layout-land ni d'ecran_donnees) — la cible est non ambiguë.
        val source = """
            package com.exemple.mini;

            public class NavId {
                int viser() {
                    return R.id.vue_perso;
                }
            }
        """.trimIndent()
        val targets = engine.definition("/com/exemple/mini/NavId.java", source, source.indexOf("vue_perso"))

        assertEquals(1, targets.size)
        val target = targets.single()
        assertTrue(target.path!!.endsWith("res/layout/ecran_principal.xml"), "l'id du layout qui le déclare : ${target.path}")
        val text = Files.readString(target.path)
        val extracted = text.substring(target.range.startOffset, target.range.endOffset)
        assertEquals("vue_perso", extracted)
        // La cible vit DANS la valeur @+id/vue_perso (pas ailleurs).
        assertTrue(extracted.isNotEmpty() && text.regionMatches(target.range.startOffset - 5, "@+id/", 0, 5), "la plage désigne le nom dans @+id/")
    }

    @Test
    fun `r point string and styleable visent the values xml a the range exact`() {
        val engine = engineMini()
        val source = """
            package com.exemple.mini;

            public class NavValeurs {
                int valeurs(int code) {
                    if (code == 1) return R.string.app_nom;
                    return R.styleable.Exemple_libelle;
                }
            }
        """.trimIndent()

        val targetString = engine.definition("/com/exemple/mini/NavValeurs.java", source, source.indexOf("app_nom")).single()
        assertTrue(targetString.path!!.endsWith("values/ressources.xml"))
        assertEquals("app_nom", Files.readString(targetString.path).substring(targetString.range.startOffset, targetString.range.endOffset))

        val targetStyleable = engine.definition("/com/exemple/mini/NavValeurs.java", source, source.indexOf("Exemple_libelle")).single()
        assertTrue(targetStyleable.path!!.endsWith("values/ressources.xml"))
        assertEquals(
            "libelle",
            Files.readString(targetStyleable.path).substring(targetStyleable.range.startOffset, targetStyleable.range.endOffset),
            "le champ X_attr vise l'attribut <attr name=\"attr\">",
        )
    }

    @Test
    fun `the type r lui-same is un type binary synthetic - pas a source`() {
        val engine = engineMini()
        // Le R light vit hors des sources : la sonde fiche 005 le dit
        // (le client proposera l'aperçu décompilé de l'API light).
        assertTrue(
            engine.typeIndex().find("com.exemple.mini.R") is jo.codeide.lsp.java.classpath.EnvironmentNames.Location.Synthetic,
        )
        // Et la définition du TYPE R (pas d'un champ) : cible BINAIRE
        // décompilée — jamais une cible source inventée.
        val source = """
            package com.exemple.mini;

            public class NavType {
                Class<?> type() {
                    return R.class;
                }
            }
        """.trimIndent()
        val targets = engine.definition("/com/exemple/mini/NavType.java", source, source.indexOf("R.class"))
        assertTrue(
            targets.isEmpty() || targets.all { it.kind == KindTarget.BINARY_DECOMPILE },
            "le type light n'a pas de fausse cible source : $targets",
        )
    }
}
