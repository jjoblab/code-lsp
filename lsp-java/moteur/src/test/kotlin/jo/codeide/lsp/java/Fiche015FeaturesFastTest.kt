package jo.codeide.lsp.java

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fiche 015 — EcjFastFeaturesTest : extension du fast-path aux features par
 * frappe (hover et signature help) servis par la chaîne à 3 niveaux —
 * arbre focalisé retenu → arbre réel du parseCache → réduction
 * SourceFocuser. Oracle d'équivalence stricte contre un moteur témoin NEUF.
 */
class Fiche015FeaturesFastTest {

    /** Fixture Main (paquet app, marqueur « ⌂ ») — méthodes add/join/edite/autre/bourre. */
    private val base = """
        package app;

        public class Main {
            private int total = 10;

            int add(int a, int b) {
                return a + b;
            }

            String join(String first, String second) {
                return first + second;
            }

            void edite() {⌂}

            void autre() {
                String mot = "mot";
                String r = mot.toUpperCase();
            }

            void bourre() {
                int b1 = 1;
                int b2 = 2;
            }
        }
    """.trimIndent()

    private val frappe = " int somme = add(total, 2);"

    private fun sourceWith(contenu: String): String {
        val marker = base.indexOf('⌂')
        return base.substring(0, marker) + contenu + base.substring(marker + 1)
    }

    /** Le témoin neuf : moteur vierge, aucune réponse périmée possible. */
    private fun witness(): JavaEngine = JavaEngine()

    @Test
    fun hoverInBodyEditedServiPerTreeFocalise() {
        val engine = JavaEngine()
        val path = "/app/Main.java"
        // didChange + diagnose initial, puis didChange + diagnose de la frappe.
        engine.diagnose(path, sourceWith(""))
        val sourceFrappe = sourceWith(frappe)
        engine.invalidateParseCache(path)
        engine.diagnose(path, sourceFrappe)
        assertEquals(1, engine.fastDiagnoseHits, "la frappe confinée est un diagnose rapide")

        val witness = witness()
        for (point in listOf("somme", "add(", "total")) {
            val offset = offsetOf(sourceFrappe, point)
            val response = engine.hoverAt(path, sourceFrappe, offset)
            val attendu = witness.hoverAt(path, sourceFrappe, offset)
            assertEquals(attendu, response, "hover « $point » identique au témoin")
            assertNotNull(response, "hover non null pour « $point »")
        }
        assertTrue(engine.fastResolveHits >= 1, "fastResolveHits ≥ 1 : ${engine.fastResolveHits}")
        assertEquals(0, engine.cachedResolveHits, "le cache est vide après un diagnose RAPIDE")
    }

    @Test
    fun hoverOutsideBodyHostFallbackWithoutTreeFocalise() {
        val engine = JavaEngine()
        val path = "/app/Main.java"
        engine.diagnose(path, sourceWith(""))
        val sourceFrappe = sourceWith(frappe)
        engine.diagnose(path, sourceFrappe)

        val witness = witness()
        // Premier hover : « mot.toUpperCase » dans le corps MASQUE autre.
        val offsetWord = offsetOf(sourceFrappe, "mot.toUpperCase")
        assertEquals(witness.hoverAt(path, sourceFrappe, offsetWord), engine.hoverAt(path, sourceFrappe, offsetWord), "hover mot.toUpperCase identique au témoin")
        assertEquals(0, engine.fastResolveHits, "l'arbre focalisé ne sert JAMAIS un offset hors du corps hôte")
        assertEquals(0, engine.cachedResolveHits, "le repli par chemin réduit REMPLIT le cache sans compter un hit")
        // Second hover : « first + second » — paramètres de join(), autre corps masqué.
        val offsetFirst = offsetAfter(sourceFrappe, "return first", "first")
        assertEquals(witness.hoverAt(path, sourceFrappe, offsetFirst), engine.hoverAt(path, sourceFrappe, offsetFirst), "hover first identique au témoin")
        assertEquals(1, engine.cachedResolveHits, "servi par l'arbre réel du parseCache")
        assertEquals(0, engine.fastResolveHits)
    }

    @Test
    fun contenuDifferentTreeExpiredNeverServi() {
        val engine = JavaEngine()
        val path = "/app/Main.java"
        engine.diagnose(path, sourceWith(frappe))
        // Frappe suivante SANS diagnose (debounce non tiré) : changement de TYPE.
        val s2 = sourceWith("String somme = \"a\";")
        val offset = offsetOf(s2, "somme")
        val witness = witness()
        val response = engine.hoverAt(path, s2, offset)
        assertEquals(witness.hoverAt(path, s2, offset), response, "réponse = témoin")
        assertNotNull(response)
        assertTrue(response.contains("String"), "le NOUVEAU type est rendu : $response")
        assertTrue(!response.contains("int somme"), "jamais ce qu'aurait répondu l'arbre périmé : $response")
        assertEquals(0, engine.fastResolveHits, "la garde de contenu rejette avant tout comptage")
    }

    @Test
    fun signatureHelpInBodyEditedServiPerTreeFocalise() {
        val engine = JavaEngine()
        val path = "/app/Main.java"
        engine.diagnose(path, sourceWith(""))
        val sourceFrappe = sourceWith(frappe)
        engine.diagnose(path, sourceFrappe)
        // Caret juste après la virgule de « add(total, 2) ».
        val offset = sourceFrappe.indexOf("add(total, 2);") + "add(total,".length
        val witness = witness()
        val response = engine.signatureHelp(path, sourceFrappe, offset)
        val attendu = witness.signatureHelp(path, sourceFrappe, offset)
        assertNotNull(response)
        assertNotNull(attendu)
        assertEquals(attendu.parameterActive, response.parameterActive, "paramètre actif identique")
        assertEquals(attendu.signatures, response.signatures, "signatures identiques au témoin")
        assertEquals(1, response.parameterActive, "activeParameter = 1 (deuxième argument en saisie)")
        assertTrue(
            response.signatures[response.signatureActive].label.contains("add"),
            "le label de la signature active contient « add »",
        )
        assertTrue(engine.fastResolveHits >= 1)
    }

    @Test
    fun signatureHelpOutsideBodyHostFallback() {
        val engine = JavaEngine()
        val path = "/app/Main.java"
        engine.diagnose(path, sourceWith(""))
        val sourceFrappe = sourceWith(frappe)
        engine.diagnose(path, sourceFrappe)
        // « add(total, 7) » vit dans le corps masqué autre().
        val withSept = sourceFrappe.replace("String r = mot.toUpperCase();", "int r2 = add(total, 7);")
        val offset = withSept.indexOf("add(total, 7);") + "add(total,".length
        val witness = witness()
        val response = engine.signatureHelp(path, withSept, offset)
        assertEquals(witness.signatureHelp(path, withSept, offset), response, "équivalence stricte hors corps hôte")
        assertEquals(0, engine.fastResolveHits, "aucun service par l'arbre focalisé hors du corps hôte")
    }

    @Test
    fun afterDiagnoseCompletFeaturesPerTreeReal() {
        val engine = JavaEngine()
        val path = "/app/Main.java"
        // didChange + PREMIER diagnose (complet, jamais fast) de la source avec frappe.
        val sourceFrappe = sourceWith(frappe)
        engine.invalidateParseCache(path)
        engine.diagnose(path, sourceFrappe)
        assertEquals(0, engine.fastDiagnoseHits, "premier diagnose : complet")
        assertEquals(1, engine.fullDiagnoseCount)

        val witness = witness()
        // Hover sur « somme » (corps édité) ET « mot.toUpperCase » (corps masqué),
        // plus signature help sur « add(total, ».
        val points = listOf(
            offsetOf(sourceFrappe, "somme"),
            offsetOf(sourceFrappe, "mot.toUpperCase"),
        )
        for (offset in points) {
            assertEquals(witness.hoverAt(path, sourceFrappe, offset), engine.hoverAt(path, sourceFrappe, offset), "hover identique au témoin")
        }
        val offsetSignature = sourceFrappe.indexOf("add(total, 2);") + "add(total,".length
        assertEquals(
            witness.signatureHelp(path, sourceFrappe, offsetSignature),
            engine.signatureHelp(path, sourceFrappe, offsetSignature),
            "signature help identique au témoin",
        )
        assertEquals(0, engine.fastResolveHits)
        assertTrue(engine.cachedResolveHits >= 3, "hover×2 + signature help servis par l'arbre réel : ${engine.cachedResolveHits}")
    }

    @Test
    fun bigFileTreeFocaliseContreSourceReduced() {
        // Fixture bigSrc : ≥ 2 000 caractères (bourre étendu — 70 lignes).
        val linesBourre = (1..70).joinToString("\n") { "                int g$it = $it; // ligne de bourre numero $it" }
        val big = base.replace("int b2 = 2;", "int b2 = 2;\n" + linesBourre)
        assertTrue(big.length >= 2_000, "précondition : bigSrc ≥ 2 000 caractères (${big.length})")
        val marker = big.indexOf('⌂')
        val bigFrappe = big.substring(0, marker) + frappe + big.substring(marker + 1)

        val engine = JavaEngine()
        val path = "/app/Main.java"
        engine.diagnose(path, big)
        engine.diagnose(path, bigFrappe)
        assertEquals(1, engine.fastDiagnoseHits, "frappe confinée → diagnose rapide même sur gros fichier")

        val witness = witness()
        val offsetSum = offsetOf(bigFrappe, "somme")
        assertEquals(
            witness.hoverAt(path, bigFrappe, offsetSum),
            engine.hoverAt(path, bigFrappe, offsetSum),
            "hover « somme » : arbre focalisé ISOMORPHE contre source RÉDUITE — équivalence",
        )
        val offsetSignature = bigFrappe.indexOf("add(total, 2);") + "add(total,".length
        assertEquals(
            witness.signatureHelp(path, bigFrappe, offsetSignature),
            engine.signatureHelp(path, bigFrappe, offsetSignature),
            "signature help : isomorphe contre réduit — équivalence",
        )
        assertTrue(engine.fastResolveHits >= 2, "fastResolveHits ≥ 2 : ${engine.fastResolveHits}")
    }

    @Test
    fun sessionMultiToursResponsesToujoursEquivalentes() {
        val engine = JavaEngine()
        val path = "/app/Main.java"
        val witness = witness()

        // Tour 0 : diagnose initial.
        engine.diagnose(path, sourceWith(""))
        // Tour 1 : frappe « int somme = add(total, 2); ».
        val s1 = sourceWith(frappe)
        engine.invalidateParseCache(path)
        engine.diagnose(path, s1)
        // Tour 2 : « add(total, 5) ».
        val s2 = sourceWith(" int somme = add(total, 5);")
        engine.invalidateParseCache(path)
        engine.diagnose(path, s2)
        // Tour 3 : changement de TYPE + suppression de l'appel ; hover AVANT diagnose.
        val s3 = sourceWith("long somme = 9L;")
        val offsetSum = offsetOf(s3, "somme")
        val hoverBefore = engine.hoverAt(path, s3, offsetSum)
        assertEquals(witness.hoverAt(path, s3, offsetSum), hoverBefore, "hover avant diagnose = témoin")
        assertNotNull(hoverBefore)
        assertTrue(hoverBefore.contains("long"), "le tour 3 rend « long » : $hoverBefore")
        assertTrue(!hoverBefore.contains("int somme"), "l'arbre du tour 2 est évincé par la clé de contenu")
        engine.invalidateParseCache(path)
        engine.diagnose(path, s3)
        // Signature help au tour 3 : plus d'appel sous le caret — null des deux côtés.
        assertNull(engine.signatureHelp(path, s3, offsetSum), "plus d'appel sous le caret")
        assertNull(witness.signatureHelp(path, s3, offsetSum), "null des deux côtés")
        assertEquals(3, engine.fastDiagnoseHits, "fastDiagnoseHits 1→2→3 : ${engine.fastDiagnoseHits}")
    }

    /** Offset du point d'interrogation — recherche APRÈS la zone de frappe (usages, pas déclarations). */
    private fun offsetOf(source: String, chunk: String): Int {
        val zone = source.indexOf(frappe.substringBefore(';')).coerceAtLeast(0)
        val index = source.indexOf(chunk, zone)
        check(index >= 0) { "morceau introuvable après la frappe : $chunk" }
        return index + (chunk.length / 2)
    }

    /** Offset d'un morceau cherché après une amorce donnée (occurrences d'usage). */
    private fun offsetAfter(source: String, primer: String, chunk: String): Int {
        val zone = source.indexOf(primer).coerceAtLeast(0)
        val index = source.indexOf(chunk, zone)
        check(index >= 0) { "morceau introuvable après « $primer » : $chunk" }
        return index + (chunk.length / 2)
    }
}
