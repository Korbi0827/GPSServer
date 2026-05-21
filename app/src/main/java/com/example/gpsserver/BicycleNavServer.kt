package com.example.gpsserver

import android.bluetooth.*
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.*

class BicycleNavServer(private val context: Context) {

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter = bluetoothManager.adapter
    private var gattServer: BluetoothGattServer? = null
    private var advertiseCallback: AdvertiseCallback? = null

    private val SERVICE_UUID = UUID.fromString("00001819-0000-1000-8000-00805f9b34fb")
    private val GPS_CHAR_UUID = UUID.fromString("00002a67-0000-1000-8000-00805f9b34fb")
    private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    fun start() {
        if (adapter == null || !adapter.isEnabled) {
            Log.e("NavServer", "Bluetooth Adapter is disabled or unavailable.")
            return
        }
        
        // Prevent starting multiple instances
        if (gattServer != null || advertiseCallback != null) {
            Log.w("NavServer", "Server is already running. Stopping before restart.")
            stop()
        }

        setupGattServer()
        startAdvertising()
    }

    private fun setupGattServer() {
        val callback = object : BluetoothGattServerCallback() {
            override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    Log.i("NavServer", "ESP32 Connected: ${device?.address}")
                }
            }

            override fun onDescriptorWriteRequest(
                device: BluetoothDevice?, requestId: Int, descriptor: BluetoothGattDescriptor?,
                preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?
            ) {
                if (responseNeeded) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                }
            }
        }

        gattServer = bluetoothManager.openGattServer(context, callback)

        val gpsCharacteristic = BluetoothGattCharacteristic(
            GPS_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        )

        val configDescriptor = BluetoothGattDescriptor(
            CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
        )
        gpsCharacteristic.addDescriptor(configDescriptor)

        val navService = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        navService.addCharacteristic(gpsCharacteristic)
        gattServer?.addService(navService)
    }

    private fun startAdvertising() {
        val advertiser = adapter?.bluetoothLeAdvertiser
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setConnectable(true)
            .setTimeout(0)
            .build()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        advertiseCallback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                Log.i("NavServer", "Advertising started smoothly.")
            }
            override fun onStartFailure(errorCode: Int) {
                Log.e("NavServer", "Advertising failed with error code: $errorCode")
            }
        }

        advertiser?.startAdvertising(settings, data, advertiseCallback)
    }

    fun updateGpsData(latitude: Double, longitude: Double) {
        val service = gattServer?.getService(SERVICE_UUID)
        val characteristic = service?.getCharacteristic(GPS_CHAR_UUID) ?: return

        val latInt = (latitude * 1_000_000).toInt()
        val lonInt = (longitude * 1_000_000).toInt()

        val buffer = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(latInt)
        buffer.putInt(lonInt)
        val bytes = buffer.array()

        val connectedDevices = bluetoothManager.getConnectedDevices(BluetoothProfile.GATT)
        for (device in connectedDevices) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gattServer?.notifyCharacteristicChanged(device, characteristic, false, bytes)
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = bytes
                @Suppress("DEPRECATION")
                gattServer?.notifyCharacteristicChanged(device, characteristic, false)
            }
        }
    }

    fun stop() {
        // 1. Stop Advertising
        if (advertiseCallback != null) {
            val advertiser = adapter?.bluetoothLeAdvertiser
            try {
                advertiser?.stopAdvertising(advertiseCallback)
            } catch (e: Exception) {
                Log.e("NavServer", "Failed to stop advertising", e)
            }
            advertiseCallback = null
        }

        // 2. Close GATT Server
        gattServer?.close()
        gattServer = null
    }
}
