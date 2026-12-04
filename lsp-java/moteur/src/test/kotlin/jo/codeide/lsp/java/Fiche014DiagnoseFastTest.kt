package jo.codeide.lsp.java

import jo.codeide.lsp.java.diagnostics.Diagnostic
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Fiche 014 — EcjFastDiagnoseTest : diagnostics incrémentaux par corps de
 * méthode (P6). Oracle d'équivalence stricte : chaque tour de frappe est
 * joué sur le moteur sous test ET sur un moteur témoin NEUF (mémo vide) —
 * les listes doivent être STRICTEMENT identiques (taille, offsets, sévérité,
 * message, code) : le fast-path ne peut que gagner du temps, jamais perdre
 * ni inventer un diagnostic.
 */
class Fiche014DiagnoseFastTest {

    /** Fixture riche du cahier : classe Main du paquet app, marqueur « ⌂ ». */
    private val base = """
        package app;

        import java.util.List;

        public class Main {
            private int champPrive = 1;

            void corpsVide() { }

            void court() { int x = 1; }

            int nonVoid() { return 42; }

            void edite() {⌂}

            void utiliseListEtChamp() { List<Object> l = null; champPrive = l.size(); }

            void avecErreur() { methodeInexistante(); }

            void jamaisAppelee() { int localeMorte = 42; }

            void signatureCasse(TypeInconnu mauvaisNom) { int essai = mauvaisNom2; }
        }
    """.trimIndent()

    /** Témoin neuf par tour : moteur vierge, diagnose complet. */
    private fun witness(source: String): List<Diagnostic> = JavaEngine().diagnose("/app/Main.java", source)

    /**
     * La part STABLE du témoin pour l'équivalence stricte (retours appareil
     * du 30/10/2026 : familles analytiques élargies).
     *
     * Les signaux ANALYTIQUES de niveau UNITÉ (import inutilisé, champ/méthode/
     * type privé inutilisé — familles ecj UNUSED_IMPORT et UnusedPrivate*)
     * suivent une politique de STICKY-PORTAGE pendant la frappe : ils sont
     * portés du dernier diagnose COMPLET ([DiagnoseRapide.portablesHorsCorps])
     * parce que leur analyse d'usages traverse tout le fichier — le masquage
     * des corps non hôtes la fausserait (fiche 014, piège « import utilisé
     * seulement par un corps masqué »). Deux conséquences honnêtes, assumées
     * et documentées (elles n'existaient pas quand la table analytique ne
     * portait que l'import inutilisé, jamais atteint par cette fixture) :
     *
     *  - un fichier syntaxiquement cassé (le marqueur ⌂ de la fixture l'est)
     *    ne produit PAS ces signaux (ecj les saute sur unité non parsable) —
     *    ils apparaissent au prochain diagnose COMPLET, pas à la frappe ;
     *  - l'inverse est stable par conception : un signal déjà publié RESTE
     *    affiché pendant une cassure transitoire (meilleur UX qu'un cligno-
     *    tement, même choix qu'Android Studio).
     *
     * L'équivalence stricte de la fiche 014 porte donc sur TOUT LE RESTE :
     * erreurs, avertissements de corps (locale inutilisée, null pointer…) —
     * recalculés frais sur le corps hôte et portés exactement pour les corps
     * masqués. Cette projection retire des DEUX côtés les signaux unitaires
     * analytiques ; leur contrat propre (persistance pendant la frappe) est
     * verrouillé par [Repro20261030AppareilTest].
     */
    private fun List<Diagnostic>.partStable(): List<Diagnostic> =
        filterNot { diagnostic ->
            when (jo.codeide.lsp.java.codeactions.FamilleProbleme.fromCode(diagnostic.code)) {
                jo.codeide.lsp.java.codeactions.FamilleProbleme.UNUSED_IMPORT -> true
                jo.codeide.lsp.java.codeactions.FamilleProbleme.UNUSED_DECLARATION ->
                    // La LOCALE inutilisée est de niveau CORPS (équivalence
                    // exacte) ; les membres privés (champ/méthode/type) sont
                    // de niveau unité (portage sticky).
                    diagnostic.code in FAMILLE_MEMBERS_PRIVES
                else -> false
            }
        }

    /** Les IDs ecj des membres privés inutilisés (champ/méthode/type). */
    private val FAMILLE_MEMBERS_PRIVES =
        setOf("570425421", "603979894", "553648135") // UnusedPrivateField/Method/Type

    @Test
    fun frappesInUnBodyEquivalenceAndFastPath() {
        val engine = JavaEngine()
        val marker = base.indexOf('⌂')
        fun frappe(contenu: String): String =
            base.substring(0, marker) + contenu + base.substring(marker + 1)

        val tours = listOf("", " int localeMorte2 = 2;", " int x = ; ", " int x = 3; System.out.println(x);")
        var attenduFull = 0
        var attenduFast = 0
        for (tour in tours) {
            val source = frappe(tour)
            val reference = witness(source).partStable()
            val results = engine.diagnose("/app/Main.java", source).partStable()
            assertEquals(reference.size, results.size, "taille identique au témoin (tour « $tour »)")
            assertEquals(
                reference.map { listOf(it.range.startOffset, it.range.endOffset, it.severity, it.message, it.code) },
                results.map { listOf(it.range.startOffset, it.range.endOffset, it.severity, it.message, it.code) },
                "équivalence stricte (offsets/sévérité/message/code) au tour « $tour »",
            )
            if (tour.isEmpty()) attenduFull++ else attenduFast++
            assertEquals(attenduFull, engine.fullDiagnoseCount, "fullDiagnoseCount au tour « $tour »")
            assertEquals(attenduFast, engine.fastDiagnoseHits, "fastDiagnoseHits au tour « $tour »")
        }
        assertEquals(1, engine.fullDiagnoseCount, "aucun diagnose complet supplémentaire sur toute la session")
    }

    @Test
    fun editThenJumpInUnOtherBodyEquivalence() {
        val engine = JavaEngine()
        val marker = base.indexOf('⌂')
        fun frappe(contenu: String): String =
            base.substring(0, marker) + contenu + base.substring(marker + 1)

        // Diagnose initial.
        engine.diagnose("/app/Main.java", base)
        // Frappe dans edite().
        val s1 = frappe(" int a = 1;")
        val r1 = engine.diagnose("/app/Main.java", s1)
        assertEquals(r1.partStable(), witness(s1).partStable(), "équivalence tour 1")
        assertEquals(1, engine.fastDiagnoseHits)
        // Saut dans jamaisAppelee() : localeMorte 42→43 (corps masqué au tour précédent).
        val s2 = s1.replace("int localeMorte = 42;", "int localeMorte = 43;")
        val r2 = engine.diagnose("/app/Main.java", s2)
        assertEquals(r2.partStable(), witness(s2).partStable(), "équivalence tour 2 (corps d'arrivée recalculé frais)")
        assertEquals(2, engine.fastDiagnoseHits)
        // Retour dans signatureCasse() : renommage du corps (mauvaisNom2→mauvaisNom3).
        val s3 = s2.replace("int essai = mauvaisNom2;", "int essai = mauvaisNom3;")
        val r3 = engine.diagnose("/app/Main.java", s3)
        assertEquals(r3.partStable(), witness(s3).partStable(), "équivalence tour 3 (problèmes du corps quitté PORTÉS)")
        assertEquals(3, engine.fastDiagnoseHits, "fastDiagnoseHits = 3 après le retour")
    }

    @Test
    fun sameSourceMemoWithoutReparse() {
        val engine = JavaEngine()
        val marker = base.indexOf('⌂')
        val source = base.substring(0, marker) + " int x = 1;" + base.substring(marker + 1)
        val first = engine.diagnose("/app/Main.java", source)
        val second = engine.diagnose("/app/Main.java", source)
        assertEquals(first.size, second.size, "mêmes tailles")
        assertEquals(
            first.map { it.message to it.range.startOffset },
            second.map { it.message to it.range.startOffset },
            "mêmes messages et offsets de début",
        )
        assertEquals(1, engine.fastDiagnoseHits, "mémo : un fast hit")
        assertEquals(1, engine.fullDiagnoseCount, "rien de re-parsé")
    }

    @Test
    fun editsStructuralFallbackOnDiagnoseComplet() {
        val engine = JavaEngine()
        val marker = base.indexOf('⌂')
        fun frappe(contenu: String): String =
            base.substring(0, marker) + contenu + base.substring(marker + 1)

        engine.diagnose("/app/Main.java", base)
        val edits = listOf(
            // (1) suppression de l'accolade fermante du corps édité.
            frappe(" int a = 1;").replaceFirst("void edite() { int a = 1;}", "void edite() { int a = 1;"),
            // (2) renommage d'un paramètre de SIGNATURE.
            base.replace("TypeInconnu mauvaisNom)", "TypeInconnu meilleurNom)"),
            // (3) édition d'un initialiseur de champ (hors corps).
            base.replace("private int champPrive = 1;", "private int champPrive = 2;"),
            // (4) remplacement à cheval sur deux corps (fusion edite/utiliseListEtChamp).
            frappe(" int b = 2;").replace(
                "void edite() { int b = 2; }\n\n            void utiliseListEtChamp() { List<Object> l = null; champPrive = l.size(); }",
                "void edite() { int b = 2; void utiliseListEtChamp() { List<Object> l = null; champPrive = l.size(); }",
            ),
        )
        var attenduFull = 1
        for (edit in edits) {
            val results = engine.diagnose("/app/Main.java", edit)
            assertEquals(witness(edit), results, "équivalence stricte sur édition structurelle")
            attenduFull++
            assertEquals(attenduFull, engine.fullDiagnoseCount, "repli complet obligatoire : $attenduFull")
        }
        assertEquals(0, engine.fastDiagnoseHits, "AUCUN fast-path sur les éditions structurelles")
    }

    @Test
    fun bodyMasquesPasOfUnusedFallacious() {
        // Précondition : la base ne signale pas List/champPrive comme « never used »
        // (la LOCALE x de court() est un VRAI signal désormais — table analytique
        // élargie le 30/10/2026 — hors périmètre de cette précondition).
        val baseDiagnostics = witness(base)
        assertTrue(
            baseDiagnostics.none {
                (it.message.contains("never used") || it.message.contains("is not used")) &&
                    (it.message.contains("List") || it.message.contains("champPrive"))
            },
            "précondition : la base ne signale pas List/champ comme jamais utilisés",
        )
        val engine = JavaEngine()
        engine.diagnose("/app/Main.java", base)
        val marker = base.indexOf('⌂')
        val frappee = base.substring(0, marker) + " int y = 2;" + base.substring(marker + 1)
        val results = engine.diagnose("/app/Main.java", frappee)
        assertTrue(
            results.none {
                (it.message.contains("never used") || it.message.contains("is not used")) &&
                    (it.message.contains("List") || it.message.contains("champPrive"))
            },
            "AUCUN diagnostic « unused » fallacieux sur List/champPrive",
        )
        assertEquals(witness(frappee).partStable(), results.partStable(), "équivalence stricte avec la référence")
    }

    @Test
    fun killSwitchDeclareInTheClass() {
        // Contrat de présence du flag (test réflexif, fiche 014) : le champ
        // existe, statique final de type boolean, lisible et non nul.
        val field = JavaEngine::class.java.getDeclaredField("FAST_DIAGNOSE_DISABLED")
        assertEquals(java.lang.Boolean.TYPE, field.type, "le type du champ est boolean")
        kotlin.test.assertNotNull(field.get(null), "valeur lisible non nulle")
    }

    @Test
    fun noneProblemeFreshInUnBodyMasque() {
        val engine = JavaEngine()
        engine.diagnose("/app/Main.java", base)
        val marker = base.indexOf('⌂')
        val frappee = base.substring(0, marker) + " methodeInexistante2();" + base.substring(marker + 1)
        val results = engine.diagnose("/app/Main.java", frappee)
        assertEquals(1, engine.fastDiagnoseHits, "fastDiagnoseHits = 1")
        assertTrue(
            results.any { it.message.contains("methodeInexistante2") },
            "l'erreur fraîche « methodeInexistante2 » EST publiée (corps édité parsé frais)",
        )
        // Équivalence stricte : l'erreur de « methodeInexistante » (corps masqué)
        // est PORTÉE avec les mêmes offsets — aucun problème frais inventé.
        val reference = witness(frappee).partStable()
        assertEquals(
            reference.map { listOf(it.range.startOffset, it.range.endOffset, it.severity, it.message, it.code) },
            results.partStable().map { listOf(it.range.startOffset, it.range.endOffset, it.severity, it.message, it.code) },
            "équivalence stricte (portage à offsets identiques)",
        )
    }

    @Test
    fun bodyHostLongIdentifieStructurallyPasPerIdentity() {
        // Régression v1.1.1 (retour appareil du 30/10 : « l'éditeur n'affiche rien
        // quand je tape, aucun signe des fonctionnalités du serveur ») : quand le
        // corps hôte est ASSEZ LONG pour être masquable (>= SYNTHETIQUE.length),
        // sourceMasquee comparait l'hôte par IDENTITÉ (===) — or l'hôte rendu par
        // preuveDeConfinement est une instance de SON scan interne, et
        // diagnostiquerRapide re-scanne la source : DEUX scans distincts produisent
        // des instances DISTINCTES. L'hôte n'était jamais reconnu : il était masqué
        // par le synthétique « throw new RuntimeException(); » comme les autres
        // corps — la frappe de l'utilisateur était EFFACÉE du texte diagnostiqué,
        // et l'erreur fraîche du corps édité n'apparaissait JAMAIS (0 diagnostic).
        // Les corps de la fixture historique sont tous plus courts que le
        // synthétique (laissés verbatim) : c'est pourquoi ce défaut a traversé la
        // CI de la v1.1.0. Ici, le corps hôte dépasse volontairement la longueur
        // du synthétique — la voie masquable est exercée.
        val sourceValid = """
            package app;

            public class LongCorps {
                void edite() { System.out.println("une ligne assez longue pour etre masquee"); }
            }
        """.trimIndent()
        val sourceBroken = sourceValid.replace("System.out.println", "Systeme.out.printl")
        val engine = JavaEngine()
        engine.diagnose("/app/LongCorps.java", sourceValid) // état initial (diagnose complet)
        val results = engine.diagnose("/app/LongCorps.java", sourceBroken) // frappe confinée, corps masquable
        assertEquals(1, engine.fastDiagnoseHits, "le fast-path est bien emprunté (corps confiné)")
        // Témoin AU MÊME CHEMIN que le moteur sous test (le helper [temoin] diagnostique
        // à « /app/Main.java » : le nom de fichier du témoin doit correspondre à la
        // classe de CETTE fixture — sinon un « must be defined in its own file » parasite
        // la référence).
        val reference = JavaEngine().diagnose("/app/LongCorps.java", sourceBroken)
        assertEquals(reference.size, results.size, "l'erreur fraîche « Systeme » doit PARAÎTRE (taille du témoin)")
        assertEquals(
            reference.map { listOf(it.range.startOffset, it.range.endOffset, it.severity, it.message, it.code) },
            results.map { listOf(it.range.startOffset, it.range.endOffset, it.severity, it.message, it.code) },
            "équivalence stricte au témoin neuf (l'hôte diagnostiqué INTACT)",
        )
    }
}
