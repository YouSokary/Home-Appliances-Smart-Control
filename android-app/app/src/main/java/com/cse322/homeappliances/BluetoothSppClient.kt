package com.cse322.homeappliances

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Thread-safe Classic Bluetooth SPP (RFCOMM) client for HC-05 modules.
 * Exchanges '\n'-terminated ASCII lines at 9600 baud (configured on HC-05).
 */
class BluetoothSppClient(
    private val listener: Listener
) {
    interface Listener {
        fun onConnecting(deviceName: String)
        fun onConnected(deviceName: String)
        fun onDisconnected(reason: String)
        fun onLineReceived(line: String)
        fun onLineSent(line: String)
    }

    companion object {
        /** Standard Bluetooth Serial Port Profile (SPP) UUID used by HC-05 */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val writeExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var outputStream: OutputStream? = null

    @Volatile
    private var readerThread: Thread? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    @SuppressLint("MissingPermission")
    fun connect(adapter: BluetoothAdapter?, device: BluetoothDevice) {
        disconnect(silent = true)

        val displayName = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: device.address

        mainHandler.post { listener.onConnecting(displayName) }

        val thread = Thread({
            try {
                runCatching { adapter?.cancelDiscovery() }

                val btSocket = openRfcommSocket(device)
                socket = btSocket
                outputStream = btSocket.outputStream
                isConnected = true

                mainHandler.post { listener.onConnected(displayName) }

                readLoop(btSocket.inputStream)
            } catch (e: IOException) {
                val wasConnected = isConnected
                closeQuietly()
                val msg = if (wasConnected) {
                    "Connection closed"
                } else {
                    "Could not connect to $displayName (${e.message ?: "RFCOMM error"})"
                }
                mainHandler.post { listener.onDisconnected(msg) }
            }
        }, "HC05-SPP-Reader")

        readerThread = thread
        thread.isDaemon = true
        thread.start()
    }

    @SuppressLint("MissingPermission")
    private fun openRfcommSocket(device: BluetoothDevice): BluetoothSocket {
        // Attempt standard secure RFCOMM first; fall back to insecure RFCOMM for ZS-040 clones
        return try {
            val secure = device.createRfcommSocketToServiceRecord(SPP_UUID)
            secure.connect()
            secure
        } catch (firstErr: IOException) {
            val insecure = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            try {
                insecure.connect()
                insecure
            } catch (secondErr: IOException) {
                runCatching { insecure.close() }
                throw firstErr
            }
        }
    }

    private fun readLoop(input: InputStream) {
        val buffer = ByteArray(256)
        val lineBuilder = StringBuilder(64)

        while (isConnected && !Thread.currentThread().isInterrupted) {
            val readCount = input.read(buffer)
            if (readCount < 0) {
                throw IOException("End of Bluetooth stream")
            }
            for (i in 0 until readCount) {
                val ch = (buffer[i].toInt() and 0xFF).toChar()
                when (ch) {
                    '\r' -> Unit
                    '\n' -> {
                        if (lineBuilder.isNotEmpty()) {
                            val completedLine = lineBuilder.toString()
                            lineBuilder.setLength(0)
                            mainHandler.post { listener.onLineReceived(completedLine) }
                        }
                    }
                    else -> {
                        if (lineBuilder.length < 256) {
                            lineBuilder.append(ch)
                        }
                    }
                }
            }
        }
    }

    /**
     * Sends an ASCII command line ending with '\n' over Bluetooth SPP.
     */
    fun sendLine(commandLine: String): Boolean {
        val clean = commandLine.trimEnd('\r', '\n')
        if (!isConnected || clean.isEmpty()) return false

        writeExecutor.execute {
            val out = outputStream ?: return@execute
            try {
                val payload = (clean + "\n").toByteArray(StandardCharsets.US_ASCII)
                synchronized(out) {
                    out.write(payload)
                    out.flush()
                }
                mainHandler.post { listener.onLineSent(clean) }
            } catch (e: IOException) {
                closeQuietly()
                mainHandler.post { listener.onDisconnected("Connection lost while sending") }
            }
        }
        return true
    }

    fun disconnect(silent: Boolean = false) {
        val wasActive = isConnected || socket != null
        closeQuietly()
        if (wasActive && !silent) {
            mainHandler.post { listener.onDisconnected("Disconnected") }
        }
    }

    private fun closeQuietly() {
        isConnected = false
        readerThread?.interrupt()
        readerThread = null
        runCatching { outputStream?.close() }
        outputStream = null
        runCatching { socket?.close() }
        socket = null
    }

    fun shutdown() {
        closeQuietly()
        writeExecutor.shutdownNow()
    }
}
