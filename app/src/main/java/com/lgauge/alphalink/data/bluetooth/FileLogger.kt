package com.lgauge.alphalink.data.bluetooth

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.time.LocalDateTime

class FileLogger(file: File) : Closeable {

    private val writer = PrintWriter(FileOutputStream(file, true))

    override fun close() {
        writer.close()
    }

    fun flush() {
        writer.flush()
    }

    fun write(message: String) {
        writer.printf("[%tF %<tT] ", LocalDateTime.now())
        writer.println(message)
        writer.flush()
    }

}