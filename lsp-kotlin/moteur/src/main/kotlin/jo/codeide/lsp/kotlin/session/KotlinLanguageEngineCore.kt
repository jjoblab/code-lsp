// CodeIDE — moteur de langage Kotlin noyau (module :kotlin, étage 1 vague
// 1b — session documents ; vague 1d — la passe nourrit réellement l'index
// des appelables ; vague 1e — les racines nourrissent les classes
// synthétiques). Code NEUF jjoblab (contrat : fiches 049/042 puis
// 008/009/034 du cahier ; nourrissage moteur ADR 0211 : une passe par sync
// sur fil dédié, snapshot immuable publié, sessions branchées sans
// re-lecture).
package jo.codeide.lsp.kotlin.session

import java.io.File
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.api.KotlinLanguageSession
import jo.codeide.lsp.kotlin.index.IndexCallablesKotlin
import jo.codeide.lsp.kotlin.index.PasseurIndexationKotlin
import jo.codeide.lsp.kotlin.synthetics.ClassesSynthetic

/**
 * Le moteur de langage Kotlin du NOYAU — fournisseur du SPI
 * [ServiceMoteurLangageKotlin] (chargé par [ServiceMoteurLangageKotlin.unique]
 * via ServiceLoader ou repli).
 *
 * ## Nourrissage (ADR 0211 — fiches 042/009)
 *
 * Le moteur est NOURRICIER : [definirClasspath] confie le classpath au
 * PILOTE de passages ([PasseurIndexationKotlin]) — la passe part sur le fil
 * démon dédié (segments des bibliothèques, puis scan des sources), PUBLIE
 * le snapshot immuable à l'issue des segments et rend IMMÉDIATEMENT ; les
 * sessions créées se branchent dessus sans rien relire, et consultent
 * l'état publié À CHAQUE requête (sous-lecture honnête tant que rien n'est
 * couvert, guérison à la requête suivante dès publication).
 *
 * ## Sessions
 *
 * Chaque [creerSession] rend une session NEUVE et étanche (états
 * indépendants — fiche 049) : documents, classpath et scan propres à la
 * session ; seuls l'index des appelables et la passe du moteur sont
 * PARTAGÉS entre les sessions d'un même moteur.
 *
 * ## Classes synthétiques (vague 1e — voie C R1/R2)
 *
 * Le moteur possède AUSSI les classes synthétiques Android
 * ([ClassesSynthetiques] — R, BuildConfig, ViewBinding/DataBinding avant
 * tout build) : [definirClasspath] y pose les racines sources au moment
 * de la synchronisation (invalidation immédiate au changement, calcul
 * PARESSEUX au premier consult — le coût est celui du parcours borné des
 * ressources). Les groupes sont consultables par les requêtes à venir de
 * l'étage 2 (fusion au moment de résoudre, avec la COUPURE : une classe
 * générée RÉELLE dans le scan efface le groupe synthétique homonyme — la
 * sortie du build est la source de vérité, jamais contredite).
 */
public class KotlinLanguageEngineCore(
    private val chainCompletion: jo.codeide.lsp.kotlin.api.ChainRankingKotlin =
        jo.codeide.lsp.kotlin.api.ChainRankingKotlin(),
) : KotlinLanguageEngineService {

    /** Le verrou de la publication (pas sur le chemin des requêtes). */
    private val lockEngine = Any()

    // ── Descripteur de pack (étage 6 vague 6a — fiche 001, contrat D6) ──

    /** L'identifiant du pack, lu du descripteur généré (valeur réelle). */
    override val identifiant: String
        get() = DescriptorPackKotlin.value("id")

    /** La version du pack : celle du projet, générée à la construction. */
    override val version: String
        get() = DescriptorPackKotlin.value("version")

    /** La version de la grammaire vendorée (épinglage unique ADR 0121). */
    override val versionGrammar: String
        get() = DescriptorPackKotlin.value("grammaire")

    /** La version minimale de l'app consommatrice du pack. */
    override val versionMinimaleApp: String
        get() = DescriptorPackKotlin.value("minApp")

    /** Le dernier snapshot publié (volatil : lectures sans verrou des requêtes). */
    @Volatile
    private var published: SnapshotClasspath? = null

    /**
     * L'index des appelables partagé par les passes du moteur (interne —
     * inspection des fiches 009/034 : couverture, nom de segment).
     */
    internal val index = IndexCallablesKotlin()

    /** Le scanneur des racines mené par la passe du moteur. */
    private val scanEngine = ScanProjectParesseux()

    /**
     * Les classes synthétiques Android du moteur (vague 1e — voie C
     * R1/R2) : partagées comme l'index, invalidées au changement de
     * racines, calculées paresseusement à la première consultation.
     */
    private val synthetic = ClassesSynthetic()

    /**
     * Le pilote des passages : nourrit l'index, publie les événements et
     * invoque la publication du snapshot à l'issue des SEGMENTS (les
     * sessions voient les appelables sans attendre le scan des sources).
     */
    private val passeur =
        PasseurIndexationKotlin(index, scanEngine) { classpath ->
            synchronized(lockEngine) {
                published = SnapshotClasspath(classpath, index)
            }
        }

    /**
     * Crée une session NEUVE, câblée sur le nourrissage de CE moteur.
     *
     * @return la session indépendante (documents/classpath/scan propres) ;
     * jamais nulle.
     */
    override fun createSession(): KotlinLanguageSession {
        return SessionLanguageKotlinDocuments(FeedingImp(), chainCompletion = chainCompletion)
    }

    /**
     * Confie le classpath à la passe du moteur (UNE fois par
     * synchronisation côté hôte, ADR 0211) : le travail part sur le fil
     * dédié, le snapshot est publié à l'issue des segments.
     *
     * @param classpath le classpath (entrées ordonnées + racines + dossier
     * d'index) ;
     * @return toujours `true` — le moteur est nourricier (une session
     * branchée ne re-lect rien).
     */
    override fun definirClasspath(classpath: ClasspathKotlin): Boolean {
        // Les racines sources nourrissent AUSSI les classes synthétiques
        // (vague 1e) : pose synchrone BORNEE (invalidation seulement — le
        // calcul des groupes reste paresseux, au premier consult).
        synthetic.definirRoots(classpath.rootsSources.map(::File))
        passeur.definirClasspath(classpath)
        return true
    }

    /**
     * Les groupes synthétiques courants (interne — étage 1 : inspection et
     * câblage ; étage 2 : fusion dans la résolution avec la coupure par
     * classe générée réelle).
     *
     * @return les groupes courants des racines posées (calcul paresseux au
     * premier appel, borné par les garde-fous du module repris) ; vide
     * sans racines Android conventionnelles.
     */
    internal fun groupesSynthetic(): List<ClassesSynthetic.GroupeSynthetic> =
        synthetic.groupes()

    /**
     * Le snapshot courant publié par la dernière passe (interne —
     * inspection de la fiche 042 : « l'index reste tel quel »).
     */
    internal val snapshotCurrent: SnapshotClasspath?
        get() = published

    /**
     * L'implémentation de la couture de nourrissage remise aux sessions de
     * ce moteur (interne).
     */
    private inner class FeedingImp : FeedingEngine {

        /** Le moteur noyau est TOUJOURS nourricier. */
        override val feedingPerEngine: Boolean
            get() = true

        /**
         * Rend le snapshot publié s'il couvre exactement [entrees] (liste
         * ORDONNÉE d'empreintes — la préséance du classpath fait la garde,
         * et la couverture de l'index fait foi : une passe PARTIELLE ou
         * annulée ne couvre pas, le guichet se tait).
         */
        override fun indexSiPret(entries: List<EntryClasspathKotlin>): SnapshotClasspath? {
            val current = published ?: return null
            if (current.classpath.entries != entries) return null
            return if (index.covers(entries)) current else null
        }

        /** Les groupes synthétiques du moteur (fusion AVEC COUPURE, fiche 047). */
        override fun groupesSynthetic(): List<ClassesSynthetic.GroupeSynthetic> =
            this@KotlinLanguageEngineCore.groupesSynthetic()
    }
}
