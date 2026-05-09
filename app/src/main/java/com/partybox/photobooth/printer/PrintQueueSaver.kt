package com.partybox.photobooth.printer

import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Requirement 2: The Print Queue Saver
 * Saves images to the tablet's SD card for the printer hardware to read.
 */
fun saveImageForPrinter(bitmap: Bitmap): String {
    val directoryPath = "/storage/emulated/0/DCIM/PrintQueue/"
    val directory = File(directoryPath)
    
    // Ensure directory exists
    if (!directory.exists()) {
        directory.mkdirs()
    }

    // Name the file using the current timestamp
    val timestamp = System.currentTimeMillis().toString()
    val fileName = "$timestamp.jpg"
    val file = File(directory, fileName)

    try {
        FileOutputStream(file).use { out ->
            // Save as high-quality JPEG
            bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)
            out.flush()
        }
    } catch (e: IOException) {
        e.printStackTrace()
        // In a real app, we might want to log this or throw a custom exception
    }

    // Return just the filename, e.g., "1778187708388.jpg"
    return fileName
}
