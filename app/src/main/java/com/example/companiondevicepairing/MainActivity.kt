package com.example.companiondevicepairing

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.*
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.*
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresPermission
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.companiondevicepairing.ui.theme.CompanionDevicePairingTheme
import java.util.regex.Pattern

private const val REQUEST_ASSOCIATE_DEVICE = 101
private const val PREFS_NAME = "ble_prefs"
private const val KEY_DEVICE_ADDRESS = "associated_device_address"

class MainActivity : ComponentActivity() {

    private var bluetoothGatt: BluetoothGatt? = null
    private val gattCallback = createGattCallback()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestBlePermissions()

        setContent {
            CompanionDevicePairingTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    DeviceAssociationScreen()
                }
            }
        }

        // Try reconnecting automatically to previously associated device
        reconnectToAssociatedDevice()
    }

    // ---- Request runtime permissions ----
    private fun requestBlePermissions() {
        val requiredPermissions = mutableListOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION
        )

        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 0)
        }
    }

    // ---- Handle CDP Association result ----
    @SuppressLint("MissingPermission")
    private val associationLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                val extras = result.data!!.extras
                val deviceExtra = extras?.get(CompanionDeviceManager.EXTRA_DEVICE)

                val device: BluetoothDevice? = when (deviceExtra) {
                    is BluetoothDevice -> deviceExtra
                    is android.bluetooth.le.ScanResult -> deviceExtra.device
                    else -> null
                }

                device?.let {
                    Log.d("CDP", "✅ Associated with ${it.name ?: "Unknown"} (${it.address})")
                    saveDeviceAddress(it.address)
                    connectToDevice(it)
                } ?: run {
                    Log.e("CDP", "⚠️ Could not extract BluetoothDevice from result")
                }
            }
        }


    @SuppressLint("MissingPermission")
    private fun connectToDevice(device: BluetoothDevice) {
        Log.d("CDP", "🔗 Connecting to ${device.address}")
        bluetoothGatt = device.connectGatt(this, true, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun createGattCallback(): BluetoothGattCallback {
        return object : BluetoothGattCallback() {
            @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
            override fun onConnectionStateChange(
                gatt: BluetoothGatt?,
                status: Int,
                newState: Int
            ) {
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        Log.d("CDP", "✅ Connected to ${gatt?.device?.address}")
                        gatt?.discoverServices()
                    }

                    BluetoothProfile.STATE_DISCONNECTED -> {
                        Log.d("CDP", "⚠️ Disconnected from ${gatt?.device?.address}")
                        // CDP will handle automatic reconnection when the device advertises again
                    }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt?, status: Int) {
                Log.d("CDP", "🧩 Services discovered on ${gatt?.device?.address}")
            }
        }
    }

    // ---- Attempt auto-reconnection if a device was associated before ----
    @SuppressLint("MissingPermission")
    private fun reconnectToAssociatedDevice() {
        val address = getSavedDeviceAddress() ?: return
        Log.d("CDP", "Attempting auto-reconnect to $address")

        val bluetoothManager = getSystemService(BluetoothManager::class.java)
        val device = bluetoothManager.adapter.getRemoteDevice(address)
        connectToDevice(device)
    }

    // ---- SharedPreferences helpers ----
    private fun saveDeviceAddress(address: String) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DEVICE_ADDRESS, address)
            .apply()
    }

    fun removeDeviceAddress() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(KEY_DEVICE_ADDRESS)
            .apply()
    }

    private fun getSavedDeviceAddress(): String? {
        return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DEVICE_ADDRESS, null)
    }


    // ---- Start CDP association flow ----
    @SuppressLint("NewApi")
    fun startDeviceAssociation() {
        val cdm = getSystemService(CompanionDeviceManager::class.java)

        val deviceFilter = BluetoothLeDeviceFilter.Builder()
            .setNamePattern(Pattern.compile("SK-BLE.*")) // Adjust as needed
            .build()

        val associationRequest = AssociationRequest.Builder()
            .addDeviceFilter(deviceFilter)
            .setSingleDevice(true)
            .build()

        cdm.associate(associationRequest, object : CompanionDeviceManager.Callback() {
            override fun onDeviceFound(chooserLauncher: IntentSender) {
                Log.d("CDP", "Device found — launching chooser")
                associationLauncher.launch(
                    IntentSenderRequest.Builder(chooserLauncher).build()
                )
            }

            override fun onFailure(error: CharSequence?) {
                Log.e("CDP", "Association failed: $error")
            }
        }, null)
    }
}

// ---------------------------
// Jetpack Compose UI
// ---------------------------
@Composable
fun DeviceAssociationScreen() {
    val context = LocalContext.current
    val activity = context as MainActivity
    var status by remember { mutableStateOf("Idle") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Button(onClick = {
            activity.startDeviceAssociation()
            status = "Associating..."
        }) {
            Text("🔗 Associate BLE Device")
        }

        Spacer(modifier = Modifier.height(24.dp))
        Text("Status: $status")
    }
}
