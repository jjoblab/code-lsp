// CodeIDE — CHANTIER E (parité Android Studio — Inline Variable,
// 14/11/2026) : au caret sur une `val` locale à initialisateur SANS
// EFFET DE BORD DÉMONTRABLE (littéral ou référence simple), l'action
// « Inline » remplace chaque usage par l'initialisateur et RETIRE la
// déclaration — kind refactor.inline, l'inverse de l'extraction KC-11.
package jo.codeide.lsp.kotlin.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Le chantier E : l'inline de variable locale.
 *
 * **Les cas verrouillés** :
 *  - une `val` locale à littéral, utilisée DEUX fois : le plan retire
 *    la ligne de déclaration et remplace les DEUX usages par le
 *    littéral ;
 *  - une `var` ne reçoit RIEN (l'inline changerait la sémantique de
 *    réécriture) ;
 *  - un initialisateur À EFFET DE BORD (appel) refuse le plan — le
 *    moteur ne répète pas un calcul sous silence ;
 *  - une propriété de CLASSE refuse (l'usage peut vivre ailleurs) ;
 *  - une seconde déclaration du même nom refuse (ambiguïté d'ombre).
 */
class ChantierEInlineVariableTest {

    /** Une session de documents SANS classpath (les actions vivent de l'arbre seul). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine =
            (jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService.unique)
                as KotlinLanguageEngineCore
        return engine.createSession() as SessionLanguageKotlinDocuments
    }

    @Test
    fun `chantierE---val-litterale-used-two-times-s-inline-entierement`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(): Int {\n" +
                "    val taille = 3\n" +
                "    return taille + taille\n" +
                "}\n"
        val uri = "file:///ce1.kt"
        session.open(uri, source)
        val plans = session.actions(uri, source.indexOf("taille"))
        val plan = plans.firstOrNull { it.title.startsWith("Inline") }
        assertNotNull(plan, "le plan d'inline devait exister ; rendu : ${plans.map { it.title }}")
        assertEquals("Inline 'taille' (2 usages)", plan.title)
        val edits = plan.edits.single().edits
        // 3 éditions : le retrait de la ligne + les 2 usages.
        assertEquals(3, edits.size, "retrait de la déclaration + 2 remplacements : $edits")
        // Le retrait : la ligne entière de la déclaration.
        val retrait = edits[0]
        assertEquals("", retrait.text)
        assertEquals(
            "    val taille = 3\n",
            source.substring(retrait.range.start, retrait.range.end),
            "le retrait emporte la ligne de déclaration complète",
        )
        // Les remplacements : le littéral aux DEUX usages.
        assertEquals("3", edits[1].text)
        assertEquals("3", edits[2].text)
        assertEquals("taille", source.substring(edits[1].range.start, edits[1].range.end))
        session.close()
    }

    @Test
    fun `chantierE---var-ne-s-inline-pas`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(): Int {\n" +
                "    var taille = 3\n" +
                "    taille += 1\n" +
                "    return taille\n" +
                "}\n"
        val uri = "file:///ce2.kt"
        session.open(uri, source)
        val plans = session.actions(uri, source.indexOf("taille"))
        assertNull(
            plans.firstOrNull { it.title.startsWith("Inline") },
            "une var ne devait PAS s'inliner ; rendu : ${plans.map { it.title }}",
        )
        session.close()
    }

    @Test
    fun `chantierE---initializer-a-effet-of-bord-refused`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(): Int {\n" +
                "    val taille = calculer()\n" +
                "    return taille + taille\n" +
                "}\n" +
                "fun calculer(): Int = 3\n"
        val uri = "file:///ce3.kt"
        session.open(uri, source)
        val plans = session.actions(uri, source.indexOf("taille"))
        assertNull(
            plans.firstOrNull { it.title.startsWith("Inline") },
            "un appel ne devait PAS s'inliner (effet de bord possible) ; rendu : ${plans.map { it.title }}",
        )
        session.close()
    }

    @Test
    fun `chantierE---property-of-class-refused`() {
        val session = session()
        val source =
            "package demo\n" +
                "class Panier {\n" +
                "    val taille = 3\n" +
                "    fun total(): Int = taille * 2\n" +
                "}\n"
        val uri = "file:///ce4.kt"
        session.open(uri, source)
        val plans = session.actions(uri, source.indexOf("taille"))
        assertNull(
            plans.firstOrNull { it.title.startsWith("Inline") },
            "une propriété de classe ne devait PAS s'inliner (usages inter-fichiers) ; rendu : ${plans.map { it.title }}",
        )
        session.close()
    }

    @Test
    fun `chantierE---second-declaration-of-same-name-refused`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(): Int {\n" +
                "    val taille = 3\n" +
                "    if (taille > 1) {\n" +
                "        val taille = 5\n" +
                "        return taille\n" +
                "    }\n" +
                "    return taille\n" +
                "}\n"
        val uri = "file:///ce5.kt"
        session.open(uri, source)
        val plans = session.actions(uri, source.indexOf("taille"))
        assertNull(
            plans.firstOrNull { it.title.startsWith("Inline") },
            "l'ombre d'une seconde déclaration devait refuser l'inline ; rendu : ${plans.map { it.title }}",
        )
        session.close()
    }

    @Test
    fun `chantierE---reference-simple-s-inline-also`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(base: Int): Int {\n" +
                "    val copie = base\n" +
                "    return copie + copie\n" +
                "}\n"
        val uri = "file:///ce6.kt"
        session.open(uri, source)
        val plans = session.actions(uri, source.indexOf("copie"))
        val plan = plans.firstOrNull { it.title.startsWith("Inline") }
        assertNotNull(plan, "une référence simple devait s'inliner ; rendu : ${plans.map { it.title }}")
        // Le remplacement : le NOM de la référence, pas sa valeur.
        val replacements = plan.edits.single().edits.filter { it.text.isNotEmpty() }
        assertTrue(
            replacements.all { it.text == "base" },
            "les usages deviennent la référence base : $replacements",
        )
        session.close()
    }
}
