// Format d'échange du banc de parité croisé (étage T, ADR 0016) —
// sérialisation minimale MAISON du corpus et des résultats entre
// l'orchestrateur (JVM du moteur neuf) et le pilote oracle (sous-processus
// du vendored).
//
// POURQUOI un format maison : le pilote oracle doit rester SANS dépendance
// (aucune bibliothèque — le sous-processus ne porte que le jar vendored,
// kotlin-stdlib et lsp4j/gson du vendored) ; et le dépôt ne dépend pas de
// gson. La grammaire est donc volontairement RESTREINTE au deux formes
// réellement échangées, documentées ci-dessous, et couvertes par des tests
// aller-retour (`FormatEchangeTest`).
//
// Grammaire (JSON restreint, UTF-8, sorties ASCII-pures par échappement) :
//  corpus   := { "positions": [ pos* ] , "succession": [ pos* ] }
//  resultats:= { "resultats": [ res* ] }
//  pos      := { "nom": CHAINE , "source": CHAINE }
//  res      := { "nom": CHAINE , "libelles": [ CHAINE* ] }
// Les clés superflues sont REJETÉES (dérive de format = échec bruyant).
package jo.codeide.lsp.java.bench

/** Une position brute sérialisée vers le pilote (source AVEC marqueur « ¦ »). */
public data class PositionBrute(
    /** Le nom court de la position (identifiant stable du corpus versionné). */
    public val name: String,
    /** La source Java complète, caret marqué par « ¦ » (convention du cahier). */
    public val source: String,
)

/** Le corpus brut sérialisé vers le pilote oracle. */
public data class CorpusRaw(
    /** Les positions étiquetées du corpus (rejouées par les deux moteurs). */
    public val positions: List<PositionBrute>,
    /** La succession de frappe du contrat « zéro saut » (même marqueur). */
    public val succession: List<PositionBrute>,
)

/** Le résultat d'un moteur sur une position — libellés ORDONNÉS (l'ordre est l'information de parité). */
public data class ResultPosition(
    /** Le nom de la position rejouée (correspondance avec [PositionBrute.nom]). */
    public val name: String,
    /** Les libellés dans l'ordre exact rendu par le moteur (null moteur = liste vide). */
    public val labels: List<String>,
)

/**
 * Lecteur/rédacteur du format d'échange du banc de parité.
 *
 * Chaque fonction est REFUSIVE : toute entrée qui ne respecte pas la
 * grammaire documentée lève [IllegalArgumentException] avec la position
 * approximative de l'erreur — un fichier corrompu ne passe jamais inaperçu.
 */
public object FormatExchange {

    /** Sérialise le corpus (forme compacte à une entrée par ligne, diffable). */
    public fun writeCorpus(corpus: CorpusRaw): String {
        val sb = StringBuilder()
        sb.append("{\n  \"positions\": [\n")
        writePositions(sb, corpus.positions, "    ")
        sb.append("  ],\n  \"succession\": [\n")
        writePositions(sb, corpus.succession, "    ")
        sb.append("  ]\n}\n")
        return sb.toString()
    }

    /** Sérialise les résultats (forme compacte, une entrée par ligne). */
    public fun writeResults(results: List<ResultPosition>): String {
        val sb = StringBuilder()
        sb.append("{\n  \"resultats\": [\n")
        results.forEachIndexed { i, r ->
            sb.append("    { \"nom\": ")
            writeChain(sb, r.name)
            sb.append(", \"libelles\": [")
            r.labels.forEachIndexed { j, label ->
                if (j > 0) sb.append(", ")
                writeChain(sb, label)
            }
            sb.append("] }")
            if (i < results.size - 1) sb.append(",")
            sb.append('\n')
        }
        sb.append("  ]\n}\n")
        return sb.toString()
    }

    /** Lit un corpus sérialisé — @throws IllegalArgumentException grammaire invalide. */
    public fun lireCorpus(text: String): CorpusRaw {
        val l = Reader(text)
        l.attendre('{')
        var positions: List<PositionBrute>? = null
        var succession: List<PositionBrute>? = null
        while (l.current() != '}') {
            when (val key = l.lireKey()) {
                "positions" -> positions = l.lireListPositions()
                "succession" -> succession = l.lireListPositions()
                else -> l.error("clé inconnue « $key » (positions/succession attendues)")
            }
            l.attendreSeparateur('}')
        }
        l.attendre('}')
        l.end()
        return CorpusRaw(
            positions ?: l.error("clé « positions » absente"),
            succession ?: l.error("clé « succession » absente"),
        )
    }

    /** Lit des résultats sérialisés — @throws IllegalArgumentException grammaire invalide. */
    public fun lireResults(text: String): List<ResultPosition> {
        val l = Reader(text)
        l.attendre('{')
        var results: List<ResultPosition>? = null
        while (l.current() != '}') {
            when (val key = l.lireKey()) {
                "resultats" -> results = lireListResults(l)
                else -> l.error("clé inconnue « $key » (resultats attendu)")
            }
            l.attendreSeparateur('}')
        }
        l.attendre('}')
        l.end()
        return results ?: l.error("clé « resultats » absente")
    }

    /** Écrit une liste de positions sous forme d'objets une-ligne. */
    private fun writePositions(sb: StringBuilder, positions: List<PositionBrute>, marge: String) {
        positions.forEachIndexed { i, p ->
            sb.append(marge).append("{ \"nom\": ")
            writeChain(sb, p.name)
            sb.append(", \"source\": ")
            writeChain(sb, p.source)
            sb.append(" }")
            if (i < positions.size - 1) sb.append(',')
            sb.append('\n')
        }
    }

    /** Échappe une chaîne JSON (sortie ASCII pure : tout non-ASCII en \\uXXXX). */
    private fun writeChain(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> {
                    if (c.code < 0x20 || c.code > 0x7E) {
                        sb.append("\\u").append("%04x".format(c.code))
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        sb.append('"')
    }

    /** Lit une liste de positions (« [ {...}, ... ] »). */
    private fun Reader.lireListPositions(): List<PositionBrute> {
        attendre('[')
        val positions = mutableListOf<PositionBrute>()
        while (current() != ']') {
            attendre('{')
            var name: String? = null
            var source: String? = null
            while (current() != '}') {
                when (val key = lireKey()) {
                    "nom" -> name = lireChain()
                    "source" -> source = lireChain()
                    else -> error("clé inconnue « $key » dans une position (nom/source)")
                }
                attendreSeparateur('}')
            }
            attendre('}')
            positions.add(
                PositionBrute(
                    name ?: error("clé « nom » absente dans une position"),
                    source ?: error("clé « source » absente dans une position"),
                ),
            )
            attendreSeparateur(']')
        }
        attendre(']')
        return positions
    }

    /** Lit une liste de résultats (« [ {...}, ... ] »). */
    private fun lireListResults(l: Reader): List<ResultPosition> {
        l.attendre('[')
        val results = mutableListOf<ResultPosition>()
        while (l.current() != ']') {
            l.attendre('{')
            var name: String? = null
            var labels: List<String>? = null
            while (l.current() != '}') {
                when (val key = l.lireKey()) {
                    "nom" -> name = l.lireChain()
                    "libelles" -> labels = l.lireListChains()
                    else -> l.error("clé inconnue « $key » dans un résultat (nom/libelles)")
                }
                l.attendreSeparateur('}')
            }
            l.attendre('}')
            results.add(
                ResultPosition(
                    name ?: l.error("clé « nom » absente dans un résultat"),
                    labels ?: l.error("clé « libelles » absente dans un résultat"),
                ),
            )
            l.attendreSeparateur(']')
        }
        l.attendre(']')
        return results
    }

    /** Lit une liste de chaînes (« [ "a", "b" ] »). */
    private fun Reader.lireListChains(): List<String> {
        attendre('[')
        val chains = mutableListOf<String>()
        while (current() != ']') {
            chains.add(lireChain())
            attendreSeparateur(']')
        }
        attendre(']')
        return chains
    }

    /**
     * Analyseur récursif descendant minimal (private) — un curseur, aucun
     * état global, messages d'erreur avec position.
     */
    private class Reader(private val text: String) {
        private var i = 0

        fun current(): Char {
            sauterBlancs()
            if (i >= text.length) error("fin de texte inattendue")
            return text[i]
        }

        fun attendre(c: Char) {
            sauterBlancs()
            if (i >= text.length || text[i] != c) {
                error("« $c » attendu")
            }
            i++
        }

        fun attendreSeparateur(closing: Char) {
            sauterBlancs()
            if (i >= text.length) error("fin de texte inattendue (séparateur)")
            when (text[i]) {
                ',' -> i++
                closing -> {}
                else -> error("« , » ou « $closing » attendu")
            }
        }

        fun end() {
            sauterBlancs()
            if (i != text.length) error("trailing content après la racine")
        }

        fun lireKey(): String {
            sauterBlancs()
            if (i >= text.length || text[i] != '"') error("clé (chaîne) attendue")
            val key = lireChain()
            sauterBlancs()
            if (i >= text.length || text[i] != ':') error("« : » attendu après la clé")
            i++
            return key
        }

        fun lireChain(): String {
            sauterBlancs()
            if (i >= text.length || text[i] != '"') error("chaîne attendue")
            i++
            val sb = StringBuilder()
            while (true) {
                if (i >= text.length) error("chaîne non fermée")
                when (val c = text[i]) {
                    '"' -> {
                        i++
                        return sb.toString()
                    }
                    '\\' -> {
                        i++
                        if (i >= text.length) error("échappement non fermé")
                        when (val e = text[i]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                if (i + 4 >= text.length) error("échappement \\u tronqué")
                                val hex = text.substring(i + 1, i + 5)
                                val code = hex.toIntOrNull(16) ?: error("\\uXXXX invalide : « $hex »")
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> error("échappement inconnu « \\$e »")
                        }
                        i++
                    }
                    else -> {
                        sb.append(c)
                        i++
                    }
                }
            }
        }

        fun error(message: String): Nothing =
            throw IllegalArgumentException("FormatEchange — $message (position ~$i)")

        private fun sauterBlancs() {
            while (i < text.length && (text[i] == ' ' || text[i] == '\n' || text[i] == '\r' || text[i] == '\t')) i++
        }
    }
}
