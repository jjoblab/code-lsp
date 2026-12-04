package jo.codeide.lsp.java.diagnostics

import jo.codeide.lsp.java.CompilationEnvironment
import jo.codeide.lsp.java.JavaEngine

/**
 * Service de diagnostics (étage N1, cahier fiche 001) — couche de service
 * au-dessus du moteur.
 *
 * Deux comportements verrouillés par le cahier :
 *  - **diagnose nominal** : la liste rendue est NON NULLE, chaque
 *    diagnostic porte une sévérité, un message non vide et une plage
 *    cohérente (`startOffset >= 0`, `endOffset >= startOffset`) — les
 *    plages sont en offsets absolus dans le fichier (pas ligne/colonne) ;
 *  - **repli syntaxe** (fiche 028) : quand la plateforme manque
 *    (`isLikelyUsable()` faux — NI image jrt NI jar du classpath porteur
 *    de `java.lang.Object`, v1.1.4), le service sert
 *    la syntaxe seule : une source cassée rend ses erreurs de SYNTAXE
 *    (garantie ①), une source saine non résolue rend une liste VIDE
 *    (garantie ② — jamais de « cannot be resolved » fabriqué).
 *
 * @param moteur le moteur qui exécute les diagnostics.
 */
public class ServiceDiagnostics(
    private val engine: JavaEngine,
) {

    /**
     * Construit le service autour d'un ENVIRONNEMENT (fiche 001 : « le
     * service est instancié autour d'un CompilationEnvironment vierge —
     * aucun classpath n'est requis ») : le moteur du contexte défaut.
     *
     * @param environnement l'environnement de compilation.
     */
    public constructor(environment: CompilationEnvironment) : this(environment.engine())

    /**
     * Diagnostique une source : diagnose plein si la plateforme est
     * disponible, repli syntaxe sinon.
     *
     * @param nomFichier chemin logique du document (`Test.java`).
     * @param source le texte Java complet.
     * @return la liste de diagnostics (jamais nulle ; triée par offset).
     */
    public fun diagnose(nameFile: String, source: String): List<Diagnostic> {
        return if (engine.isLikelyUsable()) {
            engine.diagnose(nameFile, source)
        } else {
            engine.diagnoseSyntax(nameFile, source)
        }
    }
}
