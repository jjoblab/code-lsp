// CodeIDE — correctifs de TEXTE d'un document (module :kotlin, étage 2
// vague 2f — fiche 016 du cahier). Code NEUF jjoblab (clean-room) : les
// familles « accès non sûr » (`?.`, `!!`, entourage `if (x != null)`) et
// « conversion de littéral » (changement de type + conversion fermée par
// famille). Le moteur RE-PROUVE le document — un correctif existe si et
// seulement si le diagnostic correspondant existe (alignement par
// construction, jamais un diagnostic périmé).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.QuickfixTextKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Les correctifs de texte (pur — aucun état, appelé sous verrou de
 * lecture) : chaque famille dérive SES diagnostics par les MÊMES
 * prédicats que la passe typée ([DiagnosticsTypage]) — l'alignement
 * « un correctif si et seulement si le diagnostic correspondant » tient
 * par construction (les deux marchent le même arbre avec les mêmes
 * gardes).
 *
 * ## Les familles (fiche 016)
 *
 * - **Accès non sûr** (`x.foo` à récepteur nominal nullable, hors garde)
 *   : « Accès sûr » remplace le POINT du segment par `?.` ; « Assertion
 *   non nulle » INSÈRE `!!` après le récepteur ; « Entourer » remplace
 *   l'INSTRUCTION entière par `if (x != null) { … }` (multi-ligne quand
 *   l'instruction s'étend sur plusieurs lignes, EN LIGNE quand elle
 *   partage sa ligne) — l'entourage n'est pas proposé au PREMIER NIVEAU
 *   sans bloc (D3).
 * - **Conversion de littéral** (propriété à type écrit d'une autre
 *   famille que son littéral) : « Changer le type » remplace le type
 *   écrit par la famille du littéral ; « Convertir » insère la
 *   conversion FERMÉE par famille (`.toInt()`, `.toString()`…) après le
 *   littéral — une cible NON PRIMITIVE ne reçoit que le changement de
 *   type, un type NULLABLE ou une conversion numérique légitime ne
 *   reçoivent RIEN (la passe n'émet pas, le correctif non plus).
 */
internal object QuickfixesText {

    /** Les conversions FERMÉES par famille (fiche 016 — matrice close). */
    private val CONVERSIONS: Map<String, String> = mapOf(
        "String to Int" to "toInt",
        "String to Long" to "toLong",
        "String to Double" to "toDouble",
        "Int to String" to "toString",
        "Long to String" to "toString",
        "Double to String" to "toString",
        "Boolean to String" to "toString",
        "Char to String" to "toString",
    )

    /** Les types PRIMITIFS (les autres cibles : changement de type seul). */
    private val PRIMITIFS: Set<String> = setOf(
        "String", "Int", "Long", "Double", "Float", "Boolean", "Char", "Short", "Byte",
    )

    /**
     * Calcule les correctifs du document.
     *
     * @param document le document ouvert (texte + arbre) ;
     * @param uri l'identifiant du document ;
     * @param univers l'univers des preuves (la même matière que la passe) ;
     * @return les correctifs en ordre du document ; liste vide sans
     * diagnostic corrigeable.
     */
    internal fun compute(
        document: DocumentOpened,
        uri: String,
        univers: UniversPreuves,
    ): List<QuickfixTextKotlin> {
        val quickfixes = mutableListOf<QuickfixTextKotlin>()
        val linkDocument = MarcheTypee.Link(tree = univers.tree, univers = univers, region = null)
        walk(document.tree.node, univers, linkDocument, document.text, document.tree.node, null, quickfixes)
        return quickfixes
    }

    /**
     * La marche des nœuds (les deux familles se rencontrent en profondeur).
     * La RÉGION suivie est la PREMIÈRE fonction/propriété ENGLOBANTE
     * (l'outermost — miroir de la passe typée : la liaison d'une fonction
     * couvre ses propriétés locales, les paramètres y vivent).
     */
    private fun walk(
        node: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        text: CharSequence,
        root: NodeTree,
        region: NodeTree?,
        quickfixes: MutableList<QuickfixTextKotlin>,
    ) {
        val regionCurrent = region ?: node.takeIf {
            it.kind == KtNodeTypes.FUN || it.kind == KtNodeTypes.PROPERTY
        }
        val linkCurrent = if (regionCurrent != null && regionCurrent !== region) {
            MarcheTypee.Link(tree = univers.tree, univers = univers, region = regionCurrent)
        } else {
            link
        }
        if (node.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION) {
            quickfixesAccesNonOn(node, univers, linkCurrent, text, root, quickfixes)
        }
        if (node.kind == KtNodeTypes.PROPERTY) {
            quickfixesConversion(node, text, quickfixes)
        }
        node.children.forEach { walk(it, univers, linkCurrent, text, root, regionCurrent, quickfixes) }
    }

    // ------------------------------------------------------------------
    // Famille 1 : l'accès non sûr.
    // ------------------------------------------------------------------

    /** Les correctifs d'un accès non sûr (les MÊMES gardes que la passe). */
    private fun quickfixesAccesNonOn(
        node: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        text: CharSequence,
        root: NodeTree,
        quickfixes: MutableList<QuickfixTextKotlin>,
    ) {
        val receiver = node.children.firstOrNull() ?: return
        if (receiver.kind != KtNodeTypes.REFERENCE_EXPRESSION) return
        val name = receiver.textCanonique
        if (name.isEmpty()) return

        // Le type ÉCRIT nullable (miroir de [DiagnosticsTypage]) et les
        // gardes de non-nullité (un accès sûr ou une garde ne reçoit
        // RIEN, D3 — la passe n'émet pas, le correctif non plus).
        val typeEcrit = link(name, receiver.start)?.trim() ?: return
        if (!typeEcrit.substringBefore('<').trimEnd().endsWith("?")) return
        val raffinement = TypingBound.raffinementAuPoint(univers.tree, receiver.start, name)
        if (raffinement != null && (raffinement.nonNul || raffinement.typeName != null)) return

        // 1. « Accès sûr » : le POINT du segment (le plus profond porté
        //    par ce récepteur) devient `?.`.
        if (receiver.end < node.end) {
            quickfixes.add(
                QuickfixTextKotlin(
                    title = "Accès sûr : $name?.",
                    range = RangeText(receiver.end, receiver.end + 1),
                    text = "?.",
                ),
            )
        }

        // 2. « Assertion non nulle » : `!!` inséré après le récepteur.
        quickfixes.add(
            QuickfixTextKotlin(
                title = "Assertion non nulle : $name!!",
                range = RangeText(receiver.end, receiver.end),
                text = "!!",
            ),
        )

        // 3. « Entourer » : l'INSTRUCTION entière — seulement dans un
        //    BLOC (le premier niveau sans bloc n'est pas entourable, D3).
        instructionContenant(root, node)?.let { instruction ->
            // L'entourage MULTI-LIGNE est la FORME PAR DÉFAUT ; il est EN
            // LIGNE quand l'instruction PARTAGE SA LIGNE avec du contenu
            // voisin (frères sur la même ligne — le `;` du test de la
            // fiche) : le bloc généré épargne alors la ligne.
            val sharingSaLine = sharingSaLine(text, instruction)
            val entoure = if (sharingSaLine) {
                "if ($name != null) { " + extracted(text, instruction) + " }"
            } else {
                "if ($name != null) {\n" + extracted(text, instruction) + "\n}"
            }
            quickfixes.add(
                QuickfixTextKotlin(
                    title = "Entourer d'une garde de nullité : if ($name != null)",
                    range = RangeText(instruction.start, instruction.end),
                    text = entoure,
                ),
            )
        }
    }

    /**
     * L'INSTRUCTION (l'enfant direct d'un BLOC) contenant le nœud ; `null`
     * au premier niveau sans bloc (D3 — pas d'entourage) : la marche
     * descend depuis la racine en gardant le DERNIER enfant de BLOC qui
     * couvre la cible.
     */
    private fun instructionContenant(root: NodeTree, target: NodeTree): NodeTree? {
        var result: NodeTree? = null
        fun descendre(node: NodeTree) {
            if (target.start < node.start || target.end > node.end) return
            if (node.kind == KtNodeTypes.BLOCK) {
                for (child in node.children) {
                    if (target.start >= child.start && target.end <= child.end) {
                        result = child
                        descendre(child)
                    }
                }
            } else {
                node.children.forEach(::descendre)
            }
        }
        descendre(root)
        return result
    }

    // ------------------------------------------------------------------
    // Famille 2 : la conversion de littéral.
    // ------------------------------------------------------------------

    /** Les correctifs d'une propriété à littéral hors famille (fiche 016). */
    private fun quickfixesConversion(
        property: NodeTree,
        text: CharSequence,
        quickfixes: MutableList<QuickfixTextKotlin>,
    ) {
        val reference = property.children.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE } ?: return
        val typeEcrit = nameTypeEcritOf(reference) ?: return
        val initializer = property.children.lastOrNull {
            it.kind != KtNodeTypes.TYPE_REFERENCE &&
                it.kind != KtNodeTypes.MODIFIER_LIST &&
                it.kind != KtNodeTypes.PROPERTY_DELEGATE &&
                it.kind != KtNodeTypes.PROPERTY_ACCESSOR
        } ?: return
        val familleLiteral = TypingBound.familleLiteral(initializer) ?: return
        if (familleLiteral == familleOfTypeEcrit(typeEcrit)) return
        if (familleOfTypeEcrit(typeEcrit) == "NUMERIQUE" && familleOfTypeEcrit(familleLiteral) == "NUMERIQUE") return

        // 1. « Changer le type » : le type écrit devient la famille du
        //    littéral (toujours proposé — cible primitive ou non).
        quickfixes.add(
            QuickfixTextKotlin(
                title = "Changer le type en $familleLiteral",
                range = RangeText(reference.start, reference.end),
                text = familleLiteral,
            ),
        )

        // 2. « Convertir » : la conversion FERMÉE par famille — cible
        //    PRIMITIVE seule (une cible non primitive reçoit le
        //    changement de type seul, D3).
        if (typeEcrit in PRIMITIFS) {
            CONVERSIONS["$familleLiteral to $typeEcrit"]?.let { conversion ->
                quickfixes.add(
                    QuickfixTextKotlin(
                        title = "Convertir le littéral : .$conversion()",
                        range = RangeText(initializer.end, initializer.end),
                        text = ".$conversion()",
                    ),
                )
            }
        }
    }

    /** Le nom simple du type écrit d'une référence (nullable déballée). */
    private fun nameTypeEcritOf(reference: NodeTree): String? {
        var holder: NodeTree = reference.children.firstOrNull { it.kind == KtNodeTypes.NULLABLE_TYPE } ?: reference
        if (holder.kind == KtNodeTypes.NULLABLE_TYPE) {
            holder = holder.children.firstOrNull { it.kind == KtNodeTypes.USER_TYPE } ?: return null
        }
        val user = holder.children.firstOrNull { it.kind == KtNodeTypes.USER_TYPE } ?: holder
        return user.textCanonique.substringBefore('<').substringBefore('?').trim().ifEmpty { null }
    }

    /** La famille d'un type écrit (miroir borné de la passe typée). */
    private fun familleOfTypeEcrit(name: String): String? = when (name) {
        "String" -> "String"
        "Int", "Long", "Short", "Byte", "Double", "Float" -> "NUMERIQUE"
        "Boolean" -> "Boolean"
        "Char" -> "Char"
        else -> null
    }

    /**
     * L'instruction PARTAGE-T-ELLE SA LIGNE : du contenu non blanc avant
     * elle sur sa ligne (après le retour précédent) ou après elle (avant
     * le retour suivant) — un point-virgule voisin, une accolade.
     */
    private fun sharingSaLine(text: CharSequence, instruction: NodeTree): Boolean {
        val bound = text.length
        var startLine = instruction.start
        while (startLine > 0 && text[startLine - 1] != '\n') startLine--
        if (text.substring(startLine, instruction.start).any { !it.isWhitespace() }) return true
        var endLine = instruction.end.coerceAtMost(bound)
        while (endLine < bound && text[endLine] != '\n') endLine++
        if (text.substring(instruction.end.coerceAtMost(bound), endLine).any { !it.isWhitespace() }) return true
        return false
    }

    /** L'extrait texte d'un nœud. */
    private fun extracted(text: CharSequence, node: NodeTree): String =
        text.substring(node.start.coerceIn(0, text.length), node.end.coerceIn(0, text.length))
}
