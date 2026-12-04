package jo.lspxml.api

import java.io.Closeable

/**
 * Types NEUTRES du contrat d'indexation observable du moteur XML
 * (ADR 0213 — demande D3 de CodeIDE, écran d'indexation multi-moteurs
 * v0.178.0) : miroir VOLONTAIRE de `jo.lspkotlin.api.IndexationKotlin`
 * (mêmes champs, mêmes sémantiques — la façade hôte traduit vers le
 * MÊME `EtatIndexation` public que Java et Kotlin).
 *
 * DÉLIBÉRÉMENT sans kotlinx-coroutines : le pack langue XML est une
 * entité indépendante (décision X2), le SPI n'impose aucun runtime de
 * concurrence à un pack tiers.
 */

/** Phase d'un passage — miroir de `PhaseIndexation` (`lsp:host`). */
public enum class PhaseIndexationXml {
    /** Aucun nourrissage demandé (avant la première sync). */
    INITIAL,

    /** Passage en cours (catalogue/AAR puis racines res). */
    CONSTRUCTION,

    /** Passage abouti sans écart. */
    PRET,

    /** Passage abouti AVEC écarts (unités douteuses, passage annulé). */
    PARTIAL,

    /** Réservé — erreur fatale de passage (jamais émis à ce jour). */
    ERROR,
}

/** Phase détaillée — affinage pendant CONSTRUCTION. */
public enum class PhaseDetailleeIndexationXml {
    /** Hors construction. */
    NONE,

    /** Catalogue XE2 de la plateforme + AAR des dépendances. */
    LIBRARIES,

    /** Racines `res/` du projet (convention AGP). */
    SOURCES,
}

/** État d'une unité de la liste de travail (miroir Java/Kotlin). */
public enum class StateEntryWorkXml {
    /** Pas encore traitée par ce passage. */
    EN_WAIT,

    /** En cours de traitement. */
    ACTIVE,

    /** Scannée pour la première fois (décodage/parse effectif). */
    TERMINE,

    /** Reprise sans re-travail (mtime inchangé — cache incrémental). */
    REPRIS,

    /** Écartée honnêtement (AAR illisible — doute X4, PARTIEL). */
    ECARTE,
}

/** Entrée de la liste de travail (nom lisible + état courant). */
public data class EntryWorkXml(
    public val name: String,
    public val state: StateEntryWorkXml,
)

/** Temps cumulé d'un indexeur du passage. */
public data class BreakdownIndexeurXml(
    public val identifiant: String,
    public val label: String,
    public val millisecondesCumulees: Long,
    public val nombreEntries: Int,
)

/** Durées des phases du passage. */
public data class DurationsPhasesXml(
    public val librariesMs: Long,
    public val sourcesMs: Long,
)

/** Bilan du dernier passage (parité Java/Kotlin). */
public data class BilanLastPassageXml(
    public val durationMs: Long,
    public val artefactsTotal: Int,
    public val artefactsRepris: Int,
    public val artefactsReconstruits: Int,
    public val filesParcourus: Int,
    public val filesReanalyses: Int,
    public val indexeurPlusCouteux: String?,
    public val horodatageMs: Long,
)

/**
 * UN événement d'indexation — l'état complet du passage au moment de
 * l'émission (remplace l'état courant, jamais de delta).
 */
public data class EventIndexationXml(
    public val phase: PhaseIndexationXml,
    public val faits: Int,
    public val total: Int,
    public val entryCurrent: String?,
    public val warnings: List<String>,
    public val errors: List<String>,
    public val phaseDetaillee: PhaseDetailleeIndexationXml,
    public val listWork: List<EntryWorkXml>,
    public val breakdownIndexeurs: List<BreakdownIndexeurXml>,
    public val durationsPhases: DurationsPhasesXml?,
    public val bilanLastPassage: BilanLastPassageXml?,
    public val settled: Boolean,
    public val reprises: Int,
) {
    public companion object {
        /** Avant tout nourrissage (valeur initiale cohérente). */
        public val INITIAL: EventIndexationXml =
            EventIndexationXml(
                phase = PhaseIndexationXml.INITIAL,
                faits = 0,
                total = 0,
                entryCurrent = null,
                warnings = emptyList(),
                errors = emptyList(),
                phaseDetaillee = PhaseDetailleeIndexationXml.NONE,
                listWork = emptyList(),
                breakdownIndexeurs = emptyList(),
                durationsPhases = null,
                bilanLastPassage = null,
                settled = false,
                reprises = 0,
            )
    }
}

/**
 * Observateur des événements d'indexation du moteur — appelé depuis le
 * fil de fond du moteur, rapide, ne JAMAIS lever (un fautif est
 * journalisé et ignoré).
 */
public fun interface ObserverIndexationXml {
    /** Reçoit l'état complet du passage. */
    public fun onEvent(event: EventIndexationXml)
}

/** Poignée de désinscription vide (défaut des packs anciens). */
public object PoigneeObservationVideXml : Closeable {
    override fun close() = Unit
}
