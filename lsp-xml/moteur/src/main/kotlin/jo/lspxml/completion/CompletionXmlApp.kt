package jo.lspxml.completion

import jo.lspxml.api.KindCompletionXml
import jo.lspxml.api.ProposalCompletionXml
import jo.lspxml.context.Context

/**
 * Complétion du genre XML_APP (XP12, plan de stabilisation LSP §3.3
 * S2 — « genres étendus … res/xml ») : fichiers de CONFIGURATION
 * d'application — `appwidget-provider` (widgets), `shortcuts`
 * (raccourcis launcher), `paths` (FileProvider), sécurité réseau
 * (`network-security-config`), règles de sauvegarde
 * (`data-extraction-rules`, `full-backup-content`).
 *
 * Catalogue FIXE par la documentation (motif XE5). Particularité :
 * ces familles vivent sous DES espaces de noms hétérogènes —
 * `android:` (appwidget, shortcuts), SANS préfixe (FileProvider,
 * sécurité réseau, sauvegardes) — les attributs portent leur nom
 * COMPLET comme les contributeurs voisins. Conservateur (X4) :
 * racine inconnue du catalogue = silence (un `res/xml` peut porter
 * n'importe quelle config personnalisée — ne rien inventer).
 */
internal object CompletionXmlApp {
    /** Racines de configuration connues (nom → détail). */
    private val BALISES: Map<String, String> =
        mapOf(
            "appwidget-provider" to "fournisseur de widget (minWidth, initialLayout…)",
            "shortcuts" to "raccourcis du launcher (shortcut → intent)",
            "shortcut" to "raccourci (shortcutId, shortcutShortLabel)",
            "intent" to "intention lancée par le raccourci (action, targetClass)",
            "paths" to "chemins partagés du FileProvider (meta-data)",
            "files-path" to "chemin interne (Context.getFilesDir)",
            "cache-path" to "chemin cache (Context.getCacheDir)",
            "external-path" to "racine du stockage externe",
            "external-files-path" to "fichiers externes de l'application",
            "external-cache-path" to "cache externe de l'application",
            "external-media-path" to "média externe de l'application (API 21)",
            "network-security-config" to "configuration de sécurité réseau (API 24)",
            "base-config" to "règles par défaut de l'application",
            "domain-config" to "règles par domaine (API 24)",
            "domain" to "domaine couvert (name)",
            "trust-anchors" to "ancres de confiance (certificats)",
            "certificates" to "certificat épinglé (src)",
            "debug-overrides" to "dérogations en mode debug",
            "data-extraction-rules" to "règles de sauvegarde/transfert (API 31)",
            "cloud-backup" to "règles de sauvegarde cloud",
            "device-transfer" to "règles de transfert d'appareil",
            "include" to "chemin INCLUS (domain, path)",
            "exclude" to "chemin EXCLU (domain, path)",
            "full-backup-content" to "règles de sauvegarde historiques (API 23)",
        )

    /** Enfants ADMISSIBLES selon le parent (null = racine du fichier). */
    private val CHILDREN: Map<String, List<String>> =
        mapOf(
            "shortcuts" to listOf("shortcut"),
            "shortcut" to listOf("intent"),
            "paths" to listOf(
                "files-path", "cache-path", "external-path", "external-files-path",
                "external-cache-path", "external-media-path",
            ),
            "network-security-config" to listOf("base-config", "domain-config", "debug-overrides"),
            "base-config" to listOf("trust-anchors"),
            "domain-config" to listOf("domain", "trust-anchors"),
            "trust-anchors" to listOf("certificates"),
            "data-extraction-rules" to listOf("cloud-backup", "device-transfer", "include", "exclude"),
            "cloud-backup" to listOf("include", "exclude"),
            "device-transfer" to listOf("include", "exclude"),
            "full-backup-content" to listOf("include", "exclude"),
        )

    /**
     * Racines LÉGALES d'un `res/xml` — les autres entrées de
     * [BALISES] ne vivent que comme enfants (shortcut, paths…).
     */
    private val ROOTS: Set<String> =
        setOf(
            "appwidget-provider", "shortcuts", "paths", "network-security-config",
            "data-extraction-rules", "full-backup-content",
        )

    /** Attributs d'un chemin FileProvider (SANS préfixe de namespace). */
    private val ATTRIBUTES_PATH: List<Pair<String, String>> =
        listOf(
            "name" to "nom du chemin (référencé dans les URI)",
            "path" to "sous-chemin partagé (vide = racine)",
        )

    /** Attributs d'une règle de sauvegarde include/exclude. */
    private val ATTRIBUTES_SAUVEGARDE: List<Pair<String, String>> =
        listOf(
            "domain" to "domaine : root, database, sharedpref, external, file, device_root…",
            "path" to "chemin visé dans le domaine",
            "requireFlags" to "drapeaux requis (clientSideEncryption, deviceToDeviceTransfer)",
        )

    /** Attributs PAR BALISE (nom complet → détail court). */
    private val ATTRIBUTES: Map<String, List<Pair<String, String>>> =
        mapOf(
            "appwidget-provider" to listOf(
                "android:minWidth" to "largeur minimale (dp)",
                "android:minHeight" to "hauteur minimale (dp)",
                "android:minResizeWidth" to "largeur minimale redimensionnable",
                "android:minResizeHeight" to "hauteur minimale redimensionnable",
                "android:maxResizeWidth" to "largeur maximale redimensionnable (API 31)",
                "android:maxResizeHeight" to "hauteur maximale redimensionnable (API 31)",
                "android:targetCellWidth" to "largeur cible en cellules (API 31)",
                "android:targetCellHeight" to "hauteur cible en cellules (API 31)",
                "android:updatePeriodMillis" to "période de mise à jour (ms, min 1800000)",
                "android:initialLayout" to "layout affiché à l'ajout (@layout/…)",
                "android:previewImage" to "aperçu du sélecteur (@drawable/…)",
                "android:previewLayout" to "layout d'aperçu (API 31)",
                "android:configure" to "activité de configuration (FQN)",
                "android:resizeMode" to "redimension : horizontal, vertical, none",
                "android:widgetCategory" to "emplacement : home_screen, searchbox",
                "android:description" to "description accessible (API 31)",
            ),
            "shortcut" to listOf(
                "android:shortcutId" to "identifiant stable du raccourci",
                "android:shortcutShortLabel" to "libellé court (@string/…)",
                "android:shortcutLongLabel" to "libellé long (@string/…)",
                "android:shortcutDisabledMessage" to "message si désactivé",
                "android:icon" to "icône du raccourci (@drawable/…)",
                "android:enabled" to "activé",
            ),
            "intent" to listOf(
                "android:action" to "action (android.intent.action.…)",
                "android:data" to "donnée (URI)",
                "android:mimeType" to "type MIME",
                "android:targetPackage" to "paquet cible",
                "android:targetClass" to "classe cible (FQN)",
            ),
            "files-path" to ATTRIBUTES_PATH,
            "cache-path" to ATTRIBUTES_PATH,
            "external-path" to ATTRIBUTES_PATH,
            "external-files-path" to ATTRIBUTES_PATH,
            "external-cache-path" to ATTRIBUTES_PATH,
            "external-media-path" to ATTRIBUTES_PATH,
            "base-config" to listOf(
                "cleartextTrafficPermitted" to "HTTP en clair autorisé (true/false)",
            ),
            "domain-config" to listOf(
                "cleartextTrafficPermitted" to "HTTP en clair autorisé (true/false)",
            ),
            "domain" to listOf("name" to "nom du domaine couvert"),
            "certificates" to listOf(
                "src" to "certificat (@raw/…, @system, @user ou ressource)",
                "overridePins" to "épingles DOMINANTES substituées (true/false)",
            ),
            "include" to ATTRIBUTES_SAUVEGARDE,
            "exclude" to ATTRIBUTES_SAUVEGARDE,
        )

    /** Énumérations des attributs CONNUS (nom local → valeurs). */
    private val ENUMERATIONS: Map<String, List<String>> =
        mapOf(
            "resizeMode" to listOf("none", "horizontal", "vertical"),
            "widgetCategory" to listOf("home_screen", "searchbox"),
            "cleartextTrafficPermitted" to listOf("true", "false"),
            "overridePins" to listOf("true", "false"),
            "enabled" to listOf("true", "false"),
        )

    /**
     * Complétion du NOM DE BALISE — racine de config connue ou enfant
     * du parent connu (X4 : racine inconnue = silence — une config
     * personnalisée n'est pas devinable).
     */
    internal fun balises(context: Context.NameOfBalise): List<ProposalCompletionXml> {
        val parent = context.parent
        val admissibles =
            when {
                parent == null -> BALISES.keys.filter { it in ROOTS }.sorted()

                CHILDREN.containsKey(parent.name) -> CHILDREN.getValue(parent.name)

                else -> return emptyList()
            }
        val prefix = context.prefixTape
        val proposals = mutableListOf<ProposalCompletionXml>()
        for (name in admissibles) {
            if (prefix.isEmpty() || name.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.BALISE,
                        detail = BALISES[name],
                        textTri = RankingXml.keyTri(RankingXml.rankBalise(name), name),
                    ),
                )
            }
        }
        return proposals.sortedBy { it.textTri }
    }

    /**
     * Complétion du NOM D'ATTRIBUT — PAR BALISE, déclarations xmlns:
     * en frappe de préfixe.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
     * sont les RÉGIMES distincts (xmlns en frappe, balise inconnue) —
     * chacun porte sa décision de silence X4.
     */
    @Suppress("ReturnCount")
    internal fun attributes(context: Context.NameAttribute): List<ProposalCompletionXml> {
        val prefix = context.prefixTape
        if (CompletionXml.frappeOfDeclarationXmlns(prefix)) {
            return CompletionXml.attributesXmlns(prefix)
        }
        val element = context.element ?: return emptyList()
        val candidates = ATTRIBUTES[element.name] ?: return emptyList()
        val proposals = mutableListOf<ProposalCompletionXml>()
        for ((name, detail) in candidates) {
            if (CompletionXml.mappingPrefix(prefix, name)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.ATTRIBUTE,
                        detail = detail,
                        textTri = RankingXml.keyTri(RankingXml.rankAttribute(name), name),
                    ),
                )
            }
        }
        return proposals.sortedBy { it.textTri }
    }

    /** Complétion de VALEUR — énumérations de configuration connues. */
    internal fun values(context: Context.Value): List<ProposalCompletionXml> {
        val values = ENUMERATIONS[context.attribute.substringAfter(':')] ?: return emptyList()
        val prefix = context.prefixTape
        return values
            .filter { prefix.isEmpty() || it.startsWith(prefix) }
            .map { name ->
                ProposalCompletionXml(
                    label = name,
                    kind = KindCompletionXml.VALUE_ENUM,
                    detail = "enum",
                    textTri = RankingXml.keyTri(RankingXml.RANK_VALUE, name),
                )
            }
    }
}
