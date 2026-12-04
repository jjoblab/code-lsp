// CodeIDE — symboles d'espace d'une session Kotlin (module :kotlin, étage 6
// vague 6b). Code NEUF jjoblab (contrat : fiche 015 du cahier
// lsp-kotlin/docs/cahier-specifications-kotlin/ — la palette `workspace/symbol` : les
// déclarations de PREMIER NIVEAU des documents OUVERTS et du SCAN, requête
// CONTIENT insensible à la casse, ordre par nom ; les LOCALES ne remontent
// JAMAIS).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.KindSymbolKotlin
import jo.codeide.lsp.kotlin.api.SymbolSpaceKotlin
import jo.codeide.lsp.kotlin.parse.kt.KtClass
import jo.codeide.lsp.kotlin.parse.kt.KtDeclaration
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.KtFunction
import jo.codeide.lsp.kotlin.parse.kt.KtProperty
import jo.codeide.lsp.kotlin.parse.kt.KtTypealias
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.ContributionFile
import jo.codeide.lsp.kotlin.resolve.KindTypeProject
import org.jetbrains.kotlin.kmp.lexer.KtTokens

/**
 * Calcul des SYMBOLES D'ESPACE (pur — consulte les documents ouverts et le
 * snapshot du scan, appelé hors verrou d'écriture).
 *
 * ## Le périmètre de la palette (fiche 015)
 *
 * Les déclarations de PREMIER NIVEAU : celles des documents OUVERTS (leur
 * arbre VIVANT — jamais leur doublon périmé du disque) et celles du SCAN
 * des racines (fichiers fermés). Les LOCALES (valeurs de corps, paramètres)
 * ne remontent JAMAIS — la palette parcourt le premier niveau seulement.
 *
 * Une requête VIDE rend TOUT ; une requête sans correspondance rend une
 * liste VIDE (honnête D3).
 */
internal object SymbolsSpaceDocuments {

    /**
     * Rend les symboles d'espace de la requête.
     *
     * @param documents les documents ouverts (URI → arbre VIVANT, en ordre
     * d'ouverture) ;
     * @param scan les contributions du snapshot du scan publié (fichiers
     * fermés — leurs URI d'ouvertes sont déjà exclues par l'appelant) ;
     * @param requete le texte cherché (CONTIENT, insensible à la casse ;
     * vide = tout) ;
     * @return les symboles triés par nom (puis URI — ordre stable) ; liste
     * VIDE sans correspondance.
     */
    internal fun symbols(
        documents: List<Pair<String, KtFile>>,
        scan: List<ContributionFile>,
        request: String,
    ): List<SymbolSpaceKotlin> {
        val find = request.lowercase()
        val result = mutableListOf<SymbolSpaceKotlin>()
        for ((uri, tree) in documents) {
            for (declaration in tree.declarations()) {
                val name = declaration.name() ?: continue
                if (find.isNotEmpty() && !name.lowercase().contains(find)) continue
                val token = declaration.node.tokensPropres
                    .firstOrNull { it.kind == KtTokens.IDENTIFIER } ?: continue
                result.add(
                    SymbolSpaceKotlin(
                        name = name,
                        kind = kindOf(declaration),
                        uri = uri,
                        rangeName = RangeText(token.start, token.end),
                    ),
                )
            }
        }
        for (contribution in scan) {
            for (type in contribution.types) {
                if (find.isNotEmpty() && !type.nameSimple.lowercase().contains(find)) continue
                result.add(
                    SymbolSpaceKotlin(
                        name = type.nameSimple,
                        kind = kindOfType(type.kind),
                        uri = contribution.uri,
                        rangeName = null,
                    ),
                )
            }
            for (callable in contribution.callables + contribution.extensions) {
                val name = callable.name
                if (find.isNotEmpty() && !name.lowercase().contains(find)) continue
                result.add(
                    SymbolSpaceKotlin(
                        name = name,
                        kind = if (callable.isFunction) KindSymbolKotlin.FUNCTION else KindSymbolKotlin.PROPERTY,
                        uri = contribution.uri,
                        rangeName = callable.startName.takeIf { it >= 0 }
                            ?.let { RangeText(it, it + name.length) },
                    ),
                )
            }
        }
        return result.sortedWith(compareBy({ it.name }, { it.uri }))
    }

    /** Le genre neutre d'une déclaration typée du document. */
    private fun kindOf(declaration: KtDeclaration): KindSymbolKotlin = when (declaration) {
        is KtClass -> when (declaration.kindClass) {
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.CLASSE -> KindSymbolKotlin.CLASSE
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.INTERFACE -> KindSymbolKotlin.INTERFACE
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.ENUM -> KindSymbolKotlin.ENUM
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.OBJET -> KindSymbolKotlin.OBJET
        }
        is jo.codeide.lsp.kotlin.parse.kt.KtObject -> KindSymbolKotlin.OBJET
        is KtFunction -> KindSymbolKotlin.FUNCTION
        is KtProperty -> KindSymbolKotlin.PROPERTY
        is KtTypealias -> KindSymbolKotlin.TYPEALIAS
        else -> KindSymbolKotlin.CLASSE
    }

    /** Le genre neutre d'un type du scan (les classes Java → CLASSE). */
    private fun kindOfType(kind: KindTypeProject): KindSymbolKotlin = when (kind) {
        KindTypeProject.CLASSE, KindTypeProject.JAVA -> KindSymbolKotlin.CLASSE
        KindTypeProject.INTERFACE -> KindSymbolKotlin.INTERFACE
        KindTypeProject.ENUM -> KindSymbolKotlin.ENUM
        KindTypeProject.OBJET -> KindSymbolKotlin.OBJET
    }
}
