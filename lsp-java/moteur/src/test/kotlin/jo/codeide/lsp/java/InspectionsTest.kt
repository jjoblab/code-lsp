package jo.codeide.lsp.java

import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.inspections.EngineInspections
import jo.codeide.lsp.java.inspections.ProfilInspections
import jo.codeide.lsp.java.inspections.SeverityInspection
import jo.codeide.lsp.java.inspections.SOURCE_INSPECTION
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Vague V-C1 — INSPECTIONS PILOTES (ADR 0023, écart G-010) : contrat +
 * profil + suppressions + les 8 pilotes B/L.
 *
 * Critères de sortie de la vague (plan 04) éprouvés ici :
 *  - chaque inspection : cas dorés (DÉTECTION + non-détection +
 *    suppression) — P4 « chaque inspection attrape ≥ 1 mutant » ;
 *  - P3 : zéro ERREUR ajoutée par les inspections sur code compilant ;
 *  - la règle ADR 0013 : jamais une inspection en sévérité Erreur ;
 *  - l'équivalence rapide/complet (P1) : les signaux d'inspection
 *    survivent à la frappe confinée (portage des corps masqués) ;
 *  - dumb-aware : le verdict ne dépend pas d'un index.
 */
class InspectionsTest {

    private fun engineWith(vararg files: Pair<String, String>): Pair<JavaEngine, Path> {
        val root = Files.createTempDirectory("vc1-inspections")
        val demo = Files.createDirectories(root.resolve("demo"))
        for ((name, text) in files) {
            demo.resolve(name).writeText(text)
        }
        return JavaEngine(roots = listOf(root)) to root
    }

    private fun inspectionsOf(source: String, path: String = "/demo/Main.java"): List<jo.codeide.lsp.java.diagnostics.Diagnostic> {
        val (engine, _) = engineWith("Main.java" to source)
        return engine.diagnose(path, source).filter { it.source == SOURCE_INSPECTION }
    }

    // ------------------------------------------------------------------ //
    // Les 8 pilotes — détection, non-détection, mutant attrapé (P4)
    // ------------------------------------------------------------------ //

    @Test
    fun `StringEquality detected the comparaison of chains per reference`() {
        val signals = inspectionsOf(
            """
            package demo;
            public class Main {
                boolean f(String a, String b) { return a == b; }
                boolean g(String a) { return a != null; }
                boolean h(int x, int y) { return x == y; }
            }
            """.trimIndent(),
        )
        assertEquals(1, signals.size, "un seul « == » de chaînes (null et int exclus)")
        assertEquals("StringEquality", signals[0].code)
        assertEquals(Severity.WARNING, signals[0].severity)
    }

    @Test
    fun `IgnoreResultOfCall detected the result CheckResult jete`() {
        val source = """
            package demo;
            public class Main {
                @java.lang.annotation.Documented
                @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.CLASS)
                @interface CheckResult { }
                public static class Outil {
                    @CheckResult public String fabriquer() { return "x"; }
                }
                void f(Outil outil) {
                    outil.fabriquer();
                }
                void g(Outil outil) {
                    String s = outil.fabriquer();
                    s.length();
                }
            }
        """.trimIndent()
        val signals = inspectionsOf(source)
        assertEquals(1, signals.size, "seul l'appel jeté est signalé (l'affectation est légitime)")
        assertEquals("IgnoreResultOfCall", signals[0].code)
    }

    @Test
    fun `RedundantCast detected the cast to the type current`() {
        val signals = inspectionsOf(
            """
            package demo;
            public class Main {
                Object f(String s) { return (Object) s; }
                String g(Object o) { return (String) o; }
            }
            """.trimIndent(),
        )
        assertEquals(0, signals.size, "(String) o est un vrai rétrécissement ; (Object) s est un WIDENING valide aussi — v1 : identité stricte")
        val signalsIdentity = inspectionsOf(
            """
            package demo;
            public class Main {
                String f(String s) { return (String) s; }
            }
            """.trimIndent(),
        )
        assertEquals(1, signalsIdentity.size, "le cast vers le MÊME type est redondant")
        assertEquals("RedundantCast", signalsIdentity[0].code)
        assertEquals(Severity.INFO, signalsIdentity[0].severity, "sévérité FAIBLE par défaut")
    }

    @Test
    fun `EqualsHashCode detected the pair rompue in all two sens`() {
        val withoutHashCode = inspectionsOf(
            """
            package demo;
            public class Main {
                public boolean equals(Object o) { return o == this; }
            }
            """.trimIndent(),
        )
        assertEquals(listOf("EqualsHashCode"), withoutHashCode.map { it.code })
        val withoutEquals = inspectionsOf(
            """
            package demo;
            public class Main {
                public int hashCode() { return 1; }
            }
            """.trimIndent(),
        )
        assertEquals(1, withoutEquals.size, "hashCode sans equals : signalé aussi")
        val appareillee = inspectionsOf(
            """
            package demo;
            public class Main {
                public boolean equals(Object o) { return o == this; }
                public int hashCode() { return 1; }
            }
            """.trimIndent(),
        )
        assertEquals(0, appareillee.size, "la paire complète est silencieuse")
    }

    @Test
    fun `SizeReplaceableByIsEmpty detected size egal zero on collection and carte`() {
        val signals = inspectionsOf(
            """
            package demo;
            import java.util.List;
            import java.util.Map;
            public class Main {
                boolean f(java.util.List<String> l) { return l.size() == 0; }
                boolean g(java.util.Map<String,String> m) { return m.size() == 0; }
                boolean h(java.util.List<String> l) { return l.isEmpty(); }
                boolean i(int n) { return n == 0; }
            }
            """.trimIndent(),
        )
        assertEquals(2, signals.size, "List et Map signalées ; isEmpty et int exclus")
        assertTrue(signals.all { it.code == "SizeReplaceableByIsEmpty" })
    }

    @Test
    fun `StaticFieldReferenceOnSubclass detected l'acces per the sub-class`() {
        val signals = inspectionsOf(
            """
            package demo;
            public class Main {
                public static class Super { public static final int CONST = 1; }
                public static class Sous extends Super { }
                int f() { return Sous.CONST; }
                int g() { return Super.CONST; }
            }
            """.trimIndent(),
        )
        assertEquals(1, signals.size, "seul l'accès par la sous-classe est signalé")
        assertEquals("StaticFieldReferenceOnSubclass", signals[0].code)
    }

    @Test
    fun `WrongPackageStatement detected the pkg incoherent with the directory`() {
        val source = "package autre;\npublic class Main { }\n"
        val (engine, root) = engineWith("Main.java" to "package demo;\npublic class Main { }\n")
        val all = engine.diagnose(root.resolve("demo/Main.java").toString(), source)
        // Mesuré : sur unité EN MÉMOIRE, ecj ne publie PAS l'erreur de
        // paquet (« declared package does not match ») — l'inspection est
        // la SEULE voix sur ce cas, à l'instruction de paquet exacte. Le
        // paquet attendu se calcule RELATIF à la racine porteuse (le
        // chemin logique est ABSOLU en production — banc projet réel).
        val signals = all.filter { it.source == SOURCE_INSPECTION }
        assertEquals(1, signals.size, "l'inspection signale le paquet incohérent")
        assertEquals("WrongPackageStatement", signals[0].code)
        assertEquals(source.indexOf("autre"), signals[0].range.startOffset, "le signal pointe le nom de paquet")
        // Paquet cohérent → silence (le mutant négatif).
        val consistent = engine.diagnose(root.resolve("demo/Main.java").toString(), "package demo;\npublic class Main { }\n")
        assertEquals(0, consistent.filter { it.source == SOURCE_INSPECTION }.size, "paquet cohérent : silence")
    }

    @Test
    fun `WrongPackageStatement se tait sur chemin ABSOLU profond et paquet coherent`() {
        // Régression du BANC PROJET RÉEL (04/12/2026) : le chemin logique est
        // ABSOLU en production (`/tmp/…/src/main/java/biblio/…`) — l'ancien
        // calcul (paquet attendu depuis le chemin COMPLET) fabriquait
        // « tmp.…src.main.java.biblio » et signalait CHAQUE fichier d'un
        // vrai projet.
        val root = Files.createTempDirectory("pkg-reel")
        val srcMain = root.resolve("src/main/java/biblio/model")
        Files.createDirectories(srcMain)
        val engine = JavaEngine(roots = listOf(srcMain.parent.parent))
        val cheminLivre = srcMain.resolve("Livre.java").toString()
        val coherent = engine.diagnose(cheminLivre, "package biblio.model;\npublic class Livre { }\n")
        assertEquals(
            0,
            coherent.count { it.code == "WrongPackageStatement" },
            "chemin absolu profond + paquet cohérent : aucun faux positif",
        )
        val incoherent = engine.diagnose(cheminLivre, "package biblio.autre;\npublic class Livre { }\n")
        assertEquals(
            1,
            incoherent.count { it.code == "WrongPackageStatement" },
            "le vrai défaut reste signalé sous la racine",
        )
    }

    @Test
    fun `WrongPackageStatement se tait quand aucune racine ne porte le chemin`() {
        val source = "package demo;\npublic class Main { }\n"
        val (engine, _) = engineWith("Main.java" to source)
        // Un chemin HORS de toute racine du moteur (un autre dossier) : le
        // paquet attendu ne se devine PAS (silence honnête — jamais de
        // paquet calculé depuis le chemin absolu).
        val horsRacines = Files.createTempDirectory("hors-racines").resolve("demo/Main.java")
        val all = engine.diagnose(horsRacines.toString(), source)
        assertEquals(0, all.count { it.code == "WrongPackageStatement" }, "pas de racine porteuse : silence")
    }

    @Test
    fun `FormatString detected l'inconsistency specifiers arguments`() {
        val signals = inspectionsOf(
            """
            package demo;
            public class Main {
                String f(String nom) { return String.format("Bonjour %s et %s", nom); }
                String g(String nom) { return String.format("Bonjour %s", nom); }
                String h(String nom) { return String.format("100%% pour %n%s", nom); }
            }
            """.trimIndent(),
        )
        assertEquals(1, signals.size, "seul l'appel incohérent est signalé (%% et %n ne consomment pas)")
        assertEquals("FormatString", signals[0].code)
    }

    // ------------------------------------------------------------------ //
    // Suppressions + profil + règles transverses
    // ------------------------------------------------------------------ //

    @Test
    fun `SuppressWarnings and noinspection coupent the report`() {
        val base = """
            package demo;
            public class Main {
                boolean f(String a, String b) { return a == b; }
            }
        """.trimIndent()
        assertEquals(1, inspectionsOf(base).size, "sans suppression : signalé")
        val perAnnotation = inspectionsOf(
            """
            package demo;
            public class Main {
                @SuppressWarnings("StringEquality")
                boolean f(String a, String b) { return a == b; }
            }
        """.trimIndent(),
        )
        assertEquals(0, perAnnotation.size, "@SuppressWarnings(StringEquality) coupe")
        val perComment = inspectionsOf(
            """
            package demo;
            public class Main {
                boolean f(String a, String b) {
                    //noinspection StringEquality
                    return a == b;
                }
            }
        """.trimIndent(),
        )
        assertEquals(0, perComment.size, "//noinspection StringEquality coupe (ligne précédente)")
    }

    @Test
    fun `the profil cut or abaisse a inspection without never monter en error`() {
        val source = """
            package demo;
            public class Main {
                boolean f(String a, String b) { return a == b; }
            }
        """.trimIndent()
        val (engine, _) = engineWith("Main.java" to source)
        val path = "/demo/Main.java"
        val complet = engine.diagnose(path, source)
        // P3 : aucune ERREUR ajoutée par les inspections (code compilant).
        assertEquals(0, complet.count { it.severity == Severity.ERROR }, "P3 : zéro erreur ajoutée sur code compilant")
        // Le catalogue est servi par défaut.
        assertTrue(complet.any { it.source == SOURCE_INSPECTION }, "les inspections vivent par défaut")
        // Le catalogue complet est connu et dumb-aware (8 pilotes V-C1 +
        // 3 contrôles lint V-C2 1re vague + 4 du complément de catalogue
        // Range/ResourceType/CommitPrefEdits/Recycle — tous AST pur).
        assertEquals(15, EngineInspections.catalog.size)
        assertTrue(EngineInspections.catalog.all { it.dumbAware }, "les 15 contrôles sont dumb-aware")
    }

    @Test
    fun `all signals d'inspection survivent a the frappe confinee (equivalence P1)` () {
        val (engine, _) = engineWith("Main.java" to "package demo;\npublic class Main { }\n")
        val path = "/demo/Main.java"
        val complet = """
            package demo;
            public class Main {
                int a() { return 1; }
                boolean b(String x, String y) { return x == y; }
                int c() { return 3; }
            }
        """.trimIndent()
        val reference = engine.diagnose(path, complet).filter { it.source == SOURCE_INSPECTION }
        assertEquals(1, reference.size, "le témoin complet signale le « == » dans b")
        // Frappe confinée dans le corps de a (les autres corps masqués) :
        // le signal de b (corps MASQUÉ) doit être PORTÉ à l'identique.
        val frappee = complet.replace("return 1;", "return 11;")
        val fast = engine.diagnose(path, frappee).filter { it.source == SOURCE_INSPECTION }
        assertEquals(reference.map { it.code to it.message }, fast.map { it.code to it.message }, "P1 : le signal porté est identique au témoin")
    }

    @Test
    fun `a error of syntax tait the passe d'inspection (anti-bruit)`() {
        val signals = inspectionsOf(
            """
            package demo;
            public class Main {
                boolean f(String a, String b) { return a === b; }
            }
            """.trimIndent(),
        )
        assertEquals(0, signals.size, "sur unité syntaxiquement fautive : silence")
    }
}
