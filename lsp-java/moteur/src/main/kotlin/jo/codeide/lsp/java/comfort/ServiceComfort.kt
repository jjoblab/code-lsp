package jo.codeide.lsp.java.comfort

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.formatting.StyleFormatting
import jo.codeide.lsp.java.tools.EditText
import jo.codeide.lsp.java.hover.HoverRiche

/**
 * Genre de marquage d'un contenu rendu au client (fiche 057) : les kinds
 * du protocole LSP.
 *
 * @property libelleLsp la valeur `kind` du protocole.
 */
public enum class KindMarking(public val labelLsp: String) {
    /** Texte brut — signature seule, jamais de clôtures de code. */
    TEXT_RAW("plaintext"),

    /** Markdown — signature en bloc de code ```java puis la javadoc. */
    MARKDOWN("markdown"),
}

/**
 * Un contenu marqué rendu au client (fiche 057) : le genre et la valeur —
 * JAMAIS la forme MarkedString-string dépréciée.
 *
 * @property genre le genre de marquage.
 * @property valeur la valeur rendue.
 */
public data class ContenuMarking(
    public val kind: KindMarking,
    public val value: String,
)

/**
 * Capacités de confort annoncées par le serveur (fiche 057) : le miroir
 * moteur du bloc `capabilities` — la couche LSP4J (étage N8) la recopiera
 * telle quelle.
 *
 * @property formatagePlageDocument `documentRangeFormattingProvider`,
 *   annoncé en forme BOOLÉENNE (pas en options détaillées).
 */
public data class CapabilitiesComfort(
    public val formattingRangeDocument: Boolean = true,
)

/**
 * Requête refusée par la garde de cycle de vie I2 (fiche 057) : tout
 * service recevait une requête AVANT `initialized` — le miroir moteur de
 * la `ResponseErrorException` du domaine ; l'étage N8 la traduit en code
 * d'erreur protocole.
 */
public class RequestRefused(message: String) : RuntimeException(message)

/**
 * Service du lot S2-a « confort structurel » (étage N7 — cahier fiche
 * 057) : formatage de SÉLECTION borné à la plage et survol riche
 * marqué — le MIROIR MOTEUR de la façade `JavaTextDocumentService` (la
 * couche LSP4J et son cycle de vie complet arrivent à l'étage N8 ; les
 * capacités et la garde I2 vivent ICI, prêtes à être branchées).
 *
 * Garde lifecycle : le service refuse toute requête avant
 * [initialiser] — exactement la garde I2 du cahier.
 *
 * @param moteur le moteur hôte (formatage de plage, survol riche).
 */
public class ServiceComfort(private val engine: JavaEngine) {

    /** Vrai ssi [initialiser] a été appelé (le cycle de vie est ouvert). */
    private var initialise: Boolean = false

    /**
     * Ouvre le cycle de vie du service (équivalent moteur du
     * `initialized` LSP).
     */
    public fun initialiser() {
        initialise = true
    }

    /**
     * Les capacités de confort annoncées (fiche 057 :
     * `documentRangeFormattingProvider` en forme booléenne TRUE).
     */
    public fun capabilities(): CapabilitiesComfort = CapabilitiesComfort(formattingRangeDocument = true)

    /**
     * Formatage de SÉLECTION (fiche 057) : les éditions sont bornées à la
     * plage demandée — le code hors plage n'est JAMAIS touché (vérifié
     * par reconstruction du texte complet côté client).
     *
     * @param chemin le chemin logique du document.
     * @param source la source originale.
     * @param debut le début de la sélection.
     * @param longueur la longueur de la sélection.
     * @param style le style de formatage (défaut Eclipse).
     * @return les éditions ordonnées, ou null (imparsable).
     * @throws RequeteRefusee si le service n'est pas initialisé (garde I2).
     */
    public fun formattingRange(
        path: String,
        source: String,
        start: Int,
        length: Int,
        style: StyleFormatting = StyleFormatting.ECLIPSE,
    ): List<EditText>? {
        exigerInitialisation("rangeFormatting")
        return engine.editsFormattingRange(source, start, length, style)
    }

    /**
     * Contenu de survol MARQUÉ (fiche 057) : signature seule → PLAINTEXT
     * (aucune clôture de code) ; signature + javadoc → MARKDOWN, la valeur
     * COMMENÇANT par « ```java\n » (bloc de code de la signature) puis la
     * javadoc. Jamais la forme MarkedString-string dépréciée.
     *
     * @param chemin le chemin logique du document.
     * @param source la source originale.
     * @param offset la position du caret.
     * @return le contenu marqué, ou null (aucun survol à cet offset).
     * @throws RequeteRefusee si le service n'est pas initialisé (garde I2).
     */
    public fun contenuHover(path: String, source: String, offset: Int): ContenuMarking? {
        exigerInitialisation("hover")
        val hover: HoverRiche = engine.hoverRiche(path, source, offset) ?: return null
        val documentation = hover.documentation?.trim().orEmpty()
        return if (documentation.isEmpty()) {
            ContenuMarking(KindMarking.TEXT_RAW, hover.signature)
        } else {
            ContenuMarking(KindMarking.MARKDOWN, "```java\n${hover.signature}\n```\n$documentation")
        }
    }

    /** Garde lifecycle I2 : toute requête avant initialisation est rejetée. */
    private fun exigerInitialisation(service: String) {
        if (!initialise) {
            throw RequestRefused("requête $service refusée : service non initialisé (garde I2)")
        }
    }
}
