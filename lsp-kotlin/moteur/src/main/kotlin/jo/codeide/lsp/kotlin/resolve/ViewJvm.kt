// CodeIDE — vue JVM des MEMBRES du classpath (module :kotlin, étage 2 vague
// 2b — fiche 046 : sélecteurs sur récepteurs CLASSPATH typés, ADR 0223 ;
// vague 2c — fiches 044/028/032/040 : les DESCRIPTEURS sont lus (typage et
// survol des membres hérités), la dérivation ADR 0219 devient CONSCIENTE
// des descripteurs (un getter à paramètre ne synthétise RIEN), les classes
// IMBRIQUÉES `$` se consultent et la chaîne porte ses PROPRIÉTAIRES).
// Code NEUF jjoblab (clean-room — lecteur maison du format class-file JLS
// §4, miroir de la discipline de LecteurClassBrut R5 SANS la reprendre :
// celui-ci lit les CHAMPS et MÉTHODES déclarés AVEC leurs descripteurs,
// l'arbitrage Q-K1 « lecteur maison vs :index » est tranché À MINIMA pour
// la vague — aucun lien inter-modules, aucune dépendance neuve, le budget
// dex E-K8 est épargné.
package jo.codeide.lsp.kotlin.resolve

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.util.zip.ZipFile
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin

/**
 * La vue JVM des membres du CLASSPATH : ce que les preuves ADR 0223
 * consultent quand le récepteur est un type DE BIBLIOTHÈQUE
 * (`android.widget.TextView`, `kotlin.String`…) — le jeu de membres COMPLET
 * (déclarés + chaîne de supertypes + propriétés dérivées des accesseurs +
 * implicites de Any/Object) d'un FQCN, lu des ENTRÉES posées.
 *
 * ## La discipline « pilotée par les entrées » (miroir de l'index, 1d)
 *
 * La vue ne lit QUE les jars/aars des entrées du classpath posé : un type
 * absent des entrées (le `java.lang.String` d'un android.jar de stub, le
 * `kotlin.String` mappé d'un stdlib seul) rend un jeu `null` — le récepteur
 * reste TYPABLE mais jamais ABSENCE-FIABLE (sélecteur muet, complétion
 * membre vide d'entrées : les EXTENSIONS de l'index se proposent encore).
 * La vue de l'HÔTE n'est jamais consultée (D6 : le moteur est
 * autonome) ; la ressource du RUNTIME n'est jamais lue (déterminisme
 * bac à sable = CI = appareil).
 *
 * ## Lecture paresseuse et tolérante
 *
 * Tout est PARESSEUX (rien n'est lu à la construction — le snapshot se
 * publie à vil coût) et TOUT est tolérant (D3) : une entrée absente, un
 * zip corrompu, un class-file hostile rendent `null`/vide, jamais
 * d'exception vers l'appelant. Les lectures sont SYNCHRONISÉES sur la vue
 * (les requêtes de session sont parallèles — ADR 0117).
 *
 * @property entrees les entrées du classpath couvert (ordre de préséance).
 */
internal class ViewJvmMembers(private val entries: List<EntryClasspathKotlin>) {

    /** Les zip ouverts par entrée (paresseux — l'ordre des entrées fait foi). */
    private val zips = arrayOfNulls<ZipFile>(entries.size)

    /** Le cache des membres DÉCLARÉS par FQCN (`null` = classe introuvable). */
    private val cacheDeclares = CacheBoundBytes<String, MembersDeclaresJvm?>(
        BUDGET_BYTES_DECLARES,
    ) { key, value -> bytesText(key) + bytesMembersDeclares(value) }

    /** Le cache des jeux COMPLETS par FQCN (`null` = chaîne non lisible). */
    private val cacheSets = CacheBoundBytes<String, SetMembersJvm?>(
        BUDGET_BYTES_SETS,
    ) { key, value -> bytesText(key) + bytesSet(value) }

    /** Le cache des infos de chaîne par (FQCN, nom) — vague 2c. */
    private val cacheMembersChain = CacheBoundBytes<Pair<String, String>, MemberChainJvm?>(
        BUDGET_BYTES_MEMBERS_CHAIN,
    ) { key, value -> bytesText(key.first) + bytesText(key.second) + 96L + bytesChain(value) }

    /** Le cache des imbriquées par FQCN parent (vague 2c — fiche 028/029). */
    private val cacheImbriques = CacheBoundBytes<String, List<String>>(
        BUDGET_BYTES_IMBRIQUES,
    ) { key, value -> bytesText(key) + bytesTexts(value) }

    /** Le cache des COMPAGNONS par FQCN (vague 2d — fiche 024). */
    private val cacheCompagnons = CacheBoundBytes<String, CompagnonJvm?>(
        BUDGET_BYTES_COMPAGNONS,
    ) { key, value -> bytesText(key) + (value?.names?.sumOf { bytesText(it) } ?: 0L) + 48L }

    /** Le cache des CHAÎNES de supertypes par FQCN (vague 2d — fiche 033). */
    private val cacheChains = CacheBoundBytes<String, List<String>?>(
        BUDGET_BYTES_CHAINS,
    ) { key, value -> bytesText(key) + bytesTexts(value) }

    /** Le cache des jeux DÉTAILLÉS par FQCN (étage 3 vague 3a — fiche 045). */
    private val cacheSetsDetailles = CacheBoundBytes<String, List<MemberDetailleJvm>?>(
        BUDGET_BYTES_SETS_DETAILLES,
    ) { key, value ->
        bytesText(key) + (value?.sumOf { bytesText(it.name) + bytesText(it.typeDetail) + 48L } ?: 0L)
    }

    /**
     * L'ANNUAIRE paresseux des types des entrées (étage 3 vague 3a —
     * fiche 045 : complétion de nom avec auto-import et complétion
     * d'import) : `null` tant qu'aucune requête ne l'exige, puis UNE
     * marche des entrées construit les trois tables — noms SIMPLES triés
     * (recherche par préfixe), noms simples → FQCN (les collisions sont
     * LÉGALES : plusieurs paquets portent un `Builder`), paquets CONNUS
     * (tout préfixe de paquet d'une classe, intermédiaires compris).
     */
    private var registry: RegistryTypesJvm? = null

    /**
     * L'annuaire des types — construit à la PREMIÈRE requête (une seule
     * marche des entrées : les noms d'entrées du zip central seuls, aucun
     * class-file n'est ouvert — la complétion de nom reste une requête
     * légère), puis servi du champ.
     *
     * @return l'annuaire immuable (jamais `null` après construction).
     */
    private fun registryTypes(): RegistryTypesJvm {
        registry?.let { return it }
        val perNameSimple = HashMap<String, MutableList<String>>()
        val pkgs = HashSet<String>()
        for (i in entries.indices) {
            val zip = zipOf(i) ?: continue
            val entriesZip = try {
                zip.entries()
            } catch (_: Exception) {
                continue
            }
            for (entry in entriesZip) {
                val name = entry.name
                if (!name.endsWith(".class")) continue
                if (name.endsWith("/module-info.class") ||
                    name.endsWith("/package-info.class")
                ) {
                    continue
                }
                val base = name.substringAfterLast('/')
                if ('\$' in base) continue
                val fqcn = name.removeSuffix(".class").replace('/', '.')
                perNameSimple.getOrPut(base.removeSuffix(".class")) { mutableListOf() }.add(fqcn)
                // Tout PRÉFIXE de paquet est un paquet CONNU (les
                // intermédiaires `android` de `android.widget.TextView`
                // n'ont aucune classe propre — ils existent pourtant).
                var pkg = fqcn
                while (true) {
                    pkg = pkg.substringBeforeLast('.', "")
                    if (pkg.isEmpty()) break
                    if (!pkgs.add(pkg)) break
                }
            }
        }
        val built = RegistryTypesJvm(
            namesSorted = perNameSimple.keys.sorted(),
            perNameSimple = perNameSimple,
            pkgs = pkgs,
        )
        registry = built
        return built
    }

    /**
     * Les FQCN des classes des entrées dont le nom SIMPLE porte ce
     * PRÉFIXE (étage 3 — fiche 045 : « types du classpath avec
     * auto-import ») : marche binaire bornée sur les noms triés, chaque
     * nom rend TOUS ses FQCN (les collisions se proposent toutes —
     * l'hôte arbitre par import).
     *
     * @param prefixe le préfixe sensible à la casse (`TextV`) ;
     * @param limite le nombre maximum de noms simples parcourus ;
     * @return les FQCN distincts, triés (déterminisme) ; liste vide sans
     * classe correspondante ou entrée lisible.
     */
    internal fun fqcnPerPrefix(prefix: String, limit: Int): List<String> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        synchronized(this) {
            val registryTypes = registryTypes()
            val found = sortedSetOf<String>()
            var index = registryTypes.namesSorted.binarySearch { name ->
                name.compareTo(prefix).takeIf { it != 0 } ?: 1
            }
            if (index < 0) index = -index - 1
            var visites = 0
            while (index < registryTypes.namesSorted.size && visites < limit) {
                val name = registryTypes.namesSorted[index]
                if (!name.startsWith(prefix)) break
                registryTypes.perNameSimple[name]?.let { found.addAll(it) }
                index++
                visites++
            }
            return found.toList()
        }
    }

    /**
     * Les SOUS-PAQUETS DIRECTS d'un paquet des entrées (étage 3 — fiche
     * 045 : « complétion import : sous-paquets du paquet tapé ») : les
     * enfants immédiats qui PORTENT des classes ou en portent plus bas
     * (`android` → `widget`, `view`…).
     *
     * @param parent le paquet parent (`android`) ;
     * @return les sous-paquets directs, TRIÉS (déterminisme) ; liste vide
     * si le paquet n'est pas connu.
     */
    internal fun subPkgsDirects(parent: String): List<String> {
        if (parent.isEmpty()) return emptyList()
        synchronized(this) {
            val registryTypes = registryTypes()
            if (parent !in registryTypes.pkgs) return emptyList()
            val target = "$parent."
            val children = sortedSetOf<String>()
            for (pkg in registryTypes.pkgs) {
                if (!pkg.startsWith(target)) continue
                children.add(target + pkg.removePrefix(target).substringBefore('.'))
            }
            return children.toList()
        }
    }

    /**
     * Les FQCN des classes directement posées dans ce PAQUET (étage 3 —
     * complétion d'import : les types directs du paquet tapé, sous les
     * sous-paquets dominants).
     *
     * @param paquet le paquet (`android.widget`) ;
     * @return les FQCN triés ; liste vide si le paquet n'est pas connu.
     */
    internal fun typesInPkg(pkg: String): List<String> {
        if (pkg.isEmpty()) return emptyList()
        synchronized(this) {
            val registryTypes = registryTypes()
            if (pkg !in registryTypes.pkgs) return emptyList()
            val target = "$pkg."
            val found = sortedSetOf<String>()
            for ((_, fqcns) in registryTypes.perNameSimple) {
                for (fqcn in fqcns) {
                    if (fqcn.startsWith(target) && fqcn.removePrefix(target).indexOf('.') == -1) {
                        found.add(fqcn)
                    }
                }
            }
            return found.toList()
        }
    }

    /**
     * Le FICHIER porteur d'un FQCN des entrées (navigation classpath —
     * test utilisateur Android) : la première entrée (ordre de préséance)
     * qui porte un class-file à ce nom gagne.
     *
     * @param fqcn le nom pleinement qualifié (`androidx.compose.material3.TextKt`) ;
     * @return le fichier jar/aar sur disque ; `null` si aucune entrée ne
     * porte la classe.
     */
    internal fun fileHolder(fqcn: String): File? {
        val target = fqcn.replace('.', '/') + ".class"
        synchronized(this) {
            for (i in entries.indices) {
                val zip = zipOf(i) ?: continue
                val entryZip = try {
                    zip.getEntry(target)
                } catch (_: Exception) {
                    null
                } ?: continue
                if (entryZip.isDirectory) continue
                return File(entries[i].path)
            }
            return null
        }
    }

    /**
     * Les membres DÉCLARÉS d'un FQCN des entrées (sans héritage).
     *
     * @param fqcn le nom pleinement qualifié (`android.widget.TextView`) ;
     * @return les membres déclarés ; `null` si la classe n'est dans AUCUNE
     * entrée (ou est illisible — la preuve d'absence se tait, D3).
     */
    internal fun membersDeclares(fqcn: String): MembersDeclaresJvm? {
        synchronized(this) {
            if (cacheDeclares.contains(fqcn)) return cacheDeclares[fqcn]
            val lus = lireMembers(fqcn)
            cacheDeclares[fqcn] = lus
            return lus
        }
    }

    /**
     * La classe existe-t-elle dans les ENTRÉES (vague 2c — fiche 044 E4 :
     * un type QUALIFIÉ existant `android.os.Bundle` rend ses segments
     * muets ; la résolution des chemins FQN s'appuie sur cette porte).
     *
     * @param fqcn le nom pleinement qualifié ;
     * @return `true` si une entrée porte un class-file lisible à ce nom.
     */
    /**
     * Les FQCN des CLASSES de premier niveau dont le nom SIMPLE porte le
     * préfixe (chantier J — Go to Class incluant bibliothèques) : balayage
     * BORNÉ de l'index central de chaque zip (les entrées `.class` de
     * premier niveau — les imbriquées `Outer$Inner.class` sont exclues).
     *
     * @param prefixe le préfixe du nom simple (VIDE interdit — la borne
     * anti-noyade vit chez l'appelant) ;
     * @param limite le plafond de rendus ;
     * @return les FQCN correspondants, ordre du zip.
     */
    internal fun namesClassesPerPrefix(prefix: String, limit: Int): List<String> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        val rendered = mutableListOf<String>()
        for ((index, entry) in entries.withIndex()) {
            if (rendered.size >= limit) break
            val zip = zipOrNul(index) ?: continue
            val entriesZip = zip.entries().asSequence()
            for (element in entriesZip) {
                if (rendered.size >= limit) break
                val name = element.name
                if (!name.endsWith(".class")) continue
                if (name.endsWith("/package-info.class") || name.endsWith("/module-info.class")) continue
                val lastSlash = name.lastIndexOf('/')
                val nameSimple = name.substring(lastSlash + 1, name.length - ".class".length)
                if (nameSimple.isEmpty() || '$' in nameSimple) continue
                if (!nameSimple.startsWith(prefix)) continue
                val pkg = if (lastSlash > 0) name.substring(0, lastSlash).replace('/', '.') else ""
                rendered.add(if (pkg.isEmpty()) nameSimple else "$pkg.$nameSimple")
            }
        }
        return rendered
    }

    /** Le zip d'une entrée, ouvert paresseusement (ou `null` si absent). */
    private fun zipOrNul(index: Int): ZipFile? {
        zips[index]?.let { return it }
        return try {
            val file = java.io.File(entries[index].path)
            if (!file.isFile) return null
            val zip = ZipFile(file)
            zips[index] = zip
            zip
        } catch (_: Throwable) {
            null
        }
    }

    internal fun possedeClass(fqcn: String): Boolean = membersDeclares(fqcn) != null

    /**
     * Le jeu de membres COMPLET d'un FQCN : les DÉCLARÉS de toute la chaîne
     * de supertypes (superclasse et interfaces, en profondeur bornée et
     * gardée contre les cycles), les PROPRIÉTÉS DÉRIVÉES des accesseurs
     * Java (`getText` → `text`, ADR 0219) et les IMPLICITES de
     * Any/Object — la matière des preuves ADR 0223 et de la complétion
     * membre.
     *
     * `java.lang.Object` est un TERMINAL CONNU (ses membres publics et
     * protégés sont le socle commun — jamais requis lisible) ; un maillon
     * manquant des entrées rend le jeu `null` (chaîne non prouvable).
     *
     * @param fqcn le nom pleinement qualifié du récepteur ;
     * @return le jeu complet ; `null` si la chaîne n'est pas lisible.
     */
    internal fun setComplet(fqcn: String): SetMembersJvm? {
        synchronized(this) {
            if (cacheSets.contains(fqcn)) return cacheSets[fqcn]
            val set = assemblerSet(fqcn)
            cacheSets[fqcn] = set
            return set
        }
    }

    /**
     * Le jeu de membres DÉTAILLÉ d'un FQCN (étage 3 vague 3a — fiche 045 :
     * « champ et méthode le long de la chaîne de supertypes ») : la MÊME
     * marche que [jeuComplet], mais chaque nom emporte son GENRE (fonction
     * ou propriété) et son TYPE de présentation (le type nu du champ, le
     * type de la propriété dérivée — nom simple, `CharSequence`) — le
     * plus dérivé gagne par nom, miroir de [chercherMembreChaine].
     *
     * @param fqcn le nom pleinement qualifié du récepteur ;
     * @return le jeu détaillé ; `null` si la chaîne n'est pas lisible.
     */
    internal fun setDetaille(fqcn: String): List<MemberDetailleJvm>? {
        synchronized(this) {
            if (cacheSetsDetailles.contains(fqcn)) return cacheSetsDetailles[fqcn]
            val set = assemblerSetDetaille(fqcn)
            cacheSetsDetailles[fqcn] = set
            return set
        }
    }

    /**
     * L'information COMPLÈTE d'un membre sur la chaîne d'un FQCN (vague
     * 2c — fiches 040/028 : le SURVOL rend `val layoutInflater:
     * LayoutInflater` AVEC son propriétaire déclarant, le TYPAGE lit le
     * type de retour du descripteur) : le PREMIER maillon de la chaîne
     * (le plus dérivé) qui déclare le nom — membre OU propriété dérivée
     * ADR 0219 — porte la réponse.
     *
     * @param fqcn le FQCN du récepteur ;
     * @param nom le nom du membre cherché ;
     * @return le membre de chaîne (propriétaire + signatures + dérivée) ;
     * `null` si la chaîne ne se lit pas ou qu'aucun maillon ne le porte.
     */
    internal fun memberChain(fqcn: String, name: String): MemberChainJvm? {
        synchronized(this) {
            val key = Pair(fqcn, name)
            if (cacheMembersChain.contains(key)) return cacheMembersChain[key]
            val member = findMemberChain(fqcn, name)
            cacheMembersChain[key] = member
            return member
        }
    }

    /**
     * Le TYPE d'un membre de la chaîne (vague 2c — le typage des sélecteurs
     * sur récepteurs de bibliothèque : `layoutInflater.inflate(…)` type le
     * récepteur `LayoutInflater` par le RETOUR du descripteur du getter).
     * Les surcharges au RETOUR divergent rendent `null` (sous-rapport D3 —
     * le sélecteur suivant reste muet, jamais faux).
     *
     * @param fqcn le FQCN du récepteur ;
     * @param nom le nom du membre ;
     * @return le FQCN Kotlin du type (retour de méthode, type de champ,
     * type de la propriété dérivée) ; `null` si absent ou divergent.
     */
    internal fun typeOfMember(fqcn: String, name: String): String? {
        val member = memberChain(fqcn, name) ?: return null
        member.propertyDerivee?.let { return it.typeFqcn }
        val results = member.signatures.mapNotNull { it.result }.toSet()
        if (results.size != 1) return null
        return results.single()
    }

    /**
     * Les noms SIMPLES des classes IMBRIQUÉES d'un FQCN des entrées
     * (vague 2c — fiche 028 : `Peinture.Capitaine.ROND` traverse
     * `Peinture$Capitaine` ; les imbriquées des SUPERTYPES entrent à la
     * clôture — `Resultats` nu hérité de `Base$Resultats`).
     *
     * @param fqcnParent le FQCN du conteneur ;
     * @return les noms simples des imbriquées DIRECTES (sans `$` interne),
     * triés (déterminisme) ; liste vide si aucune.
     */
    internal fun imbriquesOf(fqcnParent: String): List<String> {
        synchronized(this) {
            cacheImbriques[fqcnParent]?.let { return it }
            val prefix = fqcnParent.replace('.', '/') + "$"
            val found = sortedSetOf<String>()
            for (i in entries.indices) {
                val zip = zipOf(i) ?: continue
                val entriesZip = try {
                    zip.entries()
                } catch (_: Exception) {
                    continue
                }
                for (entry in entriesZip) {
                    val name = entry.name
                    if (!name.startsWith(prefix) || !name.endsWith(".class")) continue
                    // Le nom simple vit APRÈS LE DERNIER `$` (l'entrée est
                    // déjà préfixée `conteneur$` — les imbriquées profondes
                    // `A$B$C` y rendent leur feuille C, sur-approximation
                    // sûre pour la clôture).
                    val simple = name.removeSuffix(".class").substringAfterLast('$')
                    if (simple.isEmpty() || '\$' in simple) continue
                    found.add(simple)
                }
            }
            val list = found.toList()
            cacheImbriques[fqcnParent] = list
            return list
        }
    }

    /**
     * Le conteneur porte-t-il une IMBRIQUÉE de ce nom simple (vague 2c —
     * la preuve de présence du sélecteur `Capitaine` sur `Peinture`) :
     * consultation DIRECTE de l'entrée `conteneur$Nom.class`.
     *
     * @param fqcnParent le FQCN du conteneur ;
     * @param nomSimple le nom simple cherché ;
     * @return `true` si une entrée porte la classe imbriquée.
     */
    internal fun possedeNested(fqcnParent: String, nameSimple: String): Boolean {
        if (nameSimple.isEmpty() || '\$' in nameSimple) return false
        synchronized(this) {
            return entryExiste(fqcnParent.replace('.', '/') + "\$" + nameSimple + ".class")
        }
    }

    /**
     * Le COMPAGNON d'une classe du classpath (vague 2d — fiche 024 : le
     * compilateur Kotlin émet `fqcn$Companion`, les membres du compagnon
     * y vivent — `Regex.escape` est une méthode d'INSTANCE de
     * `kotlin.text.Regex$Companion`, les `const` des champs STATIQUES —
     * le lecteur ne distingue pas, il lit tout).
     *
     * Les trois états (jamais de faux positif, D3) : l'entrée ABSENTE
     * rend `null` (la classe n'a pas de compagnon — l'absence des
     * sélecteurs se prouve sur le seul jeu d'instance) ; l'entrée
     * PRÉSENTE et LISIBLE rend les NOMS (membres + propriétés dérivées
     * — la classe du compagnon est close et énumérable, l'absence y
     * reste prouvable) ; l'entrée PRÉSENTE mais ILLISIBLE rend
     * [CompagnonJvm.illisible] (la preuve se tait).
     *
     * @param fqcn le FQCN de la classe porteuse ;
     * @return le compagnon ; `null` si aucune entrée ne porte
     * `fqcn$Companion.class`.
     */
    internal fun compagnonOf(fqcn: String): CompagnonJvm? {
        synchronized(this) {
            if (cacheCompagnons.contains(fqcn)) return cacheCompagnons[fqcn]
            val nameCompanion = fqcn + "\$Companion"
            if (!entryExiste(nameCompanion.replace('.', '/') + ".class")) {
                cacheCompagnons[fqcn] = null
                return null
            }
            val declares = lireMembers(nameCompanion)
            val compagnon = if (declares == null) {
                CompagnonJvm(emptySet(), illisible = true)
            } else {
                val names = LinkedHashSet<String>()
                for (member in declares.members) names.add(member.name)
                for (derivee in declares.propertiesDerivees) names.add(derivee.name)
                CompagnonJvm(names, illisible = false)
            }
            cacheCompagnons[fqcn] = compagnon
            return compagnon
        }
    }

    /**
     * La chaîne des FQCN de SUPERTYPES d'une classe des entrées (vague 2d
     * — fiche 033 : l'extension `collect` vit sur `Flow`, le récepteur
     * `SharedFlow` l'atteint par son MAILLON DISTANCIÉ) : la fermeture
     * transitive superclass + interfaces, cycle-interrompue et bornée —
     * les TERMINAUX CONNUS (`java.lang.Object`, `kotlin.Any`,
     * `java.lang.Enum`) n'y entrent PAS (leurs membres sont le socle
     * commun, jamais des clés d'extensions).
     *
     * @param fqcn le FQCN de départ ;
     * @return les FQCN des maillons (le récepteur EXCLU) ; `null` si un
     * maillon manque des entrées (chaîne non lisible — miroir de
     * [jeuComplet]).
     */
    internal fun chainsOf(fqcn: String): List<String>? {
        synchronized(this) {
            if (cacheChains.contains(fqcn)) return cacheChains[fqcn]
            val maillons = LinkedHashSet<String>()
            val visites = HashSet<String>()
            val stack = ArrayDeque<String>()
            stack.addLast(fqcn)
            var depth = 0
            var readable = true
            while (stack.isNotEmpty()) {
                if (++depth > DEPTH_MAX) {
                    readable = false
                    break
                }
                val current = stack.removeLast()
                if (!visites.add(current)) continue
                if (current == "java.lang.Object" || current == "kotlin.Any" ||
                    current == "java.lang.Enum"
                ) {
                    continue
                }
                val declares = lireMembers(current)
                if (declares == null) {
                    readable = false
                    break
                }
                if (current != fqcn) maillons.add(current)
                declares.superFqcn?.let { stack.addLast(it) }
                stack.addAll(declares.interfaces)
            }
            val result = if (readable) maillons.toList() else null
            cacheChains[fqcn] = result
            return result
        }
    }

    /**
     * Les FQCN des classes des entrées portant EXACTEMENT ce nom simple
     * (quick-fix d'import `importsCandidats`, fiche 046) : les entrées sont
     * parcourues en ordre de préséance, les classes INTERNES (`$`) et les
     * fichiers spéciaux (`module-info`, `package-info`) sont ÉCARTÉS.
     *
     * @param nomSimple le nom cherché (`TextView`) ;
     * @return les FQCN distincts, TRIÉS (déterminisme) ; liste vide si
     * aucune entrée ne porte ce nom.
     */
    internal fun fqcnPerNameSimple(nameSimple: String): List<String> {
        synchronized(this) {
            val found = sortedSetOf<String>()
            for (i in entries.indices) {
                val zip = zipOf(i) ?: continue
                val prefix = "$nameSimple.class"
                val entriesZip = try {
                    zip.entries()
                } catch (_: Exception) {
                    continue
                }
                for (entry in entriesZip) {
                    val name = entry.name
                    if (!name.endsWith(".class")) continue
                    if (name.endsWith("/module-info.class") ||
                        name.endsWith("/package-info.class")
                    ) {
                        continue
                    }
                    val base = name.substringAfterLast('/')
                    if (base != prefix) continue
                    if ('\$' in base) continue
                    found.add(name.removeSuffix(".class").replace('/', '.'))
                }
            }
            return found.toList()
        }
    }

    // ------------------------------------------------------------------
    // Assemblage du jeu complet (la chaîne de supertypes).
    // ------------------------------------------------------------------

    /**
     * Assemble le jeu complet par marche en profondeur bornée de la chaîne
     * des supertypes (cycle-interrompue ; `java.lang.Object` terminal).
     *
     * @param fqcn le FQCN de départ ;
     * @return le jeu ; `null` si un maillon manque des entrées.
     */
    private fun assemblerSet(fqcn: String): SetMembersJvm? {
        val names = LinkedHashSet<String>()
        val visites = HashSet<String>()
        val stack = ArrayDeque<String>()
        stack.addLast(fqcn)
        var depth = 0
        while (stack.isNotEmpty()) {
            if (++depth > DEPTH_MAX) return null
            val current = stack.removeLast()
            if (!visites.add(current)) continue
            if (current == "java.lang.Object" || current == "kotlin.Any") {
                names.addAll(IMPLICITS_ANY)
                continue
            }
            if (current == "java.lang.Enum") {
                // TERMINAL CONNU (vague 2c — fiche 032) : la superclasse
                // BINAIRE de tout enum Kotlin vit dans le JDK, jamais dans
                // les entrées — ses membres y sont le socle commun des
                // récepteurs d'enum (sur-approximation conservatrice : le
                // silence prime, jamais un faux positif).
                names.addAll(IMPLICITS_ENUM)
                continue
            }
            val declares = lireMembers(current) ?: return null
            for (member in declares.members) names.add(member.name)
            for (derivee in declares.propertiesDerivees) names.add(derivee.name)
            declares.superFqcn?.let { stack.addLast(it) }
            stack.addAll(declares.interfaces)
        }
        names.addAll(IMPLICITS_ANY)
        return SetMembersJvm(names)
    }

    /**
     * Assemble le jeu DÉTAILLÉ par la même marche bornée que
     * [assemblerJeu] (chaîne de supertypes, cycle-interrompue, terminaux
     * connus) — chaque nom emporte genre et type de présentation, le
     * PREMIER maillon déclarant gagne (le plus dérivé).
     *
     * @param fqcn le FQCN de départ ;
     * @return le jeu détaillé ; `null` si un maillon manque des entrées.
     */
    private fun assemblerSetDetaille(fqcn: String): List<MemberDetailleJvm>? {
        val members = LinkedHashMap<String, MemberDetailleJvm>()
        fun add(detaille: MemberDetailleJvm) {
            if (detaille.name !in members) members[detaille.name] = detaille
        }
        val visites = HashSet<String>()
        val stack = ArrayDeque<String>()
        stack.addLast(fqcn)
        var depth = 0
        while (stack.isNotEmpty()) {
            if (++depth > DEPTH_MAX) return null
            val current = stack.removeLast()
            if (!visites.add(current)) continue
            if (current == "java.lang.Object" || current == "kotlin.Any") {
                IMPLICITS_ANY.forEach { add(MemberDetailleJvm(it, KindMemberInherited.FUNCTION, null)) }
                continue
            }
            if (current == "java.lang.Enum") {
                IMPLICITS_ENUM.forEach { add(MemberDetailleJvm(it, KindMemberInherited.PROPERTY, null)) }
                continue
            }
            val declares = lireMembers(current) ?: return null
            for (member in declares.members) {
                add(
                    MemberDetailleJvm(
                        name = member.name,
                        kind = if (member.isField) KindMemberInherited.PROPERTY else KindMemberInherited.FUNCTION,
                        typeDetail = member.result()?.substringAfterLast('.'),
                    ),
                )
            }
            for (derivee in declares.propertiesDerivees) {
                add(
                    MemberDetailleJvm(
                        name = derivee.name,
                        kind = KindMemberInherited.PROPERTY,
                        typeDetail = derivee.typeFqcn?.substringAfterLast('.'),
                    ),
                )
            }
            declares.superFqcn?.let { stack.addLast(it) }
            stack.addAll(declares.interfaces)
        }
        IMPLICITS_ANY.forEach { add(MemberDetailleJvm(it, KindMemberInherited.FUNCTION, null)) }
        return members.values.toList()
    }

    /**
     * Cherche un membre PAR NOM sur la chaîne (vague 2c) : le premier
     * maillon qui DÉCLARE le nom (membre brut ou propriété dérivée)
     * — le plus dérivé gagne, miroir de la sémantique de surcharge.
     */
    private fun findMemberChain(fqcn: String, name: String): MemberChainJvm? {
        val visites = HashSet<String>()
        val stack = ArrayDeque<String>()
        stack.addLast(fqcn)
        var depth = 0
        while (stack.isNotEmpty()) {
            if (++depth > DEPTH_MAX) return null
            val current = stack.removeLast()
            if (!visites.add(current)) continue
            // Les TERMINAUX CONNUS ne portent RIEN de lisible dans les
            // entrées — la marche CONTINUE sur le reste de la pile (étage
            // 3, fiche 045 : le récepteur TextView porte des INTERFACES
            // dont la superclasse binaire EST Object — l'exploration
            // d'Object AVANT la superclasse View ne doit pas éteindre la
            // recherche d'un membre hérité ; miroir de [assemblerJeu]).
            if (current == "java.lang.Object" || current == "kotlin.Any") continue
            if (current == "java.lang.Enum") continue
            val declares = lireMembers(current) ?: return null
            val signatures = declares.members.filter { it.name == name }
                .map { SignatureJvm(it.name, it.isField, it.parameters(), it.result()) }
            val derivee = declares.propertiesDerivees.firstOrNull { it.name == name }
            if (signatures.isNotEmpty() || derivee != null) {
                return MemberChainJvm(current, signatures, derivee)
            }
            declares.superFqcn?.let { stack.addLast(it) }
            stack.addAll(declares.interfaces)
        }
        return null
    }

    // ------------------------------------------------------------------
    // Lecture des entrées (le lecteur maison des membres).
    // ------------------------------------------------------------------

    /**
     * Lit les membres déclarés d'un FQCN dans la PREMIÈRE entrée qui le
     * porte (ordre de préséance du classpath).
     *
     * @param fqcn le nom pleinement qualifié ;
     * @return les membres déclarés avec la chaîne écrite ; `null` si
     * introuvable ou illisible (D3).
     */
    private fun lireMembers(fqcn: String): MembersDeclaresJvm? {
        val path = fqcn.replace('.', '/') + ".class"
        for (i in entries.indices) {
            val zip = zipOf(i) ?: continue
            val bytes = try {
                val entry = zip.getEntry(path) ?: continue
                zip.getInputStream(entry).use { it.readBytes() }
            } catch (_: Exception) {
                continue
            }
            return ReaderMembersClass.lire(bytes)
        }
        return null
    }

    /** Une entrée de zip existe-t-elle dans l'une des entrées posées ? */
    private fun entryExiste(path: String): Boolean {
        for (i in entries.indices) {
            val zip = zipOf(i) ?: continue
            try {
                if (zip.getEntry(path) != null) return true
            } catch (_: Exception) {
                continue
            }
        }
        return false
    }

    /**
     * Le zip ouvert d'une entrée (paresseux, CACHÉ — la vue vit tant que le
     * snapshot la sert ; l'abandon du snapshot rend le zip unreachable et le
     * nettoyeur du JDK le referme ; une entrée JAR est lue telle quelle, une
     * AAR est lue dans son `classes.jar` imbriqué).
     *
     * @param index l'ordre de l'entrée dans le classpath ;
     * @return le zip ouvert ; `null` si l'entrée est absente/corrompue.
     */
    private fun zipOf(index: Int): ZipFile? {
        zips[index]?.let { return it }
        val entry = entries[index]
        if (entry.kind != KindEntryKotlin.JAR && entry.kind != KindEntryKotlin.AAR) return null
        val file = File(entry.path)
        if (!file.isFile) return null
        val zip = try {
            if (entry.kind == KindEntryKotlin.JAR) {
                ZipFile(file)
            } else {
                // AAR : les classes vivent dans classes.jar — un zip IMBRIQUÉ
                // est lu en mémoire (miroir minimal du décodage 1d).
                val externe = ZipFile(file)
                val bytes = try {
                    val entryInternal = externe.getEntry("classes.jar") ?: run {
                        externe.close()
                        return null
                    }
                    externe.getInputStream(entryInternal).use { it.readBytes() }
                } finally {
                    externe.close()
                }
                ZipFile(
                    File.createTempFile("vuejvm-aar", ".jar").apply {
                        deleteOnExit()
                        writeBytes(bytes)
                    },
                )
            }
        } catch (_: Exception) {
            return null
        }
        zips[index] = zip
        return zip
    }

    /** Le companion des constantes et implicites. */
    private companion object {
        /** La borne de profondeur de la chaîne de supertypes. */
        private const val DEPTH_MAX: Int = 24

        /**
         * Les membres IMPLICITES de `java.lang.Object`/`kotlin.Any` — le
         * socle commun de tout récepteur (miroir de
         * `UniversPreuves.MEMBRES_IMPLICITS`, conservateur : les membres
         * protégés compris).
         */
        private val IMPLICITS_ANY: List<String> = listOf(
            "equals", "hashCode", "toString", "getClass", "wait", "notify",
            "notifyAll", "clone", "finalize",
        )

        /**
         * Les membres IMPLICITES de `java.lang.Enum` (vague 2c — le socle
         * commun des récepteurs d'enum : `name`, `ordinal`, `compareTo`…
         * sur-approximation conservatrice).
         */
        private val IMPLICITS_ENUM: List<String> = IMPLICITS_ANY + listOf(
            "name", "ordinal", "compareTo", "describeConstable", "getDeclaringClass",
        )

        // ── V-A : les BUDGETS D'OCTETS des caches (ADR 0117/0134 — chaque
        // cache déclare un plafond en octets ESTIMÉS ; la vidange au
        // plafond est TOTALE : tout se reconstruit à la demande, jamais
        // une perte de justesse). Les ordres de grandeur visent un appareil
        // Android modeste : ~10 Mo cumulés maximum pour la vue JVM.
        private const val BUDGET_BYTES_DECLARES: Long = 4L * 1024 * 1024
        private const val BUDGET_BYTES_SETS: Long = 2L * 1024 * 1024
        private const val BUDGET_BYTES_SETS_DETAILLES: Long = 2L * 1024 * 1024
        private const val BUDGET_BYTES_MEMBERS_CHAIN: Long = 2L * 1024 * 1024
        private const val BUDGET_BYTES_IMBRIQUES: Long = 1024L * 1024
        private const val BUDGET_BYTES_COMPAGNONS: Long = 512L * 1024
        private const val BUDGET_BYTES_CHAINS: Long = 512L * 1024

        /** L'estimation en octets d'une chaîne (en-tête objet + chars UTF-16). */
        private fun bytesText(text: String?): Long =
            if (text == null) 0L else 40L + 2L * text.length

        /** L'estimation en octets d'une liste de chaînes. */
        private fun bytesTexts(texts: List<String>?): Long =
            if (texts == null) 0L else 40L + texts.sumOf { bytesText(it) }

        /** L'estimation en octets d'une lecture déclarée (membres + dérivées). */
        private fun bytesMembersDeclares(declares: MembersDeclaresJvm?): Long {
            if (declares == null) return 0L
            val members = declares.members.sumOf {
                bytesText(it.name) + bytesText(it.descriptor) + 32L
            }
            val derivees = declares.propertiesDerivees.sumOf {
                bytesText(it.name) + bytesText(it.typeFqcn) + 32L
            }
            return 64L + members + derivees +
                bytesText(declares.superFqcn) + bytesTexts(declares.interfaces)
        }

        /** L'estimation en octets d'un jeu complet. */
        private fun bytesSet(set: SetMembersJvm?): Long =
            if (set == null) 0L else 48L + set.names.sumOf { bytesText(it) }

        /** L'estimation en octets d'une info de chaîne (signatures). */
        private fun bytesChain(member: MemberChainJvm?): Long {
            if (member == null) return 0L
            val signatures = member.signatures.sumOf {
                bytesText(it.name) + bytesText(it.result) + bytesTexts(it.parameters) + 40L
            }
            return 48L + bytesText(member.owner) + signatures
        }
    }

    /**
     * V-A — l'OCCUPATION ESTIMÉE des caches de la vue (observabilité du
     * budget octets — le banc et l'hôte s'en servent).
     */
    internal fun occupationBytesEstimee(): Long = synchronized(this) {
        cacheDeclares.bytesEstimated + cacheSets.bytesEstimated + cacheSetsDetailles.bytesEstimated +
            cacheMembersChain.bytesEstimated + cacheImbriques.bytesEstimated +
            cacheCompagnons.bytesEstimated + cacheChains.bytesEstimated
    }

    /**
     * V-A — VIDANGE des caches de lecture paresseuse (ADR 0117/0134 : la
     * réponse à la pression mémoire de l'hôte — tout se RECONSTRUIT à la
     * demande, jamais une perte de justesse). L'ANNUAIRE des types (une
     * marche des zips) ne se vidange qu'à la demande explicite.
     *
     * @param avecAnnuaire `true` pour vidanger AUSSI l'annuaire des types
     * (pression CRITIQUE/URGENTE — sa reconstruction re-marche les entrées).
     */
    internal fun clearCaches(withRegistry: Boolean) {
        synchronized(this) {
            cacheDeclares.clear()
            cacheSets.clear()
            cacheSetsDetailles.clear()
            cacheMembersChain.clear()
            cacheImbriques.clear()
            cacheCompagnons.clear()
            cacheChains.clear()
            if (withRegistry) registry = null
        }
    }
}

/**
 * V-A — une table de cache BORNÉE EN OCTETS ESTIMÉS (ADR 0117/0134 : chaque
 * cache déclare son plafond ; la vidange AU PLAFOND est TOTALE — tout ce qui
 * s'y trouve se RECONSTRUIT à la demande, jamais une perte de justesse).
 * L'estimation est CONSCIENTE (en-têtes d'objets + chars UTF-16) : elle
 * sur-estime légèrement plutôt que de sous-estimer.
 *
 * @param K le type de clé ;
 * @param V le type de valeur (`null` EST une valeur cachable — le témoin
 * « introuvable » compte dans le budget) ;
 * @param budgetOctets le plafond en octets estimés ;
 * @param estimation l'estimation en octets d'une entrée (clé + valeur).
 */
internal class CacheBoundBytes<K, V>(
    private val budgetBytes: Long,
    private val estimation: (K, V) -> Long,
) {

    private val table = HashMap<K, V>()

    /** Les octets estimés occupés (observabilité). */
    internal var bytesEstimated: Long = 0L
        private set

    /** L'entrée existe-t-elle (témoin « introuvable » compris) ? */
    internal fun contains(key: K): Boolean = table.containsKey(key)

    /** L'entrée cachée (ou `null` si absente — le témoin null EST retourné). */
    internal operator fun get(key: K): V? = table[key]

    /**
     * Cache l'entrée : au-delà du PLAFOND d'octets estimés, la table se
     * VIDANGE ENTIÈREMENT avant d'accueillir la nouvelle entrée (tout se
     * reconstruit — jamais de perte de justesse).
     */
    internal operator fun set(key: K, value: V) {
        if (table.containsKey(key)) {
            bytesEstimated -= estimation(key, table[key] as V)
        }
        val cout = estimation(key, value)
        if (bytesEstimated + cout > budgetBytes) {
            table.clear()
            bytesEstimated = 0L
        }
        table[key] = value
        bytesEstimated += cout
    }

    /** Vidange explicite (pression mémoire — la reconstruction est à la demande). */
    internal fun clear() {
        table.clear()
        bytesEstimated = 0L
    }
}

/**
 * Les membres DÉCLARÉS d'une classe du classpath (sans héritage) —
 * vague 2c : les DESCRIPTEURS sont portés (typage, survol, dérivation
 * consciente des signatures).
 *
 * @property membres les champs et méthodes NON synthétiques NON pont (les
 * constructeurs `<init>`/`<clinit>` exclus) AVEC leurs descripteurs ;
 * @property proprietesDerivees les propriétés dérivées des accesseurs Java
 * (ADR 0219, consciente des descripteurs depuis la vague 2c : un getter à
 * PARAMÈTRE ne synthétise RIEN — `getDrawable(I)` n'est pas `drawable` ;
 * `getText()` → `text` VAL, `setText(X)` → `text` VAR) ;
 * @property superFqcn la superclasse ÉCRITE (`null` = racine) ;
 * @property interfaces les interfaces directes ÉCRITES.
 */
internal class MembersDeclaresJvm(
    internal val members: List<MemberJvm>,
    internal val propertiesDerivees: List<PropertyDeriveeJvm>,
    internal val superFqcn: String?,
    internal val interfaces: List<String>,
    /** Les DRAPEAUX D'ACCÈS de la CLASSE (étage 6 — fiche 018 : le genre `public class/interface/enum` de la fiche structurelle, ACC_INTERFACE 0x0200, ACC_ENUM 0x4000, ACC_FINAL 0x0010). */
    internal val accesClass: Int = 0,
)

/**
 * Un membre JVM lu du class-file (vague 2c — le descripteur compris).
 *
 * @property nom le nom appelé ;
 * @property descripteur le descripteur de champ/méthode (`(I)Ljava/lang/String;`) ;
 * @property estChamp `true` pour un champ, `false` pour une méthode.
 */
internal class MemberJvm(
    internal val name: String,
    internal val descriptor: String,
    internal val isField: Boolean,
    /** Le membre est ABSTAIT au bytecode (ACC_ABSTRACT — vague 2f : les membres à implémenter d'un supertype classpath). */
    internal val isAbstrait: Boolean = false,
    /** Les DRAPEAUX D'ACCÈS du membre (étage 6 — fiche 018 : public/privé/statique/final de la fiche structurelle). */
    internal val acces: Int = 0,
) {
    /** Les types FQCN Kotlin des PARAMÈTRES (`null` si tableau/illisible). */
    internal fun parameters(): List<String>? = DescriptorsJvm.parameters(descriptor)

    /**
     * Le type FQCN Kotlin du RETOUR ou du CHAMP (`null` si tableau/
     * illisible) — vague 2d : un descripteur de CHAMP n'a PAS la forme
     * `(params)retour`, c'est le TYPE NU du champ (`Lexo/theme/Typography;`)
     * — le dépouillement s'y adapte (le survol d'un membre d'objet
     * `MaterialTheme.typography` rend son type, fiche 033).
     */
    internal fun result(): String? =
        if (isField) {
            DescriptorsJvm.typeNu(descriptor)
        } else {
            DescriptorsJvm.result(descriptor)
        }
}

/**
 * Une propriété DÉRIVÉE d'un accesseur Java (ADR 0219 — vague 2c : le type
 * et le genre VAL/VAR suivent le descripteur).
 *
 * @property nom le nom dérivé (`text`, `isEnabled`) ;
 * @property typeFqcn le FQCN Kotlin du type (retour du getter, paramètre du
 * setter) ;
 * @property estVar `true` si un SETTER (ou le setter seul) la porte —
 * l'affectation nue y résout.
 */
internal class PropertyDeriveeJvm(
    internal val name: String,
    internal val typeFqcn: String?,
    internal val isVar: Boolean,
)

/**
 * La signature dépouillée d'un membre JVM (vague 2c — le rendu du survol
 * `fun getString(Int): String`).
 *
 * @property nom le nom appelé ;
 * @property estChamp `true` pour un champ ;
 * @property parametres les types FQCN Kotlin des paramètres (méthodes) ;
 * @property retour le type FQCN Kotlin du retour ou du champ.
 */
internal class SignatureJvm(
    internal val name: String,
    internal val isField: Boolean,
    internal val parameters: List<String>?,
    internal val result: String?,
)

/**
 * L'information complète d'un membre TROUVÉ sur une chaîne de supertypes
 * (vague 2c — le survol et le typage des membres hérités).
 *
 * @property proprietaire le FQCN du maillon DÉCLARANT (le plus dérivé) ;
 * @property signatures les signatures portées au nom (surcharges) ;
 * @property proprieteDerivee la dérivation ADR 0219 le cas échéant.
 */
internal class MemberChainJvm(
    internal val owner: String,
    internal val signatures: List<SignatureJvm>,
    internal val propertyDerivee: PropertyDeriveeJvm?,
)

/**
 * Le COMPAGNON d'une classe du classpath (vague 2d — fiche 024) : les
 * NOMS appelables du compagnon `fqcn$Companion`, ou le témoin ILLISIBLE
 * qui muet la preuve (D3).
 *
 * @property noms les noms des membres + propriétés dérivées du compagnon ;
 * @property illisible l'entrée compagnon existe mais ne se parse PAS — la
 * preuve d'absence se tait (univers ouvert).
 */
internal class CompagnonJvm(
    internal val names: Set<String>,
    internal val illisible: Boolean,
)

/**
 * Un membre du jeu DÉTAILLÉ (étage 3 vague 3a — fiche 045) : le nom, son
 * genre et son type de présentation (nom SIMPLE — `CharSequence`), la
 * matière des propositions de complétion membre riches.
 *
 * @property nom le nom appelé ;
 * @property genre fonction ou propriété ;
 * @property typeDetail le type de présentation (nom simple), `null` sans
 * type démontrable (une fonction sans détail de signature).
 */
internal class MemberDetailleJvm(
    internal val name: String,
    internal val kind: KindMemberInherited,
    internal val typeDetail: String?,
)

/**
 * Le jeu de membres COMPLET d'un récepteur classpath (la matière des
 * preuves ADR 0223 — présence et absence) : déclarés de toute la chaîne,
 * propriétés dérivées et implicites de Any/Object.
 *
 * @property noms les noms appelables (dédupliqués, ordre de rencontre).
 */
internal class SetMembersJvm(internal val names: Set<String>) {

    /**
     * Le nom est-il un membre du jeu ?
     *
     * @param nom le nom du sélecteur ;
     * @return `true` si présent (la référence RÉSOUT).
     */
    internal fun contains(name: String): Boolean = name in names
}

/**
 * L'ANNUAIRE des types des entrées du classpath (étage 3 vague 3a —
 * fiche 045) : la structure servie par la marche paresseuse de la vue —
 * noms simples TRIÉS (recherche par préfixe en binaire), noms simples →
 * FQCN (les collisions se proposent toutes), paquets CONNUS
 * (intermédiaires compris).
 *
 * @property nomsTries les noms SIMPLES des classes, triés ;
 * @property parNomSimple les FQCN par nom simple ;
 * @property paquets les paquets portant (ou précédant) des classes.
 */
internal class RegistryTypesJvm internal constructor(
    internal val namesSorted: List<String>,
    internal val perNameSimple: Map<String, List<String>>,
    internal val pkgs: Set<String>,
)

/**
 * Le dépouillement des DESCRIPTEURS de la JVMS §4.3 (vague 2c) : les types
 * de paramètres et de retour en FQCN KOTLIN (`I` → `kotlin.Int`,
 * `Ljava/lang/String;` → `java.lang.String`, `V` → `kotlin.Unit`) ; les
 * TABLEAUX (`[I`) rendent `null` (conservateur — le membre reste muet,
 * jamais faux).
 */
internal object DescriptorsJvm {

    /** Les types FQCN Kotlin des paramètres du descripteur (`null` si tableau). */
    internal fun parameters(descriptor: String): List<String>? {
        val closing = descriptor.indexOf(')')
        if (closing <= 0 || !descriptor.startsWith("(")) return null
        return lire(descriptor, 1, closing)?.first
    }

    /** Le type FQCN Kotlin du retour du descripteur (`null` si tableau). */
    internal fun result(descriptor: String): String? {
        val closing = descriptor.indexOf(')')
        if (closing < 0 || !descriptor.startsWith("(")) return null
        return lire(descriptor, closing + 1, descriptor.length)?.first?.singleOrNull()
    }

    /**
     * Le type FQCN Kotlin d'un descripteur de CHAMP NU (vague 2d — le type
     * DU champ, pas un retour : `Lexo/theme/Typography;` →
     * `exo.theme.Typography`) ; `null` si tableau/illisible (conservateur).
     */
    internal fun typeNu(descriptor: String): String? {
        if (descriptor.startsWith("(")) return null
        return lire(descriptor, 0, descriptor.length)?.first?.singleOrNull()
    }

    /** La lecture d'une tranche de descripteur (types lus, position finale). */
    private fun lire(descriptor: String, start: Int, end: Int): Pair<List<String>, Int>? {
        val types = mutableListOf<String>()
        var i = start
        while (i < end) {
            when (val c = descriptor[i]) {
                'L' -> {
                    val pointVirgule = descriptor.indexOf(';', i)
                    if (pointVirgule < 0 || pointVirgule >= end) return null
                    types.add(descriptor.substring(i + 1, pointVirgule).replace('/', '.'))
                    i = pointVirgule + 1
                }
                '[', 'V' -> return null // tableau : conservateur (D3).
                else -> {
                    val fqcn = PRIMITIFS[c] ?: return null
                    types.add(fqcn)
                    i++
                }
            }
        }
        return Pair(types, i)
    }

    /** Les primitifs JVM → FQCN Kotlin. */
    private val PRIMITIFS: Map<Char, String> = mapOf(
        'Z' to "kotlin.Boolean", 'B' to "kotlin.Byte", 'C' to "kotlin.Char",
        'S' to "kotlin.Short", 'I' to "kotlin.Int", 'J' to "kotlin.Long",
        'F' to "kotlin.Float", 'D' to "kotlin.Double",
    )
}

/**
 * Le lecteur maison des MEMBRES d'un class-file (JLS §4 : pool de
 * constantes, `fields_count`/`methods_count`, en-têtes u2×3 par membre) —
 * la même discipline octet par octet que `LecteurClassBrut` (R5), le
 * périmètre des membres ET DESCRIPTEURS EN PLUS ; les attributs sont sautés
 * balancés. Tolérant (D3) : tout écart rend `null`, jamais d'exception.
 */
private object ReaderMembersClass {

    /** Magie d'un fichier de classe JVM. */
    private const val MAGIE_CLASS: Int = 0xCAFEBABE.toInt()

    /** Accès SYNTHETIC (les membres générés ne sont pas appelables par nom). */
    private const val ACC_SYNTHETIC: Int = 0x1000

    /** Accès BRIDGE (les ponts génériques ne sont pas appelables par nom). */
    private const val ACC_BRIDGE: Int = 0x0040

    /** Accès ABSTRACT (vague 2f — les membres à implémenter d'un supertype). */
    private const val ACC_ABSTRACT_METHOD: Int = 0x0400

    /**
     * Lit les membres déclarés d'un class-file.
     *
     * @param octets les octets du `.class` ;
     * @return les membres + la chaîne écrite ; `null` si illisible (D3 —
     * le consommateur sous-rapporte, jamais d'exception).
     */
    internal fun lire(bytes: ByteArray): MembersDeclaresJvm? {
        return try {
            lireOrNull(bytes)
        } catch (_: Exception) {
            null
        }
    }

    /** Le corps de lecture (toute exception devient `null` par [lire]). */
    private fun lireOrNull(bytes: ByteArray): MembersDeclaresJvm? {
        val stream = DataInputStream(ByteArrayInputStream(bytes))
        if (stream.readInt() != MAGIE_CLASS) return null
        stream.readInt() // version mineure + majeure.
        val compte = stream.readUnsignedShort()
        val utf8 = arrayOfNulls<String>(compte)
        // L'indirection des constantes CLASS (tag 7 : index → name_index)
        // — sans elle, la superclasse et les interfaces restent muettes.
        val classes = IntArray(compte)
        var i = 1
        while (i < compte) {
            val tag = stream.readUnsignedByte()
            when (tag) {
                1 -> {
                    val length = stream.readUnsignedShort()
                    val text = ByteArray(length)
                    stream.readFully(text)
                    utf8[i] = text.toString(Charsets.UTF_8)
                }
                3, 4 -> stream.skipBytes(4)
                5, 6 -> {
                    stream.skipBytes(8)
                    i++ // les longs/doubles occupent DEUX index du pool.
                }
                7 -> classes[i] = stream.readUnsignedShort()
                8, 16, 19, 20 -> stream.skipBytes(2)
                9, 10, 11, 12, 17, 18 -> stream.skipBytes(4)
                15 -> stream.skipBytes(3)
                else -> return null
            }
            i++
        }
        fun nameClass(index: Int): String? {
            if (index <= 0 || index >= compte) return null
            return utf8[classes[index]]?.replace('/', '.')
        }

        val accesClass = stream.readUnsignedShort() // access_flags (fiche 018 : le genre).
        stream.skipBytes(2) // this_class.
        val superIndex = stream.readUnsignedShort()
        val superFqcn = if (superIndex == 0) null else nameClass(superIndex)
        val nbInterfaces = stream.readUnsignedShort()
        val interfaces = mutableListOf<String>()
        repeat(nbInterfaces) {
            nameClass(stream.readUnsignedShort())?.let { interfaces.add(it) }
        }

        val members = mutableListOf<MemberJvm>()
        for (isField in listOf(true, false)) {
            val nombre = stream.readUnsignedShort()
            repeat(nombre) {
                val acces = stream.readUnsignedShort()
                val name = utf8[stream.readUnsignedShort()] ?: return null
                val descriptor = utf8[stream.readUnsignedShort()] ?: return null
                val nbAttributes = stream.readUnsignedShort()
                repeat(nbAttributes) {
                    stream.skipBytes(2)
                    val length = stream.readInt()
                    stream.skipBytes(length)
                }
                if (name == "<init>" || name == "<clinit>") return@repeat
                if (acces and (ACC_SYNTHETIC or ACC_BRIDGE) != 0) return@repeat
                members.add(MemberJvm(name, descriptor, isField, acces and ACC_ABSTRACT_METHOD != 0, acces))
            }
        }

        // La dérivation ADR 0219 CONSCIENTE des descripteurs (vague 2c) :
        // `getText()` (aucun paramètre, retour non void) → `text` VAL ;
        // `isEnabled()` → `isEnabled` VAL ; `setText(X)` (un paramètre,
        // retour void) → `text` VAR ; un getter À PARAMÈTRE ne synthétise
        // RIEN (`getDrawable(I)` n'est pas `drawable` — fiche 040).
        val derivees = LinkedHashMap<String, PropertyDeriveeJvm>()
        for (member in members) {
            if (member.isField) continue
            val parameters = member.parameters() ?: continue
            val result = member.result()
            val name = member.name
            if (name.length > 3 && name.startsWith("get") && parameters.isEmpty() && result != null && result != "kotlin.Unit") {
                val property = name.substring(3).replaceFirstChar { it.lowercaseChar() }
                inscrireDerivee(derivees, property, result, isVar = false)
            } else if (name.length > 2 && name.startsWith("is") && parameters.isEmpty() && result != null && result != "kotlin.Unit") {
                inscrireDerivee(derivees, name, result, isVar = false)
            } else if (name.length > 3 && name.startsWith("set") && parameters.size == 1) {
                val property = name.substring(3).replaceFirstChar { it.lowercaseChar() }
                inscrireDerivee(derivees, property, parameters.single(), isVar = true)
            }
        }
        return MembersDeclaresJvm(members, derivees.values.toList(), superFqcn, interfaces, accesClass)
    }

    /** Inscrire une dérivation (getter+setter → VAR, getter seul → VAL). */
    private fun inscrireDerivee(
        derivees: LinkedHashMap<String, PropertyDeriveeJvm>,
        name: String,
        typeFqcn: String,
        isVar: Boolean,
    ) {
        if (name.isEmpty()) return
        val current = derivees[name]
        if (current == null) {
            derivees[name] = PropertyDeriveeJvm(name, typeFqcn, isVar)
        } else if (isVar) {
            derivees[name] = PropertyDeriveeJvm(name, current.typeFqcn ?: typeFqcn, true)
        }
    }
}
