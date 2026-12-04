package jo.codeide.lsp.java.protocol

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.diagnostics.TextRange
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.Range

/**
 * Les symboles de document (étage N8 — cahier fiche 054 :
 * `documentSymbol`) : la structure hiérarchique d'une unité — types au
 * premier niveau, leurs membres (champs, méthodes, constructeurs) et les
 * types imbriqués en enfants.
 *
 * Le contrat de la fiche : « 1 symbole au premier niveau (la classe T) ;
 * au moins 2 enfants ; un enfant nommé “a” » — la FORME hiérarchique
 * `DocumentSymbol` (plage de la déclaration entière, plage de sélection
 * sur le JETON nom).
 *
 * La lecture est RÉSILIENTE par construction : l'arbre ecj en recovery
 * (source cassée) rend ce qui est parsable — chaque membre est extrait
 * indépendamment, un nœud fautif n'annule jamais ses frères (convention
 * de [jo.codeide.lsp.java.internal.LectureAst.VisiteurResilient],
 * appliquée ici par parcours direct et garde par membre).
 *
 * @param moteur le moteur hôte (arbre résolu du cache de parse).
 */
public class SymbolsDocument(private val engine: JavaEngine) {

    /**
     * Les symboles hiérarchiques d'un document.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @return les symboles du premier niveau (les types de l'unité), les
     *   membres en enfants ; liste VIDE honnête si l'arbre est absent
     *   (convention I9 — jamais null, jamais d'exception).
     */
    public fun symbols(path: String, source: String): List<DocumentSymbol> {
        val tree = engine.resolveUnit(path, source, generateCode = false)?.tree ?: return emptyList()
        val types = tree.types ?: return emptyList()
        return types.mapNotNull { type -> symbolOf(type, source) }
    }

    /**
     * Le symbole d'une déclaration de type (récursif — les membres et les
     * types imbriqués deviennent les enfants).
     *
     * @param type la déclaration de type ecj.
     * @param source le texte source du document.
     * @return le symbole, ou null si le nom est introuvable dans le texte
     *   (nœud en recovery — la fiche « fuite des classes imbriquées » 032
     *   a verrouillé l'honnêteté : pas de symbole plutôt qu'un faux).
     */
    private fun symbolOf(type: TypeDeclaration, source: String): DocumentSymbol? {
        val name = String(type.name)
        val rangeName = rangeToken(name, type.declarationSourceStart, type.declarationSourceEnd, source)
            ?: return null
        val symbol = DocumentSymbol()
        symbol.name = name
        symbol.kind = kindOf(name, type, source)
        symbol.range = range(
            type.declarationSourceStart,
            declarationSourceEnd(type, source),
            source,
        )
        symbol.selectionRange = rangeName

        val children = ArrayList<DocumentSymbol>()

        // Champs (fiche 054 : le champ « total » est un enfant de T).
        type.fields?.forEach { field ->
            symbolOfField(field, source)?.let { children.add(it) }
        }

        // Méthodes et constructeurs (fiche 054 : la méthode « a » est un
        // enfant de T).
        type.methods?.forEach { method ->
            symbolOfMethod(method, source)?.let { children.add(it) }
        }

        // Types imbriqués (récursion).
        type.memberTypes?.forEach { nested ->
            symbolOf(nested, source)?.let { children.add(it) }
        }

        symbol.children = children
        return symbol
    }

    /** Le symbole d'un champ. */
    private fun symbolOfField(field: FieldDeclaration, source: String): DocumentSymbol? {
        val name = String(field.name)
        val end = field.declarationSourceEnd.takeIf { it > 0 } ?: (field.declarationSourceStart + name.length)
        val rangeName = rangeToken(name, field.declarationSourceStart, end, source) ?: return null
        val symbol = DocumentSymbol()
        symbol.name = name
        symbol.kind = SymbolKind.Field
        symbol.range = range(field.declarationSourceStart, end, source)
        symbol.selectionRange = rangeName
        return symbol
    }

    /** Le symbole d'une méthode ou d'un constructeur. */
    private fun symbolOfMethod(method: AbstractMethodDeclaration, source: String): DocumentSymbol? {
        val name = if (method.isConstructor) {
            // Le constructeur porte le nom de la classe (sélecteur vide
            // chez ecj pour les constructeurs).
            nameClassOf(method, source) ?: return null
        } else {
            String(method.selector)
        }
        val end = method.declarationSourceEnd.takeIf { it > 0 }
            ?: (method.declarationSourceStart + name.length)
        val rangeName = rangeToken(name, method.declarationSourceStart, end, source) ?: return null
        val symbol = DocumentSymbol()
        symbol.name = name
        symbol.kind = if (method.isConstructor) SymbolKind.Constructor else SymbolKind.Method
        symbol.range = range(method.declarationSourceStart, end, source)
        symbol.selectionRange = rangeName
        symbol.children = emptyList()
        return symbol
    }

    /** Le nom de la classe propriétaire d'une méthode (constructeurs). */
    private fun nameClassOf(method: AbstractMethodDeclaration, source: String): String? {
        // La classe déclarante précède la déclaration dans le texte : le
        // premier identifiant avant « ( » sur la ligne du sélecteur. Le
        // parent est accessible par le scope — mais en recovery le scope
        // peut manquer : repli lexical sur le texte.
        val start = method.declarationSourceStart
        val limit = minOf(start + 200, source.length)
        val window = source.substring(start, limit)
        val egal = window.indexOf('(')
        if (egal <= 0) return null
        val head = window.substring(0, egal).trim()
        return head.substringAfterLast(' ').takeIf { it.isNotBlank() && it.all { c -> c.isJavaIdentifierPart() } }
    }

    /**
     * Le genre LSP d'un type selon le MOT-CLÉ déclarant : le texte entre
     * le début de la déclaration et le jeton nom contient exactement l'un
     * des mots-clés de nature (les modificateurs précèdent, le mot-clé
     * précède immédiatement le nom). Le champ `kind` d'ecj n'est pas
     * visible hors de son paquet — la lecture lexicale est le contrat
     * HONNÊTE (et le même que [SymbolesEspace]).
     */
    private fun kindOf(name: String, type: TypeDeclaration, source: String): SymbolKind {
        val start = type.declarationSourceStart.coerceIn(0, source.length)
        val endName = source.indexOf(name, start)
        if (endName < 0) return SymbolKind.Class
        val head = source.substring(start, endName)
        return when {
            head.contains(Regex("""(\b|\s)interface\s*$""")) -> SymbolKind.Interface
            head.contains(Regex("""@?interface\s*$""")) -> SymbolKind.Interface
            head.contains(Regex("""\benum\s*$""")) -> SymbolKind.Enum
            head.contains(Regex("""\brecord\s*$""")) -> SymbolKind.Struct
            else -> SymbolKind.Class
        }
    }

    /** La fin de déclaration BORNEE au texte (sourceEnd peut déborder en recovery). */
    private fun declarationSourceEnd(type: TypeDeclaration, source: String): Int =
        type.declarationSourceEnd.coerceAtMost(source.length).coerceAtLeast(type.declarationSourceStart)

    /** La plage LSP d'un couple d'offsets. */
    private fun range(start: Int, end: Int, source: String): Range =
        LspConverter.map(source).range(TextRange(start, end))

    /**
     * La plage du JETON nom : recherche du premier identifiant ÉGAL au nom
     * dans la fenêtre de la déclaration (l'approche « plageJeton » de
     * [jo.codeide.lsp.java.hierarchy.ServiceHierarchies] — les
     * modificateurs et annotations précèdent le nom, on ne devine jamais
     * sa position).
     */
    private fun rangeToken(name: String, startWindow: Int, endWindow: Int, source: String): org.eclipse.lsp4j.Range? {
        val start = startWindow.coerceIn(0, source.length)
        val end = endWindow.coerceIn(start, source.length)
        val window = source.substring(start, end)
        var index = 0
        while (index < window.length) {
            val c = window[index]
            if (c.isJavaIdentifierStart()) {
                var j = index + 1
                while (j < window.length && window[j].isJavaIdentifierPart()) j++
                if (window.substring(index, j) == name) {
                    return range(start + index, start + j, source)
                }
                index = j
            } else {
                index++
            }
        }
        return null
    }
}
