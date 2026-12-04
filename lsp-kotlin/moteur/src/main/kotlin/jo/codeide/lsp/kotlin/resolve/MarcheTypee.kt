// CodeIDE — la marche TYPÉE des expressions (module :kotlin, étage 2 vague
// 2a — socle de résolution). Code NEUF jjoblab (clean-room — contrat : fiche
// 022 du cahier : le typage BORNÉ par types écrits et initialiseurs, la
// « sélection par types complets » ADR 0223 ; l'ancien `resolve/` est en
// lecture interdite R9.1).
package jo.codeide.lsp.kotlin.resolve

import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le typage BORNÉ des expressions du document (ADR 0107 — périmètre assumé :
 * ce qui se DÉCIDE sur l'arbre + la résolution bornée) :
 *
 * - un NOM LIÉ par les portées (paramètre, locale, membre) : son type ÉCRIT,
 *   ou le type de son INITIALISATEUR (fiche 022 : `val q = p.copy(x = 1)` —
 *   q est un `Point` par le retour écrit de `copy`) ;
 * - un NOM DE TYPE en position d'expression (objet, accès statique) ;
 * - un appel NU de constructeur (le type du construct) ou de fonction au
 *   RETOUR ÉCRIT ;
 * - une CHAÎNE qualifiée : le type de retour ÉCRIT du membre typé.
 *
 * Tout le reste (littéraux, appels classpath, `this`, lambdas) rend `null` :
 * le récepteur n'est pas typable à cet étage — le sélecteur reste muet (D3).
 */
internal object MarcheTypee {

    /**
     * La liaison nom → type écrit des portées d'une région (PARESSEUSE et
     * mémoïsée : le typage d'un initialiseur requiert la marche typée, qui
     * requiert la liaison — la récursion est gardée contre les cycles).
     *
     * ## La sélection POSITIONNELLE (vague 2b — fiche 046)
     *
     * Les candidats d'un nom (paramètres, locales, propriétés du document)
     * sont collectés en ordre de SOURCE ; la consultation À POSITION rend
     * le DERNIER déclaré AVANT la position — la locale ombreuse gagne
     * (fiche 046 : « le cast ne fuit pas »), le membre déclaré avant la
     * méthode reste atteignable. Sans position (ou sans candidat antérieur)
     * : le PREMIER candidat — la garde documentaire P1 de la fiche 017
     * (sur-résolution assumée, jamais faux).
     *
     * @param arbre le document porteur ;
     * @param univers l'univers des preuves (modèle du projet) ;
     * @param region la région consultée (fonction ou propriété propre) ;
     * `null` pour la liaison du document (hors régions de fonction).
     */
    internal class Link(
        private val tree: KtFile,
        private val univers: UniversPreuves,
        private val region: NodeTree?,
    ) {
        /** Un candidat de liaison (la fin de sa déclaration, son type écrit). */
        private class Candidate(internal val end: Int, internal val type: String?)

        private val cache = HashMap<String, List<Candidate>>()
        private val inProgress = HashSet<String>()

        /**
         * Le type écrit du nom lié (`null` si aucune liaison ne le porte).
         *
         * @param nom le nom consulté ;
         * @param position la position de l'USAGE (offset du récepteur) —
         * `-1` pour la consultation sans position (garde documentaire).
         */
        operator fun invoke(name: String, position: Int = -1): String? {
            val candidates = candidatesOf(name) ?: return null
            if (candidates.isEmpty()) return null
            if (position >= 0) {
                candidates.lastOrNull { it.end <= position }?.let { return it.type }
            }
            return candidates.first().type
        }

        /**
         * Le nom est-il LIÉ par une portée locale, typé OU NON (étage 3
         * vague 3d — fiche 038 : un composant DÉSTRUCTURÉ `(_, total)` lie
         * sans type écrit démontrable — la preuve de résolution tient par
         * la seule existence de la liaison).
         *
         * @param nom le nom consulté ;
         * @return `true` si une liaison le porte (paramètre, locale ou
         * composant destructuré).
         */
        internal fun isLie(name: String): Boolean {
            return !candidatesOf(name).isNullOrEmpty()
        }

        /** Les candidats du nom (collectés une fois, mémoïsés ; `null` en cycle). */
        private fun candidatesOf(name: String): List<Candidate>? {
            if (cache.containsKey(name)) return cache[name]
            if (!inProgress.add(name)) return null
            val collectes = mutableListOf<Candidate>()
            if (region != null) {
                find(region, name, locaux = true, collectes = collectes)
            }
            find(tree.node, name, locaux = false, collectes = collectes, outside = region)
            inProgress.remove(name)
            // Ordre de SOURCE : le dernier candidat avant la position est le
            // plus récent — l'ombre interne gagne (fiche 046).
            val sorted = collectes.sortedBy { it.end }
            cache[name] = sorted
            return sorted
        }

        /**
         * Cherche les liaisons du nom dans un sous-arbre : paramètre de
         * valeur ou propriété (type écrit, sinon initialiseur typé par la
         * marche). Quand [locaux] est faux, les sous-arbres de FONCTION ne
         * sont pas descendus (les locales d'une fonction n'existent que dans
         * sa région). Les paramètres NUS du constructeur PRIMAIRE (sans
         * `val`/`var` — vague 2c, fiche 028) ne LIENT PAS : ils ne vivent
         * que dans la zone de construction, leur typage relève du modèle.
         */
        private fun find(
            node: NodeTree,
            name: String,
            locaux: Boolean,
            collectes: MutableList<Candidate>,
            outside: NodeTree? = null,
            inPrimaire: Boolean = false,
        ) {
            if (node === outside) return
            when (node.kind) {
                KtNodeTypes.VALUE_PARAMETER -> {
                    val n = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                    val nuOfPrimaire = inPrimaire && node.tokensPropres.none {
                        it.kind == KtTokens.VAL_KEYWORD || it.kind == KtTokens.VAR_KEYWORD
                    }
                    if (n == name && !nuOfPrimaire) {
                        node.children.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
                            ?.let { reference ->
                                nameTypeEcritOfReference(reference)?.let { collectes.add(Candidate(node.end, it)) }
                            }
                    }
                    // La DESTRUCTURATION du paramètre (étage 3 vague 3d —
                    // fiche 038 : `{ (_, total) -> total }` — chaque
                    // COMPOSANT NOMMÉ lie comme un paramètre, sans type
                    // écrit démontrable (le typage par componentN relève
                    // du modèle complet : la LIAISON seule résout).
                    node.children
                        .firstOrNull { it.kind == KtNodeTypes.DESTRUCTURING_DECLARATION }
                        ?.children
                        ?.filter { it.kind == KtNodeTypes.DESTRUCTURING_DECLARATION_ENTRY }
                        ?.forEach { entry ->
                            val nameEntry = entry.tokensPropres
                                .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                            if (nameEntry == name) collectes.add(Candidate(entry.end, null))
                        }
                }
                KtNodeTypes.PROPERTY -> {
                    val n = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                    if (n == name) {
                        var typeNomme: String? = null
                        node.children.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
                            ?.let { reference -> nameTypeEcritOfReference(reference)?.let { typeNomme = it } }
                        if (typeNomme == null) {
                            // Pas de type écrit : l'INITIALISEUR type la propriété
                            // (marche typée — `val q = p.copy(…)` en 2a, `val x =
                            // "une chaîne"` par LITTÉRAL en 2b — fiche 046).
                            val initializer = initializerOf(property = node)
                            if (initializer != null) {
                                when (val type = TypingBound.typeOfLexpression(initializer, univers, this)) {
                                    is TypeValue.Project -> typeNomme = type.type.nameSimple
                                    is TypeValue.Jvm -> {
                                        // Les ARGUMENTS DE TYPE voyagent avec le
                                        // FQCN (chantier typage inféré — parité
                                        // IDE) : `val m = mutableMapOf<Long, Note>()`
                                        // lie `kotlin.collections.MutableMap<Long,
                                        // Note>` — resoudreTypeEcrit dépose les
                                        // arguments sur le Jvm rendu, la matière
                                        // de la substitution (values → MutableSet<Note>).
                                        typeNomme = if (type.arguments.isEmpty()) {
                                            type.fqcn
                                        } else {
                                            type.fqcn + "<" + type.arguments.joinToString(", ") + ">"
                                        }
                                    }
                                    null -> Unit
                                }
                            }
                        }
                        typeNomme?.let { collectes.add(Candidate(node.end, it)) }
                    }
                }
                else -> Unit
            }
            if (node.kind != KtNodeTypes.FUN || locaux) {
                for (child in node.children) {
                    find(
                        child, name, locaux, collectes, outside,
                        inPrimaire || child.kind == KtNodeTypes.PRIMARY_CONSTRUCTOR,
                    )
                }
            }
        }

        /** L'initialisateur d'une propriété (le dernier enfant expression). */
        private fun initializerOf(property: NodeTree): NodeTree? {
            return property.children.lastOrNull {
                it.kind != KtNodeTypes.TYPE_REFERENCE &&
                    it.kind != KtNodeTypes.MODIFIER_LIST &&
                    it.kind != KtNodeTypes.PROPERTY_DELEGATE &&
                    it.kind != KtNodeTypes.PROPERTY_ACCESSOR
            }
        }

        /**
         * Le nom ÉCRIT du type d'une référence — la NULLABILITÉ EST
         * CONSERVÉE (`String?` rend `String?` : c'est elle qui prouve
         * `kt.unsafeNullable`, fiche 046) et les ARGUMENTS DE TYPE sont
         * CONSERVÉS depuis la vague V-B (`List<Int>?` rend `List<Int>?` :
         * [UniversPreuves.resoudreTypeEcrit] en extrait les arguments pour
         * la substitution des paramètres de type — les consommateurs qui
         * n'en veulent pas dépouillent par `substringBefore('<')`, la
         * passe typée regarde le `?`).
         */
        private fun nameTypeEcritOfReference(reference: NodeTree): String? {
            val nullable = reference.children.any { it.kind == KtNodeTypes.NULLABLE_TYPE }
            var holder: NodeTree =
                reference.children.firstOrNull { it.kind == KtNodeTypes.NULLABLE_TYPE } ?: reference
            if (holder.kind == KtNodeTypes.NULLABLE_TYPE) {
                holder = holder.children.firstOrNull { it.kind == KtNodeTypes.USER_TYPE } ?: return null
            }
            val user = holder.children.firstOrNull { it.kind == KtNodeTypes.USER_TYPE }
                ?: holder.takeIf { it.kind == KtNodeTypes.USER_TYPE }
                ?: return null
            val name = user.textCanonique
            if (name.isEmpty()) return null
            return if (nullable) "$name?" else name
        }
    }
}
