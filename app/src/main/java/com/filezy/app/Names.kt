package com.filezy.app

object Names {
    /** Linux file systems allow at most 255 bytes per name. */
    fun isValid(name: String): Boolean =
        name.isNotBlank() && name != "." && name != ".." && !name.contains('/') && !name.contains('\u0000') &&
            name.toByteArray(Charsets.UTF_8).size <= 255
}
