// CodeIDE — occurrences PROUVÉES (module :kotlin, étage 4 vague 4a). Code
// NEUF jjoblab (clean-room — contrat : fiche 048 du cahier
// lsp-kotlin/docs/cahier-specifications-kotlin/ : le contrat S2 « references /
// documentHighlight / rename borné » du plan de stabilisation LSP §3.2,
// multi-fichiers par la PREUVE DE LIAISON — jamais de faux usage, jamais
// de faux renommage). Le germe de la vague 2e (occurrences périmètre
// document, sans preuve) demeure : la version prouvée vit à côté.
package jo.codeide.lsp.kotlin.session

import com.intellij.platform.syntax.SyntaxElementType
import java.nio.file.Files
import java.nio.file.Paths
import jo.codeide.lsp.kotlin.api.LocationKotlin
import jo.codeide.lsp.kotlin.api.KindHighlightingKotlin
import jo.codeide.lsp.kotlin.api.RangeRenamableKotlin
import jo.codeide.lsp.kotlin.api.HighlightingDocumentKotlin
import jo.codeide.lsp.kotlin.index.ViewCallables
import jo.codeide.lsp.kotlin.parse.TokenRaw
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.ParseurKotlin
import jo.codeide.lsp.kotlin.parse.kt.KtDirectiveImport
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.ContributionFile
import jo.codeide.lsp.kotlin.resolve.Couches
import jo.codeide.lsp.kotlin.resolve.StateScan
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.ModelProject
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import jo.codeide.lsp.kotlin.resolve.ViewJvmMembers
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le moteur des OCCURRENCES PROUVÉES (étage 4 — fiche 048) : la CIBLE sous
 * le point, puis chaque usage LIÉ — multi-fichiers (document courant,
 * documents ouverts, fichiers FERMÉS du scan re-parsés paresseusement à la
 * demande).
 *
 * ## La cible sous le point
 *
 * - le caret sur le NOM D'UNE DÉCLARATION : la déclaration visée (locale,
 * paramètre, membre — propriété de constructeur comprise —, appelable
 * top-level, type) ;
 * - le caret sur un USAGE NU : la cascade de portées — locale/paramètre
 * lié positionnellement (l'OMBRE la plus récente avant l'usage gagne),
 * membre nu par la PILE des this (le `proprietaireFqcn` du membre de la
 * couche prouve le déclarant), déclaration top-level du MÊME FICHIER
 * d'abord (ADR 0204 : la garde d'homonymie ne confond plus la cible avec
 * un homonyme du paquet), puis type du modèle (paquet préféré, nom
 * unique), import exact, appelable du paquet courant ;
 * - le caret sur un SÉLECTEUR QUALIFIÉ (`b.ouvrir()`) : le typage BORNÉ
 * du récepteur puis la CLÔTURE du type — le `proprietaireFqcn` du membre
 * doit désigner le déclarant de la cible ;
 * - le caret sur le MOT-CLÉ `fun`/`class` d'une déclaration : la
 *   DÉCLARATION ENGLOBANTE (ADR 0218, miroir du repli Android Studio) ;
 *   le curseur dans le CORPS ne vise RIEN (le corps n'est pas l'en-tête).
 *
 * ## La preuve de liaison d'un usage (le cœur conservateur)
 *
 * Un usage du nom dans un fichier F n'entre dans la liste QUE s'il y
 * RÉSOUT vers la cible : par IMPORT EXACT (le segment du chemin importé
 * est une référence à éditer ; un alias rend l'usage sous son ALIAS), par
 * MÊME PAQUET sans homonyme top-level local (l'homonyme local de F PRIME
 * — la copie fantôme du scan d'un document ouvert est naturellement écartée
 * par cette garde), par MÊME FICHIER déclarant, ou — pour les membres —
 * par le typage du récepteur / la pile des this. Une locale ombrageante,
 * un homonyme d'un autre paquet sans import, un sélecteur sans récepteur
 * démontrable restent HORS liste (D3 — jamais de faux usage).
 *
 * Le re-parse paresseux des fichiers FERMÉS est la décision d'architecture
 * de l'étage : le scan ne garde NI texte NI arbre (budget mémoire
 * appareil), la requête de navigation est PONCTUELLE (pas une frappe) —
 * chaque fichier candidat est lu (pré-filtre par contenu) puis parsé à la
 * demande, le coût est documenté au journal §5.
 */
internal object OccurrencesProuvees {

    // ------------------------------------------------------------------
    // Les genres de cible (la portée de la preuve de liaison).
    // ------------------------------------------------------------------

    /**
     * Le genre d'une cible d'occurrences — il décide de la PORTÉE de la
     * preuve de liaison (le fichier déclarant seul pour une locale, le
     * paquet et les imports pour un appelable, la clôture pour un membre).
     */
    internal enum class KindTarget {

        /** Une propriété LOCALE d'un corps de fonction (fichier déclarant). */
        LOCALE,

        /** Un paramètre de fonction (confiné au corps). */
        PARAMETER,

        /** Un membre de type (fonction, propriété, propriété de constructeur). */
        MEMBER,

        /** Une fonction ou propriété de premier niveau (paquet + imports). */
        CALLABLE_TOP,

        /** Un type déclaré : classe, interface, objet, enum, typealias. */
        TYPE,
    }

    /**
     * La CIBLE d'une requête d'occurrences : le symbole désigné sous le
     * point, avec tout ce que la preuve de liaison doit savoir de lui.
     *
     * @property nom le nom ÉCRIT de la cible ;
     * @property genre le genre (la portée de la preuve) ;
     * @property uriDeclarante l'URI du fichier portant la DÉCLARATION ;
     * @property plageNom la plage du NOM déclaré dans le fichier déclarant ;
     * @property paquet le paquet du fichier déclarant (`""` à la racine) ;
     * @property fqcnDeclarant pour un [GenreCible.MEMBRE] : le FQCN pointé
     * du type portant le membre (miroir de `MembreHerite.proprietaireFqcn`).
     */
    internal class Target(
        internal val name: String,
        internal val kind: KindTarget,
        internal val uriDeclaring: String,
        internal val rangeName: RangeText,
        internal val pkg: String,
        internal val fqcnDeclaring: String? = null,
    )

    // ------------------------------------------------------------------
    // Le montage : la matière par fichier (assemblé par la session, hors
    // verrou — les instantanés sont immuables).
    // ------------------------------------------------------------------

    /**
     * Le montage d'une requête d'occurrences : les documents OUVERTS (leurs
     * arbres vifs), les fichiers du SCAN non ouverts (re-parsés à la
     * demande), les contributions au modèle de symboles (ouvertes vives
     * PRIMANT leurs doublons scannés) et le guichet de classpath.
     *
     * @property documents les documents ouverts (URI → document, ordre
     * d'ouverture préservé par la liste des URI) ;
     * @property ordreDocuments les URI des documents ouverts, en ordre
     * d'ouverture ;
     * @property urisScan les URI des fichiers Kotlin `.kt`/`.kts` du scan
     * NON OUVERTS (les `.java` et les groupes synthétiques n'entrent pas :
     * le moteur Kotlin ne renomme pas le Java et les synthétiques n'ont pas
     * de source à éditer) ;
     * @property contributions les contributions au modèle (toutes — le
     * modèle global sert chaque fichier) ;
     * @property index la vue des appelables du classpath (`null` = guichet
     * muet) ;
     * @property vueJvm la vue JVM des membres (`null` = pas d'annuaire) ;
     * @property etatScan l'état du scan au consult.
     */
    internal class Assembly(
        private val documents: Map<String, DocumentOpened>,
        private val orderDocuments: List<String>,
        private val urisScan: List<String>,
        private val contributions: List<ContributionFile>,
        private val index: ViewCallables?,
        private val viewJvm: ViewJvmMembers?,
        private val stateScan: StateScan,
    ) {

        /** Le parseur des fichiers fermés (sans état). */
        private val parseur = ParseurKotlin()

        /** Le cache paresseux des arbres des fichiers fermés (null = illisible). */
        private val treesFermes = HashMap<String, KtFile?>()

        /** Le cache des textes des fichiers fermés (null = illisible). */
        private val textsFermes = HashMap<String, String?>()

        /** Le cache des univers par URI (un univers par fichier consulté). */
        private val universPerUri = HashMap<String, UniversPreuves?>()

        /** Le cache des liaisons par (URI, début de région). */
        private val linksPerRegion = HashMap<Pair<String, Int>, MarcheTypee.Link>()

        /**
         * Le MODÈLE GLOBAL des symboles (figé UNE fois — chaque univers le
         * partage ; seuls l'arbre et le paquet varient par fichier).
         */
        internal val model: ModelProject by lazy {
            val batisseur = ModelProject.Batisseur()
            for (contribution in contributions) batisseur.add(contribution)
            batisseur.figer()
        }

        /**
         * Rend l'ARBRE d'un fichier : l'arbre VIF du document ouvert (le
         * doublon scanné d'un document ouvert n'est JAMAIS servi), sinon le
         * re-parse paresseux du fichier du scan.
         *
         * @param uri l'URI du fichier ;
         * @return l'arbre ; `null` si le fichier est fermé ET illisible.
         */
        internal fun treeOf(uri: String): KtFile? {
            documents[uri]?.let { return it.tree }
            if (uri !in treesFermes) {
                val text = textOf(uri)
                treesFermes[uri] = text?.let { parseur.tree(it, uri.endsWith(".kts")) }
            }
            return treesFermes[uri]
        }

        /**
         * Rend le TEXTE d'un fichier : le texte vif du document ouvert,
         * sinon la lecture disque (mise en cache pour la requête).
         *
         * @param uri l'URI du fichier ;
         * @return le texte complet ; `null` si illisible (silence honnête).
         */
        internal fun textOf(uri: String): String? {
            documents[uri]?.let { return it.text }
            if (uri !in textsFermes) {
                textsFermes[uri] = lireFile(uri)
            }
            return textsFermes[uri]
        }

        /**
         * Rend l'UNIVERS DES PREUVES d'un fichier (paresseux, mémoïsé) :
         * le modèle GLOBAL partagé, l'arbre et le paquet DU FICHIER — la
         * matière du typage des récepteurs et des piles de CE fichier.
         *
         * @param uri l'URI du fichier ;
         * @return l'univers ; `null` si l'arbre est indisponible.
         */
        internal fun universOf(uri: String): UniversPreuves? {
            if (universPerUri.containsKey(uri)) return universPerUri[uri]
            val tree = treeOf(uri)
            val univers = tree?.let {
                UniversPreuves(
                    tree = it,
                    pkg = it.directivePackage()?.nameQualifie().orEmpty(),
                    model = model,
                    index = index,
                    stateScan = stateScan,
                    script = uri.endsWith(".kts"),
                    viewJvm = viewJvm,
                )
            }
            universPerUri[uri] = univers
            return univers
        }

        /**
         * Rend la LIAISON typée d'une position d'un fichier (paresseuse,
         * mémoïsée par région porteuse — miroir du montage de la complétion).
         *
         * @param uri l'URI du fichier ;
         * @param position l'offset de l'usage à lier ;
         * @return la liaison ; `null` sans univers.
         */
        internal fun linkA(uri: String, position: Int): MarcheTypee.Link? {
            val univers = universOf(uri) ?: return null
            val tree = treeOf(uri) ?: return null
            val key = uri to (regionContenant(tree.node, position)?.start ?: -1)
            return linksPerRegion.getOrPut(key) {
                MarcheTypee.Link(
                    tree = tree,
                    univers = univers,
                    region = regionContenant(tree.node, position),
                )
            }
        }

        /**
         * Les FICHIERS CANDIDATS contenant un nom, en ordre de visite : le
         * document courant, les autres documents ouverts (ordre d'ouverture),
         * puis les fichiers du scan non ouverts (ordre de marche) —
         * pré-filtrés par contenu (la navigation de types et les
         * implémentations s'y servent).
         *
         * @param nom le nom cherché dans le contenu ;
         * @param uriCourante l'URI du document consulté ;
         * @return les URI candidates, pré-filtrées.
         */
        internal fun filesPerContenu(name: String, uriCurrent: String): List<String> {
            val order = LinkedHashSet<String>()
            order.add(uriCurrent)
            for (uri in orderDocuments) order.add(uri)
            for (uri in urisScan) order.add(uri)
            return order.filter { uri -> textOf(uri)?.let { it.contains(name) } == true }
        }

        /**
         * Les FICHIERS CANDIDATS d'une cible, en ordre de visite : le
         * fichier DÉCLARANT d'abord (ses usages se lient par lui), le
         * document courant, les autres documents ouverts (ordre d'ouverture),
         * puis les fichiers du scan non ouverts (ordre de marche). Le
         * pré-filtre par contenu (le nom ou son alias potentiel doit vivre
         * dans le texte) épargne le re-parse des fichiers étrangers — le
         * déclarant est TOUJOURS candidat.
         *
         * @param cible la cible cherchée ;
         * @param uriCourante l'URI du document consulté ;
         * @return les URI candidates, pré-filtrées.
         */
        internal fun filesCandidates(target: Target, uriCurrent: String): List<String> {
            val order = LinkedHashSet<String>()
            order.add(target.uriDeclaring)
            order.add(uriCurrent)
            for (uri in orderDocuments) order.add(uri)
            for (uri in urisScan) order.add(uri)
            return order.filter { uri ->
                uri == target.uriDeclaring || textOf(uri)?.let { it.contains(target.name) } == true
            }
        }

        /** La lecture disque tolérante d'un fichier du scan (null si inaccessible). */
        private fun lireFile(uri: String): String? {
            return try {
                String(Files.readAllBytes(Paths.get(java.net.URI(uri))), Charsets.UTF_8)
            } catch (_: Exception) {
                null
            }
        }
    }

    // ------------------------------------------------------------------
    // Les entrées (appelées par la session, HORS verrou — le re-parse et
    // la lecture disque ne tiennent jamais le verrou, ADR 0212).
    // ------------------------------------------------------------------

    /**
     * Rend les RÉFÉRENCES PROUVÉES du symbole sous le point (fiche 048).
     *
     * @param document le document ouvert consulté ;
     * @param uri l'URI du document consulté ;
     * @param deplacement l'offset du caret ;
     * @param inclureDeclaration `true` pour la déclaration en tête ;
     * @param montage la matière de la preuve ;
     * @return les emplacements des usages liés (déclaration en tête si
     * demandée) ; liste vide sans cible prouvable.
     */
    internal fun references(
        document: DocumentOpened,
        uri: String,
        move: Int,
        includeDeclaration: Boolean,
        assembly: Assembly,
    ): List<LocationKotlin> {
        val target = targetSubPoint(document, uri, move, assembly) ?: return emptyList()
        val result = mutableListOf<LocationKotlin>()
        if (includeDeclaration) {
            result.add(LocationKotlin(uri = target.uriDeclaring, range = target.rangeName))
        }
        for (uriFile in assembly.filesCandidates(target, uri)) {
            result.addAll(usagesIn(uriFile, target, assembly))
        }
        return result
    }

    /**
     * Rend les SURLIGNAGES de document au point (fiche 048 :
     * documentHighlight — périmètre le document SEUL).
     *
     * @param document le document ouvert consulté ;
     * @param uri l'URI du document consulté ;
     * @param deplacement l'offset du caret ;
     * @param montage la matière de la preuve ;
     * @return les surlignages (déclaration ECRITURE en tête si le document
     * la porte, usages LECTURE en ordre du document) ; liste vide sans cible.
     */
    internal fun highlights(
        document: DocumentOpened,
        uri: String,
        move: Int,
        assembly: Assembly,
    ): List<HighlightingDocumentKotlin> {
        val target = targetSubPoint(document, uri, move, assembly) ?: return emptyList()
        val result = mutableListOf<HighlightingDocumentKotlin>()
        if (target.uriDeclaring == uri) {
            result.add(HighlightingDocumentKotlin(range = target.rangeName, kind = KindHighlightingKotlin.WRITE))
        }
        for (location in usagesIn(uri, target, assembly)) {
            result.add(HighlightingDocumentKotlin(range = location.range, kind = KindHighlightingKotlin.READ))
        }
        return result
    }

    /**
     * Rend la PLAGE RENOMMABLE sous le point (fiche 048 : prepareRename —
     * la plage de l'IDENTIFIANT sous le caret, pas celle de la déclaration :
     * le caret peut vivre sur un usage).
     *
     * @param document le document ouvert consulté ;
     * @param deplacement l'offset du caret ;
     * @param montage la matière de la preuve ;
     * @return la plage et son placeholder ; `null` hors identifiant ou sans
     * cible prouvable (jamais deviné).
     */
    internal fun rangeRenamable(
        document: DocumentOpened,
        move: Int,
        assembly: Assembly,
    ): RangeRenamableKotlin? {
        val token = tokenIdentifierA(document.tree.node, move) ?: return null
        if (targetSubPoint(document, "", move, assembly, token) == null) return null
        return RangeRenamableKotlin(
            range = RangeText(token.start, token.end),
            placeholder = token.text,
        )
    }

    /**
     * Rend les occurrences à ÉDITER du RENOMMAGE BORNÉ (fiche 048) : la
     * déclaration en tête puis chaque usage LIÉ — multi-fichiers, segments
     * d'import compris.
     *
     * @param document le document ouvert consulté ;
     * @param uri l'URI du document consulté ;
     * @param deplacement l'offset du caret ;
     * @param montage la matière de la preuve ;
     * @return les emplacements à éditer ; liste VIDE sans cible prouvée.
     */
    internal fun rename(
        document: DocumentOpened,
        uri: String,
        move: Int,
        assembly: Assembly,
    ): List<LocationKotlin> {
        return references(document, uri, move, includeDeclaration = true, assembly = assembly)
    }

    // ------------------------------------------------------------------
    // La cible sous le point.
    // ------------------------------------------------------------------

    /**
     * Résout la CIBLE sous le point : le site de déclaration désigné,
     * l'usage résolu par la cascade de portées, le sélecteur qualifié par
     * le typage du récepteur, ou le repli mot-clé ADR 0218.
     *
     * @param document le document consulté ;
     * @param uri l'URI du document (le repli mot-clé en a besoin pour la
     * cible du site — `""` quand seul l'identifiant intéresse l'appelant) ;
     * @param deplacement l'offset du caret ;
     * @param montage la matière de la preuve ;
     * @param identifiantConnu le jeton identifiant déjà calculé (réutilisé
     * par [plageRenommable] — évite la double marche) ;
     * @return la cible ; `null` sans cible prouvable (D3).
     */
    private fun targetSubPoint(
        document: DocumentOpened,
        uri: String,
        move: Int,
        assembly: Assembly,
        identifiantKnown: TokenRaw? = null,
    ): Target? {
        val tree = document.tree
        val pkg = tree.directivePackage()?.nameQualifie().orEmpty()
        val sites = sitesDeclaration(tree)

        // 1. L'IDENTIFIANT sous le caret : le site de déclaration désigné
        // d'abord, puis la cascade de portées de l'usage.
        val identifiant = identifiantKnown ?: tokenIdentifierA(tree.node, move)
        if (identifiant != null) {
            val auSite = sites
                .filter { it.rangeName.start == identifiant.start && it.rangeName.end == identifiant.end }
                .minByOrNull { it.node.end - it.node.start }
            if (auSite != null) return targetOfSite(auSite, uri, pkg)
            return targetOfLUsage(tree, uri, pkg, sites, identifiant, assembly)
        }

        // 2. Le repli MOT-CLÉ (ADR 0218) : la déclaration englobante dont
        // l'EN-TÊTE couvre le caret — le mot-clé de déclaration vit dans
        // l'en-tête, jamais dans le corps.
        val tokenWordKey = tokenWordKeyDeclarationA(tree.node, move) ?: return null
        val englobante = sites
            .filter { site ->
                site.node.start <= tokenWordKey.start && tokenWordKey.end <= site.node.end &&
                    tokenWordKey.start < startOfBody(site.node)
            }
            .minByOrNull { it.node.end - it.node.start }
            ?: return null
        return targetOfSite(englobante, uri, pkg)
    }

    /**
     * La cible d'un USAGE NU (la cascade de portées — chaque étape prouve
     * ou passe la main, jamais ne devine).
     */
    private fun targetOfLUsage(
        tree: KtFile,
        uri: String,
        pkg: String,
        sites: List<Site>,
        identifiant: TokenRaw,
        assembly: Assembly,
    ): Target? {
        val name = identifiant.text

        // 1. La LOCALE / le PARAMÈTRE lié positionnellement (l'ombre la plus
        // récente avant l'usage gagne) — l'ombrage est la preuve.
        val liee = declarationLocaleLiee(tree, identifiant.start, name)
        if (liee != null) return targetOfSite(liee, uri, pkg)

        // 2. Le MEMBRE NU de la pile des this (le proprietaireFqcn prouve
        // le déclarant — propriété de constructeur comprise, ADR 0206).
        val univers = assembly.universOf(uri)
        if (univers != null) {
            val link = assembly.linkA(uri, identifiant.start)
            if (link != null) {
                val member = Couches.aPosition(tree, univers, link, identifiant.start).member(name)
                if (member != null) {
                    return targetMember(name, member.ownerFqcn, assembly)
                }
            }
        }

        // 3. La déclaration TOP-LEVEL du MÊME FICHIER (ADR 0204 : la garde
        // d'homonymie ne confond plus la cible avec un homonyme du paquet).
        val topOfFile = sites.firstOrNull { it.container == Container.TOP && it.name == name }
        if (topOfFile != null) return targetOfSite(topOfFile, uri, pkg)

        // 4. Le TYPE du modèle (paquet préféré, nom globalement unique).
        val type = assembly.model.typePerNameSimple(name, pkg)
        if (type != null) {
            return targetType(type.nameSimple, type.fqcn, type.uri, assembly)
        }

        // 5. L'import EXACT : un type du PROJET sous le chemin importé (un
        // import de bibliothèque ne se renomme pas ici — silence, D3).
        for (directive in tree.imports()) {
            if (directive.isJoker()) continue
            val path = directive.nameQualifie() ?: continue
            if (path.substringAfterLast('.') != name && directive.alias() != name) continue
            monteTypeOfPath(path, assembly)?.let { return it }
        }

        // 6. L'APPELABLE de premier niveau du PAQUET courant.
        val callable = assembly.model.callables(name, pkg).firstOrNull()
        if (callable != null) {
            return targetAppele(name, callable.pkgSource, callable.uri, assembly)
        }
        return null
    }

    /** La cible d'un site de déclaration (le genre porte la portée de preuve). */
    private fun targetOfSite(site: Site, uri: String, pkg: String): Target? {
        val fqcnEnglobant = (listOf(pkg) + site.path).filter { it.isNotEmpty() }.joinToString(".")
        return when {
            site.isType -> Target(
                name = site.name,
                kind = KindTarget.TYPE,
                uriDeclaring = uri,
                rangeName = site.rangeName,
                pkg = pkg,
                fqcnDeclaring = if (fqcnEnglobant.isEmpty()) site.name else "$fqcnEnglobant.${site.name}",
            )
            site.container == Container.PRIMAIRE && site.withValVar -> Target(
                // Une PROPRIÉTÉ DE CONSTRUCTEUR : le déclarant est la
                // CLASSE PORTEUSE (le chemin des englobants, SANS le nom
                // du membre — miroir de MembreHerite.proprietaireFqcn).
                name = site.name,
                kind = KindTarget.MEMBER,
                uriDeclaring = uri,
                rangeName = site.rangeName,
                pkg = pkg,
                fqcnDeclaring = fqcnEnglobant.takeIf { it.isNotEmpty() },
            )
            site.container == Container.BODY_CLASS -> Target(
                // Un MEMBRE du corps : le déclarant est la classe porteuse.
                name = site.name,
                kind = KindTarget.MEMBER,
                uriDeclaring = uri,
                rangeName = site.rangeName,
                pkg = pkg,
                fqcnDeclaring = fqcnEnglobant.takeIf { it.isNotEmpty() },
            )
            site.container == Container.PRIMAIRE -> Target(
                // Paramètre NU du constructeur primaire : la portée de
                // construction (la liaison ne le lie pas — usages perdus,
                // jamais faux ; pas couvert par la fiche, D3 assumé).
                name = site.name,
                kind = KindTarget.PARAMETER,
                uriDeclaring = uri,
                rangeName = site.rangeName,
                pkg = pkg,
            )
            site.container == Container.BLOC -> Target(
                // Une déclaration dans un bloc de fonction (locale — une
                // fonction locale y vit pareil : preuve positionnelle).
                name = site.name,
                kind = KindTarget.LOCALE,
                uriDeclaring = uri,
                rangeName = site.rangeName,
                pkg = pkg,
            )
            site.container == Container.PARAMETERS -> Target(
                name = site.name,
                kind = KindTarget.PARAMETER,
                uriDeclaring = uri,
                rangeName = site.rangeName,
                pkg = pkg,
            )
            else -> Target(
                name = site.name,
                kind = KindTarget.CALLABLE_TOP,
                uriDeclaring = uri,
                rangeName = site.rangeName,
                pkg = pkg,
            )
        }
    }

    /**
     * La cible d'un MEMBRE prouvé par son FQCN déclarant : la déclaration
     * se CHERCHE dans le fichier porteur du type (l'arbre vif du document
     * ouvert, sinon le re-parse du fichier du scan) — sans plage trouvée,
     * la cible n'existe pas (un renommage sans déclaration serait un
     * renommage partiel : 0 conflit manqué exige mieux, D3).
     */
    private fun targetMember(name: String, fqcnDeclaring: String, assembly: Assembly): Target? {
        val type = assembly.model.type(fqcnDeclaring) ?: return null
        val uriDeclaring = type.uri ?: return null
        val tree = assembly.treeOf(uriDeclaring) ?: return null
        val pkg = tree.directivePackage()?.nameQualifie().orEmpty()
        val rangeName = siteMemberOf(tree, pkg, fqcnDeclaring, name) ?: return null
        return Target(
            name = name,
            kind = KindTarget.MEMBER,
            uriDeclaring = uriDeclaring,
            rangeName = rangeName,
            pkg = pkg,
            fqcnDeclaring = fqcnDeclaring,
        )
    }

    /** La cible d'un TYPE par nom simple + FQCN + URI déclarante. */
    private fun targetType(name: String, fqcn: String, uri: String?, assembly: Assembly): Target? {
        if (uri == null) return null
        val tree = assembly.treeOf(uri) ?: return null
        val pkg = tree.directivePackage()?.nameQualifie().orEmpty()
        val rangeName = siteTypeOf(tree, fqcn) ?: return null
        return Target(
            name = name,
            kind = KindTarget.TYPE,
            uriDeclaring = uri,
            rangeName = rangeName,
            pkg = pkg,
            fqcnDeclaring = fqcn,
        )
    }

    /** La cible d'un APPELABLE top-level (paquet source + URI déclarante). */
    private fun targetAppele(name: String, pkg: String, uri: String, assembly: Assembly): Target? {
        val tree = assembly.treeOf(uri) ?: return null
        val site = sitesDeclaration(tree)
            .firstOrNull { it.container == Container.TOP && it.name == name } ?: return null
        return Target(
            name = name,
            kind = KindTarget.CALLABLE_TOP,
            uriDeclaring = uri,
            rangeName = site.rangeName,
            pkg = pkg,
        )
    }

    /** La cible du type du modèle porté par un chemin importé (étape 5). */
    private fun monteTypeOfPath(path: String, assembly: Assembly): Target? {
        val type = assembly.model.type(path) ?: return null
        return targetType(type.nameSimple, type.fqcn, type.uri, assembly)
    }

    // ------------------------------------------------------------------
    // Les usages liés d'un fichier.
    // ------------------------------------------------------------------

    /**
     * Rend les USAGES LIÉS de la cible dans UN fichier (la preuve de
     * liaison par genre de cible).
     *
     * @param uriFichier l'URI du fichier candidat ;
     * @param cible la cible cherchée ;
     * @param montage la matière de la preuve ;
     * @return les emplacements des usages liés, en ordre du document.
     */
    private fun usagesIn(uriFile: String, target: Target, assembly: Assembly): List<LocationKotlin> {
        val tree = assembly.treeOf(uriFile) ?: return emptyList()
        val isDeclaring = uriFile == target.uriDeclaring
        val pkgF = tree.directivePackage()?.nameQualifie().orEmpty()

        // L'import EXACT de la cible dans ce fichier (alias compris) — le
        // segment du chemin importé est une référence à éditer.
        val pathTarget = when (target.kind) {
            KindTarget.TYPE -> target.fqcnDeclaring ?: target.name
            KindTarget.CALLABLE_TOP -> if (target.pkg.isEmpty()) target.name else "${target.pkg}.${target.name}"
            else -> null
        }
        val importExact = pathTarget?.let { path ->
            tree.imports().firstOrNull { directive ->
                !directive.isJoker() && directive.nameQualifie() == path
            }
        }
        val alias = importExact?.alias()

        // Les noms cherchés : le nom de la cible, et l'ALIAS sous lequel le
        // fichier l'importe (les usages d'alias sont des usages liés).
        val namesCherches = mutableSetOf(target.name)
        if (alias != null) namesCherches.add(alias)

        val usages = collectUsages(tree, namesCherches)
        val result = mutableListOf<LocationKotlin>()

        // La DIRECTIVE d'import exacte : le segment du chemin (le nom) est
        // une référence à éditer — miroir IntelliJ (le renommage liste
        // aussi l'import à renommer).
        if (importExact != null) {
            segmentImported(importExact, target.name)?.let { range ->
                result.add(LocationKotlin(uri = uriFile, range = range))
            }
        }

        when (target.kind) {
            KindTarget.LOCALE, KindTarget.PARAMETER -> {
                if (!isDeclaring) return result
                for (usage in usages) {
                    if (usage.isSelector || usage.inType) continue
                    val liee = declarationLocaleLiee(tree, usage.start, target.name)
                    if (liee != null && liee.rangeName == target.rangeName) {
                        result.add(locationOf(uriFile, usage))
                    }
                }
            }
            KindTarget.MEMBER -> {
                val univers = assembly.universOf(uriFile)
                if (univers == null) return result
                // La garde d'HOMONYMIE DÉCLARANTE : un fichier qui DÉCLARE
                // lui-même ce membre (même fqcn déclarant) lie ses usages à
                // SA déclaration — la COPIE FANTÔME du scan d'un document
                // ouvert (URI distincte, même contenu) est écartée ainsi,
                // miroir de la garde top-level des appelables et des types.
                if (!isDeclaring &&
                    siteMemberOf(tree, pkgF, target.fqcnDeclaring.orEmpty(), target.name) != null
                ) {
                    return result
                }
                for (usage in usages) {
                    if (usage.isSelector) {
                        // Le sélecteur QUALIFIÉ : le typage du récepteur puis
                        // la clôture — le proprietaireFqcn désigne le déclarant.
                        val qualifie = usage.qualifie ?: continue
                        val receiver = qualifie.children.firstOrNull() ?: continue
                        val link = assembly.linkA(uriFile, receiver.start) ?: continue
                        val type = TypingBound.typeOfLexpression(receiver, univers, link)
                        if (type is TypeValue.Project) {
                            val member = univers.clotureOf(type.type)?.member(target.name)
                            if (member != null && member.ownerFqcn == target.fqcnDeclaring) {
                                result.add(locationOf(uriFile, usage))
                            }
                        }
                    } else {
                        // L'usage NU : la PILE des this à la position — le
                        // proprietaireFqcn du membre de la couche.
                        val link = assembly.linkA(uriFile, usage.start) ?: continue
                        val member = Couches.aPosition(tree, univers, link, usage.start)
                            .member(usage.text)
                        if (member != null && member.ownerFqcn == target.fqcnDeclaring) {
                            result.add(locationOf(uriFile, usage))
                        }
                    }
                }
            }
            KindTarget.CALLABLE_TOP -> {
                val visible = isDeclaring ||
                    importExact != null ||
                    visiblePerPkg(tree, target, assembly, findTypes = false)
                if (visible) {
                    for (usage in usages) {
                        if (usage.isSelector || usage.inType) continue
                        if (alias != null && usage.text == target.name && !isDeclaring) continue
                        if (alias == null && usage.text != target.name) continue
                        result.add(locationOf(uriFile, usage))
                    }
                }
            }
            KindTarget.TYPE -> {
                val visible = isDeclaring ||
                    importExact != null ||
                    visiblePerPkg(tree, target, assembly, findTypes = true)
                if (visible) {
                    for (usage in usages) {
                        if (usage.isSelector) continue
                        if (alias != null && usage.text == target.name && !isDeclaring) continue
                        if (alias == null && usage.text != target.name) continue
                        result.add(locationOf(uriFile, usage))
                    }
                }
            }
        }
        return result.sortedBy { it.range.start }
    }

    /**
     * Le nom est-il VISIBLE PAR PAQUET dans le fichier : même paquet que
     * la cible SANS homonyme top-level local de la même famille, ou JOKER
     * porteur unique (l'ambiguïté de jokers rend le silence — deux jokers
     * porteurs du même nom ne prouvent rien, D3).
     *
     * @param arbre l'arbre du fichier de l'usage ;
     * @param cible la cible cherchée ;
     * @param montage la matière (le modèle) ;
     * @param chercherTypes `true` pour la famille des TYPES, `false` pour
     * celle des APPELABLES (les familles ne se masquent pas entre elles).
     */
    private fun visiblePerPkg(tree: KtFile, target: Target, assembly: Assembly, findTypes: Boolean): Boolean {
        val pkgF = tree.directivePackage()?.nameQualifie().orEmpty()
        val homonymeLocal = homonymeTopLevel(tree, target.name, findTypes)
        if (pkgF == target.pkg && !homonymeLocal) return true

        // Les JOKERS porteurs : les jokers dont le paquet rend le nom visible
        // (un appelable ou un type du modèle y vit) — exactement UN porteur
        // qui est le paquet de la cible prouve, sinon silence.
        val jokers = tree.imports().filter { it.isJoker() }.mapNotNull { it.nameQualifie() }
        if (jokers.isEmpty()) return false
        val holders = jokers.filter { pkgJ ->
            if (findTypes) {
                assembly.model.typePerNameSimple(target.name, pkgJ) != null
            } else {
                assembly.model.callables(target.name, pkgJ).isNotEmpty()
            }
        }
        return holders.size == 1 && holders.single() == target.pkg && !homonymeLocal
    }

    /**
     * Le fichier porte-t-il un HOMONYME top-level de la même famille (la
     * déclaration locale du fichier PRIME — l'usage désigne ELLE).
     */
    private fun homonymeTopLevel(tree: KtFile, name: String, findTypes: Boolean): Boolean {
        for (site in sitesDeclaration(tree)) {
            if (site.container != Container.TOP || site.name != name) continue
            if (findTypes == site.isType) return true
        }
        return false
    }

    /**
     * La PLAGE du SEGMENT importé d'une directive : le dernier segment du
     * chemin (`outils.triple` → la plage de `triple`) — la référence à
     * éditer au renommage, jamais l'alias (miroir IntelliJ).
     */
    private fun segmentImported(directive: KtDirectiveImport, name: String): RangeText? {
        val path = directive.firstChildOfKind(KtNodeTypes.DOT_QUALIFIED_EXPRESSION)
            ?: directive.firstChildOfKind(KtNodeTypes.REFERENCE_EXPRESSION)
            ?: return null
        val segments = collectUsagesTree(path, setOf(name))
        return segments.lastOrNull()?.let { RangeText(it.start, it.end) }
    }

    /** L'emplacement d'un usage candidat. */
    private fun locationOf(uri: String, usage: Usage): LocationKotlin =
        LocationKotlin(uri = uri, range = RangeText(usage.start, usage.end))

    // ------------------------------------------------------------------
    // Les marches de l'arbre.
    // ------------------------------------------------------------------

    /** Le conteneur d'un site (la portée de sa preuve). */
    private enum class Container {
        /** Premier niveau du fichier (ou du bloc d'un script). */
        TOP,

        /** Corps de classe (membre). */
        BODY_CLASS,

        /** Bloc de fonction (locale). */
        BLOC,

        /** Liste de paramètres d'une fonction. */
        PARAMETERS,

        /** Constructeur primaire (paramètre, propriété de constructeur). */
        PRIMAIRE,
    }

    /**
     * Un SITE de déclaration : toute déclaration nommée du document, avec
     * son conteneur, son chemin de types englobants et sa PORTÉE (le bloc
     * d'une locale, la fonction d'un paramètre — la preuve positionnelle
     * s'y joue).
     */
    private class Site(
        internal val node: NodeTree,
        internal val kindNode: SyntaxElementType,
        internal val name: String,
        internal val rangeName: RangeText,
        internal val container: Container,
        internal val path: List<String>,
        internal val withValVar: Boolean,
        internal val portee: NodeTree?,
    ) {

        /** Le site déclare-t-il un TYPE (classe, objet, enum, typealias). */
        internal val isType: Boolean =
            kindNode == KtNodeTypes.CLASS ||
                kindNode == KtNodeTypes.OBJECT_DECLARATION ||
                kindNode == KtNodeTypes.TYPEALIAS
    }

    /**
     * Collecte TOUS les sites de déclaration d'un document (marche
     * récursive — premier niveau, membres, imbriqués, locales, paramètres).
     *
     * La PORTÉE suit la marche : le BLOC d'une locale (elle y vit jusqu'à
     * sa fin), la FUN d'un paramètre (il vit dans tout son corps) — les
     * paramètres de LAMBDA n'ont pas de FUN porteuse (portée `null` : la
     * preuve positionnelle ne les lie pas, D3 assumé).
     *
     * @param arbre la racine du document ;
     * @return les sites en ordre du document.
     */
    private fun sitesDeclaration(tree: KtFile): List<Site> {
        val result = mutableListOf<Site>()
        val root = tree.node
        val holders: List<NodeTree> =
            root.children.firstOrNull { it.kind == KtNodeTypes.SCRIPT }
                ?.children?.firstOrNull { it.kind == KtNodeTypes.BLOCK }?.children
                ?: root.children

        fun nameOf(node: NodeTree): String? =
            node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text

        fun walk(
            node: NodeTree,
            container: Container,
            path: List<String>,
            inPrimaire: Boolean,
            portee: NodeTree?,
        ) {
            val isDeclaration = node.kind in FabriqueKinds.DECLARATIONS
            val isParameter = node.kind == KtNodeTypes.VALUE_PARAMETER
            if (isDeclaration || isParameter) {
                val name = nameOf(node)
                if (name != null) {
                    val range = node.tokensPropres
                        .firstOrNull { it.kind == KtTokens.IDENTIFIER }
                        ?.let { RangeText(it.start, it.end) }
                    if (range != null) {
                        val containerSite = when {
                            isParameter && inPrimaire -> Container.PRIMAIRE
                            isParameter -> Container.PARAMETERS
                            else -> container
                        }
                        result.add(
                            Site(
                                node = node,
                                kindNode = node.kind,
                                name = name,
                                rangeName = range,
                                container = containerSite,
                                path = path,
                                withValVar = node.tokensPropres.any {
                                    it.kind == KtTokens.VAL_KEYWORD || it.kind == KtTokens.VAR_KEYWORD
                                },
                                portee = portee,
                            ),
                        )
                    }
                }
                // Un type déclaré ouvre un CHEMIN pour ses membres — le
                // constructeur PRIMAIRE (explicite ou liste directe) y
                // entre, le corps de classe aussi. Un type TRONQUÉ sans
                // nom n'ouvre pas de chemin (ses membres restent au
                // chemin courant — jamais faux).
                if (isDeclaration &&
                    (node.kind == KtNodeTypes.CLASS || node.kind == KtNodeTypes.OBJECT_DECLARATION)
                ) {
                    val pathSomeMembers = if (name != null) path + name else path
                    for (child in node.children) {
                        val primaire = child.kind == KtNodeTypes.PRIMARY_CONSTRUCTOR ||
                            child.kind == KtNodeTypes.VALUE_PARAMETER_LIST
                        walk(
                            child,
                            if (child.kind == KtNodeTypes.CLASS_BODY) Container.BODY_CLASS else container,
                            pathSomeMembers,
                            primaire,
                            portee,
                        )
                    }
                    return
                }
            }
            for (child in node.children) {
                val containerChild = when (child.kind) {
                    KtNodeTypes.CLASS_BODY -> Container.BODY_CLASS
                    // Un BLOC rencontré en cours de marche est TOUJOURS un
                    // CORPS (de fonction, de lambda, de contrôle) — le bloc
                    // RACINE d'un script vit à part : ses declarations sont
                    // exposées au niveau TOP par les porteurs (jamais par
                    // ici, la marche n'y descend pas).
                    KtNodeTypes.BLOCK -> Container.BLOC
                    else -> container
                }
                val porteeChild = when {
                    // Les paramètres directs d'une FUN vivent dans TOUT son
                    // corps — la FUN porteuse est leur portée.
                    node.kind == KtNodeTypes.FUN &&
                        child.kind == KtNodeTypes.VALUE_PARAMETER_LIST -> node
                    // Les déclarations d'un BLOC y vivent jusqu'à sa fin.
                    child.kind == KtNodeTypes.BLOCK && containerChild == Container.BLOC -> child
                    else -> portee
                }
                walk(
                    child,
                    containerChild,
                    path,
                    inPrimaire || child.kind == KtNodeTypes.PRIMARY_CONSTRUCTOR,
                    porteeChild,
                )
            }
        }
        for (holder in holders) {
            if (holder.kind == KtNodeTypes.PACKAGE_DIRECTIVE || holder.kind == KtNodeTypes.IMPORT_LIST) continue
            walk(holder, Container.TOP, emptyList(), false, null)
        }
        return result
    }

    /**
     * Le SITE du membre d'un type (recherche par FQCN déclarant + nom) —
     * le corps de classe ET le constructeur primaire (`val`/`var`).
     */
    internal fun siteMemberOf(tree: KtFile, pkg: String, fqcnDeclaring: String, name: String): RangeText? {
        for (site in sitesDeclaration(tree)) {
            if (site.name != name) continue
            if (site.container != Container.BODY_CLASS && site.container != Container.PRIMAIRE) continue
            if (site.container == Container.PRIMAIRE && !site.withValVar) continue
            val fqcnSite = (listOf(pkg) + site.path).filter { it.isNotEmpty() }.joinToString(".")
            if (fqcnSite == fqcnDeclaring) return site.rangeName
        }
        return null
    }

    /** Le SITE du type déclaré par FQCN (la plage de son nom). */
    private fun siteTypeOf(tree: KtFile, fqcn: String): RangeText? {
        val pkg = tree.directivePackage()?.nameQualifie().orEmpty()
        for (site in sitesDeclaration(tree)) {
            if (!site.isType || site.container != Container.TOP && site.container != Container.BODY_CLASS) continue
            val fqcnSite = (listOf(pkg) + site.path + site.name)
                .filter { it.isNotEmpty() }
                .joinToString(".")
            if (fqcnSite == fqcn) return site.rangeName
        }
        return null
    }

    /**
     * La LOCALE ou le PARAMÈTRE lié à une position (la résolution
     * positionnelle — miroir de `MarcheTypee.Liaison` : le site doit ÊTRE
     * EN PORTÉE à la position — sa FUN pour un paramètre, son BLOC pour
     * une locale — et déclaré AVANT elle ; le plus RÉCEMMENT DÉCLARÉ
     * gagne, l'ombre interne comprise. Les paramètres NUS du constructeur
     * primaire ne lient pas (ils relèvent du membre).
     *
     * @param arbre la racine du document ;
     * @param position l'offset de l'usage ;
     * @param nom le nom lié cherché ;
     * @return le site de la déclaration liée ; `null` si aucune portée locale
     * ne porte le nom à cette position.
     */
    private fun declarationLocaleLiee(tree: KtFile, position: Int, name: String): Site? {
        return sitesDeclaration(tree)
            .filter { site ->
                (site.container == Container.PARAMETERS || site.container == Container.BLOC) &&
                    site.name == name &&
                    site.node.end <= position &&
                    site.portee != null &&
                    site.portee.start <= position && position <= site.portee.end
            }
            .maxByOrNull { it.node.end }
    }

    /** Un usage candidat collecté par la marche des références. */
    private class Usage(
        internal val start: Int,
        internal val end: Int,
        internal val text: String,
        internal val isSelector: Boolean,
        internal val qualifie: NodeTree?,
        internal val inType: Boolean,
    )

    /**
     * Collecte les USAGES CANDIDATS d'un document : les références des noms
     * cherchés (les directives d'import et de package EXCLUES — le segment
     * d'import se prouve à part), avec leurs drapeaux de preuve.
     *
     * @param arbre la racine du document ;
     * @param noms les noms cherchés (le nom de la cible et son alias) ;
     * @return les usages en ordre du document.
     */
    private fun collectUsages(tree: KtFile, names: Set<String>): List<Usage> {
        val result = mutableListOf<Usage>()
        walkUsages(tree.node, names, inType = false, result)
        return result
    }

    /** La marche des références d'un sous-arbre (segment d'import compris). */
    private fun collectUsagesTree(root: NodeTree, names: Set<String>): List<Usage> {
        val result = mutableListOf<Usage>()
        walkUsages(root, names, inType = false, result)
        return result
    }

    /**
     * La marche des usages : une REFERENCE_EXPRESSION du nom cherché est
     * candidate ; le DERNIER segment d'un qualifié (`b.ouvrir()`) porte le
     * drapeau sélecteur (sa preuve passe par le typage du récepteur), les
     * références sous TYPE_REFERENCE portent le drapeau de type.
     */
    private fun walkUsages(
        node: NodeTree,
        names: Set<String>,
        inType: Boolean,
        result: MutableList<Usage>,
    ) {
        when (node.kind) {
            KtNodeTypes.PACKAGE_DIRECTIVE, KtNodeTypes.IMPORT_LIST, KtNodeTypes.IMPORT_DIRECTIVE -> return
            KtNodeTypes.TYPE_REFERENCE -> {
                for (child in node.children) walkUsages(child, names, true, result)
                return
            }
            KtNodeTypes.DOT_QUALIFIED_EXPRESSION, KtNodeTypes.SAFE_ACCESS_EXPRESSION -> {
                val receiver = node.children.firstOrNull()
                val selector = node.children.lastOrNull()
                if (receiver != null && selector != null && receiver !== selector) {
                    walkUsages(receiver, names, inType, result)
                    placeSelector(selector, node, names, inType, result)
                    // Les arguments du sélecteur appelé se marchent aussi.
                    if (selector.kind == KtNodeTypes.CALL_EXPRESSION) {
                        for (child in selector.children) {
                            if (child.kind == KtNodeTypes.REFERENCE_EXPRESSION) continue
                            walkUsages(child, names, inType, result)
                        }
                    }
                    return
                }
            }
            else -> Unit
        }
        if (node.kind == KtNodeTypes.REFERENCE_EXPRESSION) {
            val text = node.textCanonique
            if (text in names) {
                result.add(
                    Usage(
                        start = node.start,
                        end = node.end,
                        text = text,
                        isSelector = false,
                        qualifie = null,
                        inType = inType,
                    ),
                )
            }
            return
        }
        for (child in node.children) walkUsages(child, names, inType, result)
    }

    /** Pose le drapeau SÉLECTEUR sur la référence du dernier segment. */
    private fun placeSelector(
        selector: NodeTree,
        qualifie: NodeTree,
        names: Set<String>,
        inType: Boolean,
        result: MutableList<Usage>,
    ) {
        when (selector.kind) {
            KtNodeTypes.REFERENCE_EXPRESSION -> {
                val text = selector.textCanonique
                if (text in names) {
                    result.add(
                        Usage(
                            start = selector.start,
                            end = selector.end,
                            text = text,
                            isSelector = true,
                            qualifie = qualifie,
                            inType = inType,
                        ),
                    )
                }
            }
            KtNodeTypes.CALL_EXPRESSION -> {
                val callee = selector.children.firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                if (callee != null) {
                    val text = callee.textCanonique
                    if (text in names) {
                        result.add(
                            Usage(
                                start = callee.start,
                                end = callee.end,
                                text = text,
                                isSelector = true,
                                qualifie = qualifie,
                                inType = inType,
                            ),
                        )
                    }
                }
            }
            else -> Unit
        }
    }

    // ------------------------------------------------------------------
    // Les jetons sous le caret.
    // ------------------------------------------------------------------

    /** Les genres de nœuds qui sont des déclarations nommées (miroir FabriqueKt). */
    private object FabriqueKinds {
        internal val DECLARATIONS: Set<SyntaxElementType> = setOf(
            KtNodeTypes.CLASS,
            KtNodeTypes.OBJECT_DECLARATION,
            KtNodeTypes.FUN,
            KtNodeTypes.PROPERTY,
            KtNodeTypes.TYPEALIAS,
            KtNodeTypes.ENUM_ENTRY,
        )
    }

    /** Le jeton IDENTIFIER qui contient l'offset du caret (ou `null`). */
    private fun tokenIdentifierA(root: NodeTree, move: Int): TokenRaw? {
        var found: TokenRaw? = null
        fun walk(node: NodeTree) {
            for (token in node.tokensPropres) {
                if (token.kind == KtTokens.IDENTIFIER && token.start <= move && move < token.end) {
                    found = token
                }
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /**
     * Le jeton MOT-CLÉ DE DÉCLARATION sous le caret (ADR 0218) : `fun`,
     * `class`, `interface`, `object`, `val`, `var`, `typealias` — le
     * vocabulaire des en-têtes de déclaration.
     */
    private fun tokenWordKeyDeclarationA(root: NodeTree, move: Int): TokenRaw? {
        val wordsKeys = setOf(
            KtTokens.FUN_MODIFIER,
            KtTokens.CLASS_KEYWORD,
            KtTokens.INTERFACE_KEYWORD,
            KtTokens.OBJECT_KEYWORD,
            KtTokens.VAL_KEYWORD,
            KtTokens.VAR_KEYWORD,
            KtTokens.TYPE_ALIAS_KEYWORD,
        )
        var found: TokenRaw? = null
        fun walk(node: NodeTree) {
            for (token in node.tokensPropres) {
                if (token.kind in wordsKeys && token.start <= move && move < token.end) {
                    found = token
                }
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /**
     * Le DÉBUT DU CORPS d'une déclaration (BLOCK d'une fonction, CLASS_BODY
     * d'un type) — l'EN-TÊTE vit avant ; une déclaration sans corps est
     * toute en-tête (corps d'expression compris).
     */
    private fun startOfBody(node: NodeTree): Int {
        val body = node.children.firstOrNull {
            it.kind == KtNodeTypes.BLOCK || it.kind == KtNodeTypes.CLASS_BODY
        }
        return body?.start ?: node.end
    }

    /**
     * La RÉGION contenant un point : la plus profonde déclaration de
     * fonction ou de propriété (miroir de la complétion — la liaison y vit).
     */
    private fun regionContenant(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.FUN || node.kind == KtNodeTypes.PROPERTY) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }
}
