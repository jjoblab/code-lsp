package jo.codeide.lsp.java.hover

/**
 * Nettoyeur javadoc → markdown (étage N3 — cahier fiche 021) : convertit le
 * texte BRUT d'un commentaire javadoc (de l'ouverture « slash-étoile-étoile »
 * à la fermeture « étoile-slash ») en documentation markdown affichable par
 * le survol riche.
 *
 * Sémantique de conversion verrouillée par la fiche :
 *  - les marqueurs d'ouverture et de fermeture du commentaire disparaissent,
 *    ainsi que les astérisques de marge (` * ` en tête de ligne) ;
 *  - les balises INLINE deviennent du markdown : `{@code X}` et
 *    `{@link X}` → code span `` `X` `` (le `#` d'un lien devient un `.`),
 *    `{@linkplain X}` → `` `X` ``, `{@literal X}` → `X` verbatim ;
 *  - `<p>` (et `<p/>`) devient un saut de PARAGRAPHE markdown (ligne
 *    vide), `<br>` et `<br/>` un saut de ligne simple ;
 *  - les balises de BLOC (`@param`, `@return`…) sont conservées VERBATIM —
 *    le nettoyeur n'interprète pas la sémantique des blocs ;
 *  - `null` en entrée (pas de javadoc) ou un commentaire vide donnent `null`
 *    en sortie — la documentation NULLE est distincte d'une documentation
 *    vide (contrat explicite de la fiche 021).
 *
 * L'ordre des passes est structurel : retrait des marges LIGNE PAR LIGNE
 * d'abord (l'astérisque de marge est un fait de mise en page), puis
 * conversion des balises inline (qui n'introduisent aucun saut de ligne),
 * puis conversion des sauts `<p>`/`<br>` (qui en introduisent), puis
 * épuration des lignes vides de tête et de queue (les sauts de paragraphe
 * INTERNES sont conservés).
 */
public object CleanerJavadocMarkdown {

    /**
     * Nettoie un commentaire javadoc brut.
     *
     * @param javadoc le texte du commentaire, ou null si la déclaration
     *   n'en porte pas.
     * @return la documentation markdown, ou null quand il n'y a rien à
     *   dire (entrée nulle, blancs, ou commentaire vide) — jamais une
     *   chaîne vide.
     */
    public fun nettoyer(javadoc: String?): String? {
        if (javadoc == null) return null
        val text = javadoc.trim()
        if (text.isEmpty()) return null
        if (!text.startsWith("/*" + "*") || !text.endsWith("*" + "/")) return null
        // Le cœur : sans les marqueurs d'ouverture (3 caractères) ni de
        // fermeture (2 caractères). Un commentaire vide donne un cœur vide.
        val core = text.substring(3, text.length - 2)
        val lines = core.split('\n').map { removeMarge(it) }
        val converted = lines
            .map { convertBalisesInline(it) }
            .map { convertJumps(it) }
        // Épuration : lignes vides de tête et de queue supprimées, sauts de
        // paragraphe internes conservés ; blancs de fin de ligne retirés.
        val utiles = converted
            .map { it.trimEnd() }
            .dropWhile { it.isEmpty() }
            .dropLastWhile { it.isEmpty() }
        if (utiles.isEmpty()) return null
        val result = utiles.joinToString("\n").trim()
        return result.ifEmpty { null }
    }

    /**
     * Retire l'astérisque de marge d'une ligne de javadoc : blancs de tête,
     * puis `*`, puis AU PLUS un espace (la convention ` * texte` garde le
     * texte tel quel, ` *texte` aussi).
     */
    private fun removeMarge(line: String): String {
        var i = 0
        while (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
        if (i < line.length && line[i] == '*') {
            i++
            if (i < line.length && line[i] == ' ') i++
        }
        return if (i == 0) line else line.substring(i)
    }

    /**
     * Convertit les balises inline en markdown : `{@code X}` → `` `X` ``,
     * `{@link Foo#bar()}` → `` `Foo.bar()` `` (le dièse devient un point),
     * `{@linkplain X}` → `` `X` ``, `{@literal X}` → `X` verbatim.
     */
    private fun convertBalisesInline(line: String): String {
        var text = line
        // {@literal …} d'abord : il rend son contenu VERBATIM (pas de code
        // span) et ne doit pas être rattrapé par les règles suivantes.
        text = replaceBalise(text, "literal") { contenu -> contenu }
        text = replaceBalise(text, "linkplain") { contenu -> "`${contenu.trim()}`" }
        text = replaceBalise(text, "code") { contenu -> "`${contenu.trim()}`" }
        text = replaceBalise(text, "link") { contenu -> "`${contenu.trim().replace('#', '.')}`" }
        return text
    }

    /**
     * Remplace toutes les occurrences de la balise `{@<nom> …}` par le
     * résultat de la transformation appliquée à son contenu.
     */
    private fun replaceBalise(text: String, name: String, transformation: (String) -> String): String {
        val opening = "{@$name"
        val output = StringBuilder()
        var i = 0
        while (i < text.length) {
            val start = text.indexOf(opening, i)
            if (start < 0) {
                output.append(text.substring(i))
                break
            }
            val end = text.indexOf('}', start)
            if (end < 0) {
                output.append(text.substring(i))
                break
            }
            output.append(text.substring(i, start))
            val contenu = text.substring(start + opening.length, end)
            // Le contenu commence par au moins un blanc («{@code X}») — la
            // transformation retrime elle-même ; un contenu sans blanc
            // («{@code}») est une balise dégénérée, rendue telle quelle.
            if (contenu.isBlank()) {
                output.append(text.substring(start, end + 1))
            } else {
                output.append(transformation(contenu))
            }
            i = end + 1
        }
        return output.toString()
    }

    /**
     * Convertit les balises de saut : `<p>`/`<p/>` → ligne vide (saut de
     * paragraphe markdown), `<br>`/`<br/>` → saut de ligne simple.
     */
    private fun convertJumps(line: String): String = line
        .replace("<p>", "\n\n")
        .replace("<p/>", "\n\n")
        .replace("<br>", "\n")
        .replace("<br/>", "\n")
}
