package com.filezy.app.photo

enum class Turn { LEFT, RIGHT, FLIP_HORIZONTAL, FLIP_VERTICAL }

/**
 * One applied edit. The editor keeps a list of these and never changes the original picture: the preview runs the list
 * on a small copy, saving runs the same list on the full size picture. Undo just drops the last one.
 */
sealed class EditOp {
    class Rotate(val turn: Turn) : EditOp()

    class Straighten(val degrees: Float) : EditOp()

    /** Parts of the width and height, 0..1. */
    class Crop(val box: Box) : EditOp()

    /**
     * Free edit and distort: the four corners [TL, TR, BR, BL] of the picture go to [quad] (parts of its width and
     * height). [keepFrame] = the picture keeps its size and [background] fills the empty part; otherwise the result is
     * as big as the new shape. A [background] of 0 is transparent.
     */
    class Warp(val quad: FloatArray, val keepFrame: Boolean, val background: Int) : EditOp()

    class Draw(val shapes: List<Shape>) : EditOp()

    class Tune(val params: ColorParams) : EditOp()
}
