package jo.lspxml.session

import jo.lspxml.api.CodesDiagnosticsXml
import jo.lspxml.rules.KindDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests SESSION des genres ÉTENDUS (XP12, plan de stabilisation LSP
 * §3.3 S2 — « genres étendus res/color, res/xml, res/navigation,
 * res/anim* ») : déduction d'URI (qualifiers et conteneurs compris),
 * complétion PAR FAMILLE (balises racines/enfants, attributs,
 * énumérations), extension de la règle xmlns:android et SILENCE X4
 * (parents inconnus, AUTRE inchangé).
 */
class SessionXp12Test {
    private val uriCouleur = "file:///projets/app/src/main/res/color/fond.xml"
    private val uriAnim = "file:///projets/app/src/main/res/anim/pop.xml"
    private val uriAnimateur = "file:///projets/app/src/main/res/animator/slide.xml"
    private val uriXmlApp = "file:///projets/app/src/main/res/xml/widget.xml"
    private val uriNavigation = "file:///projets/app/src/main/res/navigation/graphe.xml"
    private val uriTransition = "file:///projets/app/src/main/res/transition/disparait.xml"
    private val uriPolice = "file:///projets/app/src/main/res/font/roberto.xml"

    private fun session(): SessionLanguageXmlImpl = SessionLanguageXmlImpl(jo.lspxml.parse.ParseurXml())

    // ── Genres déduits de l'URI ────────────────────────────────────

    @Test
    fun `kind — uris some familles extended, qualifiers and containers compris`() {
        assertEquals(KindDocument.COULEUR, KindDocument.sinceUri("file:///a/res/color/puce.xml"))
        assertEquals(KindDocument.COULEUR, KindDocument.sinceUri("file:///a/res/color-night/puce.xml"))
        assertEquals(KindDocument.ANIMATION, KindDocument.sinceUri("file:///a/res/anim/pop.xml"))
        assertEquals(KindDocument.ANIMATION, KindDocument.sinceUri("file:///a/res/anim-v24/pop.xml"))
        assertEquals(KindDocument.ANIMATEUR, KindDocument.sinceUri("file:///a/res/animator/slide.xml"))
        assertEquals(KindDocument.XML_APP, KindDocument.sinceUri("file:///a/res/xml/chemins.xml"))
        assertEquals(KindDocument.NAVIGATION, KindDocument.sinceUri("file:///a/res/navigation/graphe.xml"))
        assertEquals(KindDocument.TRANSITION, KindDocument.sinceUri("file:///a/res/transition/disparait.xml"))
        assertEquals(KindDocument.POLICE, KindDocument.sinceUri("file:///a/res/font/roberto.xml"))
        // Conteneurs composites (couture XP13) et AUTRE inchangé.
        assertEquals(
            KindDocument.XML_APP,
            KindDocument.sinceUri("jar:file:///b/x.aar!/res/xml/chemins.xml"),
        )
        assertEquals(KindDocument.OTHER, KindDocument.sinceUri("file:///a/res/truc/inconnu.xml"))
    }

    @Test
    fun `kind — animator before anim (prefix inclus)`() {
        // L'ordre du when décide : sans ce garde, res/animator porterait
        // deux genres (le préfixe de animator contient anim).
        val uri = "file:///a/res/animator/x.xml"
        assertEquals(KindDocument.ANIMATEUR, KindDocument.sinceUri(uri))
        assertFalse(KindDocument.sinceUri(uri) == KindDocument.ANIMATION)
    }

    // ── COULEUR — réutilisation du contributeur drawables ──────────

    @Test
    fun `completion couleur — root selector, item child, drawables ABSENTS`() {
        val session = session()
        session.openDocument(uriCouleur, "<sel")
        assertEquals(listOf("selector"), session.completion(uriCouleur, 4).map { it.label })
        session.modifierDocument(uriCouleur, "<selector><")
        val children = session.completion(uriCouleur, "<selector><".length).map { it.label }
        assertEquals(listOf("item"), children)
        // X4 : une color list n'admet pas de shape ni de vector —
        // proposer des drawables ici serait FAUX.
        session.modifierDocument(uriCouleur, "<shape")
        assertTrue(session.completion(uriCouleur, 6).isEmpty())
    }

    @Test
    fun `completion couleur — item colorise (android color) and states partages`() {
        val session = session()
        val source = "<selector><item "
        session.openDocument(uriCouleur, source)
        val attributes = session.completion(uriCouleur, source.length).map { it.label }
        // La colorisation distingue du selector drawable…
        assertTrue(attributes.contains("android:color"))
        assertTrue(attributes.contains("android:alpha"))
        // …les états voyagent PARTAGÉS avec le contributeur drawables.
        assertTrue(attributes.contains("android:state_pressed"))
        assertFalse(attributes.contains("android:drawable"))
    }

    @Test
    fun `diagnostics couleur — xmlns android missing, quick-fix`() {
        val session = session()
        session.openDocument(
            uriCouleur,
            "<selector><item android:color=\"#fff\" android:state_pressed=\"true\"/></selector>",
        )
        val diagnostics = session.diagnostics(uriCouleur)
        assertTrue(diagnostics.any { it.code == CodesDiagnosticsXml.MANQUE_XMLNS_ANDROID })
        val diagnostic = diagnostics.first { it.code == CodesDiagnosticsXml.MANQUE_XMLNS_ANDROID }
        assertTrue(session.quickfixes(uriCouleur, diagnostic.start).isNotEmpty())
    }

    // ── ANIMATION (tween) ──────────────────────────────────────────

    @Test
    fun `completion animation — roots tween, children of set, attributes of transformation`() {
        val session = session()
        session.openDocument(uriAnim, "<")
        val roots = session.completion(uriAnim, 1).map { it.label }
        assertTrue(roots.containsAll(listOf("set", "alpha", "scale", "translate", "rotate")))
        // Enfants d'un set.
        session.modifierDocument(uriAnim, "<set><")
        val children = session.completion(uriAnim, 6).map { it.label }
        assertTrue(children.containsAll(listOf("alpha", "scale", "translate", "rotate")))
        // Attributs d'une transformation.
        val source = "<translate "
        session.modifierDocument(uriAnim, source)
        val attributes = session.completion(uriAnim, source.length).map { it.label }
        assertTrue(attributes.containsAll(listOf("android:fromXDelta", "android:toYDelta", "android:duration")))
        // X4 : un parent inconnu ne propose rien.
        session.modifierDocument(uriAnim, "<machin><")
        assertTrue(session.completion(uriAnim, 9).isEmpty())
    }

    @Test
    fun `completion animation — enumerations of timing and interpolateurs framework`() {
        val session = session()
        val source = "<set><translate android:repeatMode=\""
        session.openDocument(uriAnim, source)
        val values = session.completion(uriAnim, source.length).map { it.label }
        assertTrue(values.containsAll(listOf("restart", "reverse")))
        val sourceInterpolateur = "<set><translate android:interpolator=\""
        session.modifierDocument(uriAnim, sourceInterpolateur)
        val interpolateurs = session.completion(uriAnim, sourceInterpolateur.length).map { it.label }
        assertTrue(interpolateurs.contains("@android:anim/accelerate_interpolator"))
        assertTrue(interpolateurs.contains("@android:anim/bounce_interpolator"))
    }

    // ── ANIMATEUR (propriété) ──────────────────────────────────────

    @Test
    fun `completion animateur — roots property, objectAnimator, ordering of set`() {
        val session = session()
        session.openDocument(uriAnimateur, "<")
        val roots = session.completion(uriAnimateur, 1).map { it.label }
        assertTrue(roots.containsAll(listOf("set", "objectAnimator", "animator")))
        assertFalse(roots.contains("alpha"))
        // propertyValuesHolder n'est JAMAIS racine.
        assertFalse(roots.contains("propertyValuesHolder"))
        // Enfants d'un set + ordering.
        session.modifierDocument(uriAnimateur, "<set><")
        val children = session.completion(uriAnimateur, "<set><".length).map { it.label }
        assertTrue(children.containsAll(listOf("objectAnimator", "animator", "propertyValuesHolder")))
        val sourceAttributes = "<set "
        session.modifierDocument(uriAnimateur, sourceAttributes)
        val attributes = session.completion(uriAnimateur, sourceAttributes.length).map { it.label }
        assertTrue(attributes.contains("android:ordering"))
        // Valeurs de ordering.
        val sourceValues = "<set android:ordering=\""
        session.modifierDocument(uriAnimateur, sourceValues)
        assertTrue(
            session.completion(uriAnimateur, sourceValues.length).map { it.label }
                .containsAll(listOf("together", "sequentially")),
        )
    }

    // ── XML_APP (configurations) ───────────────────────────────────

    @Test
    fun `completion xml app — roots of config, attributes heterogenes`() {
        val session = session()
        session.openDocument(uriXmlApp, "<")
        val roots = session.completion(uriXmlApp, 1).map { it.label }
        assertTrue(
            roots.containsAll(
                listOf(
                    "appwidget-provider", "shortcuts", "paths",
                    "network-security-config", "data-extraction-rules",
                ),
            ),
        )
        // Attributs android: d'un widget.
        val sourceWidget = "<appwidget-provider "
        session.modifierDocument(uriXmlApp, sourceWidget)
        val attributes = session.completion(uriXmlApp, sourceWidget.length).map { it.label }
        assertTrue(
            attributes.containsAll(
                listOf("android:minWidth", "android:initialLayout", "android:updatePeriodMillis"),
            ),
        )
        // Attributs SANS namespace des chemins FileProvider.
        session.modifierDocument(uriXmlApp, "<paths><files-path ")
        val attributesPath = session.completion(uriXmlApp, "<paths><files-path ".length).map { it.label }
        assertTrue(attributesPath.containsAll(listOf("name", "path")))
    }

    @Test
    fun `completion xml app — children of shortcuts and config personnalisee quiet`() {
        val session = session()
        session.openDocument(uriXmlApp, "<shortcuts><")
        assertEquals(listOf("shortcut"), session.completion(uriXmlApp, "<shortcuts><".length).map { it.label })
        // X4 : une racine de config personnalisée n'est pas devinable.
        session.modifierDocument(uriXmlApp, "<ma-config ")
        assertTrue(session.completion(uriXmlApp, 11).isEmpty())
    }

    // ── NAVIGATION ─────────────────────────────────────────────────

    @Test
    fun `completion navigation — root, destinations, actions and arguments`() {
        val session = session()
        session.openDocument(uriNavigation, "<")
        assertEquals(listOf("navigation"), session.completion(uriNavigation, 1).map { it.label })
        // Enfants d'une destination fragment : action/argument/deepLink.
        val source = "<navigation><fragment><"
        session.modifierDocument(uriNavigation, source)
        val children = session.completion(uriNavigation, source.length).map { it.label }
        assertTrue(children.containsAll(listOf("action", "argument", "deepLink")))
        // Attributs d'une action (app: destination).
        val sourceAction = "<navigation><fragment><action "
        session.modifierDocument(uriNavigation, sourceAction)
        val attributes = session.completion(uriNavigation, sourceAction.length).map { it.label }
        assertTrue(attributes.containsAll(listOf("app:destination", "app:popUpTo", "android:id")))
        // startDestination sur la racine.
        val sourceRoot = "<navigation "
        session.modifierDocument(uriNavigation, sourceRoot)
        val rootAttributes = session.completion(uriNavigation, sourceRoot.length).map { it.label }
        assertTrue(rootAttributes.contains("android:startDestination"))
    }

    // ── TRANSITION ─────────────────────────────────────────────────

    @Test
    fun `completion transition — roots, children of set, slideEdge`() {
        val session = session()
        session.openDocument(uriTransition, "<")
        val roots = session.completion(uriTransition, 1).map { it.label }
        assertTrue(roots.containsAll(listOf("transitionSet", "fade", "slide", "changeBounds")))
        // Enfants d'un set (transitions + cibles).
        session.modifierDocument(uriTransition, "<transitionSet><")
        val children = session.completion(uriTransition, "<transitionSet><".length).map { it.label }
        assertTrue(children.containsAll(listOf("fade", "slide", "targets")))
        // Énumération du bord de glissement.
        val source = "<slide android:slideEdge=\""
        session.modifierDocument(uriTransition, source)
        val values = session.completion(uriTransition, source.length).map { it.label }
        assertTrue(values.containsAll(listOf("start", "end", "top", "bottom")))
    }

    // ── POLICE ─────────────────────────────────────────────────────

    @Test
    fun `completion police — famille, font, styles and graisses`() {
        val session = session()
        session.openDocument(uriPolice, "<")
        assertEquals(listOf("font-family"), session.completion(uriPolice, 1).map { it.label })
        session.modifierDocument(uriPolice, "<font-family><")
        assertEquals(listOf("font"), session.completion(uriPolice, "<font-family><".length).map { it.label })
        // Attributs d'un font local.
        val source = "<font-family><font "
        session.modifierDocument(uriPolice, source)
        val attributes = session.completion(uriPolice, source.length).map { it.label }
        assertTrue(attributes.containsAll(listOf("android:font", "android:fontStyle", "android:fontWeight")))
        // Valeurs du style.
        val sourceValues = "<font-family><font android:fontStyle=\""
        session.modifierDocument(uriPolice, sourceValues)
        assertTrue(
            session.completion(uriPolice, sourceValues.length).map { it.label }
                .containsAll(listOf("normal", "italic")),
        )
    }

    // ── Diagnostics transverses ────────────────────────────────────

    @Test
    fun `diagnostics navigation — xmlns declare, silence some regles of kind`() {
        val session = session()
        session.openDocument(
            uriNavigation,
            "<navigation xmlns:android=\"http://schemas.android.com/apk/res/android\" " +
                "android:startDestination=\"@+id/accueil\" />",
        )
        assertTrue(
            session.diagnostics(uriNavigation)
                .none { it.code == CodesDiagnosticsXml.MANQUE_XMLNS_ANDROID },
        )
    }

    @Test
    fun `diagnostics xml app — without namespace android, none alarm`() {
        val session = session()
        // FileProvider : les attributs n'ont PAS de préfixe — la règle
        // xmlns:android ne doit RIEN signaler.
        session.openDocument(uriXmlApp, "<paths><files-path name=\"tele\" path=\"tele/\"/></paths>")
        assertTrue(session.diagnostics(uriXmlApp).isEmpty())
    }

    @Test
    fun `definitions and hover — kinds extended without regression`() {
        val session = session()
        // Le survol reste fonctionnel sur un genre étendu (référence
        // résolue par l'index — hors classpath ici : null honnête).
        val source = "<selector xmlns:android=\"http://schemas.android.com/apk/res/android\">" +
            "<item android:color=\"@color/absente\" android:state_pressed=\"true\"/></selector>"
        session.openDocument(uriCouleur, source)
        // Pas de plantage — le contrat tolérant tient sur les genres étendus.
        session.hover(uriCouleur, source.indexOf("absente") + 2)
        session.diagnostics(uriCouleur)
        session.symbolsDocument(uriCouleur)
        session.rangesPliables(uriCouleur)
    }
}
