package org.ascensionassociation.roamcompanion

import java.io.File
import java.io.FileOutputStream

/** Replaces this file whole, and on the disk itself, so that cutting the power can't undo or damage it. */
internal fun File.replaceWith(text: String) {
    val new = File("$path.new")
    FileOutputStream(new).use {
        it.write(text.toByteArray())
        it.fd.sync()
    }
    check(new.renameTo(this)) { "can't write $name" }
}
