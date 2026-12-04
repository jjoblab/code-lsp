// CodeIDE — documentation KDoc d'une déclaration (module :kotlin, zone
// documentation — REPRISE VOIE C, manifeste
// lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md §3 R8). Origine : codeide-lsp
// lsp/kotlin/src/main/kotlin/jo/lspkotlin/documentation/DocumentationKotlin.kt
// @ bc11253 (auteur jjoblab, dépôt propriétaire) — contrôle R9.4 PASSÉ
// (en-têtes sans mention tierce ; re-contrôle au moment de la copie,
// vague 5b). Adaptations de câblage SEULEMENT, listées ici : paquet
// jo.codeide.lsp.kotlin.documentation ; la déclaration paramètre est la
// façade neuve `parse.kt.KtDeclaration` et les jetons de COMMENTAIRE du
// document vivent à la RACINE de l'arbre neuf (kdocDe les reçoit —
// l'ancien modèle attachait le KDoc comme jeton ENFANT de la
// déclaration, le neuf les collecte à la racine : le DOC_COMMENT
// « porté par la déclaration » s'y trouve par la règle de séparation
// blancs-seuls, l'ancre étant le premier jeton propre OU le premier
// enfant — une MODIFIER_LIST d'annotations précède le mot-clé) ; la
// reconstruction de l'arbre KDoc passe par `ArbreSyntaxique.construire`
// (le reconstructeur du modèle neuf, parser-agnostique) ; la marche des
// sections fusionne enfants-productions et jetons PROPRES triés par
// position (le modèle neuf sépare nœuds et jetons). Le cœur (lex +
// parse KDoc vendorés, rendu texte neutre : sections libres en
// paragraphes, tags en lignes `@param nom — texte` / `@return texte`,
// tolérance D3) est repris TEL QUEL.
package jo.codeide.lsp.kotlin.documentation

import com.intellij.platform.syntax.lexer.performLexing
import com.intellij.platform.syntax.parser.SyntaxTreeBuilderFactory
import jo.codeide.lsp.kotlin.parse.TreeSyntaxique
import jo.codeide.lsp.kotlin.parse.TokenRaw
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtDeclaration
import org.jetbrains.kotlin.kmp.lexer.KDocKnownTag
import org.jetbrains.kotlin.kmp.lexer.KDocLexer
import org.jetbrains.kotlin.kmp.lexer.KDocTokens
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.AbstractParser
import org.jetbrains.kotlin.kmp.parser.KDocParseNodes
import org.jetbrains.kotlin.kmp.parser.KDocParser

/**
 * Extraction du KDoc d'une déclaration pour le survol riche (S2 — plan
 * de stabilisation LSP §3.2, « utiliser KDocParser déjà vendoré »).
 *
 * Chaîne d'extraction (miroir du parseur du document, même patron
 * documenté par l'amont) :
 * 1. le commentaire DOC_COMMENT PORTEUR PAR LA DÉCLARATION ELLE-MÊME —
 *    celui qui la précède à blancs-seuls (l'ancre : le premier jeton
 *    propre de la déclaration OU son premier enfant — les annotations
 *    d'une MODIFIER_LIST précèdent le mot-clé, le KDoc les précède
 *    toutes) ;
 * 2. lexification du texte du commentaire par le [KDocLexer] vendored
 *    (il découpe START/END/TEXT/TAG_NAME et STRIPPE les astérisques
 *    d'attente) ;
 * 3. parse par le [KDocParser] vendored (sections KDOC_SECTION,
 *    tags KDOC_TAG) ;
 * 4. reconstruction en arbre immuable ([ArbreSyntaxique.construire] du
 *    modèle neuf) puis rendu en TEXTE NEUTRE : sections libres en
 *    paragraphes, tags en lignes `@param nom — texte` / `@return texte`.
 *
 * Le rendu reste du TEXTE (pas du markdown) : la traduction hôte
 * décide de l'enveloppe (bloc de code Kotlin + documentation — même
 * patron que les serveurs tiers de référence), le moteur n'expose jamais LSP4J (D6).
 *
 * Tolérance (D3) : un commentaire vide, dégénéré ou incompris rend
 * `null` (survol signature seule) — JAMAIS d'exception, une doc
 * absente n'est pas une erreur.
 */
internal object DocumentationKotlin {
    /**
     * KDoc de la déclaration : le DOC_COMMENT qui la précède à
     * blancs-seuls (porté par elle), RENDU en texte lisible.
     * `null` sans commentaire KDoc (un BLOCK_COMMENT n'est PAS un
     * KDoc — il n'est pas rétro-analysé).
     *
     * @param declaration la déclaration documentée ;
     * @param commentaires les jetons de commentaire du document, en
     * ordre du document (la racine de l'arbre neuf les porte) ;
     * @return le KDoc rendu ; `null` sans KDoc ou si le rendu ne trouve
     * rien de lisible.
     */
    internal fun kdocOf(declaration: KtDeclaration, comments: List<TokenRaw>): String? =
        commentOfDeclaration(declaration, comments)?.let { rendre(it.text) }

    /**
     * Le DOC_COMMENT de la déclaration : le commentaire qui la précède
     * IMMÉDIATEMENT (des blancs seuls séparent) — l'ancre de la
     * déclaration est son premier jeton PROPRE ou son PREMIER ENFANT
     * (le plus tôt des deux : une MODIFIER_LIST d'annotations précède
     * le mot-clé, `/** doc */ @Deprecated class Old` gate sa doc).
     */
    private fun commentOfDeclaration(
        declaration: KtDeclaration,
        comments: List<TokenRaw>,
    ): TokenRaw? {
        val ancre = minOf(
            declaration.node.tokensPropres.firstOrNull()?.start ?: Int.MAX_VALUE,
            declaration.node.children.firstOrNull()?.start ?: Int.MAX_VALUE,
        ).let { if (it == Int.MAX_VALUE) declaration.node.start else it }
        val candidate = comments.lastOrNull { it.end <= ancre } ?: return null
        // Séparation : uniquement des blancs entre la fin du commentaire
        // et l'ancre de la déclaration (testé sur le SOURCE).
        for (index in candidate.end until ancre) {
            if (index < declaration.source.length &&
                !declaration.source[index].isWhitespace()
            ) {
                return null
            }
        }
        return if (candidate.kind == KtTokens.DOC_COMMENT) candidate else null
    }

    /**
     * Rendu du texte d'un KDoc (`/** … */`) : lex + parse vendorés then
     * marche of rendered. `null` si nothing of readable (comment vide).
     */
    private fun rendre(textKdoc: CharSequence): String? {
        val tree = treeKdoc(textKdoc) ?: return null
        val lines = mutableListOf<String>()
        tree.children
            .filter { it.kind == KDocParseNodes.KDOC_SECTION }
            .forEach { section -> rendreSection(section, lines) }
        return normalize(lines)
    }

    /**
     * Lex + parse du KDoc vendorés, reconstruction en arbre immuable
     * (le reconstructeur du modèle NEUF — parser-agnostique). Toute
     * exception du chemin vendoré se dégrade en `null` (D3 : une doc
     * qui résiste au parse n'est pas une erreur de survol).
     *
     * Adaptation de câblage : la reconstruction passe par un VUE du
     * parseur KDoc aux trivia VIDES ([KDocVuePleine]) — le modèle neuf
     * EXCLUT les blancs des jetons propres, or le rendu vit de la
     * STRUCTURE des blancs du KDoc (les retours à la ligne des
     * paragraphes, l'espace entre référence et description d'un tag) :
     * la vue les rend jetons plein, la marche les retrouve.
     */
    private fun treeKdoc(textKdoc: CharSequence): NodeTree? =
        try {
            val tokens = performLexing(textKdoc, KDocLexer(), null, null)
            val builder =
                SyntaxTreeBuilderFactory
                    .builder(textKdoc, tokens, KDocParser.whitespaces, KDocParser.comments)
                    .withWhitespaceOrCommentBindingPolicy(KDocParser.whitespaceOrCommentBindingPolicy)
                    .build()
            KDocParser.parse(builder)
            TreeSyntaxique.build(builder, KDocViewPleine)
        } catch (_: Throwable) {
            null
        }

    /**
     * La VUE du parseur KDoc aux ensembles de trivia VIDES : même parse
     * ([KDocParser.parse]), mais la reconstruction y garde les blancs
     * comme jetons pleins (le rendu du KDoc en dépend — adaptation de
     * câblage documentée ci-dessus).
     */
    private object KDocViewPleine : AbstractParser() {
        override val whitespaces: Set<com.intellij.platform.syntax.SyntaxElementType> = emptySet()

        override val comments: Set<com.intellij.platform.syntax.SyntaxElementType> = emptySet()

        override fun parse(builder: com.intellij.platform.syntax.parser.SyntaxTreeBuilder) {
            KDocParser.parse(builder)
        }
    }

    /** Rendu d'une section : texte libre en un paragraphe, tags en lignes. */
    private fun rendreSection(
        section: NodeTree,
        lines: MutableList<String>,
    ) {
        val free = StringBuilder()
        for (child in fusionner(section)) {
            accumulerOrTaguer(child, free, lines)
        }
        textFree(free)?.let { lines.add(it) }
    }

    /**
     * Les éléments DIRECTS d'une section en ordre du document : les
     * productions enfants (KDOC_TAG…) et les jetons PROPRES (texte
     * libre, blancs) fusionnés par position — le modèle neuf sépare
     * nœuds et jetons, la marche les réunit.
     */
    private fun fusionner(section: NodeTree): List<ElementSection> {
        val elements = mutableListOf<ElementSection>()
        section.children.forEach { elements.add(ElementSection.Node(it)) }
        section.tokensPropres.forEach { elements.add(ElementSection.Token(it)) }
        return elements.sortedBy { element -> element.start }
    }

    /** Un élément direct d'une section : production ou jeton. */
    private sealed class ElementSection {
        abstract val start: Int

        class Node(val node: NodeTree) : ElementSection() {
            override val start: Int get() = node.start
        }

        class Token(val token: TokenRaw) : ElementSection() {
            override val start: Int get() = token.start
        }
    }

    /**
     * Un élément de section : soit un TAG rendu en ligne (le texte libre
     * accumulé est flushé avant), soit du contenu libre accumulé, soit
     * de la structure ignorée (astérisques d'attente, balises markdown,
     * sections imbriquées inattendues).
     */
    private fun accumulerOrTaguer(
        child: ElementSection,
        free: StringBuilder,
        lines: MutableList<String>,
    ) {
        val tag =
            if (child is ElementSection.Node && child.node.kind == KDocParseNodes.KDOC_TAG) {
                tagLine(child.node)
            } else {
                null
            }
        if (tag != null) {
            textFree(free)?.let { lines.add(it) }
            lines.add(tag)
            return
        }
        textOfContenu(child)?.let { free.append(it) }
    }

    /** Le texte du jeton de CONTENU, ou `null` (structure ignorée). */
    private fun textOfContenu(child: ElementSection): String? =
        when {
            child !is ElementSection.Token -> null

            child.token.kind == KtTokens.WHITE_SPACE ||
                child.token.kind == KDocTokens.TEXT ||
                child.token.kind == KDocTokens.CODE_BLOCK_TEXT -> child.token.text

            else -> null
        }

    /**
     * Ligne d'un tag : `@param nom — le texte` (tag à référence), ou
     * `@return le texte` (tag sans référence). Sans contenu : le tag
     * seul (`@return`). Les blancs du contenu sont ramenés à des
     * espaces (une ligne de tag reste UNE ligne de survol).
     */
    private fun tagLine(tag: NodeTree): String? {
        val nameTag =
            tokensDescendants(tag).firstOrNull { it.kind == KDocTokens.TAG_NAME } ?: return null
        // Le jeton TAG_NAME PORTE le `@` (« @param ») : rendu sans, la
        // recherche vendored (findByTagName) le tolère tel quel.
        val raw = nameTag.text
        val name = raw.removePrefix("@")
        val contenu =
            tokensDescendants(tag)
                .filter { it.kind != KDocTokens.TAG_NAME && it.kind != KDocTokens.LEADING_ASTERISK }
                .joinToString("") { it.text }
                .replace(Regex("\\s+"), " ")
                .trim()
        val referenceRequired = KDocKnownTag.findByTagName(raw)?.isReferenceRequired ?: false
        return when {
            contenu.isEmpty() -> "@$name"

            referenceRequired -> {
                val space = contenu.indexOf(' ')
                if (space <= 0) "@$name $contenu" else "@$name ${contenu.take(space)} — ${contenu.drop(space + 1)}"
            }

            else -> "@$name $contenu"
        }
    }

    /**
     * Les jetons du sous-arbre d'un tag en ordre du document (les
     * jetons propres du nœud vivent AUTOUR de ceux de ses enfants — la
     * fusion se trie par position).
     */
    private fun tokensDescendants(node: NodeTree): List<TokenRaw> {
        val tokens = mutableListOf<TokenRaw>()
        tokens.addAll(node.tokensPropres)
        for (child in node.children) {
            tokens.addAll(tokensDescendants(child))
        }
        return tokens.sortedBy { it.start }
    }

    /**
     * Normalise le texte libre accumulé : les blancs de l'arbre
     * reproduisent la source (retours à la ligne compris) — chaque
     * ligne est ramenée aux espaces utiles, les lignes vides de bords
     * disparaissent. `null` si rien de significatif.
     */
    private fun textFree(accummule: StringBuilder): String? {
        if (accummule.isBlank()) return null
        val rendered = accummule.lines().joinToString("\n") { line -> line.trim() }
        accummule.clear()
        return rendered.ifBlank { null }
    }

    /** Nettoie la liste de lignes (trim, bords vides) ; `null` si vide. */
    private fun normalize(lines: List<String>): String? {
        val propres = lines.map { it.trim() }
        val start = propres.indexOfFirst { it.isNotEmpty() }
        val end = propres.indexOfLast { it.isNotEmpty() }
        if (start < 0 || start > end) return null
        return propres.subList(start, end + 1).joinToString("\n").ifBlank { null }
    }
}
