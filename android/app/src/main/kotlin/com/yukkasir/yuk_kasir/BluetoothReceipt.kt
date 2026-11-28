package com.yukkasir.yuk_kasir

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

@SuppressLint("MissingPermission") // Each Bluetooth operation checks permission before use.
internal class BluetoothReceipt(private val activity: Activity, messenger: BinaryMessenger) {
    private val channel = MethodChannel(messenger, "yuk_kasir/bluetooth_receipt")
    private val handler = Handler(Looper.getMainLooper())
    private var permissionResult: MethodChannel.Result? = null
    private var activePrint: BluetoothSocket? = null

    init {
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "pairedPrinters" -> listPrinters(result)
                "print" -> print(call.argument("address"), call.argument("blocks"), result)
                else -> result.notImplemented()
            }
        }
    }

    private fun hasPermission() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        activity.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun permissionDenied(result: MethodChannel.Result) {
        result.error("permission_denied", "Izinkan Perangkat di sekitar untuk Yuk Kasir di setelan aplikasi.", null)
    }

    private fun adapter(result: MethodChannel.Result): BluetoothAdapter? {
        if (!hasPermission()) {
            permissionDenied(result)
            return null
        }
        val adapter = activity.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            result.error("unavailable", "Perangkat ini tidak mendukung Bluetooth.", null)
            return null
        }
        if (!adapter.isEnabled) {
            result.error("bluetooth_off", "Nyalakan Bluetooth di setelan Android, lalu coba lagi.", null)
            return null
        }
        return adapter
    }

    private fun listPrinters(result: MethodChannel.Result) {
        if (!hasPermission()) {
            if (permissionResult != null) {
                result.error("busy", "Tunggu permintaan izin Bluetooth selesai.", null)
                return
            }
            permissionResult = result
            activity.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), PERMISSION_REQUEST)
            return
        }
        try {
            val adapter = adapter(result) ?: return
            val devices = adapter.bondedDevices
                .filter { it.type != BluetoothDevice.DEVICE_TYPE_LE }
                .map { mapOf("name" to (it.name ?: it.address), "address" to it.address) }
            result.success(devices.sortedBy { it.getValue("name").lowercase() })
        } catch (_: SecurityException) {
            permissionDenied(result)
        }
    }

    fun onRequestPermissionsResult(requestCode: Int, grants: IntArray) {
        if (requestCode != PERMISSION_REQUEST) return
        val result = permissionResult ?: return
        permissionResult = null
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            listPrinters(result)
        } else {
            permissionDenied(result)
        }
    }

    private fun print(address: String?, blocks: List<ByteArray>?, result: MethodChannel.Result) {
        if (activePrint != null) {
            result.error("busy", "Tunggu pencetakan sebelumnya selesai.", null)
            return
        }
        if (address == null || blocks.isNullOrEmpty()) {
            result.error("invalid_receipt", "Data nota thermal tidak lengkap.", null)
            return
        }
        val socket = try {
            val adapter = adapter(result) ?: return
            val printer = adapter.bondedDevices.firstOrNull { it.address == address }
            if (printer == null) {
                result.error("printer_not_paired", "Pasangkan printer di setelan Bluetooth Android.", null)
                return
            }
            printer.createRfcommSocketToServiceRecord(SERIAL_PORT)
        } catch (_: SecurityException) {
            permissionDenied(result)
            return
        } catch (_: IOException) {
            result.error("connection_failed", "Koneksi Bluetooth ke printer gagal dibuka.", null)
            return
        }
        activePrint = socket
        val timeout = Runnable {
            if (activePrint === socket) {
                activePrint = null
                runCatching { socket.close() }
                result.error("timeout", "Waktu cetak habis. Periksa hasil cetak sebelum mencoba lagi.", null)
            }
        }
        handler.postDelayed(timeout, 25_000)
        thread(name = "bluetooth-receipt") {
            var connected = false
            val failure = runCatching {
                socket.use {
                    it.connect()
                    connected = true
                    val output = it.outputStream
                    for (block in blocks) {
                        output.write(block)
                        output.flush()
                        // The printer needs time to consume each raster strip.
                        Thread.sleep(45)
                    }
                }
            }.exceptionOrNull()
            handler.post {
                handler.removeCallbacks(timeout)
                if (activePrint !== socket) return@post
                activePrint = null
                when {
                    failure == null -> result.success(null)
                    failure is SecurityException -> permissionDenied(result)
                    !connected -> result.error(
                        "connection_failed",
                        "Gagal terhubung. Pastikan printer menyala dan aplikasi cetak lain sudah terputus.",
                        null,
                    )
                    else -> result.error(
                        "write_failed", "Pengiriman terhenti. Periksa hasil cetak sebelum mencoba lagi.", null,
                    )
                }
            }
        }
    }

    fun close() {
        channel.setMethodCallHandler(null)
        handler.removeCallbacksAndMessages(null)
        val socket = activePrint
        activePrint = null
        runCatching { socket?.close() }
    }

    private companion object {
        const val PERMISSION_REQUEST = 8602
        val SERIAL_PORT: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
    }
}
