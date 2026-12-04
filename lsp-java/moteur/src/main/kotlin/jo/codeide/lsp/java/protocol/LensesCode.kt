package jo.codeide.lsp.java.protocol

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.java.JavaEngine
import org.eclipse.lsp4j.CodeLens
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.Range

/**
 * Les lentilles de code (étage N8 — cahier fiche 058 : `codeLens` +
 * `resolveCodeLens`) : une lentille PAR DÉCLARATION (la classe et chacune
 * de ses méthodes), le RESOLVE paresseux portant la commande de comptage
 * de références.
 *
 * **Contrats verrouillés par la fiche** :
 *  - « exactement 2 lenses (une par déclaration : classe + méthode) » —
 *    les CHAMPS n'en portent PAS (le montage CLBase : classe + méthode
 *    `utilise` = 2) ;
 *  - « la lens brute n'a PAS encore de commande (resolve paresseux) » ;
 *  - la lens RÉSOLUE porte une commande dont le titre est EXACTEMENT « 0
 *    référence » / « 1 référence » (singulier/pluriel français) ;
 *  - le comptage EXCLUT la déclaration et BALAYE l'overlay des documents
 *    ouverts PUIS le disque (« l'appel `b.utilise(3)` du fichier non
 *    ouvert est compté ») — le balayage complet du moteur N4
 *    ([MoteurJava.referencesParBalayageComplet]) est ce chemin : il
 *    traverse les racines sources ET consulte les tampons vivants ;
 *  - les requêtes sont bornées (resolve en 10 s max — tenu par
 *    construction sur les corpus du cahier).
 *
 * Le comptage passe par le BALAYAGE COMPLET (l'oracle N4) et non par
 * l'index QueryExecutor : la fiche verrouille le décompte MULTI-FICHIERS
 * du fichier non ouvert, l'écart moteur de l'index (parité stricte
 * §10.4, fiche 054 : « références » rend 1) ne doit PAS atteindre le
 * compteur de lentilles — deux contrats différents, deux chemins
 * différents, assumés.
 *
 * @param moteur le moteur hôte.
 * @param etats le magasin des documents ouverts (overlay vivant).
 */
public class LensesCode(
    private val engine: JavaEngine,
    private val states: StatesDocuments,
) {

    /** Une lentille brute (plage + clé de comptage, SANS commande). */
    private data class LensInternal(
        val uri: String,
        val range: Range,
        val offsetTarget: Int,
    )

    /**
     * Les lentilles brutes d'un document (fiche 058 : « exactement 2 »
     * sur le montage CLBase — une par déclaration de TYPE ou de MÉTHODE ;
     * les champs n'en portent pas).
     *
     * @param uri l'URI du document.
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @return les lentilles SANS commande (resolve paresseux).
     */
    public fun lenses(uri: String, path: String, source: String): List<CodeLens> {
        val internal = compute(uri, path, source)
        return internal.map { internal ->
            CodeLens(internal.range).also { lens ->
                // Clé de résolution transportée dans data : le resolve
                // retrouve le document et l'offset de comptage sans
                // re-parser quoi que ce soit.
                lens.data = mapOf(
                    "uri" to internal.uri,
                    "offset" to internal.offsetTarget,
                )
            }
        }
    }

    /**
     * Résout une lentille : compte les références de la déclaration
     * (balayage complet — overlay ouvert PUIS disque, déclaration
     * EXCLUE) et pose la commande au titre contractuel.
     *
     * @param lentille la lentille brute rendue par [lentilles].
     * @return la lentille résolue (commande « N référence(s) »).
     */
    public fun resolve(lens: CodeLens): CodeLens {
        // Le data arrive en JsonObject (fil JSON-RPC) OU en Map (appel
        // direct in-process) — les helpers servent les deux.
        val uri = fieldDataChain(lens.data, "uri")
        val offset = fieldDataInteger(lens.data, "offset")
        if (uri == null || offset == null) {
            lens.command = Command(LspConverter.titleCounterReferences(0), "", emptyList())
            return lens
        }
        val snapshot = states.snapshot(uri)
        val text = snapshot?.text
            ?: runCatching { Files.readString(Path.of(uri.removePrefix("file://"))) }.getOrNull()
            ?: ""
        val path = LspConverter.pathOfUri(uri) ?: uri
        val usages = engine.referencesPerScanComplet(path, text, offset)
        val counter = usages.count { !it.isDeclaration }
        lens.command = Command(
            LspConverter.titleCounterReferences(counter),
            "",
            emptyList(),
        )
        lens.data = null
        return lens
    }

    /** Le calcul des lentilles internes d'un document. */
    private fun compute(uri: String, path: String, source: String): List<LensInternal> {
        val internal = ArrayList<LensInternal>()
        val tree = engine.resolveUnit(path, source, generateCode = false)?.tree ?: return internal
        val types = tree.types ?: return internal
        val map = LspConverter.map(source)
        for (type in types) {
            val nameType = String(type.name)
            val rangeNameType = rangeToken(nameType, type.declarationSourceStart, type.declarationSourceEnd, source)
            if (rangeNameType != null) {
                internal.add(
                    LensInternal(
                        uri = uri,
                        range = map.range(rangeNameType),
                        offsetTarget = rangeNameType.startOffset,
                    ),
                )
            }
            type.methods?.forEach { method ->
                if (method.isConstructor) return@forEach // pas de lentille sur les constructeurs
                val name = String(method.selector)
                val end = method.declarationSourceEnd.takeIf { it > 0 }
                    ?: (method.declarationSourceStart + name.length)
                val rangeName = rangeToken(name, method.declarationSourceStart, end, source)
                if (rangeName != null) {
                    internal.add(
                        LensInternal(
                            uri = uri,
                            range = map.range(rangeName),
                            offsetTarget = rangeName.startOffset,
                        ),
                    )
                }
            }
        }
        return internal
    }

    /**
     * La plage du JETON nom (même approche que [SymbolesDocument] : le
     * premier identifiant ÉGAL au nom dans la fenêtre de la déclaration).
     */
    private fun rangeToken(name: String, startWindow: Int, endWindow: Int, source: String): jo.codeide.lsp.java.diagnostics.TextRange? {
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
                    return jo.codeide.lsp.java.diagnostics.TextRange(start + index, start + j)
                }
                index = j
            } else {
                index++
            }
        }
        return null
    }
}
