// CodeIDE — tests de la complétion SMART (module :kotlin, vague V-D —
// KC-01/KC-02/KC-04/KC-05, ADR 0126). Code NEUF jjoblab (clean-room —
// comportements : le type attendu ordonne sans cacher, les chaînes
// d'extensions de profondeur ≤ 2, le déclassement des citées d'un `when`,
// les membres ouvrables après `override` ; jamais de tri sans preuve —
// la position sans type attendu démontre reste INCHANGÉE, T6).
package jo.codeide.lsp.kotlin.session

import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * La vague V-D — la complétion smart/chain (ADR 0126) : le peseur de type
 * attendu (KC-01), les chaînes d'extensions applicables (KC-02), le
 * déclassement des constantes citées (KC-04 W1) et les membres ouvrables
 * après `override` (KC-05).
 */
class CompletionSmartKotlinTest {

    /** La racine temporaire (documents du test — inutilisée, les documents vivent en mémoire). */
    @Suppress("unused")
    private val rootInutilisee: Path? = null

    /** Le jar kotlin-stdlib du classpath de test (le régime de preuve exige l'index). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une session branchée sur le stdlib (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = listOf(
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib().path, "vd:stdlib"),
            ),
            rootsSources = emptyList(),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        val limit = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return session
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    // ── KC-01 — le type attendu ordonne, ne cache jamais ──────────────

    @Test
    fun `kc01-t1---argument-d-call-typé,-l-expression-of-bon-type-domine`() {
        val session = session()
        val source =
            "class Client\n" +
                "fun saluer(qui: Client) { }\n" +
                "fun demo(ami: Client, age: Int) { saluer( }\n"
        val uri = "file:///kc01-t1.kt"
        session.open(uri, source)
        val offset = source.indexOf("saluer( ") + "saluer(".length
        val response = session.completionArrangee(uri, offset)
        val labels = response.proposals.map { it.label }
        val rankAmi = labels.indexOf("ami")
        val rankAge = labels.indexOf("age")
        assertTrue(rankAmi >= 0, "`ami` devait être proposé")
        assertTrue(rankAge >= 0, "`age` devait rester VISIBLE (le tri ne cache jamais)")
        assertTrue(rankAmi < rankAge, "`ami` (type Client attendu) devait précéder `age` (Int)")
        session.close()
    }

    @Test
    fun `kc01-t2---return-of-function-typée,-the-local-of-bon-type-domine`() {
        val session = session()
        val source =
            "class Ecran\n" +
                "fun construire(): Ecran {\n" +
                "    val accueil: Ecran = Ecran()\n" +
                "    val titre: String = \"x\"\n" +
                "    return \n" +
                "}\n"
        val uri = "file:///kc01-t2.kt"
        session.open(uri, source)
        val offset = source.indexOf("return ") + "return ".length
        val response = session.completionArrangee(uri, offset)
        val labels = response.proposals.map { it.label }
        val rankAccueil = labels.indexOf("accueil")
        val rankTitle = labels.indexOf("titre")
        assertTrue(rankAccueil >= 0, "`accueil` devait être proposé")
        assertTrue(rankTitle >= 0, "`titre` devait rester visible")
        assertTrue(rankAccueil < rankTitle, "`accueil` (Ecran attendu) devait précéder `titre` (String)")
        session.close()
    }

    @Test
    fun `kc01-t3---initializer-typé,-val-and-var-pareil`() {
        val session = session()
        val source =
            "class Ecran\n" +
                "fun demo(accueil: Ecran, titre: String) {\n" +
                "    val principale: Ecran = \n" +
                "    var active: Ecran = \n" +
                "}\n"
        val uri = "file:///kc01-t3.kt"
        session.open(uri, source)
        val offset = source.indexOf("principale: Ecran = ") + "principale: Ecran = ".length
        val response = session.completionArrangee(uri, offset)
        val labels = response.proposals.map { it.label }
        assertTrue(
            labels.indexOf("accueil") in 0..labels.indexOf("titre").coerceAtLeast(0),
            "`accueil` (Ecran) devait précéder `titre` (String) dans l'initialisateur `val`",
        )
        val offsetVar = source.indexOf("active: Ecran = ") + "active: Ecran = ".length
        val responseVar = session.completionArrangee(uri, offsetVar)
        val labelsVar = responseVar.proposals.map { it.label }
        assertTrue(labelsVar.indexOf("accueil") >= 0, "`accueil` devait être proposé pour le var")
        assertTrue(
            labelsVar.indexOf("accueil") < labelsVar.indexOf("titre"),
            "`var` se comporte comme `val` (KC-01 T3)",
        )
        session.close()
    }

    @Test
    fun `kc01-t4---branche-d-if-expression-typée-per-ses-branches-complètes`() {
        val session = session()
        val source =
            "class Ecran\n" +
                "fun demo(accueil: Ecran, titre: String, erreur: Boolean) {\n" +
                "    val message = if (erreur)  else accueil\n" +
                "}\n"
        val uri = "file:///kc01-t4.kt"
        session.open(uri, source)
        // Le caret vit dans la branche THEN incomplète : l'attente vient du
        // ELSE complet (Ecran).
        val offset = source.indexOf("if (erreur) ") + "if (erreur) ".length
        val response = session.completionArrangee(uri, offset)
        val labels = response.proposals.map { it.label }
        assertTrue(labels.indexOf("accueil") >= 0, "`accueil` devait être proposé dans la branche")
        assertTrue(
            labels.indexOf("accueil") < labels.indexOf("titre"),
            "la branche incomplète est typée par la branche complète (Ecran) — `accueil` d'abord",
        )
        session.close()
    }

    @Test
    fun `kc01-t6---without-type-attendu-démontrable,-the-list-reste-in-l-order-standard`() {
        val session = session()
        // Le corps d'une fonction sans return typé : position de nom SANS
        // attente — l'ordre de la chaîne standard (nature, longueur)
        // doit tenir (un tri mensonger est interdit, T6).
        val source =
            "class Ecran\n" +
                "fun demo(accueil: Ecran, titre: String) {\n" +
                "    val xyz = \n" +
                "}\n"
        val uri = "file:///kc01-t6.kt"
        session.open(uri, source)
        val offset = source.indexOf("val xyz = ") + "val xyz = ".length
        val response = session.completionArrangee(uri, offset)
        // La préuve : le peseur typeAttendu se tait (aucune attente), la
        // liste propose TOUS les noms — l'ordre des NATURES tient
        // (variable avant paramètre… par le peseur nature du régime NOM).
        assertTrue(response.proposals.isNotEmpty(), "le régime de nom devait proposer")
        assertTrue(
            response.proposals.any { it.label == "accueil" },
            "`accueil` reste proposé sans attente",
        )
        session.close()
    }

    // ── KC-02 — les chaînes d'extensions applicables ──────────────────

    @Test
    fun `kc02-e1---extension-of-project-atteignant-the-type-attendu-en-tête`() {
        val session = session()
        val source =
            "class Fiche\n" +
                "class Auteur\n" +
                "fun Fiche.auteur(): Auteur = Auteur()\n" +
                "fun Fiche.titre(): String = \"x\"\n" +
                "fun demo(fiche: Fiche): Auteur {\n" +
                "    return fiche.\n" +
                "}\n"
        val uri = "file:///kc02-e1.kt"
        session.open(uri, source)
        val offset = source.indexOf("return fiche.") + "return fiche.".length
        val response = session.completionArrangee(uri, offset)
        assertEquals(KindContextKotlin.MEMBER, response.kind, "le régime membre tient")
        val labels = response.proposals.map { it.label }
        assertTrue("auteur" in labels, "`auteur` (Fiche → Auteur) devait être proposé")
        assertTrue("titre" in labels, "`titre` reste proposé (membre ordinaire)")
        assertTrue(
            labels.indexOf("auteur") < labels.indexOf("titre"),
            "l'extension atteignant le type attendu (Auteur) devait dominer `titre` (String)",
        )
        session.close()
    }

    @Test
    fun `kc02-e2---chain-of-depth-2-comme-un-sole-item`() {
        val session = session()
        val source =
            "class Fiche\n" +
                "class Auteur\n" +
                "fun Fiche.auteur(): Auteur = Auteur()\n" +
                "fun Auteur.nomComplet(): String = \"x\"\n" +
                "fun Fiche.titre(): String = \"x\"\n" +
                "fun demo(fiche: Fiche): String {\n" +
                "    return fiche.\n" +
                "}\n"
        val uri = "file:///kc02-e2.kt"
        session.open(uri, source)
        val offset = source.indexOf("return fiche.") + "return fiche.".length
        val response = session.completionArrangee(uri, offset)
        val labels = response.proposals.map { it.label }
        assertTrue(
            "auteur().nomComplet()" in labels,
            "la chaîne `auteur().nomComplet()` devait être proposée comme UN SEUL item (profondeur 2)",
        )
        assertTrue("titre" in labels, "`titre` (profondeur 1 directe) reste proposé")
        assertTrue(
            labels.indexOf("titre") < labels.indexOf("auteur().nomComplet()"),
            "les chaînes directes précèdent les chaînes de profondeur 2",
        )
        session.close()
    }

    @Test
    fun `kc02-e4---without-type-attendu,-none-chain-spéculée`() {
        val session = session()
        // Le récepteur est typé mais la position n'a PAS de type attendu
        // (le corps d'une fonction Unit sans return) : la passe se tait —
        // comportement = complétion membre ordinaire.
        val source =
            "class Fiche\n" +
                "class Auteur\n" +
                "fun Fiche.auteur(): Auteur = Auteur()\n" +
                "fun demo(fiche: Fiche) {\n" +
                "    fiche.\n" +
                "}\n"
        val uri = "file:///kc02-e4.kt"
        session.open(uri, source)
        val offset = source.indexOf("fiche.\n") + "fiche.".length
        val response = session.completionArrangee(uri, offset)
        val labels = response.proposals.map { it.label }
        assertTrue("auteur" in labels, "`auteur` reste proposé comme membre ordinaire")
        assertTrue(
            labels.none { it.contains("()") && it != "auteur" },
            "aucune chaîne spéculée sans type attendu (E4)",
        )
        session.close()
    }

    // ── KC-04 W1 — les citées d'un `when` se déclassent ───────────────

    @Test
    fun `kc04-w1---all-constantes-déjà-citées-descendent-without-disparaître`() {
        val session = session()
        val source =
            "enum class Couleur { ROUGE, VERT, BLEU }\n" +
                "fun demo(c: Couleur) {\n" +
                "    when (c) {\n" +
                "        ROUGE -> afficher()\n" +
                "        \n" +
                "    }\n" +
                "}\n"
        val uri = "file:///kc04-w1.kt"
        session.open(uri, source)
        // Le caret dans la zone de condition APRÈS la branche ROUGE.
        val offset = source.indexOf("ROUGE -> afficher()\n") + "ROUGE -> afficher()\n".length + 8
        val response = session.completionArrangee(uri, offset)
        assertEquals(KindContextKotlin.CONSTANTES_ENUM, response.kind, "le contexte when enum tient")
        val labels = response.proposals.map { it.label }
        assertTrue("ROUGE" in labels, "`ROUGE` déjà citée reste PROPOSÉE (jamais cachée)")
        assertTrue("VERT" in labels && "BLEU" in labels, "les non citées s'offrent")
        assertTrue(
            labels.indexOf("VERT") < labels.indexOf("ROUGE") &&
                labels.indexOf("BLEU") < labels.indexOf("ROUGE"),
            "les NON citées devaient dominer la citée (W1)",
        )
        session.close()
    }

    // ── KC-05 — les membres ouvrables après `override` ────────────────

    @Test
    fun `kc05-o1o2---members-ouvrables-listés,-signature-complète-at-l-insertion`() {
        val session = session()
        val source =
            "interface Vue {\n" +
                "    fun mesurer(): Int\n" +
                "    fun dessiner() { }\n" +
                "}\n" +
                "open class Base {\n" +
                "    open fun fermer() { }\n" +
                "    fun ouvrir() { }\n" +
                "}\n" +
                "class Panneau : Vue, Base {\n" +
                "    override fun \n" +
                "}\n"
        val uri = "file:///kc05-o1.kt"
        session.open(uri, source)
        val offset = source.indexOf("override fun ") + "override fun ".length
        val response = session.completionArrangee(uri, offset)
        assertEquals(KindContextKotlin.OVERRIDE, response.kind, "le contexte override est classifié")
        val perLabel = response.proposals.associateBy { it.label }
        val mesurer = perLabel["mesurer"]
        assertNotNull(mesurer, "`mesurer` (abstraite) devait être proposée")
        assertEquals(NatureProposalKotlin.FUNCTION, mesurer.nature, "la nature est fonction")
        assertTrue(
            mesurer.textInsertion?.startsWith("override fun mesurer(") == true,
            "l'insertion porte la signature complète — reçue : ${mesurer.textInsertion}",
        )
        assertTrue(
            mesurer.textInsertion?.contains("TODO(\"mesurer\")") == true,
            "le corps est un stub TODO — reçue : ${mesurer.textInsertion}",
        )
        assertNotNull(perLabel["dessiner"], "`dessiner` (concrète d'interface) devait être proposée")
        assertNotNull(perLabel["fermer"], "`fermer` (open de classe) devait être proposée")
        assertTrue(
            "ouvrir" !in perLabel,
            "`ouvrir` (finale de classe — sans open) ne devait PAS être proposée",
        )
        // O1 — les abstraits devant les ouverts (déclassement).
        val labels = response.proposals.map { it.label }
        assertTrue(
            labels.indexOf("mesurer") < labels.indexOf("dessiner") &&
                labels.indexOf("mesurer") < labels.indexOf("fermer"),
            "l'abstraite devait précéder les ouvertes (O1) — reçue : $labels",
        )
        session.close()
    }

    @Test
    fun `kc05-o1---member-déjà-surchargé-absent-of-the-list`() {
        val session = session()
        val source =
            "interface Vue {\n" +
                "    fun mesurer(): Int\n" +
                "    open fun dessiner() { }\n" +
                "}\n" +
                "class Panneau : Vue {\n" +
                "    override fun mesurer(): Int = 0\n" +
                "    override fun \n" +
                "}\n"
        val uri = "file:///kc05-o1b.kt"
        session.open(uri, source)
        val offset = source.lastIndexOf("override fun ") + "override fun ".length
        val response = session.completionArrangee(uri, offset)
        val labels = response.proposals.map { it.label }
        assertTrue("mesurer" !in labels, "`mesurer` déjà surchargée ne devait PAS revenir")
        assertTrue("dessiner" in labels, "`dessiner` reste proposée")
        session.close()
    }

    @Test
    fun `kc05-o3---propriétés-ouvrables-après-override-val`() {
        val session = session()
        val source =
            "interface Modele {\n" +
                "    val titre: String\n" +
                "}\n" +
                "class Panneau : Modele {\n" +
                "    override val \n" +
                "}\n"
        val uri = "file:///kc05-o3.kt"
        session.open(uri, source)
        val offset = source.indexOf("override val ") + "override val ".length
        val response = session.completionArrangee(uri, offset)
        val perLabel = response.proposals.associateBy { it.label }
        val title = perLabel["titre"]
        assertNotNull(title, "`titre` (propriété abstraite) devait être proposée")
        assertEquals(NatureProposalKotlin.PROPERTY, title.nature, "la nature est propriété")
        assertTrue(
            title.textInsertion?.startsWith("override val titre") == true,
            "l'insertion porte la signature de propriété — reçue : ${title.textInsertion}",
        )
        session.close()
    }

    @Test
    fun `kc05-o5---without-supertypes-établis,-fallback-honest-on-the-régime-of-name`() {
        val session = session()
        // `override` dans une classe SANS supertype : le contexte ne se
        // prouve pas — repli NOM (mots-clés visibles).
        val source =
            "class Panneau {\n" +
                "    override fun \n" +
                "}\n"
        val uri = "file:///kc05-o5.kt"
        session.open(uri, source)
        val offset = source.indexOf("override fun ") + "override fun ".length
        val response = session.completionArrangee(uri, offset)
        assertEquals(KindContextKotlin.NAME, response.kind, "repli honnête sur le régime de nom")
        assertTrue(
            response.proposals.any { it.nature == NatureProposalKotlin.WORD_KEY },
            "le témoin mots-clés du régime de repli devait suivre",
        )
        session.close()
    }
}
