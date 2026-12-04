package jo.codeide.lsp.java.imports

import jo.codeide.lsp.java.tools.EditText

/**
 * Les éditions d'import DIFFÉRÉES (vague V-G — ADR 0031 (f),
 * `completionItem/resolve` réel : « calcul différé des gros edits ») :
 * quand le client sait RÉSOUDRE un item de complétion (capability
 * `resolveSupport`), l'insertion d'auto-import n'est plus calculée pour
 * CHAQUE item de la liste — elle l'est pour l'item CHOISI, au moment du
 * resolve, sur le texte COURANT.
 *
 * Les règles sont le MIROIR EXACT du calcul au moment de la liste
 * (`ServiceCompletion`, insertion d'import à l'ancre — fiche 029) :
 *  - déjà importé (exact ou `.*` du porteur) → AUCUNE édition ;
 *  - `java.lang` ou paquet COURANT du fichier → AUCUNE édition ;
 *  - type imbriqué (`$`) → AUCUNE édition (jamais importé directement) ;
 *  - sinon : insertion `import <fqn>;` (ou `import static <fqn>;`) au
 *    point d'ancrage — après le DERNIER import existant, sinon après la
 *    déclaration de paquet, sinon au début.
 *
 * Le balayage est PUREMENT LEXICAL (lignes `package`/`import`) : aucune
 * résolution, aucun verrou — le resolve d'un item ne se met jamais
 * derrière une compilation en vol.
 */
public object ImportsDifferes {

    /**
     * L'édition d'import d'un FQCN dans le texte COURANT du document.
     *
     * @param source le texte Java complet du document (au moment du resolve).
     * @param fqn le FQCN à importer (points ; type imbriqué `$` → null).
     * @param statique vrai pour un import STATIQUE (membre importé).
     * @return l'édition d'insertion, ou null si l'import est inutile
     *   (déjà présent, `java.lang`, paquet courant, imbriqué).
     */
    public fun edit(source: String, fqn: String, static: Boolean): EditText? {
        if (fqn.contains('$')) return null // imbriqué : jamais importé directement
        val pkgCurrent = pkgCurrent(source)
        val imports = importsPresents(source, static)
        if (static) {
            for (imported in imports) {
                if (imported == fqn) return null
                if (imported.endsWith(".*") && fqn.startsWith(imported.removeSuffix(".*") + ".")) return null
            }
        } else {
            val pkgType = fqn.substringBeforeLast('.')
            if (pkgType == pkgCurrent) return null
            if (pkgType == "java.lang") return null
            for (imported in imports) {
                if (imported == fqn) return null
                if (imported.endsWith(".*") && fqn.startsWith(imported.removeSuffix(".*") + ".")) return null
            }
        }
        val text = if (static) "import static $fqn;\n" else "import $fqn;\n"
        return EditText(offset = pointInsertion(source), length = 0, text = text)
    }

    /** Le paquet déclaré du fichier (balayage lexical de la ligne `package`). */
    private fun pkgCurrent(source: String): String? {
        for (line in source.lineSequence()) {
            val primer = line.trimStart()
            if (primer.startsWith("package ") && primer.contains(';')) {
                return primer.removePrefix("package ").substringBefore(';').trim().takeIf { it.isNotEmpty() }
            }
            if (primer.startsWith("import ") || primer.startsWith("class ") || primer.startsWith("public ")) break
        }
        return null
    }

    /** Les imports présents (statiques ou simples selon [statique]). */
    private fun importsPresents(source: String, static: Boolean): List<String> {
        val results = mutableListOf<String>()
        for (line in source.lineSequence()) {
            val primer = line.trimStart()
            if (primer.startsWith("import ")) {
                val reste = primer.removePrefix("import ").trimStart()
                val isStatic = reste.startsWith("static ")
                if (isStatic == static) {
                    val target = if (isStatic) reste.removePrefix("static ").trimStart() else reste
                    if (target.contains(';')) {
                        results.add(target.substringBefore(';').trim())
                    }
                }
            }
        }
        return results
    }

    /**
     * Le point d'insertion d'un import : après le DERNIER import existant
     * (complets ou en frappe), sinon après la déclaration de paquet, sinon
     * au début du fichier (même règle que l'ancre de la fiche 029).
     */
    private fun pointInsertion(source: String): Int {
        var position = 0
        var point = 0
        for (line in source.lineSequence()) {
            val primer = line.trimStart()
            if (primer.startsWith("package ")) {
                position += line.length + 1
                if (primer.contains(';')) point = position
                continue
            }
            if (primer.startsWith("import ") || primer.startsWith("import\t")) {
                position += line.length + 1
                point = position
                continue
            }
            break
        }
        return point
    }
}
