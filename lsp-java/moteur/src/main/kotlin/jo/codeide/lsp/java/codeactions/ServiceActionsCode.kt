package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.diagnostics.Diagnostic

/**
 * Le service de code actions v2 (étage N6 — cahier fiche 063 ; ADR 0013
 * option 1 : `CodeActionService` réécrit sur le modèle ModCommand) : les
 * quick-fixes à ÉDITS RÉELS, calculés en LECTURE comme des plans
 * déclaratifs sérialisables ([ModCommande]) — l'exécution est déléguée au
 * client LSP, le moteur n'écrit JAMAIS sur le disque.
 *
 * Le dispatch est **ID-FIRST** ([FamilleProbleme.fromCode] du code du
 * diagnostic) et **Locale-indépendant** : jamais de parsing du message
 * localisé pour choisir un correcteur — les pièces nécessaires (type exact
 * de l'exception, types source/attendu du mismatch, nom non résolu) viennent
 * des [arguments STRUCTURÉS][Diagnostic.arguments] du diagnostic.
 *
 * Deux montages (fiche 063) :
 *  - **service TEXTE pur** — construit SANS moteur : les correcteurs texte
 *    (imports inutilisés, point-virgule, déclarations inutilisées,
 *    try-catch, throws, cast) ne dépendent d'aucun environnement — le banc
 *    est exécutable partout (note de réécriture de la fiche : les fixes
 *    texte sont DÉTACHÉS de la dépendance SDK) ;
 *  - **service AVEC INDEX** — construit sur un [MoteurJava] : les fixes
 *    d'import proposent les candidats de l'index des noms (jrt du JDK,
 *    jars du classpath, racines sources).
 *
 * Interdépendance documentée : les familles « unused » sont ÉTEINTES dans
 * le diagnose du moteur (décision fiche 014, `PontEcj` : « la valeur du
 * moteur est l'erreur de compilation fidèle, pas l'analytique IDE ») — les
 * diagnostics UnusedImport/LocalVariableIsNeverUsed servis à ce service
 * proviennent du montage synthétique du cahier, de l'hôte ou des futures
 * inspections lint (ADR 0013 option 1b) ; les correcteurs les traitent
 * identiquement, quelle que soit leur provenance.
 *
 * Le drapeau « codeactions.v2 » de l'ADR 0013 (cohabitation avec l'ancien
 * service pour retour arrière) ne s'applique pas à la réécriture
 * clean-room : il n'y a PAS d'ancien service dans ce dépôt — la migration
 * « un fix à la fois, validée par test doré » se traduit par les
 * correcteurs individuels et leurs fiches du cahier.
 *
 * @param moteur le moteur hôte (index des noms pour les fixes d'import) ;
 *   null = service TEXTE pur.
 */
public class ServiceActionsCode(
    private val engine: JavaEngine? = null,
) {

    /**
     * Les actions correctrices d'une liste de diagnostics (le
     * `textDocument/codeAction` LSP : uri + plage + context.diagnostics →
     * actions).
     *
     * @param chemin le chemin logique du document (transporté pour la
     *   couche hôte ; les correcteurs N6 sont mono-fichier).
     * @param source le texte Java complet (tampon ouvert).
     * @param diagnostics les diagnostics du contexte (seuls ceux dont la
     *   famille est corrigible produisent des actions).
     * @return les actions, chacune porte des édits NON VIDES (fiche 063 :
     *   « aucune action sans édits ») — liste jamais nulle.
     */
    public fun actions(path: String, source: String, diagnostics: List<Diagnostic>): List<ActionCode> =
        diagnostics.flatMap { actions(path, source, it) }

    /**
     * Les actions correctrices d'UN diagnostic (fiche 063 : le montage
     * synthétique du cahier appelle le correcteur par diagnostic).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param diagnostic le diagnostic à corriger.
     * @return les actions (0 à N — try-catch ET throws se servent
     *   ensemble sur une exception non gérée).
     */
    public fun actions(path: String, source: String, diagnostic: Diagnostic): List<ActionCode> {
        val result = ArrayList<ActionCode>()
        when (FamilleProbleme.fromCode(diagnostic.code)) {
            FamilleProbleme.UNUSED_IMPORT -> {
                FixersText.removalImportInutilise(source, diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.MISSING_SEMI -> {
                FixersText.pointVirguleMissing(source, diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.UNUSED_DECLARATION -> {
                FixersText.removalDeclarationInutilise(source, diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.UNCAUGHT_EXCEPTION -> {
                FixersText.entourageTryCatch(source, diagnostic)?.let { result.add(it) }
                FixersText.declarationThrows(source, diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.TYPE_MISMATCH -> {
                FixersText.insertionCast(source, diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.UNRESOLVED_REFERENCE -> {
                // Seul UndefinedType porte des candidats d'import (fiche
                // 063 : « seuls les noms ressemblant à des TYPES reçoivent
                // des candidats ») — et seulement sur le montage AVEC INDEX.
                val fqns = engine?.fqnsForSimpleName(diagnostic.arguments.firstOrNull() ?: "") ?: emptyList()
                result.addAll(FixersText.candidatesImport(source, diagnostic, fqns))
                // Nom non résolu en POSITION DE VARIABLE (vague V-A, G-014) :
                // la création de locale typée par le contexte — le banc P5 a
                // mesuré l'absence d'action sur ce profil.
                FixerCreationVariable.creationVariable(source, diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.UNDEFINED_METHOD -> {
                FixerCreationMethod.creationMethod(source, diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.METHODS_ABSTRACT -> {
                // V-D : les stubs exigent l'ARBRE RÉSOLU — servis par la passe
                // d'appoint de MoteurJava.actionsCode (stubAbstraites) ; le
                // service TEXTE n'y touche jamais.
                Unit
            }
            FamilleProbleme.BODY_MISSING -> {
                FixersExtended.bodyMissing(source, diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.RESULT_VOID -> {
                result.add(FixersExtended.resultVoid(source, diagnostic))
            }
            FamilleProbleme.IMPORT_CONFLICT -> {
                FixersExtended.importEnConflict(source, diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.CAST_USELESS -> {
                FixersExtended.castUseless(source, diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.PARAMETERS_INAPPLICABLES -> {
                // Complément de catalogue (ADR 0032) : l'action est
                // DIFFÉRÉE (clé + offset du site fautif) — les gardes
                // multi-fichiers et les éditions vivent au resolve
                // (MoteurJava.resoudreActionProjet), miroir V-D3.
                FixerAdditionParameters.action(diagnostic)?.let { result.add(it) }
            }
            FamilleProbleme.UNKNOWN -> Unit
        }
        return result
    }
}
