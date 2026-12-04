package jo.codeide.lsp.java.rename

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.tools.EditText

/**
 * Le service de renommage HONNÊTE (étage N5 — cahier fiche 061) : le
 * miroir moteur de `textDocument/prepareRename` et `textDocument/rename`.
 * La couche LSP4J et son cycle de vie complet arrivent à l'étage N8 —
 * les capacités, la négociation de forme et l'erreur typée vivent ICI,
 * prêtes à être branchées.
 *
 * Comportements clés (fiche 061, lot S0-b « rename honnête », I8) :
 *
 *  - `prepareRename` rend le placeholder EXACT et la plage EXACTE du
 *    jeton — le caret AU MILIEU du nom rend la plage du jeton ENTIER ;
 *  - `rename` sans cible REJETTE par [RenommageSansCible] (code
 *    RequestFailed -32803, message FR, `data` structuré avec le code
 *    machine « renommage.sansCible » et la position) — JAMAIS une
 *    édition vide silencieuse ;
 *  - le `WorkspaceEdit` rendu suit la forme NÉGOCIÉE : `changes`
 *    (héritée) quand le client n'annonce pas
 *    `workspace.workspaceEdit.documentChanges`, `documentChanges`
 *    versionnée quand il l'annonce — jamais les deux ;
 *  - l'édition versionnée porte la version COURANTE du document, celle
 *    posée par le didOpen ([ouvrirDocument]) — les fichiers balayés
 *    non ouverts portent une version null.
 *
 * Les COLLISIONS typées sont servies par [conflits] : le moteur calcule
 * et signale, le CLIENT décide (projection ModShowConflicts — dialogue
 * de décision utilisateur locale) ; [renommage] calcule toujours les
 * éditions (modèle serveur-calcule / client-applique, ADR 0014).
 *
 * **Régimes du moteur** (INTEGRATION-CODEIDE §3.3, option B) : le service
 * consomme un FOURNISSEUR `(chemin) -> MoteurJava?` — la forme FIGÉE
 * (constructeur de compatibilité) sert le moteur unique capturé à
 * initialize ; la forme VIVANTE résout le moteur du document RENOMMÉ par
 * le ROUTAGE fichier → module (fiche 047, relu à chaque requête : une
 * reconfiguration à chaud sert le nouveau moteur sans reconstruction du
 * service — le miroir des versions DID PAR le service survit aux sync).
 *
 * @param moteur le résolveur du moteur par chemin de document.
 * @param capacites les capacités d'édition d'espace de travail
 *   annoncées par le client à initialize (négociation de forme).
 */
public class ServiceRename(
    private val engine: (path: String) -> JavaEngine?,
    private val capabilities: CapsWorkspaceClient = CapsWorkspaceClient(),
) {

    /**
     * La forme FIGÉE (compatibilité des tests du cahier) : le moteur
     * unique sert toutes les requêtes.
     *
     * @param moteur le moteur hôte (phases du renommage).
     * @param capacites les capacités d'édition d'espace de travail
     *   annoncées par le client à initialize (négociation de forme).
     */
    public constructor(
        engine: JavaEngine,
        capabilities: CapsWorkspaceClient = CapsWorkspaceClient(),
    ) : this({ _ -> engine }, capabilities)

    /** Les versions courantes des documents ouverts (miroir didOpen). */
    private val versions = HashMap<String, Long>()

    /**
     * Ouvre un document (miroir moteur du `didOpen` LSP) : pose la
     * version courante portée par les éditions versionnées.
     *
     * @param uri l'URI du document ouvert.
     * @param version la version posée par le didOpen.
     */
    public fun openDocument(uri: String, version: Long) {
        versions[uri] = version
    }

    /**
     * Ferme un document (miroir moteur du `didClose` LSP) : la version
     * n'est plus connue.
     *
     * @param uri l'URI du document fermé.
     */
    public fun closeDocument(uri: String) {
        versions.remove(uri)
    }

    /**
     * `textDocument/prepareRename` (fiche 061) : le placeholder EXACT et
     * la plage EXACTE du jeton — le caret AU MILIEU du nom rend la plage
     * du jeton ENTIER (jamais `[caret, caret + longueur)` comme
     * l'ancien code).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset la position du caret.
     * @return la préparation { plage, placeholder }, ou null (mot-clé ou
     *   hors jeton renommable — le client n'ouvre pas la boîte de
     *   dialogue).
     */
    public fun prepareRename(path: String, source: String, offset: Int): PreparationRename? {
        val engine = engine(path) ?: return null
        // V-D3 (G-028) : une RESSOURCE Android au caret (`R.string.foo`)
        // se prépare pareil — le placeholder EXACT, la plage EXACTE du
        // jeton (celle du segment `<nom>`) ; un refus honnête (fichier,
        // styleable) ferme la boîte de dialogue.
        engine.targetRessourceA(path, source, offset)?.let { ressource ->
            if (ressource.refusal != null) return null
            return PreparationRename(ressource.token, ressource.name)
        }
        val target = engine.targetRenameA(path, source, offset) ?: return null
        val placeholder = try {
            if (target.token.startOffset in 0..source.length && target.token.endOffset <= source.length) {
                source.substring(target.token.startOffset, target.token.endOffset)
            } else {
                target.nameCurrent
            }
        } catch (_: Exception) {
            target.nameCurrent
        }
        return PreparationRename(target.token, placeholder)
    }

    /**
     * `textDocument/rename` (fiche 061) : les éditions du renommage
     * sous la forme NÉGOCIÉE — `changes` (héritée) ou `documentChanges`
     * versionnée, JAMAIS les deux.
     *
     * @param uri l'URI du document ouvert côté client (l'identité du
     *   tampon — les éditions du document courant voyagent sous CETTE
     *   URI ; les autres fichiers balayés sous `file://`).
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset la position du caret.
     * @param nouveauNom le nouveau nom.
     * @return l'édition d'espace de travail (forme négociée).
     * @throws RenommageSansCible si aucun symbole renommable ne vit au
     *   caret (erreur typée — jamais une édition vide silencieuse).
     */
    public fun rename(
        uri: String,
        path: String,
        source: String,
        offset: Int,
        newName: String,
    ): EditWorkspace {
        val engine = engine(path) ?: throw RenameWithoutTarget(positionSource(source, offset))

        // V-D3 (G-028) : le RENOMMAGE DE RESSOURCE — propagation code Java
        // (R.<type>.<nom>) ET XML (déclarations name=, références @type/,
        // @+type/, ?type/, data binding). Un refus honnête (fichier,
        // styleable) REJETE — jamais une édition vide silencieuse.
        val targetRessource = engine.targetRessourceA(path, source, offset)
        if (targetRessource != null) {
            if (targetRessource.refusal != null) {
                throw RenameWithoutTarget(positionSource(source, offset))
            }
            val perFile = engine.renameRessource(path, source, offset, newName)
            if (perFile.isEmpty()) {
                throw RenameWithoutTarget(positionSource(source, offset))
            }
            return formesNegociees(uri, path, perFile.mapValues { (_, edits) -> edits })
        }

        val target = engine.targetRenameA(path, source, offset)
            ?: throw RenameWithoutTarget(positionSource(source, offset))

        val perFile = engine.renameProject(path, source, offset)
        return formesNegociees(uri, path, perFile.mapValues { (_, occurrences) -> engine.editsRename(newName, occurrences) })
    }

    /**
     * La construction des FORMES NÉGOCIÉES (changes héritée ou
     * documentChanges versionnée) d'une map fichier → éditions : le
     * document courant voyage sous SON URI, les autres sous
     * `file://<chemin>` (convention du balayage).
     */
    private fun formesNegociees(
        uri: String,
        path: String,
        editsPerFile: Map<String, List<EditText>>,
    ): EditWorkspace {
        val pathCurrent = pathOfUri(uri)
        if (!capabilities.documentChanges) {
            // Forme héritée : URI → éditions (le client cel-lsp).
            val changes = LinkedHashMap<String, List<EditText>>()
            for ((file, edits) in editsPerFile) {
                val uriFile = if (file == pathCurrent) uri else uriOfFile(file)
                changes[uriFile] = edits
            }
            return EditWorkspace.formeChanges(changes)
        }

        // Forme versionnée : TextDocumentEdit par document, version
        // COURANTE du document ouvert (celle du didOpen), null sinon.
        val documentChanges = ArrayList<EditDocumentVersionnee>()
        for ((file, edits) in editsPerFile) {
            val uriFile = if (file == pathCurrent) uri else uriOfFile(file)
            documentChanges.add(
                EditDocumentVersionnee(
                    uri = uriFile,
                    version = versions[uriFile],
                    edits = edits,
                ),
            )
        }
        return EditWorkspace.formeDocumentChanges(documentChanges)
    }

    /**
     * `textDocument/prepareRename` D'UN DOCUMENT XML (complément de
     * catalogue — ADR 0032, « rename depuis un XML ») : la ressource au
     * caret (déclaration `name="…"` des values ou référence
     * `@&lt;type&gt;/&lt;nom&gt;`, `@+&lt;type&gt;/&lt;nom&gt;`,
     * `?&lt;type&gt;/&lt;nom&gt;`, `R.&lt;type&gt;.&lt;nom&gt;` du data binding) se
     * prépare comme depuis le code Java — placeholder EXACT, plage EXACTE
     * du segment `&lt;nom&gt;` ; un refus honnête (fichier, styleable)
     * ferme la boîte de dialogue.
     *
     * @param chemin le chemin DISQUE du document XML du module.
     * @param texte le texte XML complet (tampon ouvert).
     * @param offset la position du caret.
     * @return la préparation { plage, placeholder }, ou null.
     */
    public fun prepareRenameXml(path: String, text: String, offset: Int): PreparationRename? {
        val engine = engine(path) ?: return null
        engine.targetRessourceXmlA(path, text, offset)?.let { ressource ->
            if (ressource.refusal != null) return null
            return PreparationRename(ressource.token, ressource.name)
        }
        return null
    }

    /**
     * `textDocument/rename` D'UN DOCUMENT XML (ADR 0032) : la MÊME
     * propagation multi-fichiers que depuis le code Java (code Java par
     * bindings + XML du module), le document XML courant servi depuis son
     * TAMPON OUVERT — sous la forme NÉGOCIÉE (changes ou documentChanges
     * versionnée, jamais les deux).
     *
     * @param uri l'URI du document XML ouvert côté client.
     * @param chemin le chemin DISQUE du document XML du module.
     * @param texte le texte XML complet (tampon ouvert).
     * @param offset la position du caret.
     * @param nouveauNom le nouveau nom.
     * @return l'édition d'espace de travail (forme négociée).
     * @throws RenommageSansCible si aucune ressource renommable ne vit au
     *   caret (erreur typée — jamais une édition vide silencieuse).
     */
    public fun renameXml(
        uri: String,
        path: String,
        text: String,
        offset: Int,
        newName: String,
    ): EditWorkspace {
        val engine = engine(path) ?: throw RenameWithoutTarget(positionSource(text, offset))
        val target = engine.targetRessourceXmlA(path, text, offset)
        if (target == null || target.refusal != null) {
            throw RenameWithoutTarget(positionSource(text, offset))
        }
        val perFile = engine.renameRessourceXml(path, text, offset, newName)
        if (perFile.isEmpty()) {
            throw RenameWithoutTarget(positionSource(text, offset))
        }
        return formesNegociees(uri, path, perFile.mapValues { (_, edits) -> edits })
    }

    /**
     * Les COLLISIONS typées du renommage DEPUIS UN DOCUMENT XML (le
     * référentiel reste la source de vérité).
     *
     * @param chemin le chemin DISQUE du document XML du module.
     * @param texte le texte XML complet (tampon ouvert).
     * @param offset la position du caret.
     * @param nouveauNom le nouveau nom proposé.
     * @return les collisions typées (vide = renommage sûr).
     */
    public fun conflictsXml(
        path: String,
        text: String,
        offset: Int,
        newName: String,
    ): List<ConflictRename> {
        val engine = engine(path) ?: return emptyList()
        return engine.conflictsRessourceXml(path, text, offset, newName)
    }

    /**
     * Les COLLISIONS typées du renommage proposé (phase CONFLITS,
     * ADR 0014) : servies au client pour le dialogue de décision — le
     * moteur signale, le client décide.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset la position du caret.
     * @param nouveauNom le nouveau nom proposé.
     * @param suivreOverrides suivre les overrides (opt-in explicite).
     * @return les collisions typées (vide = renommage sûr).
     */
    public fun conflicts(
        path: String,
        source: String,
        offset: Int,
        newName: String,
        followOverrides: Boolean = false,
    ): List<ConflictRename> {
        val engine = engine(path) ?: return emptyList()
        // V-D3 (G-028) : les collisions typées d'une RESSOURCE (identifiant
        // invalide, nom déjà pris du même type — le référentiel tranche).
        val targetRessource = engine.targetRessourceA(path, source, offset)
        if (targetRessource != null) {
            return engine.conflictsRessource(path, source, offset, newName)
        }
        return engine.conflictsRename(path, source, offset, newName, followOverrides)
    }

    /**
     * L'APERÇU du renommage (preview = résultat, ADR 0014) : la source
     * d'UN fichier après application de ses éditions — la fonction est
     * PURE (application d'édits), le moteur n'y est que porteur : le
     * régime vivant résout le moteur DÉFAUT (toujours construisible),
     * l'aperçu est RENDU TEL QUEL si aucun moteur n'existe (honnête,
     * jamais une exception sur une fonction pure).
     *
     * @param source la source originale du fichier.
     * @param editions les éditions du renommage pour CE fichier.
     * @return la source previewée.
     */
    public fun preview(source: String, edits: List<EditText>): String =
        engine("")?.previewRename(source, edits) ?: source

    /**
     * La cible courante du renommage (diagnostic client : nom, genre,
     * clé structurelle, périmètre).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caret.
     * @return la cible, ou null.
     */
    public fun target(path: String, source: String, offset: Int): TargetRename? =
        engine(path)?.targetRenameA(path, source, offset)

    /**
     * La RESSOURCE au caret (V-D3 — G-028) : type R, nom, jeton et motif
     * de refus honnête — le diagnostic client du rename de ressource.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caret.
     * @return la cible ressource, ou null (caret hors R.<type>.<nom>).
     */
    public fun targetRessource(path: String, source: String, offset: Int): jo.codeide.lsp.java.rename.RenameRessources.TargetRessource? =
        engine(path)?.targetRessourceA(path, source, offset)

    // ------------------------------------------------------------------ //
    // Outils internes
    // ------------------------------------------------------------------ //

    /** Le chemin de fichier d'une URI `file://` (l'URI sinon). */
    private fun pathOfUri(uri: String): String =
        if (uri.startsWith("file://")) uri.removePrefix("file://") else uri

    /** L'URI d'un fichier balayé (convention `file://<chemin>`). */
    private fun uriOfFile(file: String): String = "file://$file"

    /** La position (ligne, caractère UTF-16, offset) d'un offset dans la source. */
    private fun positionSource(source: String, offset: Int): PositionSource {
        var line = 0
        var startLine = 0
        val bound = offset.coerceIn(0, source.length)
        for (i in 0 until bound) {
            if (source[i] == '\n') {
                line++
                startLine = i + 1
            }
        }
        return PositionSource(line, bound - startLine, bound)
    }
}
