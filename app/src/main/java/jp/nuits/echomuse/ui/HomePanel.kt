package jp.nuits.echomuse.ui

import android.graphics.Path
import jp.nuits.echomuse.home.ButtonIcon

internal fun ButtonIcon.path() = Path().apply {
    when (this@path) {
        ButtonIcon.BULB -> {
            moveTo(15f, 30f)
            cubicTo(15f, 25f, 8f, 24f, 8f, 16f)
            cubicTo(8f, -1f, 34f, -1f, 34f, 16f)
            cubicTo(34f, 24f, 27f, 25f, 27f, 30f)
            close()
            moveTo(16f, 35f)
            lineTo(26f, 35f)
            moveTo(19f, 39f)
            lineTo(23f, 39f)
        }
        ButtonIcon.MONITOR -> {
            moveTo(10f, 3f)
            lineTo(32f, 3f)
            addRoundRect(2f, 10f, 40f, 32f, 3f, 3f, Path.Direction.CW)
            moveTo(21f, 32f)
            lineTo(21f, 39f)
            moveTo(13f, 39f)
            lineTo(29f, 39f)
        }
        ButtonIcon.DESK -> {
            moveTo(6f, 38f); lineTo(27f, 38f)
            moveTo(13f, 38f); lineTo(5f, 19f); lineTo(19f, 7f); lineTo(24f, 11f)
            moveTo(16f, 20f); lineTo(23f, 11f); lineTo(31f, 11f)
            lineTo(39f, 20f); close()
            moveTo(27f, 26f); lineTo(27f, 30f)
        }
        ButtonIcon.CEILING -> {
            moveTo(21f, 3f); lineTo(21f, 11f)
            moveTo(4f, 26f); cubicTo(6f, 6f, 36f, 6f, 38f, 26f); close()
            moveTo(15f, 26f); cubicTo(15f, 36f, 27f, 36f, 27f, 26f)
        }
        ButtonIcon.PLUG -> {
            moveTo(13f, 4f); lineTo(13f, 14f)
            moveTo(29f, 4f); lineTo(29f, 14f)
            moveTo(7f, 14f); lineTo(35f, 14f); lineTo(35f, 19f)
            cubicTo(35f, 36f, 7f, 36f, 7f, 19f); close()
            moveTo(21f, 32f); lineTo(21f, 39f)
        }
        ButtonIcon.POWER -> {
            addArc(5f, 6f, 37f, 38f, -55f, 290f)
            moveTo(21f, 3f); lineTo(21f, 21f)
        }
    }
}
