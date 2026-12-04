package jo.codeide.lsp.java.completion

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.classpath.EnvironmentNames
import jo.codeide.lsp.java.internal.PontEcj
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Échelle de variantes du splice-marqueur (étage N2 — mécanisme de
 * [AnalyseurContexte]) : la réponse au phénomène découvert pendant le
 * développement — ecj ABANDONNE les membres incomplets à l'EOF (champ sans
 * nom, paramètre sans nom, sélecteur sans corps, initialiseur non terminé)
 * et le marqueur disparaît de l'arbre AVEC le membre entier. Le pipeline du
 * domaine payait le même phénomène par ses « 5 variantes de splice »
 * (ADR 0012) ; l'échelle ici est textuellement gérée, chaque variante ne
 * s'applique que dans sa grammaire, la cascade s'arrêtant à la première
 * capture.
 *
 * Chaque test FIXE le verdict d'une variante sur son cas critique — les
 * fiches d'origine des comportements sont citées au fil des tests
 * (007 stubs d'override, 008 recovery classe non fermée, 035 paramètre
 * incomplet et repli honnête).
 */
class ScaleVariantsTest {

    private companion object {
        /** Environnement + pont partagés par la suite (jrt paresseux). */
        val ENVIRONMENT: EnvironmentNames by lazy { EnvironmentNames(emptyList(), emptyList(), null) }

        val ANALYZER: AnalyzerContext by lazy { AnalyzerContext(PontEcj(ENVIRONMENT, "17"), ENVIRONMENT) }

        /**
         * Analyse au caret marqué par « ¦ » dans la source (fin de source
         * si absent) — la convention de toute la suite.
         */
        fun analyzeA(source: String): ContextCompletion {
            val position = source.indexOf('¦')
            val text = source.replace("¦", "")
            return ANALYZER.analyze("/Main.java", text, if (position >= 0) position else text.length)
        }
    }

    // ------------------------------------------------------------------ //
    // Variante 1 — REMPLACEMENT (le marqueur nu)
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun replacementCaptureClauseExtends() {
        val context = analyzeA("public class Main extends Obj¦ {}\n")
        assertEquals(KindContext.TYPE, context.kind, "clause extends → TYPE (fiche 007 : la position filtre le légal)")
        assertEquals(FilterGrammatical.CLASSES_ONLY, context.filter, "extends d'une CLASSE : interfaces refusées")
        assertEquals("Obj", context.prefix, "le préfixe tapé voyage avec le contexte")
    }

    @org.junit.jupiter.api.Test
    fun replacementCaptureMemberOfInstance() {
        val context = analyzeA("class Main { void m() { String s = \"x\"; s.tri¦; } }\n")
        assertEquals(KindContext.MEMBER, context.kind, "accès membre d'instance → MEMBRE")
        assertEquals("s", context.receiver, "le récepteur textuel est le premier segment")
        assertEquals(
            "java.lang.String",
            context.typeReceiver?.readableName()?.let { String(it) },
            "le type du récepteur est celui du PREMIER segment sain (l'échec du marqueur ne masque pas la chaîne résolue)",
        )
    }

    @org.junit.jupiter.api.Test
    fun replacementCaptureMemberAfterCall() {
        val context = analyzeA("class Main { void m() { String s = \"x\"; s.trim().toUp¦; } }\n")
        assertEquals(KindContext.MEMBER, context.kind, "accès champ après un appel (`a.b().|`) → MEMBRE")
        assertEquals(
            "java.lang.String",
            context.typeReceiver?.readableName()?.let { String(it) },
            "le récepteur est le résultat de l'appel (String)",
        )
    }

    @org.junit.jupiter.api.Test
    fun replacementCaptureMemberStatic() {
        val context = analyzeA("class Main { void m() { String.val¦; } }\n")
        assertEquals(KindContext.MEMBER_STATIC, context.kind, "qualifier DE TYPE → MEMBRE_STATIQUE (fiche 020)")
        assertEquals("java.lang.String", context.receiverFqcn, "le FQCN du qualifier est résolu par l'environnement")
    }

    @org.junit.jupiter.api.Test
    fun replacementCaptureInstruction() {
        val context = analyzeA("class Main { void m() { Stri¦; } }\n")
        assertEquals(KindContext.NAME, context.kind, "expression simple en instruction → NOM (mots-clés fiche 008)")
        assertEquals("Stri", context.prefix)
    }

    @org.junit.jupiter.api.Test
    fun replacementCaptureNameOfParameter() {
        val context = analyzeA("class Main { void autre(int no¦\n")
        assertEquals(KindContext.NAME_DECLARATION, context.kind, "paramètre AVEC type → NOM_DECLARATION (fiche 007)")
        assertEquals("no", context.prefix)
    }

    // ------------------------------------------------------------------ //
    // Variante 2 — APPEL_NEW (« () »)
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun callNewSauveInitializerNonTermine() {
        val context = analyzeA("class Main { Object x = new ArrayLi¦\n")
        assertEquals(KindContext.TYPE, context.kind, "new à l'EOF → TYPE (l'initialiseur incomplet est sinon jeté)")
        assertEquals(
            FilterGrammatical.INSTANCIABLES_ONLY,
            context.filter,
            "après new : instanciables seuls (fiche 007)",
        )
        assertEquals("ArrayLi", context.prefix)
    }

    // ------------------------------------------------------------------ //
    // Variante 3 — CHAMP (« x; » après modificateurs)
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun fieldSauveTypeWithoutNameEof() {
        // Fiche 008 EXACTE : typeCompletionOnFieldDeclarationBareClass.
        val context = analyzeA("public class MainActivity {\n    private Str¦")
        assertEquals(KindContext.TYPE, context.kind, "champ sans nom à l'EOF → TYPE (le champ est sinon jeté)")
        assertEquals("Str", context.prefix)
    }

    @org.junit.jupiter.api.Test
    fun fieldSauveTypeWithoutNameClosed() {
        // La sonde a montré que même FERMÉ (`private M;`) le champ sans nom
        // est jeté — le nom factice reste nécessaire.
        val context = analyzeA("public class MainActivity {\n    private Str¦;\n}\n")
        assertEquals(KindContext.TYPE, context.kind, "champ fermé sans nom → TYPE par la variante CHAMP")
        assertEquals("Str", context.prefix)
    }

    // ------------------------------------------------------------------ //
    // Variante 4 — PARAM (« x » en tête de liste)
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun paramSauveTypeWithoutNameEof() {
        // Fiche 035 : le token unique d'un paramètre incomplet se lit comme
        // TYPE — le paramètre sans nom est sinon jeté à l'EOF.
        val context = analyzeA("class Main { void autre(Stri¦\n")
        assertEquals(KindContext.TYPE, context.kind, "paramètre sans nom à l'EOF → TYPE (fiche 035)")
        assertEquals("Stri", context.prefix)
    }

    // ------------------------------------------------------------------ //
    // Variante 5 — METHODE (« () {} » en corps de classe)
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun methodSauveIdentifiantNuEnBodyOfClass() {
        val context = analyzeA("public class MainActivity {\n    toStr¦")
        assertEquals(KindContext.BODY_CLASS, context.kind, "identifiant nu en corps de classe → CORPS_CLASSE (stubs d'override, fiche 007)")
        assertEquals("toStr", context.prefix)
    }

    @org.junit.jupiter.api.Test
    fun methodSauveSelectorWithoutBody() {
        val context = analyzeA("class Main { ru¦\n")
        assertEquals(KindContext.BODY_CLASS, context.kind, "sélecteur sans corps (`ru|`) → CORPS_CLASSE (fiche 007)")
        assertEquals("ru", context.prefix)
    }

    // ------------------------------------------------------------------ //
    // Variante 6 — QUEUE ÉQUILIBRÉE
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun queueSauveAccesMemberNonTermine() {
        val context = analyzeA("class Main { void m() { String s = \"x\"; s.trim().toUpperCa¦\n")
        assertEquals(KindContext.MEMBER, context.kind, "accès membre non terminé à l'EOF → MEMBRE par la queue équilibrée")
        assertEquals(
            "java.lang.String",
            context.typeReceiver?.readableName()?.let { String(it) },
            "le récepteur survit à la fermeture synthétique",
        )
    }

    @org.junit.jupiter.api.Test
    fun queueSauveExpressionNonCompleted() {
        val context = analyzeA("class Main { void m() { Stri¦\n")
        assertEquals(KindContext.NAME, context.kind, "expression non terminée à l'EOF → NOM par la queue équilibrée")
        assertEquals("Stri", context.prefix)
    }

    // ------------------------------------------------------------------ //
    // Suffixe identifiant — compléter au MILIEU d'un mot
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun milieuOfWordMemberCall() {
        // Le résiduel après le caret (`ring`) doit être CONSOMMÉ — sinon le
        // marqueur fusionnerait avec lui et aucune capture ne serait
        // possible (le cas le plus courant en frappe live).
        val context = analyzeA("class Main { void m() { String s = \"x\"; s.substring(0).subst¦ring(1); } }\n")
        assertEquals(KindContext.MEMBER, context.kind, "milieu de mot d'un appel de méthode → MEMBRE (sélecteur-marqueur)")
        assertEquals("subst", context.prefix, "le préfixe s'arrête au caret")
        assertEquals(
            "java.lang.String",
            context.typeReceiver?.readableName()?.let { String(it) },
            "le récepteur est le résultat de s.substring(0)",
        )
    }

    @org.junit.jupiter.api.Test
    fun milieuOfWordName() {
        val context = analyzeA("class Main { void m() { String greet = \"hi\"; Sys¦tem.out.println(greet); } }\n")
        assertEquals(KindContext.NAME, context.kind, "milieu de mot d'une référence qualifiée → NOM (repli honnête, pas de capture parasite)")
        assertEquals("Sys", context.prefix)
    }

    // ------------------------------------------------------------------ //
    // Non capture honnête (fiche 035)
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun accesMemberOnVoidIsNonCaptureHonest() {
        // `forEach` rend void : l'accès membre sur void n'a aucun candidat —
        // INCONNU (liste vide honnête), jamais de genre parasite.
        val context = analyzeA("class Main { void m() { java.util.List.of(1).forEach(x -> x).fil¦\n")
        assertEquals(KindContext.UNKNOWN, context.kind, "accès membre sur void → non capture honnête (fiche 035)")
    }

    // ------------------------------------------------------------------ //
    // Bout en bout — la capacité phare au niveau du moteur
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun engineCompleteTypeOnClassNonClosed() {
        // Fiche 008 EXACTE : items non null, « String » présent.
        val engine = JavaEngine(roots = emptyList(), jars = emptyList())
        val source = "public class MainActivity {\n    private Str"
        val response = engine.completer("/Main.java", source, source.length)
        assertNotNull(response, "la réponse n'est jamais nulle (fiche 035)")
        assertEquals(KindContext.TYPE, response.kind, "le genre diagnostiqué est TYPE")
        assertTrue(
            response.items.any { it.label == "String" },
            "« String » est présent (pire cas de recovery, fiche 008) — items=${response.items.take(5).map { it.label }}",
        )
    }
}
