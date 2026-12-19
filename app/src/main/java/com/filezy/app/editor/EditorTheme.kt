package com.filezy.app.editor

/** Colors of the editor. [token] is indexed by the token kinds in [K]. */
class EditorTheme(
    @JvmField val background: Int,
    @JvmField val text: Int,
    @JvmField val gutterBackground: Int,
    @JvmField val gutterText: Int,
    @JvmField val gutterTextCurrent: Int,
    @JvmField val currentLine: Int,
    @JvmField val selection: Int,
    @JvmField val caret: Int,
    @JvmField val match: Int,
    @JvmField val handle: Int,
    @JvmField val scrollThumb: Int,
    @JvmField val token: IntArray
) {
    companion object {
        private fun tokens(vararg pairs: Pair<Int, Int>, base: Int): IntArray {
            val a = IntArray(K.COUNT) { base }
            for ((k, c) in pairs) a[k] = c
            return a
        }

        val LIGHT = EditorTheme(
            background = 0xFFFFFFFF.toInt(),
            text = 0xFF1F2328.toInt(),
            gutterBackground = 0xFFF3F4F6.toInt(),
            gutterText = 0xFF9AA0A6.toInt(),
            gutterTextCurrent = 0xFF4A4F55.toInt(),
            currentLine = 0xFFF1F6FF.toInt(),
            selection = 0x663D8BFD,
            caret = 0xFF1E6FD9.toInt(),
            match = 0x77FFD54F,
            handle = 0xFF1E6FD9.toInt(),
            scrollThumb = 0x99607D8B.toInt(),
            token = tokens(
                K.KEYWORD to 0xFF0033B3.toInt(),
                K.TYPE to 0xFF00627A.toInt(),
                K.FUNCTION to 0xFF7A3E00.toInt(),
                K.STRING to 0xFF067D17.toInt(),
                K.COMMENT to 0xFF8C8C8C.toInt(),
                K.NUMBER to 0xFF1750EB.toInt(),
                K.CONSTANT to 0xFF871094.toInt(),
                K.ANNOTATION to 0xFF9E880D.toInt(),
                K.PREPROC to 0xFF9E7A0D.toInt(),
                K.TAG to 0xFF0033B3.toInt(),
                K.ATTR to 0xFF174AD4.toInt(),
                K.KEY to 0xFF871094.toInt(),
                K.VARIABLE to 0xFF248F8F.toInt(),
                K.BUILTIN to 0xFF7A3E9D.toInt(),
                K.HEADING to 0xFF0033B3.toInt(),
                K.LINK to 0xFF2470B3.toInt(),
                K.ADDED to 0xFF1B7F37.toInt(),
                K.REMOVED to 0xFFB3261E.toInt(),
                K.ERROR to 0xFFD32F2F.toInt(),
                K.WARN to 0xFFE65100.toInt(),
                K.INFO to 0xFF2E7D32.toInt(),
                K.DEBUG to 0xFF607D8B.toInt(),
                K.REGISTER to 0xFF7A3E9D.toInt(),
                K.LABEL to 0xFF00627A.toInt(),
                base = 0xFF1F2328.toInt()
            )
        )

        val DARK = EditorTheme(
            background = 0xFF1E1F22.toInt(),
            text = 0xFFBCBEC4.toInt(),
            gutterBackground = 0xFF26282B.toInt(),
            gutterText = 0xFF6F737A.toInt(),
            gutterTextCurrent = 0xFFB0B3B8.toInt(),
            currentLine = 0xFF26282E.toInt(),
            selection = 0x883D6FDB.toInt(),
            caret = 0xFF6EA8FF.toInt(),
            match = 0x66C9A227,
            handle = 0xFF6EA8FF.toInt(),
            scrollThumb = 0x99A0A4AA.toInt(),
            token = tokens(
                K.KEYWORD to 0xFFCF8E6D.toInt(),
                K.TYPE to 0xFF2AACB8.toInt(),
                K.FUNCTION to 0xFF56A8F5.toInt(),
                K.STRING to 0xFF6AAB73.toInt(),
                K.COMMENT to 0xFF7A7E85.toInt(),
                K.NUMBER to 0xFF2AACB8.toInt(),
                K.CONSTANT to 0xFFC77DBB.toInt(),
                K.ANNOTATION to 0xFFB3AE60.toInt(),
                K.PREPROC to 0xFFB3AE60.toInt(),
                K.TAG to 0xFFE8BF6A.toInt(),
                K.ATTR to 0xFFBABABA.toInt(),
                K.KEY to 0xFFC77DBB.toInt(),
                K.VARIABLE to 0xFF9876AA.toInt(),
                K.BUILTIN to 0xFFC77DBB.toInt(),
                K.HEADING to 0xFFE8BF6A.toInt(),
                K.LINK to 0xFF56A8F5.toInt(),
                K.ADDED to 0xFF6AAB73.toInt(),
                K.REMOVED to 0xFFF75464.toInt(),
                K.ERROR to 0xFFF75464.toInt(),
                K.WARN to 0xFFE5A04B.toInt(),
                K.INFO to 0xFF6AAB73.toInt(),
                K.DEBUG to 0xFF7A7E85.toInt(),
                K.REGISTER to 0xFFC77DBB.toInt(),
                K.LABEL to 0xFF56A8F5.toInt(),
                base = 0xFFBCBEC4.toInt()
            )
        )
    }
}
