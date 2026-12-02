package com.example.btgamepad

import com.example.btgamepad.layout.*
import org.junit.Assert.*
import org.junit.Test

class LayoutFitTest {
    // Canvas sizes in dp (fitted with 1 px per dp)
    private val phone = CanvasMetrics(873f, 343f)
    private val cover = CanvasMetrics(900f, 300f)
    private val foldable = CanvasMetrics(850f, 658f)
    private val tablet = CanvasMetrics(1280f, 750f)

    private fun stick(id: String, x: Float, y: Float, size: Float) =
        WidgetConfig(id, WidgetType.ANALOG_STICK, x, y, size, size, mode = TouchInputMode.TAP)

    private fun button(id: String, x: Float, y: Float) =
        WidgetConfig(id, WidgetType.SINGLE_BUTTON, x, y, 0.15f, 0.15f, input = GamepadInput.A.action)

    // Spread out top to bottom on the foldable's tall canvas; piles up on a phone
    private val tallDesign = listOf(
        WidgetConfig("dpad", WidgetType.DPAD, 0f, 0f, 0.6f, 0.6f, buttons = listOf(GamepadInput.DPAD_UP, GamepadInput.DPAD_RIGHT, GamepadInput.DPAD_DOWN, GamepadInput.DPAD_LEFT).map { it.action }),
        stick("ls", 0f, 1f, 0.6f),
        WidgetConfig("abxy", WidgetType.BUTTON_PAD, 1f, 0f, 0.6f, 0.6f, buttons = listOf(GamepadInput.Y, GamepadInput.B, GamepadInput.A, GamepadInput.X).map { it.action }),
        stick("rs", 1f, 1f, 0.6f),
        button("mid", 0.5f, 0.5f)
    )

    private fun assertNoOverlaps(widgets: List<WidgetConfig>, metrics: CanvasMetrics, keep: Set<Pair<String, String>> = emptySet()) {
        assertEquals(emptySet<Pair<String, String>>(), LayoutFit.overlapping(widgets, metrics) - keep)
    }

    @Test
    fun theDefaultLayoutFitsEveryScreen() {
        val layout = DefaultLayouts.createDefaultLayout()
        for (metrics in listOf(phone, cover, foldable, tablet)) {
            assertNoOverlaps(layout.widgetsFor(metrics, 1f), metrics)
        }
    }

    @Test
    fun aLayoutMadeOnTheFoldableFitsAPhone() {
        assertNoOverlaps(tallDesign, foldable)
        assertTrue(LayoutFit.overlapping(tallDesign, phone).isNotEmpty())

        val layout = GamepadLayout("l", "L", tallDesign, mainShape = ScreenShape.SQUARE, design = DesignSize(850f, 658f))
        for (metrics in listOf(phone, cover)) {
            val fitted = layout.widgetsFor(metrics, 1f)
            assertNoOverlaps(fitted, metrics)
            for (widget in fitted) {
                val rect = metrics.rectOf(widget)
                assertTrue("${widget.id} kept a touchable size", minOf(rect.width, rect.height) >= LayoutFit.minSideDp(widget) - 0.5f)
                assertTrue("${widget.id} stays on screen", rect.left >= -0.5f && rect.right <= metrics.width + 0.5f && rect.bottom <= metrics.height + 0.5f)
            }
        }
    }

    @Test
    fun widgetsOnEdgesStayThere() {
        val fitted = GamepadLayout("l", "L", tallDesign).widgetsFor(phone, 1f).associateBy { it.id }
        assertEquals(0f, fitted.getValue("dpad").x, 0.001f)
        assertEquals(1f, fitted.getValue("abxy").x, 0.001f)
        assertEquals(1f, fitted.getValue("rs").y, 0.001f)
    }

    @Test
    fun theScreenItWasMadeOnShowsItAsIsOverlapsIncluded() {
        // A button placed on top of a stick on purpose
        val widgets = listOf(stick("ls", 0.2f, 0.5f, 0.5f), WidgetConfig("over", WidgetType.SINGLE_BUTTON, 0.25f, 0.5f, 0.12f, 0.12f))
        assertTrue(LayoutFit.overlapping(widgets, foldable).isNotEmpty())
        val layout = GamepadLayout("l", "L", widgets, mainShape = ScreenShape.SQUARE, design = DesignSize(850f, 658f))
        assertEquals(widgets, layout.widgetsFor(foldable, 1f))
        // Elsewhere that overlap is still kept
        assertEquals(LayoutFit.overlapping(widgets, foldable), LayoutFit.overlapping(layout.widgetsFor(phone, 1f), phone))
    }

    @Test
    fun fittingIsRepeatableAndStopsWhenThereIsNoRoom() {
        val layout = GamepadLayout("l", "L", tallDesign)
        assertEquals(layout.widgetsFor(phone, 1f), layout.widgetsFor(phone, 1f))

        val crowd = (0 until 12).map { stick("s$it", 0.5f, 0.5f, 0.9f) }
        val tiny = CanvasMetrics(400f, 200f)
        for (widget in GamepadLayout("l", "L", crowd).widgetsFor(tiny, 1f)) {
            assertTrue(tiny.rectOf(widget).width >= LayoutFit.minSideDp(widget) - 0.5f)
        }
    }

    @Test
    fun editsOnAnotherShapeOnlyMoveThatShape() {
        val layout = GamepadLayout("l", "L", tallDesign, mainShape = ScreenShape.SQUARE, design = DesignSize(850f, 658f))
        val onPhone = layout.widgetsFor(phone, 1f)
        val moved = onPhone.map { if (it.id == "mid") it.copy(x = 0.1f, label = "Jump") else it }
        val edited = layout.withEdits(ScreenShape.WIDE, moved, DesignSize(873f, 343f))

        val main = edited.widgets.first { it.id == "mid" }
        assertEquals(0.5f, main.x, 0.0001f)
        assertEquals("Jump", main.label)
        assertEquals(0.1f, edited.shapes.getValue(ScreenShape.WIDE).getValue("mid").x, 0.0001f)
        assertEquals(0.1f, edited.widgetsFor(phone, 1f).first { it.id == "mid" }.x, 0.0001f)
        assertEquals(0.5f, edited.widgetsFor(foldable, 1f).first { it.id == "mid" }.x, 0.0001f)

        // On the main shape the layout itself changes
        val onMain = edited.withEdits(ScreenShape.SQUARE, edited.widgets.map { if (it.id == "mid") it.copy(x = 0.3f) else it }, DesignSize(850f, 658f))
        assertEquals(0.3f, onMain.widgets.first { it.id == "mid" }.x, 0.0001f)
        assertEquals(0.1f, onMain.shapes.getValue(ScreenShape.WIDE).getValue("mid").x, 0.0001f)
    }

    @Test
    fun anotherShapeCanBecomeTheMainDesign() {
        val layout = GamepadLayout("l", "L", tallDesign, mainShape = ScreenShape.SQUARE, design = DesignSize(850f, 658f))
        val onPhone = layout.widgetsFor(phone, 1f)
        val marked = layout.asMainDesign(ScreenShape.WIDE, onPhone, DesignSize(873f, 343f))
        assertEquals(ScreenShape.WIDE, marked.mainShape)
        assertFalse(ScreenShape.WIDE in marked.shapes)
        // The foldable keeps the old main design as its own positions
        assertEquals(tallDesign.map { it.frame() }, marked.widgetsFor(foldable, 1f).map { it.frame() })
    }

    @Test
    fun shapesAndTheMainDesignAreSavedAndDeletedWidgetsLeaveThem() {
        val layout = GamepadLayout("l", "L", tallDesign, mainShape = ScreenShape.SQUARE, design = DesignSize(850f, 658f))
            .withEdits(ScreenShape.WIDE, tallDesign.map { it.copy(y = 0.2f) }, DesignSize(873f, 343f))
        val doc = LayoutsDocument(activeLayoutId = "l", layouts = listOf(layout))
        val parsed = LayoutsDocument.fromJsonString(doc.toJsonString())!!.layouts.single()
        assertEquals(layout, parsed)

        val without = parsed.withoutWidget("mid")
        assertFalse("mid" in without.shapes.getValue(ScreenShape.WIDE))
        assertTrue(without.widgets.none { it.id == "mid" })
    }

    @Test
    fun screensAreGroupedByAspectRatio() {
        assertEquals(ScreenShape.WIDE, ScreenShape.of(phone.width, phone.height))
        assertEquals(ScreenShape.SQUARE, ScreenShape.of(foldable.width, foldable.height))
        assertEquals(ScreenShape.STANDARD, ScreenShape.of(tablet.width, tablet.height))
    }
}
