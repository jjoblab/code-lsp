package jo.codeide.lsp.java.inlay

import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.internal.ReadAst.VisitorResilient
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.LambdaExpression
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding

/**
 * Genre d'un indice inlay — miroir des valeurs numériques du protocole LSP
 * 3.17 (`InlayHintKind`, 1 = Type, 2 = Parameter) : le serveur LSP complet
 * arrive à l'étage N8 ; l'étage N3 verrouille le genre côté moteur, c'est
 * le contrat visible par le client.
 */
public enum class KindIndex(
    /** Valeur numérique du kind dans le protocole LSP. */
    public val codeLsp: Int,
) {
    /** Indice de type (fin de nom d'une déclaration, frontière de chaînage). */
    TYPE(1),

    /** Indice de nom de paramètre (avant un argument d'appel). */
    PARAMETER(2),
}

/**
 * Un indice inlay servi par le moteur (étage N3 — cahier fiches 002/003/
 * 030) : position OFFSET (le client convertit en ligne/colonne par son
 * repère de document — jamais côté serveur, le repère client fait foi).
 *
 * @property offset l'ancre de l'indice dans le système du document.
 * @property libelle le texte affiché (conventions de la fiche : « : Type »
 *   collé pour les types, « nom: » pour les paramètres, nom court nu pour
 *   les frontières de chaînage).
 * @property genre le genre LSP (Type ou Parameter).
 * @property paddingGauche espacement demandé à gauche du libellé.
 * @property paddingDroit espacement demandé à droite du libellé.
 */
public data class IndexInlay(
    public val offset: Int,
    public val label: String,
    public val kind: KindIndex,
    public val paddingLeft: Boolean = false,
    public val paddingDroit: Boolean = false,
)

/**
 * Fournisseur d'indices inlay (étage N3 — cahier fiches 002, 003, 030) :
 * quatre familles, servies en DEUX passes contractuelles.
 *
 * Passe 1 — PARAMÈTRES (kind Parameter) : un indice « nom: » par argument
 * d'appel de méthode déclarée en SOURCE (même unité ou autre fichier du
 * projet — le binding est un type source) ; la surcharge exacte est celle
 * résolue par ecj. Les méthodes BINAIRES (jrt, jars) restent muettes —
 * jamais de faux noms ; les appels sans argument ne portent rien.
 *
 * Passe 2 — TYPES (kind Type) :
 *  - « : Type » en fin de nom des déclarations `var` (locale ou élément de
 *    boucle for-each) — le type RÉEL lié, généricité comprise, nom court ;
 *    les déclarations typées explicitement et les « var » textuels vivant
 *    dans une chaîne littérale ne portent RIEN (l'analyse est structurelle) ;
 *  - « : Type » en fin de nom des paramètres lambda IMPLICITES ; les
 *    paramètres typés explicitement ne portent rien ;
 *  - frontière de chaînage : sur un chaînage fluent MULTI-LIGNE, le type
 *    (nom court, sans deux-points, padding gauche) du récepteur est ancré
 *    à la fin de SA ligne ; le premier maillon (récepteur constructeur) et
 *    les chaînages monolignes restent muets.
 *
 * La liste résultante est DÉLIBÉRÉMENT non triée (paramètres avant types,
 * quelles que soient les colonnes — contrat documenté fiche 003) : le tri
 * par colonne est la responsabilité du client avant le tissage.
 *
 * Aucun filtrage par plage : la requête LSP porte une range, le serveur
 * parcourt toute l'unité et rend tous ses indices — l'éditeur filtre.
 */
public object ServiceInlay {

    /**
     * Indices inlay de l'unité.
     *
     * @param arbre l'arbre RÉSOLU (bindings vivants).
     * @param source le texte source dans le système de l'arbre.
     * @return les indices (non triés — contrat de désordre documenté).
     */
    public fun indices(tree: CompilationUnitDeclaration?, source: String): List<IndexInlay> {
        if (tree == null) return emptyList()
        val parameters = CollectorParameters()
        ReadAst.traverseResilient(tree, parameters)
        val types = CollectorTypes(source)
        ReadAst.traverseResilient(tree, types)
        return parameters.indices + types.indices
    }

    /** Nom court d'un type résolu (les libellés inlay sont des noms courts). */
    private fun court(type: org.eclipse.jdt.internal.compiler.lookup.TypeBinding?): String? = try {
        type?.shortReadableName()?.let(::String)
    } catch (_: Exception) {
        null
    }

    /**
     * Passe 1 : indices de noms de paramètres aux sites d'appel — un
     * « nom: » par argument, ancré au DÉBUT de l'argument.
     */
    private class CollectorParameters : VisitorResilient() {
        val indices = mutableListOf<IndexInlay>()

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val binding = node.binding as? MethodBinding
            if (binding == null || !binding.isValidBinding) return true
            val classe = binding.declaringClass as? ReferenceBinding ?: return true
            // Binaires : silence — jamais de faux noms (fiche 023).
            if (classe.isBinaryBinding()) return true
            val names = binding.parameterNames ?: return true
            val arguments = node.arguments ?: return true
            if (names.size != arguments.size) return true
            for (i in arguments.indices) {
                indices.add(
                    IndexInlay(
                        offset = arguments[i].sourceStart,
                        label = "${String(names[i])}:",
                        kind = KindIndex.PARAMETER,
                        paddingDroit = true,
                    ),
                )
            }
            return true
        }
    }

    /**
     * Passe 2 : indices de TYPE — var, paramètres lambda implicites,
     * frontières de chaînage.
     */
    private class CollectorTypes(private val source: String) : VisitorResilient() {
        val indices = mutableListOf<IndexInlay>()

        override fun visitLocale(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            // Seules les déclarations « var » sont annotées (fiche 030) —
            // l'anti-piège « var dans une chaîne littérale » est couvert
            // par construction : ce visiteur ne voit que des nœuds AST.
            val typeRef = node.type as? SingleTypeReference ?: return true
            if (String(typeRef.token) != "var") return true
            val typeReal = court(node.binding?.type) ?: return true
            val endName = endOfNameOf(node, source) ?: return true
            indices.add(IndexInlay(endName, ": $typeReal", KindIndex.TYPE))
            return true
        }

        override fun visitLambda(node: LambdaExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            if (!node.argumentsTypeElided()) return true
            for (parameter in node.arguments ?: emptyArray()) {
                val type = court(parameter.binding?.type) ?: continue
                indices.add(IndexInlay(parameter.sourceEnd + 1, ": $type", KindIndex.TYPE))
            }
            return true
        }

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            // Frontière de chaînage : le récepteur doit être un APPEL (le
            // premier maillon — récepteur constructeur — ne porte rien) et
            // la frontière doit être multi-lignes (un chaînage monoligne
            // ne serait que du bruit visuel — fiche 002).
            val receiver = node.receiver as? MessageSend ?: return true
            val startSel = (node.nameSourcePosition ushr 32).toInt()
            if (startSel <= receiver.sourceEnd + 1) return true
            if (!source.substring(receiver.sourceEnd + 1, startSel).contains('\n')) return true
            val typeReceiver = court(receiver.resolvedType) ?: court(node.actualReceiverType) ?: return true
            indices.add(
                IndexInlay(
                    offset = receiver.sourceEnd + 1,
                    label = typeReceiver,
                    kind = KindIndex.TYPE,
                    paddingLeft = true,
                ),
            )
            return true
        }
    }

    /**
     * Fin du NOM déclaré d'une déclaration de variable : le nom suit le
     * type (blancs franchis) — l'ancre de l'indice de type est collée à la
     * fin du nom, AVANT le « = » (fiche 030).
     *
     * @return l'offset exclusif de fin du nom, ou null (texte incohérent).
     */
    private fun endOfNameOf(node: LocalDeclaration, source: String): Int? {
        val endType = node.type?.sourceEnd ?: return null
        var i = endType + 1
        while (i < source.length && source[i].isWhitespace()) i++
        val startName = i
        while (i < source.length && source[i].isJavaIdentifierPart()) i++
        if (i == startName) return null
        return i
    }
}
