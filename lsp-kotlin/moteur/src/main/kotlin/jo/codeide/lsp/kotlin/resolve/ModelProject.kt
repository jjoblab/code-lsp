// CodeIDE — modèle de symboles du PROJET pour la résolution (module :kotlin,
// étage 2 vague 2a — socle de résolution). Code NEUF jjoblab (clean-room —
// contrat : fiches 017/022/006 du cahier lsp-kotlin/docs/cahier-specifications-kotlin/
// + ADR 0105/0106 ; les zones NOYAU anciennes resolve/ et diagnostics/ sont
// en lecture interdite R9.1 — ce modèle est écrit cahier en main).
package jo.codeide.lsp.kotlin.resolve

import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le genre d'un TYPE du projet (Kotlin ou Java — la source Java nourrit le
 * même modèle, fiche 022 : « le volet Java couvre les POJO »).
 */
internal enum class KindTypeProject {

    /** `class` Kotlin. */
    CLASSE,

    /** `interface` Kotlin. */
    INTERFACE,

    /** `enum class` Kotlin — les membres implicites n'y sont jamais prouvables absents. */
    ENUM,

    /** `object` Kotlin nommé (compagnon compris). */
    OBJET,

    /** Classe JAVA du projet (POJO, bac…). */
    JAVA,
}

/**
 * Un TYPE du projet : classe, interface, enum, objet Kotlin ou classe Java —
 * la matière des preuves d'absence sur récepteur PROJET (fiche 022 : un
 * sélecteur dont le récepteur est un type DU PROJET sans héritage écrit
 * porte un jeu de membres COMPLET — déclarés + implicites de Any/Object).
 *
 * Le modèle est CONSERVATEUR par construction : ce qui n'est pas lisible se
 * lit vide ou absent (jamais d'exception, D3).
 *
 * @property uri l'identifiant du fichier porteur (`null` = document
 * COURANT — le modèle du document ouvert, toujours frais) ;
 * @property fqcn le nom pleinement qualifié (`com.ex.app.Boite`) ;
 * @property nomSimple le nom écrit (`Boite`) ;
 * @property genre le genre du type ;
 * @property supertypesEcrits les noms de types ÉCRITS dans la clause
 * (simples, tels qu'écrits — `Base` pour `: Base()`) : une clause non vide
 * rend TOUS les membres hérités invérifiables (jamais prouvable absent,
 * fiche 022) ;
 * @property membres les membres NOMMÉS déclarés (fonctions, propriétés,
 * paramètres de constructeur `val`/`var` compris — `var contenu: String`
 * déclare le membre `contenu`) ;
 * @property estData la classe porte le modificateur `data` (membres
 * synthétisés `copy`/`componentN` — fiche 022) ;
 * @property entreesEnum les entrées d'enum déclarées (`ROUGE`, `VERT`) ;
 * @property parametresPrimaire les paramètres du constructeur PRIMAIRE
 * (val/var ou non — le témoin d'arité d'un appel de constructeur les
 * compte TOUS, fiche 046) ; liste vide sans constructeur primaire ;
 * @property membresCompagnon les membres du COMPAGNON du corps (vague 2d
 * — fiche 024 : `companion object` nommé ou anonyme — `Boite.creer()`
 * appelle le membre du compagnon par le NOM de la classe) : ils entrent
 * dans la portée STATIQUE du conteneur, jamais dans son jeu d'INSTANCE
 * (`instance.creer()` reste SIGNALÉ, miroir kotlinc) ; liste vide sans
 * compagnon ;
 * @property nomCompagnon le nom ÉCRIT du compagnon (`Fabrique`),
 * `"Companion"` pour l'anonyme (le nom EFFECTIF Kotlin), `null` sans
 * compagnon.
 */
internal class TypeProject(
    internal val uri: String?,
    internal val fqcn: String,
    internal val nameSimple: String,
    internal val kind: KindTypeProject,
    internal val supertypesEcrits: List<String>,
    internal val members: List<MemberProject>,
    internal val isData: Boolean,
    internal val entriesEnum: List<String>,
    internal val parametersPrimaire: List<ParameterProject> = emptyList(),
    internal val membersCompagnon: List<MemberProject> = emptyList(),
    internal val nameCompagnon: String? = null,
    /**
     * Les NOMS des paramètres de TYPE de la déclaration (`T` — vague 2f,
     * fiche 020 : la clause d'implémentation `: Depot<String>` substitue
     * `T` par `String` ; une clause NUE sur un supertype générique laisse
     * le membre MUET, D3).
     */
    internal val parametersType: List<String> = emptyList(),
    /**
     * Les membres sont SOUS-RAPPORTÉS (vague 2f — fiche 047 : `BuildConfig`
     * — la classe seule est synthétisée, ses champs réels vivent dans la
     * génération AGP que le moteur ne lit pas) : le jeu n'est PAS complet,
     * l'absence d'un sélecteur ne se prouve JAMAIS (muet, D3).
     */
    internal val membersSubRapportes: Boolean = false,
    /**
     * V-A — le type porte-t-il un CONSTRUCTEUR SECONDAIRE (`constructor(…) :
     * this(…)`) ? Le témoin d'arité du constructeur PRIMAIRE n'est plus
     * fiable : l'appel peut viser un secondaire d'arité différente.
     */
    internal val aConstructorSecondaire: Boolean = false,
) {

    /**
     * Interroge si le type est ABSENCE-FIABLE : un type sans clause de
     * supertype écrite et qui n'est pas un enum porte un jeu de membres
     * COMPLET (déclarés + synthétisés + implicites) — l'absence d'un
     * sélecteur s'y PROUVE (fiche 022).
     *
     * @return `true` si le jeu de membres est complet ; `false` si un
     * héritage écrit, le régime enum ou des membres sous-reportés ouvrent
     * l'univers (muet, D3).
     */
    internal val absenceFiable: Boolean
        get() = supertypesEcrits.isEmpty() && kind != KindTypeProject.ENUM && !membersSubRapportes

    /** Les noms de membres déclarés et synthétisés (avec doublons éventuels). */
    internal val namesMembers: List<String>
        get() = members.map { it.name }

    /**
     * Le membre portant ce nom (le PREMIER en ordre de déclaration).
     *
     * @param nom le nom cherché ;
     * @return le membre ; `null` si aucun membre déclaré ne le porte.
     */
    internal fun member(name: String): MemberProject? = members.firstOrNull { it.name == name }
}

/**
 * Le genre d'un membre déclaré d'un type du projet.
 */
internal enum class KindMemberProject {

    /** `fun` membre (les accesseurs synthétisés Java compris). */
    FUNCTION,

    /** `val`/`var` membre (paramètre de constructeur `val`/`var` compris). */
    PROPERTY,

    /**
     * Un TYPE IMBRIQUÉ déclaré dans le corps du conteneur (vague 2c —
     * fiche 029 : l'imbriquée de niveau 2 est extraite comme DÉCLARATION
     * MEMBRE du conteneur, `Aquarium.Bac` résout par le sélecteur `Bac`
     * sur le récepteur typé `Aquarium`).
     */
    TYPE_NESTED,
}

/**
 * Un membre NOMMÉ déclaré d'un type du projet.
 *
 * @property nom le nom appelé (`ouvrir`, `contenu`, `getTitre`) ;
 * @property genre le genre du membre ;
 * @property typeRetourNomme le nom ÉCRIT du type de retour ou de la
 * propriété (`Int`, `String`, `Boite`), `null` si absent/illisible — le
 * typage des initialiseurs s'en sert (fiche 022 : `val q = p.copy(x = 1)`).
 * @property parametres les paramètres DÉCLARÉS d'une méthode (attente
 * SAM : une interface à méthode unique type la lambda en position,
 * fiche 046) ; liste vide pour les propriétés.
 */
internal class MemberProject(
    internal val name: String,
    internal val kind: KindMemberProject,
    internal val typeResultNomme: String?,
    internal val parameters: List<ParameterProject> = emptyList(),
    /**
     * Le nom ÉCRIT du RÉCEPTEUR d'une MEMBER-EXTENSION (étage 3 vague 3d —
     * fiche 038 : `fun Maison.orner()` déclarée DANS PorteeMaison — le
     * sélecteur `Maison().orner()` résout dans la portée du scope) ;
     * `null` pour un membre simple.
     */
    internal val receiverNomme: String? = null,
    /**
     * Le membre est ABSTAIT (vague 2f — fiche 020 : un `fun` SANS corps, une
     * propriété SANS initialiseur — la matière du quick-fix « implémenter
     * les membres manquants », jamais les membres CONCRETS du supertype).
     */
    internal val isAbstrait: Boolean = false,
)

/**
 * Un paramètre DÉCLARÉ d'un appelable du projet (fonction, méthode,
 * constructeur primaire) — la matière des témoins d'ARITÉ (fiche 046 :
 * `kt.argumentCount`) et de l'ATTENTE des lambdas (paramètre explicite, `it`
 * — fiche 046 : la fonction projet type sa lambda par son paramètre).
 *
 * @property nom le nom du paramètre (`null` dans un type fonctionnel
 * écrit — `(String) -> Unit` ne nomme pas) ;
 * @property typeEcrit le nom ÉCRIT simple du type (`Int`, `String`),
 * `null` si absent/illisible ;
 * @property typeFonction le type FONCTIONNEL ÉCRIT du paramètre
 * (`(String) -> Unit` — paramètres + retour) quand il en porte un, `null`
 * sinon : c'est lui qui type la lambda ATTENDUE en position ;
 * @property aDefaut le paramètre porte une VALEUR PAR DÉFAUT (`b: Int = 2`)
 * — un défaut ÉTEINT le témoin d'arité (fiche 046) ;
 * @property estVararg le paramètre est un `vararg` — toute arité ≥ la
 * place libre est légale (le témoin se tait).
 */
internal class ParameterProject(
    internal val name: String?,
    internal val typeEcrit: String?,
    internal val typeFunction: TypeFunctionEcrit?,
    internal val aDefaut: Boolean,
    internal val isVararg: Boolean,
)

/**
 * Un type FONCTIONNEL ÉCRIT (`(String, Int) -> Unit`) — lu de la production
 * `FUNCTION_TYPE` d'une référence de type, il porte les types des PARAMÈTRES
 * et le RETOUR : l'ATTENTE qui type la lambda en position (fiche 046).
 *
 * @property parametres les noms ÉCRITS simples des types de paramètres
 * (`String`, `Int`) ; liste vide pour `() -> R` ;
 * @property retour le nom ÉCRIT simple du type de retour (`Unit`).
 */
internal class TypeFunctionEcrit(
    internal val parameters: List<String>,
    internal val result: String,
    /**
     * Le nom ÉCRIT du RÉCEPTEUR du type fonctionnel (étage 3 vague 3d —
     * fiche 038 : `PorteeMaison.() -> Unit` prête PorteeMaison comme this
     * IMPLICITE du corps de la lambda — `null` pour un type simple
     * `(String) -> Unit`).
     */
    internal val receiver: String? = null,
)

/**
 * Un appelable de PREMIER NIVEAU du projet : fonction, propriété ou
 * EXTENSION déclarée au niveau supérieur d'un fichier Kotlin des racines
 * (fiche 022 : `fun Boite.saluer()` — l'extension projet rend le sélecteur
 * muet sur tout récepteur du type).
 *
 * @property nom le nom appelé ;
 * @property recepteurNomme le nom ÉCRIT du récepteur pour une EXTENSION
 * (`Boite`), `null` pour un appelable simple ;
 * @property typeRetourNomme le nom ÉCRIT du type de retour, `null` sinon ;
 * @property paquetSource le package du fichier déclarant (la résolution du
 * récepteur écrit y préfère les types du même package) ;
 * @property uri l'identifiant du fichier déclarant (`""` = document
 * COURANT — le témoin d'arité s'y vérifie PROPRE, fiche 017) ;
 * @property parametres les paramètres DÉCLARÉS (témoins d'arité, attente
 * des lambdas) ; liste vide pour les propriétés ;
 * @property estFonction `true` pour une FUN, `false` pour une PROPRIÉTÉ
 * (étage 5 vague 5c — reprise R3 preview : la candidate d'inline est une
 * FONCTION top-level) ;
 * @property debutNom l'offset du JETON NOM de la déclaration (étage 5
 * vague 5c — reprise R3 preview : la candidate s'ouvre à sa fonction par
 * la position du nom, pas par homonymie).
 */
internal class CallableProject(
    internal val name: String,
    internal val receiverNomme: String?,
    internal val typeResultNomme: String?,
    internal val pkgSource: String,
    internal val uri: String,
    internal val parameters: List<ParameterProject>,
    internal val isFunction: Boolean = true,
    /** V-C — la fonction porte le modificateur `suspend` (preuve écrite, jamais inférée). */
    internal val isSuspend: Boolean = false,
    /**
     * V-E3 (ADR 0128 palier 1) — les FQCN des ANNOTATIONS ÉCRITES de la
     * déclaration (`@Composable` → `androidx.compose.runtime.Composable`
     * par IMPORT EXACT — miroir de la preuve des previews, jamais par
     * homonymie de nom simple) ; liste vide = aucune.
     */
    internal val annotationsFqcn: List<String> = emptyList(),
    internal val startName: Int = -1,
)

/**
 * La contribution d'UN fichier au modèle du projet (Kotlin ou Java).
 *
 * @property uri l'identifiant du fichier (`""` = document courant) ;
 * @property paquet le package déclaré (`""` si aucun) ;
 * @property types les types déclarés (imbriqués compris — nom simple) ;
 * @property appelables les appelables de premier niveau ;
 * @property extensions les extensions de premier niveau.
 */
internal class ContributionFile(
    internal val uri: String,
    internal val pkg: String,
    internal val types: List<TypeProject>,
    internal val callables: List<CallableProject>,
    internal val extensions: List<CallableProject>,
)

/**
 * Le modèle de symboles du projet : les types et appelables du SCAN des
 * racines sources (fichiers EXTERNES Kotlin et Java) et du document
 * COURANT, assemblés en tables de consultation pour la résolution (étage 2
 * — ADR 0105/0106).
 *
 * La clé des types est le FQCN (package + nom simple) ; la consultation par
 * nom simple préfère le package du DOCUMENT (le même package que le code en
 * cours d'édition), puis accepte un nom GLOBALEMENT unique (un nom porté
 * par plusieurs packages sans import est inconnu — conservateur).
 *
 * La construction est TOUJOURS tolérante : un fichier illisible ou un arbre
 * hostile rend une contribution VIDE (D3 — jamais d'exception).
 */
internal class ModelProject private constructor(
    private val types: Map<String, TypeProject>,
    private val perNameSimple: Map<String, List<TypeProject>>,
    private val callables: Map<String, List<CallableProject>>,
    private val extensions: Map<String, List<CallableProject>>,
    private val pkgsKnown: Set<String>,
    private val imbriques: Map<String, List<TypeProject>>,
    internal val extensionsNonResolved: Boolean,
) {

    /**
     * Les packages du projet (les packages énumérables — un joker sur l'un
     * d'eux laisse la preuve d'absence possible).
     */
    internal fun pkgsKnown(): Set<String> = pkgsKnown

    /**
     * Rend le type du projet portant ce FQCN exact.
     *
     * @param fqcn le nom pleinement qualifié (`com.ex.app.Boite`) ;
     * @return le type ; `null` si le modèle n'en connaît aucun.
     */
    internal fun type(fqcn: String): TypeProject? = types[fqcn]

    /**
     * Les types IMBRIQUÉS déclarés dans le corps du type portant ce FQCN
     * (vague 2c — fiche 029 : la consultation imbriquée du modèle, miroir
     * des classes `$` du classpath).
     *
     * @param fqcnParent le FQCN pointé du conteneur ;
     * @return les imbriquées DIRECTES du conteneur ; liste vide si aucune.
     */
    internal fun imbriquesOf(fqcnParent: String): List<TypeProject> = imbriques[fqcnParent].orEmpty()

    /**
     * Rend le type du projet portant ce nom SIMPLE : le package préféré
     * d'abord (celui du document en cours d'édition), puis un nom
     * GLOBALEMENT unique à défaut.
     *
     * @param nomSimple le nom écrit (`Boite`) ;
     * @param paquetPrefere le package du document (`""` si aucun) ;
     * @return le type ; `null` si absent, ou porté par PLUSIEURS packages
     * sans être dans le package préféré (ambigu — conservateur).
     */
    internal fun typePerNameSimple(nameSimple: String, pkgPreferred: String): TypeProject? {
        val candidates = perNameSimple[nameSimple] ?: return null
        candidates.firstOrNull { extractPkg(it.fqcn) == pkgPreferred }?.let { return it }
        return if (candidates.size == 1) candidates.single() else null
    }

    /**
     * Les noms SIMPLES des types du modèle (vague 2e — la complétion de
     * nom propose les types du projet par préfixe).
     *
     * @return les noms simples distincts, TRIÉS (déterminisme).
     */
    internal fun typesPerNameSimple(): List<String> = perNameSimple.keys.sorted()

    /**
     * Les NOMS des appelables de premier niveau du modèle (étage 3 vague
     * 3a — fiche 025 : la complétion de nom dans un corps propose les
     * fonctions et propriétés DECLARÉES du projet par préfixe), tous
     * packages confondus — la clé interne (package + nom) est DÉPOUILLÉE
     * de son package.
     *
     * @return les noms distincts, TRIÉS (déterminisme).
     */
    internal fun namesCallables(): List<String> =
        callables.keys.map { it.substringAfter('\u0000') }.distinct().sorted()

    /**
     * Rend les appelables de premier niveau portant EXACTEMENT ce nom dans
     * ce package.
     *
     * @param nom le nom appelé ;
     * @param paquet le package porteur ;
     * @return les appelables du nom en ce package ; liste vide si aucun.
     */
    internal fun callables(name: String, pkg: String): List<CallableProject> {
        return callables[key(name, pkg)].orEmpty()
    }

    /**
     * Rend les extensions du projet déclarées sur ce récepteur FQCN.
     *
     * @param recepteurFqcn le nom pleinement qualifié du récepteur ;
     * @return les extensions sur ce récepteur ; liste vide si aucune.
     */
    internal fun extensionsOn(receiverFqcn: String): List<CallableProject> {
        return extensions[receiverFqcn].orEmpty()
    }

    /** La clé d'un appelable (nom + package). */
    private fun key(name: String, pkg: String): String = "$pkg\u0000$name"

    /** Le package d'un FQCN (tout avant le dernier point, `""` à la racine). */
    private fun extractPkg(fqcn: String): String {
        val point = fqcn.lastIndexOf('.')
        return if (point <= 0) "" else fqcn.substring(0, point)
    }

    /** Le bâtisseur du modèle (contributions assemblées dans l'ordre de la marche). */
    internal class Batisseur {
        private val types = LinkedHashMap<String, TypeProject>()
        private val perNameSimple = LinkedHashMap<String, MutableList<TypeProject>>()
        private val callables = LinkedHashMap<String, MutableList<CallableProject>>()
        private val extensionsBrutes = mutableListOf<CallableProject>()

        /**
         * Ajoute une contribution de fichier : les types entrent par FQCN
         * (le PREMIER gagne en ordre de marche — miroir du scan), les
         * appelables s'accumulent (les surcharges relèvent de la
         * résolution), les extensions attendent la résolution de leur
         * récepteur ([figer] — deuxième passe).
         *
         * @param contribution la contribution du fichier.
         */
        internal fun add(contribution: ContributionFile) {
            for (t in contribution.types) {
                if (t.fqcn !in types) {
                    types[t.fqcn] = t
                    perNameSimple.getOrPut(t.nameSimple) { mutableListOf() }.add(t)
                }
            }
            for (a in contribution.callables) {
                callables.getOrPut(key(a.name, contribution.pkg)) { mutableListOf() }.add(a)
            }
            extensionsBrutes.addAll(contribution.extensions)
        }

        /**
         * Fige le modèle immuable : la DEUXIÈME passe résout le récepteur
         * ÉCRIT de chaque extension (le package de son fichier d'abord,
         * puis un nom globalement unique) — une extension dont le
         * récepteur ne résout à AUCUN type du projet (alias, qualifié,
         * classpath) marque le modèle [ModeleProjet.extensionsNonResolues]
         * : elle pourrait viser N'IMPORTE QUEL récepteur, l'univers est
         * ouvert (garde de sonorité D3).
         */
        internal fun figer(): ModelProject {
            val extensions = LinkedHashMap<String, MutableList<CallableProject>>()
            var nonResolved = false
            for (extension in extensionsBrutes) {
                val receiver = extension.receiverNomme
                if (receiver == null) {
                    nonResolved = true
                    continue
                }
                val targets = perNameSimple[receiver].orEmpty()
                val target = targets.firstOrNull { extractPkg(it.fqcn) == extension.pkgSource }
                    ?: if (targets.size == 1) targets.single() else null
                if (target == null) {
                    nonResolved = true
                    continue
                }
                extensions.getOrPut(target.fqcn) { mutableListOf() }.add(extension)
            }
            val pkgs = types.keys.map(::extractPkg).toSet()
            // L'index des IMBRIQUÉES par conteneur (vague 2c — fiche 029) :
            // chaque type dont le PRÉFIXE pointé est lui-même un type connu
            // est une imbriquée directe de ce conteneur.
            val indexImbriques = LinkedHashMap<String, MutableList<TypeProject>>()
            for ((fqcn, type) in types) {
                val point = fqcn.lastIndexOf('.')
                if (point <= 0) continue
                val parent = fqcn.substring(0, point)
                if (parent in types) {
                    indexImbriques.getOrPut(parent) { mutableListOf() }.add(type)
                }
            }
            return ModelProject(
                types = types,
                perNameSimple = perNameSimple,
                callables = callables,
                extensions = extensions,
                pkgsKnown = pkgs,
                imbriques = indexImbriques,
                extensionsNonResolved = nonResolved,
            )
        }

        /** Le package d'un FQCN (tout avant le dernier point, `""` à la racine). */
        private fun extractPkg(fqcn: String): String {
            val point = fqcn.lastIndexOf('.')
            return if (point <= 0) "" else fqcn.substring(0, point)
        }

        private fun key(name: String, pkg: String): String = "$pkg\u0000$name"
    }

    internal companion object {

        /** Le modèle VIDE (aucune contribution — projet sans sources). */
        internal val VIDE: ModelProject =
            ModelProject(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptySet(), emptyMap(), false)

        /**
         * Extrait la contribution d'un fichier KOTLIN parsé (le scan des
         * racines ou le document COURANT — ce dernier porte `uri = ""` pour
         * primer sur son doublon périmé du scan).
         *
         * La collecte se fait au NIVEAU DES NŒUDS (classes, objets, fonctions,
         * propriétés — les déclarations typées de la façade ne couvrent pas
         * les objets nommés à cet étage, la navigation par genre reste la
         * voie complète).
         *
         * @param arbre la racine de la façade `Kt*` du fichier ;
         * @param uri l'identifiant du fichier (`""` = document courant) ;
         * @return la contribution (vide si le fichier ne déclare rien).
         */
        internal fun contributionKotlin(tree: KtFile, uri: String): ContributionFile {
            val pkg = tree.directivePackage()?.nameQualifie().orEmpty()
            val types = mutableListOf<TypeProject>()
            val callables = mutableListOf<CallableProject>()
            val extensions = mutableListOf<CallableProject>()
            for (child in tree.node.children) {
                collectDeclaration(child, pkg, path = emptyList(), uri, types, callables, extensions)
            }
            return ContributionFile(uri, pkg, types, callables, extensions)
        }

        /**
         * Collecte une déclaration (récursif pour les membres et types
         * imbriqués) — le [chemin] porte les noms des types ENGLOBANTS
         * (vide au niveau supérieur) : une imbriquée vit au FQCN pointé
         * `paquet.Conteneur.Imbriquee` (vague 2c — fiche 029).
         */
        private fun collectDeclaration(
            node: NodeTree,
            pkg: String,
            path: List<String>,
            uri: String,
            types: MutableList<TypeProject>,
            callables: MutableList<CallableProject>,
            extensions: MutableList<CallableProject>,
        ) {
            when (node.kind) {
                KtNodeTypes.CLASS, KtNodeTypes.OBJECT_DECLARATION -> {
                    val name = nameOfDeclaration(node) ?: return
                    types.add(typeKotlin(node, name, pkg, path, uri))
                    val body = node.children.firstOrNull { it.kind == KtNodeTypes.CLASS_BODY } ?: return
                    for (member in body.children) {
                        collectDeclaration(member, pkg, path + name, uri, types, callables, extensions)
                    }
                }
                KtNodeTypes.FUN -> {
                    val name = nameOfDeclaration(node) ?: return
                    val receiver = receiverEcrit(node)
                    val callable = CallableProject(
                        name, receiver, typeResultEcrit(node), pkg, uri,
                        parametersDeclares(node),
                        isFunction = true,
                        isSuspend = holderModifierSuspend(node),
                        annotationsFqcn = annotationsEcrites(node),
                        startName = startNameDeclaration(node),
                    )
                    if (receiver == null) callables.add(callable) else extensions.add(callable)
                }
                KtNodeTypes.PROPERTY -> {
                    val name = nameOfDeclaration(node) ?: return
                    val receiver = receiverEcrit(node)
                    val callable = CallableProject(
                        name, receiver, typeEcritProperty(node), pkg, uri, emptyList(),
                        isFunction = false,
                        startName = startNameDeclaration(node),
                    )
                    if (receiver == null) callables.add(callable) else extensions.add(callable)
                }
                else -> Unit
            }
        }

        /**
         * Construit le [TypeProjet] d'une déclaration de type Kotlin (nœud) —
         * les types IMBRIQUÉS du corps entrent AUSSI comme membres
         * TYPE_IMBRIQUE du conteneur (vague 2c — fiche 029 : `Aquarium.Bac`
         * résout par le sélecteur `Bac` sur le récepteur `Aquarium`).
         */
        private fun typeKotlin(
            node: NodeTree,
            name: String,
            pkg: String,
            path: List<String>,
            uri: String,
        ): TypeProject {
            val kind = when {
                node.kind == KtNodeTypes.OBJECT_DECLARATION -> KindTypeProject.OBJET
                holderModifier(node, KtTokens.ENUM_MODIFIER) -> KindTypeProject.ENUM
                node.tokensPropres.any { it.kind == KtTokens.INTERFACE_KEYWORD } -> KindTypeProject.INTERFACE
                else -> KindTypeProject.CLASSE
            }
            val members = mutableListOf<MemberProject>()
            var nbPropertiesCtor = 0

            // Paramètres de constructeur primaire `val`/`var` : des membres.
            val primaire = node.childrenOf(KtNodeTypes.PRIMARY_CONSTRUCTOR).firstOrNull()
            val listParams = primaire?.childrenOf(KtNodeTypes.VALUE_PARAMETER_LIST)?.firstOrNull()
                ?: node.childrenOf(KtNodeTypes.VALUE_PARAMETER_LIST).firstOrNull()
            val parametersPrimaire = mutableListOf<ParameterProject>()
            if (listParams != null) {
                for (parameter in listParams.childrenOf(KtNodeTypes.VALUE_PARAMETER)) {
                    val nameParam = nameOfDeclaration(parameter) ?: continue
                    val isMember = parameter.tokensPropres.any {
                        it.kind == KtTokens.VAL_KEYWORD || it.kind == KtTokens.VAR_KEYWORD
                    }
                    parametersPrimaire.add(parameterProject(parameter, nameParam))
                    if (isMember) {
                        members.add(MemberProject(nameParam, KindMemberProject.PROPERTY, typeEcritParameter(parameter)))
                        nbPropertiesCtor++
                    }
                }
            }

            val body = node.children.firstOrNull { it.kind == KtNodeTypes.CLASS_BODY }
            val membersCompagnon = mutableListOf<MemberProject>()
            var nameCompagnon: String? = null
            if (body != null) {
                for (member in body.children) {
                    when (member.kind) {
                        // Le COMPAGNON du corps (vague 2d — fiche 024) : ses
                        // membres FUN/PROPERTY entrent dans la portée
                        // STATIQUE du conteneur (`Boite.creer()`), le nom du
                        // compagnon est porté (`"Companion"` pour l'anonyme
                        // — le nom EFFECTIF Kotlin) ; le compagnon NOMMÉ
                        // reste AUSSI un type imbriqué du modèle (la marche
                        // `Boite.Fabrique` de la collecte récursive le porte).
                        KtNodeTypes.OBJECT_DECLARATION -> {
                            if (holderModifier(member, KtTokens.COMPANION_MODIFIER)) {
                                nameCompagnon = nameOfDeclaration(member) ?: "Companion"
                                membersCompagnon.addAll(membersOfCompagnon(member))
                                nameOfDeclaration(member)?.let { n ->
                                    members.add(MemberProject(n, KindMemberProject.TYPE_NESTED, null))
                                }
                                continue
                            }
                            val n = nameOfDeclaration(member) ?: continue
                            members.add(MemberProject(n, KindMemberProject.TYPE_NESTED, null))
                        }
                        KtNodeTypes.FUN -> {
                            val n = nameOfDeclaration(member) ?: continue
                            members.add(
                                MemberProject(
                                    n, KindMemberProject.FUNCTION, typeResultEcrit(member),
                                    parametersDeclares(member),
                                    receiverNomme = receiverEcritMember(member),
                                    isAbstrait = member.children.none {
                                        it.kind != KtNodeTypes.BLOCK &&
                                            it.kind != KtNodeTypes.TYPE_REFERENCE &&
                                            it.kind != KtNodeTypes.MODIFIER_LIST &&
                                            it.kind != KtNodeTypes.VALUE_PARAMETER_LIST &&
                                            it.kind != KtNodeTypes.TYPE_PARAMETER_LIST
                                    },
                                ),
                            )
                        }
                        KtNodeTypes.PROPERTY -> {
                            val n = nameOfDeclaration(member) ?: continue
                            members.add(
                                MemberProject(
                                    n, KindMemberProject.PROPERTY, typeEcritProperty(member),
                                    isAbstrait = member.children.none {
                                        it.kind != KtNodeTypes.TYPE_REFERENCE && it.kind != KtNodeTypes.MODIFIER_LIST
                                    },
                                ),
                            )
                        }
                        KtNodeTypes.CLASS -> {
                            // Un type IMBRIQUÉ du corps est un MEMBRE du
                            // conteneur (vague 2c — fiche 029) : le
                            // sélecteur `Bac` sur un récepteur `Aquarium`
                            // résout, et le typage rend l'imbriquée.
                            val n = nameOfDeclaration(member) ?: continue
                            members.add(MemberProject(n, KindMemberProject.TYPE_NESTED, null))
                        }
                        else -> Unit
                    }
                }
            }

            val isData = holderModifier(node, KtTokens.DATA_MODIFIER)

            val entries = if (kind == KindTypeProject.ENUM && body != null) {
                body.children
                    .filter { it.kind == KtNodeTypes.ENUM_ENTRY }
                    .mapNotNull { nameOfDeclaration(it) }
            } else {
                emptyList()
            }

            var type = TypeProject(
                uri = uri,
                fqcn = (if (pkg.isEmpty()) path else listOf(pkg) + path).let {
                    if (it.isEmpty()) name else it.joinToString(".") + "." + name
                },
                nameSimple = name,
                kind = kind,
                // V-E3 (ADR 0127 : plugins de compilateur DÉCLARATIFS) —
                // Parcelize : le plugin GÉNÈRE l'implémentation de
                // `android.os.Parcelable` — la modélisation déclarative
                // INJECTE le supertype à la clause écrite (une classe
                // @Parcelize EST un Parcelable, même sans l'écrire).
                supertypesEcrits = supertypesEcrits(node) +
                    if (annotationsEcrites(node).any { it.endsWith("Parcelize") }) {
                        listOf("android.os.Parcelable")
                    } else {
                        emptyList()
                    },
                members = members,
                isData = isData,
                entriesEnum = entries,
                parametersPrimaire = parametersPrimaire,
                membersCompagnon = membersCompagnon,
                nameCompagnon = nameCompagnon,
                parametersType = namesParametersType(node),
                aConstructorSecondaire = body?.children
                    .orEmpty().any { it.kind == KtNodeTypes.SECONDARY_CONSTRUCTOR },
            )
            if (isData && nbPropertiesCtor > 0) {
                type = type.withSynthesesData(nbPropertiesCtor)
            }
            return type
        }

        /**
         * V-C — le nœud déclaration porte-t-il le modificateur `suspend`
         * (la preuve ÉCRITE du contexte d'appel) ?
         */
        private fun holderModifierSuspend(node: NodeTree): Boolean {
            return node.children
                .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
                .any { list -> list.children.any { it.kind == KtTokens.SUSPEND_MODIFIER } }
        }

        /**
         * V-E3 (ADR 0128 palier 1) — les FQCN des ANNOTATIONS ÉCRITES d'une
         * déclaration : chaque usage `@Nom` de sa MODIFIER_LIST, résolu par
         * IMPORT EXACT du fichier porteur (`@Composable` importé de
         * `androidx.compose.runtime` → le FQCN complet — jamais par
         * homonymie de nom simple : un `@Composable` d'un autre paquet
         * n'est pas le plugin Compose).
         */
        private fun annotationsEcrites(node: NodeTree): List<String> {
            val usages = node.children
                .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
                .flatMap { list -> list.children }
                .filter { it.kind == KtNodeTypes.ANNOTATION_ENTRY }
                .mapNotNull { entry -> entry.textCanonique.removePrefix("@").substringBefore('(').trim().ifEmpty { null } }
            if (usages.isEmpty()) return emptyList()
            return usages
        }

        /** Le nœud porte-t-il ce modificateur doux (MODIFIER_LIST comprise) ? */
        private fun holderModifier(node: NodeTree, modifier: com.intellij.platform.syntax.SyntaxElementType): Boolean {
            return node.children
                .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
                .any { list -> list.children.any { it.kind == modifier } }
        }

        /**
         * Les NOMS des paramètres de TYPE d'une déclaration (vague 2f —
         * fiche 020 : `class Depot<T>` porte `["T"]`).
         */
        private fun namesParametersType(node: NodeTree): List<String> {
            return node.childrenOf(KtNodeTypes.TYPE_PARAMETER_LIST).firstOrNull()
                ?.childrenOf(KtNodeTypes.TYPE_PARAMETER)
                ?.mapNotNull { nameOfDeclaration(it) }
                .orEmpty()
        }

        /** Les membres FUN/PROPERTY du CORPS d'un compagnon (vague 2d —
         * fiche 024 : la portée STATIQUE du conteneur) — le même dépouillement
         * que les membres d'instance, types de retour compris.
         */
        private fun membersOfCompagnon(compagnon: NodeTree): List<MemberProject> {
            val body = compagnon.children.firstOrNull { it.kind == KtNodeTypes.CLASS_BODY }
                ?: return emptyList()
            val members = mutableListOf<MemberProject>()
            for (member in body.children) {
                when (member.kind) {
                    KtNodeTypes.FUN -> {
                        val n = nameOfDeclaration(member) ?: continue
                        members.add(
                            MemberProject(
                                n, KindMemberProject.FUNCTION, typeResultEcrit(member),
                                parametersDeclares(member),
                            ),
                        )
                    }
                    KtNodeTypes.PROPERTY -> {
                        val n = nameOfDeclaration(member) ?: continue
                        members.add(MemberProject(n, KindMemberProject.PROPERTY, typeEcritProperty(member)))
                    }
                    else -> Unit
                }
            }
            return members
        }

        /** Les enfants directs d'un nœud interne d'un genre exact (aide). */
        private fun NodeTree.childrenOf(kind: com.intellij.platform.syntax.SyntaxElementType): List<NodeTree> {
            return children.filter { it.kind == kind }
        }

        /**
         * Les noms de types ÉCRITS dans la clause de supertypes (`Base` pour
         * `: Base()`) — INTERNE : la passe sémantique s'en sert aussi pour
         * les OBJETS ANONYMES (vague 2c — la pile des this, fiche 028).
         */
        internal fun supertypesEcrits(node: NodeTree): List<String> {
            val clause = node.childrenOf(KtNodeTypes.SUPER_TYPE_LIST).firstOrNull()
                ?: return emptyList()
            val names = mutableListOf<String>()
            for (entry in clause.children) {
                // V-A — le supertype DÉLÉGUÉ (`: X by délégué`) entre AUSSI :
                // la délegation est une implémentation — les membres du type
                // écrit restent en portée implicite (`rawLookup` nu d'un
                // bâtisseur délégué à `SemanticWhitespaceAwareSyntaxBuilder`).
                if (entry.kind != KtNodeTypes.SUPER_TYPE_ENTRY &&
                    entry.kind != KtNodeTypes.SUPER_TYPE_CALL_ENTRY &&
                    entry.kind != KtNodeTypes.DELEGATED_SUPER_TYPE_ENTRY
                ) {
                    continue
                }
                val reference = entry.childrenOf(KtNodeTypes.CONSTRUCTOR_CALLEE).firstOrNull()
                    ?.childrenOf(KtNodeTypes.TYPE_REFERENCE)?.firstOrNull()
                    ?: entry.childrenOf(KtNodeTypes.TYPE_REFERENCE).firstOrNull()
                val user = reference?.childrenOf(KtNodeTypes.USER_TYPE)?.firstOrNull()
                if (user != null && user.children.all { it.kind != KtNodeTypes.USER_TYPE }) {
                    val name = user.textCanonique.substringBefore('<')
                    if (name.isNotEmpty()) names.add(name)
                }
            }
            return names
        }

        /** Le récepteur ÉCRIT d'une fonction/propriété d'extension (`Boite`), `null` sinon. */
        private fun receiverEcrit(node: NodeTree): String? {
            val children = node.children
            val listParams = children.indexOfFirst { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
            if (listParams <= 0) return null
            for (i in 0 until listParams) {
                if (children[i].kind != KtNodeTypes.TYPE_REFERENCE) continue
                val user = children[i].childrenOf(KtNodeTypes.USER_TYPE).firstOrNull() ?: continue
                if (user.children.any { it.kind == KtNodeTypes.USER_TYPE }) continue
                val name = user.textCanonique.substringBefore('<')
                if (name.isNotEmpty()) return name
            }
            return null
        }

        /** Le type de retour ÉCRIT d'une fonction (`null` si absent). */
        private fun typeResultEcrit(node: NodeTree): String? {
            val children = node.children
            val listParams = children.indexOfFirst { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
            for (i in (listParams + 1) until children.size) {
                if (children[i].kind != KtNodeTypes.TYPE_REFERENCE) continue
                return typeEcritOfReference(children[i])
            }
            return null
        }

        /**
         * Le nom ÉCRIT du RÉCEPTEUR d'une MEMBER-EXTENSION (étage 3 vague
         * 3d — fiche 038 : `fun Maison.orner()` déclarée dans le corps d'un
         * type) : la référence de type portée AVANT la liste des
         * paramètres (`null` pour un membre simple).
         */
        private fun receiverEcritMember(node: NodeTree): String? {
            val children = node.children
            val listParams = children.indexOfFirst { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
            val bound = if (listParams >= 0) listParams else children.size
            for (i in 0 until bound) {
                if (children[i].kind != KtNodeTypes.TYPE_REFERENCE) continue
                return typeEcritOfReference(children[i])
            }
            return null
        }

        /** Le type ÉCRIT d'une propriété (`null` si absent). */
        private fun typeEcritProperty(node: NodeTree): String? {
            for (child in node.children) {
                if (child.kind == KtNodeTypes.TYPE_REFERENCE) return typeEcritOfReference(child)
            }
            return null
        }

        /** Le type ÉCRIT d'un paramètre (`null` si absent). */
        private fun typeEcritParameter(node: NodeTree): String? {
            for (child in node.children) {
                if (child.kind == KtNodeTypes.TYPE_REFERENCE) return typeEcritOfReference(child)
            }
            return null
        }

        /**
         * Les paramètres DÉCLARÉS d'une fonction (témoins d'arité et attente
         * des lambdas — fiche 046) : la liste de paramètres de valeur du
         * nœud `FUN`, chacun avec son type écrit, son type fonctionnel le
         * cas échéant, son défaut et son `vararg`.
         */
        private fun parametersDeclares(node: NodeTree): List<ParameterProject> {
            val list = node.childrenOf(KtNodeTypes.VALUE_PARAMETER_LIST).firstOrNull()
                ?: return emptyList()
            return list.childrenOf(KtNodeTypes.VALUE_PARAMETER)
                .mapNotNull { parameter ->
                    val name = nameOfDeclaration(parameter) ?: return@mapNotNull null
                    parameterProject(parameter, name)
                }
        }

        /**
 * Construit le [ParametreProjet] d'un nœud `VALUE_PARAMETER` : type
 * écrit simple, type FONCTIONNEL le cas échéant, défaut (`=` écrit) et
 * `vararg` (modificateur doux).
 */
        private fun parameterProject(parameter: NodeTree, name: String): ParameterProject {
            var typeEcrit: String? = null
            var typeFunction: TypeFunctionEcrit? = null
            for (child in parameter.children) {
                if (child.kind != KtNodeTypes.TYPE_REFERENCE) continue
                typeFunction = typeFunctionEcritOf(child)
                typeEcrit = typeEcritOfReference(child)
                break
            }
            val aDefaut = parameter.children.any {
                it.kind != KtNodeTypes.TYPE_REFERENCE && it.kind != KtNodeTypes.MODIFIER_LIST
            }
            val isVararg = parameter.children
                .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
                .any { list -> list.children.any { it.kind == KtTokens.VARARG_MODIFIER } }
            return ParameterProject(name, typeEcrit, typeFunction, aDefaut, isVararg)
        }

        /**
         * Le type FONCTIONNEL écrit d'une référence de type est lu par la
         * fonction de HAUT NIVEAU [typeFonctionEcritDe] (partagée avec
         * l'attente des lambdas, vague 2b).
         */

        /**
 * Le nom simple du type d'une référence de type (sans arguments) — la
 * référence NULLABLE (`String?`) est DÉBALLÉE vers son type utilisateur
 * (la nullabilité relève du typage, vague 2b : le nom écrit reste
 * `String`) ; un type FONCTIONNEL ne rend PAS de nom simple (`null`).
 */
        private fun typeEcritOfReference(reference: NodeTree): String? {
            // Le porteur de l'utilisateur : la référence elle-même, ou son
            // déballage NULLABLE_TYPE (`String?` → USER_TYPE `String`).
            var holder: NodeTree =
                reference.childrenOf(KtNodeTypes.NULLABLE_TYPE).firstOrNull() ?: reference
            if (holder.kind == KtNodeTypes.NULLABLE_TYPE) {
                holder = holder.childrenOf(KtNodeTypes.USER_TYPE).firstOrNull() ?: return null
            }
            val user = holder.childrenOf(KtNodeTypes.USER_TYPE).firstOrNull()
                ?: holder.takeIf { it.kind == KtNodeTypes.USER_TYPE }
                ?: return null
            val name = user.textCanonique.substringBefore('<')
            return name.ifEmpty { null }
        }

        /** Le nom d'un nœud déclaration (premier IDENTIFIER propre). */
        private fun nameOfDeclaration(node: NodeTree): String? {
            return node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
        }

        /**
         * L'offset du JETON NOM d'une déclaration (étage 5 vague 5c —
         * reprise R3 : la candidate d'inline s'ouvre à sa fonction par la
         * position du nom) ; `-1` si tronquée sans identifiant.
         */
        private fun startNameDeclaration(node: NodeTree): Int {
            return node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.start ?: -1
        }
    }
}

/**
 * Le type FONCTIONNEL écrit d'une référence de type (`(String) -> Unit`)
 * — paramètres + retour, lus des productions `FUNCTION_TYPE` ; `null`
 * si la référence n'en porte pas (partagé : modèle des paramètres et
 * attente des lambdas, vague 2b).
 */
internal fun typeFunctionEcritOf(reference: NodeTree): TypeFunctionEcrit? {
    val functional = reference.children
        .filter { it.kind == KtNodeTypes.FUNCTION_TYPE }
        .firstOrNull() ?: return null
    // Le RÉCEPTEUR du type fonctionnel (étage 3 vague 3d — fiche 038 :
    // `PorteeMaison.() -> Unit` porte FUNCTION_TYPE_RECEIVER avant la
    // liste des paramètres).
    val receiver = functional.children
        .firstOrNull { it.kind == KtNodeTypes.FUNCTION_TYPE_RECEIVER }
        ?.children?.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
        ?.let { referenceTypeEcritSimple(it) }
    val parameters = mutableListOf<String>()
    val list = functional.children
        .filter { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
        .firstOrNull()
    if (list != null) {
        for (parameter in list.children.filter { it.kind == KtNodeTypes.VALUE_PARAMETER }) {
            val type = parameter.children
                .firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
                ?.let { referenceTypeEcritSimple(it) }
            if (type != null) parameters.add(type)
        }
    }
    val result = functional.children
        .lastOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
        ?.let { referenceTypeEcritSimple(it) }
        ?: return null
    return TypeFunctionEcrit(parameters, result, receiver)
}

/** Le nom simple ÉCRIT d'une référence de type (nullable déballée — aide). */
private fun referenceTypeEcritSimple(reference: NodeTree): String? {
    var holder: NodeTree =
        reference.children.filter { it.kind == KtNodeTypes.NULLABLE_TYPE }.firstOrNull() ?: reference
    if (holder.kind == KtNodeTypes.NULLABLE_TYPE) {
        holder = holder.children.filter { it.kind == KtNodeTypes.USER_TYPE }.firstOrNull() ?: return null
    }
    val user = holder.children.filter { it.kind == KtNodeTypes.USER_TYPE }.firstOrNull()
        ?: holder.takeIf { it.kind == KtNodeTypes.USER_TYPE }
        ?: return null
    return user.textCanonique.substringBefore('<').ifEmpty { null }
}

/** Ajoute les membres synthétisés d'une data class (copy, componentN — fiche 022). */
private fun TypeProject.withSynthesesData(nbProperties: Int): TypeProject {
    val synthetises = mutableListOf<MemberProject>()
    synthetises.add(MemberProject("copy", KindMemberProject.FUNCTION, nameSimple))
    for (rank in 1..nbProperties) {
        synthetises.add(MemberProject("component$rank", KindMemberProject.FUNCTION, null))
    }
    return TypeProject(
        uri = uri,
        fqcn = fqcn,
        nameSimple = nameSimple,
        kind = kind,
        supertypesEcrits = supertypesEcrits,
        members = members + synthetises,
        isData = isData,
        entriesEnum = entriesEnum,
        parametersPrimaire = parametersPrimaire,
        membersCompagnon = membersCompagnon,
        nameCompagnon = nameCompagnon,
    )
}
