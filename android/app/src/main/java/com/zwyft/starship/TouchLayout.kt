package com.zwyft.starship

/**
 * The touch overlay's controls and their default landscape positions.
 *
 * Button bits match `crates/input/src/lib.rs` (`button` module):
 * A=1, B=2, 1=4, 2=8, +=16, -=32, UP=128, DOWN=256, LEFT=512, RIGHT=1024, Z=2048, C=4096.
 * SPIN is edge-triggered and has no bit.
 */
object TouchLayout {
    const val BTN_A = 1 shl 0
    const val BTN_B = 1 shl 1
    const val BTN_ONE = 1 shl 2
    const val BTN_TWO = 1 shl 3
    const val BTN_PLUS = 1 shl 4
    const val BTN_MINUS = 1 shl 5
    const val BTN_UP = 1 shl 7
    const val BTN_DOWN = 1 shl 8
    const val BTN_LEFT = 1 shl 9
    const val BTN_RIGHT = 1 shl 10
    const val BTN_Z = 1 shl 11
    const val BTN_C = 1 shl 12

    const val KIND_STICK = 0
    const val KIND_A = 1
    const val KIND_B = 2
    const val KIND_SPIN = 3
    const val KIND_Z = 4
    const val KIND_C = 5
    const val KIND_UP = 6
    const val KIND_DOWN = 7
    const val KIND_LEFT = 8
    const val KIND_RIGHT = 9
    const val KIND_PLUS = 10
    const val KIND_MINUS = 11
    const val KIND_ONE = 12
    const val KIND_TWO = 13
    const val KIND_MENU = 14
    const val KIND_HIDE = 15
    const val KIND_MENU_BACK = 16

    data class Circle(val kind: Int, val label: String, val bit: Int, val cx: Float, val cy: Float, val radius: Float) {
        fun contains(x: Float, y: Float, slop: Float = 0f): Boolean {
            val dx = x - cx
            val dy = y - cy
            val r = radius + slop
            return dx * dx + dy * dy <= r * r
        }
    }

    data class Layout(
        val controls: List<Circle>,
        val stick: Circle,
        val hide: Circle,
        val menuBack: Circle,
    )

    fun build(
        width: Float,
        height: Float,
        density: Float,
        scale: Float,
        leftHanded: Boolean,
        leftInset: Float,
        topInset: Float,
        rightInset: Float,
        bottomInset: Float,
    ): Layout {
        val dp = density * scale
        val margin = 18f * dp
        val mirror = { x: Float -> if (leftHanded) width - x else x }

        val stick = Circle(
            KIND_STICK, "", 0,
            mirror(leftInset + margin + 82f * dp),
            height - bottomInset - margin - 82f * dp,
            78f * dp,
        )

        val controls = mutableListOf<Circle>()
        controls += Circle(KIND_Z, "Z", BTN_Z, mirror(leftInset + margin + 58f * dp), height - bottomInset - margin - 190f * dp, 30f * dp)
        controls += Circle(KIND_C, "C", BTN_C, mirror(leftInset + margin + 126f * dp), height - bottomInset - margin - 190f * dp, 26f * dp)

        controls += Circle(KIND_A, "A", BTN_A, mirror(width - rightInset - margin - 78f * dp), height - bottomInset - margin - 78f * dp, 48f * dp)
        controls += Circle(KIND_B, "B", BTN_B, mirror(width - rightInset - margin - 168f * dp), height - bottomInset - margin - 62f * dp, 34f * dp)
        controls += Circle(KIND_SPIN, "SPIN", 0, mirror(width - rightInset - margin - 86f * dp), height - bottomInset - margin - 174f * dp, 30f * dp)

        val padX = mirror(width - rightInset - margin - 230f * dp)
        val padY = height - bottomInset - margin - 150f * dp
        val padOffset = 34f * dp
        val padRadius = 24f * dp
        controls += Circle(KIND_UP, "▲", BTN_UP, padX, padY - padOffset, padRadius)
        controls += Circle(KIND_DOWN, "▼", BTN_DOWN, padX, padY + padOffset, padRadius)
        controls += Circle(KIND_LEFT, "◀", BTN_LEFT, padX - padOffset, padY, padRadius)
        controls += Circle(KIND_RIGHT, "▶", BTN_RIGHT, padX + padOffset, padY, padRadius)

        val topY = topInset + margin + 30f * dp
        controls += Circle(KIND_MENU, "MENU", 0, mirror(width - rightInset - margin - 30f * dp), topY, 28f * dp)
        controls += Circle(KIND_PLUS, "+", BTN_PLUS, mirror(width - rightInset - margin - 92f * dp), topY, 22f * dp)
        controls += Circle(KIND_MINUS, "-", BTN_MINUS, mirror(width - rightInset - margin - 144f * dp), topY, 22f * dp)
        controls += Circle(KIND_ONE, "1", BTN_ONE, mirror(width - rightInset - margin - 196f * dp), topY, 22f * dp)
        controls += Circle(KIND_TWO, "2", BTN_TWO, mirror(width - rightInset - margin - 248f * dp), topY, 22f * dp)

        val hide = Circle(KIND_HIDE, "Hide", 0, width / 2f, topInset + margin + 18f * dp, 20f * dp)
        val menuBack = Circle(KIND_MENU_BACK, "Back", 0, leftInset + margin + 36f * dp, topInset + margin + 36f * dp, 28f * dp)
        return Layout(controls, stick, hide, menuBack)
    }
}
