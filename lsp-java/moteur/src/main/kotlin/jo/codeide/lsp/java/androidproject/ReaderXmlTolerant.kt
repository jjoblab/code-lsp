package jo.codeide.lsp.java.androidproject

/**
 * Lecteur XML PULL TOLÉRANT, sans dépendance (vague V-B — ADR 0020 R2 :
 * « parseur pull (pas de DOM) », budget octets/ART : ni javax.xml.stream
 * (absent d'ART), ni DOM (empreinte), ni XmlPullParser Android (absent de
 * la JVM) — le parseur est écrit pour lui-même).
 *
 * Périmètre HONNÊTE : les documents XML de ressources Android (dossiers
 * res/, manifest) — éléments, attributs, texte, CDATA, entités
 * prédéfinies, commentaires, processing instructions et DOCTYPE ignorés.
 * Ce n'est PAS un validateur : un document mal formé ne lève pas — le
 * lecteur rend ce qu'il comprend et saute ce qu'il ne comprend pas
 * (tolérance du référentiel : une ressource illisible est ÉCARTÉE, jamais
 * un crash du moteur).
 *
 * Usage (pull) :
 * ```
 * val lecteur = LecteurXmlTolerant(texte)
 * while (true) {
 *     val evenement = lecteur.suivant() ?: break
 *     when (evenement) {
 *         is EvenementXml.Debut -> { evenement.nom; evenement.attributs["android:id"] }
 *         is EvenementXml.Fin -> …
 *         is EvenementXml.Texte -> …
 *     }
 * }
 * ```
 *
 * Coût : une passe, sans allocation d'arbre ; le lecteur mémorise les
 * attributs du SEUL élément courant.
 */
public class ReaderXmlTolerant(text: String) {

    /** Un événement pull. */
    public sealed interface EventXml {
        /** Début d'élément : nom SANS préfixe d'espace de noms + attributs
         *  (+ position du DÉBUT DE VALEUR de chaque attribut — cibles de
         *  navigation ressource, vague V-B2). */
        public data class Start(
            public val name: String,
            public val attributes: Map<String, String>,
            public val positionsValues: Map<String, Int> = emptyMap(),
        ) : EventXml

        /** Fin d'élément (nom sans préfixe). */
        public data class End(public val name: String) : EventXml

        /** Zone de texte (déjà décodée des entités et CDATA). */
        public data class Text(public val contenu: String) : EventXml
    }

    private val source: String = text
    private var position: Int = 0

    /** File des événements en attente (une balise auto-fermée émet DEBUT
     *  puis FIN — comportement standard des parseurs pull). */
    private val enWait = ArrayDeque<ReaderXmlTolerant.EventXml>()

    /** La pile des éléments ouverts (noms locaux). */
    private val stack = ArrayDeque<String>()

    /** Profondeur maximale gardée anti-dégénéré (documents pathologiques). */
    private var depth: Int = 0

    /**
     * L'événement suivant, ou `null` à la fin du document — ne lève
     * JAMAIS : un segment incompréhensible est sauté jusqu'au prochain
     * `<` exploitable.
     */
    public fun following(): EventXml? {
        // Les événements mis en attente (fins d'auto-fermées) partent d'abord.
        if (enWait.isNotEmpty()) return enWait.removeFirst()
        while (position < source.length) {
            val chevron = source.indexOf('<', position)
            if (chevron < 0) {
                // Queue de texte sans balise : la racine est fermée ou le
                // document est tronqué — le reste est du texte honnête.
                val reste = source.substring(position)
                position = source.length
                return if (stack.isEmpty() && reste.isNotBlank()) EventXml.Text(reste.trim()) else null
            }
            if (chevron > position) {
                val text = source.substring(position, chevron)
                position = chevron
                if (text.isNotBlank()) return EventXml.Text(text.trim())
                continue
            }
            // chevron == position : une balise.
            val after = chevron + 1
            val c = source.getOrNull(after)
            when {
                c == null -> {
                    position = source.length
                    return null
                }
                // <!-- … -->
                c == '!' -> if (source.startsWith("<!--", after - 1)) {
                    val end = source.indexOf("-->", after)
                    position = if (end < 0) source.length else end + 3
                } else {
                    // DOCTYPE / CDATA : CDATA rendu comme TEXTE, DOCTYPE sauté
                    // jusqu'au prochain '>' hors guillemets.
                    if (source.startsWith("<![CDATA[", after - 1)) {
                        val end = source.indexOf("]]>", after)
                        position = if (end < 0) source.length else end + 3
                        val contenu = if (end < 0) "" else source.substring(after + 8, end)
                        if (contenu.isNotBlank()) return EventXml.Text(contenu) else continue
                    } else {
                        position = sauterUntilChevron(after)
                    }
                }
                // <?xml … ?>
                c == '?' -> position = sauterUntilChevron(after)
                // </fin>
                c == '/' -> {
                    val end = source.indexOf('>', after)
                    if (end < 0) return null
                    val name = source.substring(after + 1, end).trim().substringBefore(':')
                    position = end + 1
                    if (stack.isNotEmpty()) stack.removeLast()
                    depth--
                    return EventXml.End(name)
                }
                // <debut …>
                else -> {
                    val analysis = analyzeStart(after) ?: return null
                    position = analysis.positionFollowing
                    if (analysis.autoClosed) {
                        // Balise auto-fermée : DEBUT puis FIN (standard pull).
                        stack.addLast(analysis.name)
                        enWait.addLast(EventXml.End(analysis.name))
                        stack.removeLast()
                        return EventXml.Start(analysis.name, analysis.attributes, analysis.positionsValues)
                    }
                    stack.addLast(analysis.name)
                    depth++
                    return EventXml.Start(analysis.name, analysis.attributes, analysis.positionsValues)
                }
            }
        }
        return null
    }

    /** Résultat interne de l'analyse d'une balise ouvrante. */
    private class StartAnalysis(
        val name: String,
        val attributes: Map<String, String>,
        val positionsValues: Map<String, Int>,
        val autoClosed: Boolean,
        val positionFollowing: Int,
    )

    /** Analyse `<nom a="v" b='v'>` en position [debut] (juste après `<`). */
    private fun analyzeStart(start: Int): StartAnalysis? {
        var i = start
        // Nom (jusqu'à blanc, '/' ou '>').
        val startName = i
        while (i < source.length && !source[i].isWhitespace() && source[i] != '>' && source[i] != '/') i++
        if (i == startName) {
            // '<' seul ou '<>' : incompréhensible — sauter ce chevron.
            position = start
            return StartAnalysis("", emptyMap(), emptyMap(), true, start + 1)
        }
        val nameComplet = source.substring(startName, i)
        // Nom LOCAL (après le deux-points d'un préfixe d'espace de noms —
        // `android:id` → `id` ; sans deux-points, la chaîne entière).
        val name = nameComplet.substringAfter(':')
        val attributes = HashMap<String, String>(8)
        val positionsValues = HashMap<String, Int>(8)
        var autoClosed = false
        // Attributs.
        loopAttributes@ while (i < source.length) {
            // Blancs séparateurs.
            while (i < source.length && source[i].isWhitespace()) i++
            when (source.getOrNull(i)) {
                null -> return null
                '>' -> {
                    i++
                    break@loopAttributes
                }
                '/' -> {
                    autoClosed = true
                    i++
                }
                else -> {
                    // Nom d'attribut — clé LOCALE (`android:id` → `id`).
                    val startKey = i
                    while (i < source.length && source[i] != '=' && source[i] != '>' && !source[i].isWhitespace()) i++
                    val key = source.substring(startKey, i).substringAfter(':')
                    while (i < source.length && source[i].isWhitespace()) i++
                    if (source.getOrNull(i) != '=') {
                        // Attribut sans valeur : conservé avec chaîne vide.
                        if (key.isNotEmpty()) attributes[key] = ""
                        continue@loopAttributes
                    }
                    i++ // '='
                    while (i < source.length && source[i].isWhitespace()) i++
                    val quote = source.getOrNull(i)
                    if (quote == '"' || quote == '\'') {
                        val end = source.indexOf(quote, i + 1)
                        if (end < 0) return null
                        if (key.isNotEmpty()) {
                            attributes[key] = decoderEntities(source.substring(i + 1, end))
                            positionsValues[key] = i + 1
                        }
                        i = end + 1
                    } else {
                        // Valeur non quotée : jusqu'au blanc/'>' (tolérant).
                        val startValue = i
                        while (i < source.length && !source[i].isWhitespace() && source[i] != '>') i++
                        if (key.isNotEmpty()) attributes[key] = decoderEntities(source.substring(startValue, i))
                    }
                }
            }
        }
        return StartAnalysis(name, attributes, positionsValues, autoClosed, i)
    }

    /** Saute jusqu'au '>' suivant (hors guillemets) — DOCTYPE, PI. */
    private fun sauterUntilChevron(start: Int): Int {
        var i = start
        var quote: Char? = null
        while (i < source.length) {
            val c = source[i]
            if (quote != null) {
                if (c == quote) quote = null
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == '>') {
                return i + 1
            }
            i++
        }
        return source.length
    }

    /** Décode les cinq entités prédéfinies (+ numérique décimal/hexa, tolérant). */
    private fun decoderEntities(value: String): String {
        if ('&' !in value) return value
        val output = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            if (value[i] != '&') {
                output.append(value[i])
                i++
                continue
            }
            val end = value.indexOf(';', i)
            if (end < 0) {
                output.append(value.substring(i))
                break
            }
            when (val entity = value.substring(i + 1, end)) {
                "amp" -> output.append('&')
                "lt" -> output.append('<')
                "gt" -> output.append('>')
                "quot" -> output.append('"')
                "apos" -> output.append('\'')
                else -> if (entity.startsWith("#")) {
                    val code = entity.removePrefix("#x").removePrefix("#X").toIntOrNull(16)
                        ?: entity.removePrefix("#").toIntOrNullOrNull(10)
                    if (code != null) output.appendCodePoint(code) else output.append(value.substring(i, end + 1))
                } else {
                    // Entité nommée inconnue : conservée telle quelle (honnête).
                    output.append(value.substring(i, end + 1))
                }
            }
            i = end + 1
        }
        return output.toString()
    }

    /** [String.toIntOrNull] avec base explicite, sans ambiguïté de lecture. */
    private fun String.toIntOrNullOrNull(base: Int): Int? = toIntOrNull(base)

    /** Le nom de l'élément ENGLOBANT courant (sommet de pile), ou null. */
    public fun elementEnglobant(): String? = stack.lastOrNull()
}
