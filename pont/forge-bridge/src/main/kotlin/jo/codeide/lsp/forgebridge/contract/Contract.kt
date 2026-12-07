// Lot 1 — contrat de données « espace de travail » (ADR racine
// docs/adr/0001-fournisseur-espace-travail.md). Types PURS du contrat :
// aucune dépendance, aucun fournisseur nommé (neutralité exigée par le
// propriétaire : un fournisseur Gradle de bureau doit pouvoir l'implémenter).
// Identifiants anglais (règle 04/12), KDoc française (règle du dépôt).
package jo.codeide.lsp.forgebridge.contract

/**
 * La version du format du contrat « espace de travail ».
 *
 * Règle de compatibilité (miroir des conventions de protocole du dépôt
 * Forge, et des règles observées chez les serveurs de référence) : toute
 * évolution RÉTROCOMPATIBLE (ajout d'un champ facultatif, d'une valeur
 * d'énumération tolérée en lecture) incrémente la version mineure ; toute
 * rupture (champ retiré, sémantique changée) incrémente la version majeure
 * et rend les fichiers d'exemple précédents illisibles — le lecteur doit
 * alors refuser franchement, pas deviner.
 */
public const val CONTRACT_FORMAT_VERSION: Int = 1

/**
 * Un module de l'espace de travail, tel qu'un fournisseur le décrit et
 * qu'un pont le consomme.
 *
 * Le module est déclaratif : des chemins, un langage, un niveau Java, une
 * facette Android facultative. Toute la logique d'alimentation vit dans
 * le pont, jamais ici. Les chemins sont ABSOLUS (le fournisseur les
 * résout ; le pont ne devine rien).
 *
 * @property name le nom unique du module (clé de routage fichier →
 *   module posée au routeur du moteur Java ; ex. `:app`, `core`).
 * @property language le langage principal (`java` ou `kotlin`) — oriente
 *   le pont vers le serveur responsable (les modules mixtes existent :
 *   les racines nourrissent les deux moteurs).
 * @property sourceRoots les racines de sources PRINCIPALES, y compris
 *   les racines GÉNÉRÉES (BuildConfig, ViewBinding, KSP, processeurs) :
 *   c'est la garantie du lot 4 — le fournisseur exécute les générations
 *   utiles à l'éditeur (`prepare`), le pont ne les recrée jamais.
 * @property javaRelease le niveau Java de compilation du module
 *   (`17` par convention quand le fournisseur ne le précise pas).
 * @property android la facette Android du module (null = module JVM pur).
 * @property classpathEntries les entrées du classpath de compilation
 *   ORDONNÉES (l'ordre fait partie du contrat — miroir de l'option
 *   `--jar` « ordre conservé » des lanceurs).
 * @property kotlin la sonde Kotlin du module (null = pas de sonde : le
 *   module n'a ni Compose ni plugin compilateur à signaler).
 */
public data class WorkspaceModule(
    public val name: String,
    public val language: String,
    public val sourceRoots: List<String> = emptyList(),
    public val javaRelease: Int = 17,
    public val android: AndroidFacet? = null,
    public val classpathEntries: List<ClasspathEntry> = emptyList(),
    public val kotlin: KotlinProbe? = null,
)

/**
 * La facette Android d'un module — champ pour champ le miroir de
 * [jo.codeide.lsp.java.androidproject.ContractAndroidEngine] du moteur
 * Java (16 champs) : le pont recopie TEL QUEL, sans traduction ni perte.
 *
 * @property namespace l'espace de noms des ressources (`com.example.app`)
 *   — la CLÉ des classes light `R` et `BuildConfig` ; vide = aucune.
 * @property applicationId l'identifiant d'application (null = namespace).
 * @property minSdk le niveau d'API minimal (null = inconnu).
 * @property targetSdk le niveau d'API cible (null = inconnu).
 * @property compileSdk le niveau d'API de compilation (null = inconnu).
 * @property resourceDirs les dossiers `res/` du source set principal
 *   (premier = principal) — la source de vérité des ressources.
 * @property assetDirs les dossiers `assets/` du module.
 * @property manifest le chemin du manifeste principal (null = introuvable).
 * @property viewBinding `buildFeatures.viewBinding` (défaut AGP 8 : faux).
 * @property dataBinding `buildFeatures.dataBinding` (défaut AGP 8 : faux).
 * @property buildConfig `buildFeatures.buildConfig` (défaut AGP 8 : faux).
 * @property nonTransitiveRClass R non transitif (défaut AGP 8 : vrai).
 * @property nonFinalResIds champs de `R` non finaux (défaut : faux).
 * @property resValues les valeurs `resValue` additionnelles
 *   (clé `type:name` → valeur).
 * @property buildConfigFields les champs `buildConfigField` additionnels
 *   (nom → « type valeur »).
 * @property androidJar le `android.jar` de la plateforme de compilation
 *   du module (null = le fournisseur ne fournit pas la plateforme).
 */
public data class AndroidFacet(
    public val namespace: String,
    public val applicationId: String? = null,
    public val minSdk: Int? = null,
    public val targetSdk: Int? = null,
    public val compileSdk: Int? = null,
    public val resourceDirs: List<String> = emptyList(),
    public val assetDirs: List<String> = emptyList(),
    public val manifest: String? = null,
    public val viewBinding: Boolean = false,
    public val dataBinding: Boolean = false,
    public val buildConfig: Boolean = false,
    public val nonTransitiveRClass: Boolean = true,
    public val nonFinalResIds: Boolean = false,
    public val resValues: Map<String, String> = emptyMap(),
    public val buildConfigFields: Map<String, String> = emptyMap(),
    public val androidJar: String? = null,
    public val explodedAars: List<ExplodedAar> = emptyList(),
)

/**
 * Un AAR explosé de la facette — miroir volontaire du format d'explosion
 * v4 du fournisseur Forge (lot 4 : le `R.txt` y est EXTRAIT — les R
 * TRANSITIFS des bibliothèques pour l'éditeur, sans re-dézipper).
 *
 * Les chemins sont ABSOLUS ; chaque champ VIDE = la partie absente de CET
 * AAR (un AAR sans ressources n'a ni `res/` ni `R.txt` non vide).
 *
 * @property coordinate la coordonnée Maven de l'AAR (`g:a:v`).
 * @property directory le répertoire d'explosion (chemin absolu).
 * @property manifest le manifeste fusionnable (chemin absolu ; vide sinon).
 * @property resDirectory le répertoire `res/` (chemin absolu ; vide sinon).
 * @property rTxt le `R.txt` de l'AAR (chemin absolu ; vide sinon) — la
 *   SOURCE DES R DES BIBLIOTHÈQUES pour les classes light du moteur.
 */
public data class ExplodedAar(
    public val coordinate: String,
    public val directory: String,
    public val manifest: String = "",
    public val resDirectory: String = "",
    public val rTxt: String = "",
)

/**
 * Une entrée du classpath de compilation d'un module.
 *
 * Miroir volontaire de l'entrée du fichier `classpath.json` du fournisseur
 * Forge (coordonnée + jar + sha256 + packaging + AAR explosé) : le
 * `sha256` porte l'EMPREINTE DE CONTENU — le pont s'en sert pour
 * détecter les classpaths réellement changés (reconfiguration à chaud
 * seulement quand l'empreinte du module a bougé).
 *
 * @property coordinate la coordonnée Maven de l'artefact (`g:a:v`) ou
 *   une clé de projet frère (`:core`) ; vide pour une entrée locale.
 * @property jar le chemin du jar (pour un AAR : le `classes.jar` de
 *   l'AAR explosé — un lecteur qui ne connaît que les jars fonctionne).
 * @param sha256 l'empreinte de contenu du jar (facultative : un
 *   fournisseur peut ne pas la calculer ; l'absence dégrade le
 *   détecteur de changement à la comparaison par chemin).
 * @param packaging le conditionnement (`jar` ou `aar`).
 * @param exploded le répertoire explosé de l'AAR (parties `res/`,
 *   manifeste, `R.txt`) — null pour un jar simple.
 */
public data class ClasspathEntry(
    public val coordinate: String,
    public val jar: String,
    public val sha256: String? = null,
    public val packaging: String = "jar",
    public val exploded: String? = null,
)

/**
 * La sonde Kotlin d'un module : ce que le moteur Kotlin consomme pour
 * adapter son analyse (fonctions composables, plugins compilateur actifs).
 *
 * @property compose vrai ssi la compilation Compose est active pour ce
 *   module (le moteur Kotlin signale les fonctions `@Composable`).
 * @property compilerPlugins les identifiants des plugins compilateur
 *   ACTIFS pour ce module (`serialization`, `parcelize`…) — information
 *   d'import, pas de classpath.
 */
public data class KotlinProbe(
    public val compose: Boolean = false,
    public val compilerPlugins: List<String> = emptyList(),
)

/**
 * Un écart d'import signalé par le fournisseur : une construction du
 * descripteur de build ignorée ou dégradée, que le serveur doit porter à
 * l'éditeur comme information honnête (jamais silencieuse — règle du
 * dépôt).
 *
 * @property file le fichier source de l'écart (le descripteur de build).
 * @property message le message lisible (déjà traduit par le fournisseur).
 * @property severity la sévérité (`info`, `warning`, `error`).
 */
public data class ImportGap(
    public val file: String,
    public val message: String,
    public val severity: String = "info",
)

/**
 * Le contrat d'espace de travail COMPLET : la photographie qu'un
 * fournisseur rend après préparation du projet, et que le pont pousse
 * dans les moteurs.
 *
 * Garanties portées par la structure (vérifiées par les tests du lot 1) :
 *  - le [formatVersion] est présent et le lecteur refuse les versions
 *    qu'il ne connaît pas (refus franc, jamais de devinette) ;
 *  - les modules ont des noms UNIQUES (clés de routage) ;
 *  - les chemins sont absolus (le pont ne reconstitue rien).
 *
 * @property formatVersion la version du format (compatibilité).
 * @property projectRoot la racine ABSOLUE du projet servi.
 * @property modules les modules de l'espace de travail, ordre stable
 *   (l'ordre d'insertion des contextes moteur en dépend, miroir de la
 *   sémantique d'ordre du routeur).
 * @property importGaps les écarts d'import signalés (information pour
 *   l'éditeur, publication `window/logMessage` côté pont).
 * @property fingerprint l'empreinte du contrat calculée par le fournisseur
 *   (null = non calculée) : DEUX contrats de même empreinte décrivent le
 *   même espace de travail — le pont peut court-circuiter la
 *   reconfiguration (la sémantique « remplacer tout — configuration
 *   identique = aucun effet », fiche 034 côté moteur, s'applique).
 */
public data class WorkspaceContract(
    public val formatVersion: Int,
    public val projectRoot: String,
    public val modules: List<WorkspaceModule> = emptyList(),
    public val importGaps: List<ImportGap> = emptyList(),
    public val fingerprint: String? = null,
) {
    /** Le module portant CE nom (null = aucun — les noms sont uniques). */
    public fun moduleOf(name: String): WorkspaceModule? = modules.firstOrNull { it.name == name }

    /** Vrai ssi le contrat porte AU MOINS un module Android. */
    public val hasAndroid: Boolean get() = modules.any { it.android != null }
}
