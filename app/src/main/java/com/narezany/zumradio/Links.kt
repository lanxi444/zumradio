package com.narezany.zumradio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import androidx.core.content.ContextCompat
import java.io.InputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

enum class LinkMode { WIFI, BLUETOOTH }

/** Транспорт, по которому летит голос. */
internal interface Link {
    fun start()
    fun stop()
    fun send(data: ByteArray, len: Int)
}

// ---------------------------------------------------------------- Wi-Fi / UDP

/** Мультикаст по локальной сети: все в одной Wi-Fi сети на одном канале. */
internal class WifiLink(
    private val context: Context,
    private val onPacket: (ByteArray, Int) -> Unit
) : Link {

    private val running = AtomicBoolean(false)
    private var socket: MulticastSocket? = null
    private var wifiLock: WifiManager.MulticastLock? = null
    private val group: InetAddress by lazy { InetAddress.getByName("239.255.42.99") }

    override fun start() {
        if (!running.compareAndSet(false, true)) return

        val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifiLock = wm?.createMulticastLock("zum-radio-wifi")?.apply {
            setReferenceCounted(false)
            acquire()
        }

        Thread({ receiveLoop() }, "zum-wifi-rx").apply {
            isDaemon = true
            start()
        }
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        try {
            wifiLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    override fun send(data: ByteArray, len: Int) {
        val s = socket ?: return
        try {
            s.send(DatagramPacket(data, len, group, RadioEngine.PORT))
        } catch (_: Exception) {
        }
    }

    private fun receiveLoop() {
        val s = try {
            MulticastSocket(RadioEngine.PORT).apply {
                joinGroup(group)
                timeToLive = 1
                soTimeout = 400
            }
        } catch (_: Exception) {
            null
        } ?: return

        if (!running.get()) {
            try {
                s.close()
            } catch (_: Exception) {
            }
            return
        }
        socket = s

        val buf = ByteArray(RadioEngine.PACKET_SIZE)
        val packet = DatagramPacket(buf, buf.size)

        while (running.get()) {
            try {
                packet.length = buf.size
                s.receive(packet)
                onPacket(buf, packet.length)
            } catch (_: java.net.SocketTimeoutException) {
                // штатное ожидание
            } catch (_: Exception) {
                if (!running.get()) break
            }
        }
    }
}

// -------------------------------------------------------------------- Bluetooth

data class BtDevice(val address: String, val name: String, val bonded: Boolean)

data class BtSnapshot(
    val state: String,
    val connected: Int,
    val discovering: Boolean,
    val enabled: Boolean
)

/**
 * Bluetooth Classic (RFCOMM).
 *
 * Каждый телефон поднимает сервер на общем UUID и умеет подключаться
 * к уже сопряжённому устройству из списка. Голос идёт напрямую,
 * без Wi-Fi и без интернета.
 */
internal class BluetoothLink(
    private val context: Context,
    private val onPacket: (ByteArray, Int) -> Unit
) : Link {

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("2f1a7c1e-6b5a-4f0e-9a4c-3e1d5b7a9c21")
        private const val SERVICE_NAME = "ZumRadio"
    }

    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private val running = AtomicBoolean(false)
    private val sockets = CopyOnWriteArrayList<BluetoothSocket>()
    private val foundDevices = CopyOnWriteArrayList<BtDevice>()

    @Volatile
    var state: String = "Bluetooth не запущен"
        private set

    @Volatile
    var connectedCount: Int = 0
        private set

    @Volatile
    var discovering: Boolean = false
        private set

    private var server: BluetoothServerSocket? = null
    private var receiver: BroadcastReceiver? = null

    override fun start() {
        if (!running.compareAndSet(false, true)) return
        registerReceiver()

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.BLUETOOTH_CONNECT
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            state = "Нужно разрешение «Устройства поблизости»"
            return
        }

        if (!isEnabled()) {
            state = "Bluetooth выключен"
            return
        }
        state = "Ждём подключения"
        startServer()
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return
        stopDiscovery()
        try {
            server?.close()
        } catch (_: Exception) {
        }
        server = null
        for (s in sockets) {
            try {
                s.close()
            } catch (_: Exception) {
            }
        }
        sockets.clear()
        connectedCount = 0
        try {
            receiver?.let { context.unregisterReceiver(it) }
        } catch (_: Exception) {
        }
        receiver = null
    }

    fun isEnabled(): Boolean = try {
        adapter?.isEnabled == true
    } catch (_: Exception) {
        false
    }

    fun snapshot(): BtSnapshot =
        BtSnapshot(state, connectedCount, discovering, isEnabled())

    fun devices(): List<BtDevice> {
        val result = LinkedHashMap<String, BtDevice>()
        try {
            adapter?.bondedDevices?.forEach { d ->
                val name = try {
                    d.name
                } catch (_: Exception) {
                    null
                } ?: d.address
                result[d.address] = BtDevice(d.address, name, true)
            }
        } catch (_: Exception) {
        }
        for (d in foundDevices) {
            if (!result.containsKey(d.address)) result[d.address] = d
        }
        return result.values.toList()
    }

    fun discover(): Boolean {
        val a = adapter ?: return false
        if (!isEnabled()) {
            state = "Bluetooth выключен"
            return false
        }
        if (ContextCompat.checkSelfPermission(
                context,
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
                    android.Manifest.permission.BLUETOOTH_SCAN
                else
                    android.Manifest.permission.ACCESS_FINE_LOCATION
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            state = "Нет разрешения на поиск устройств"
            return false
        }
        try {
            if (a.isDiscovering) a.cancelDiscovery()
            foundDevices.clear()
            discovering = true
            state = "Поиск устройств..."
            return a.startDiscovery()
        } catch (_: Exception) {
            discovering = false
            state = "Поиск не запустился"
            return false
        }
    }

    fun stopDiscovery() {
        try {
            if (adapter?.isDiscovering == true) adapter.cancelDiscovery()
        } catch (_: Exception) {
        }
        discovering = false
    }

    fun bond(address: String): Boolean = try {
        val device = adapter?.getRemoteDevice(address)
        device?.createBond() ?: false
    } catch (_: Exception) {
        false
    }

    fun disconnectAll() {
        for (s in sockets) {
            try {
                s.close()
            } catch (_: Exception) {
            }
        }
        sockets.clear()
        connectedCount = 0
        state = "Отключено"
    }

    fun connect(address: String) {
        val a = adapter ?: return
        if (!isEnabled()) {
            state = "Bluetooth выключен"
            return
        }
        Thread({
            try {
                a.cancelDiscovery()
            } catch (_: Exception) {
            }
            discovering = false

            val device = try {
                a.getRemoteDevice(address)
            } catch (_: Exception) {
                null
            }
            if (device == null) {
                state = "Неверный адрес устройства"
                return@Thread
            }

            if (alreadyConnected(address)) {
                state = "Уже подключено"
                return@Thread
            }

            if (server == null) startServer()
            state = "Подключение к ${nameOf(device)}..."

            val socket = try {
                device.createRfcommSocketToServiceRecord(SERVICE_UUID)
            } catch (_: Exception) {
                null
            }
            if (socket == null) {
                state = "Не удалось создать канал"
                return@Thread
            }

            try {
                socket.connect()
            } catch (_: Exception) {
                try {
                    socket.close()
                } catch (_: Exception) {
                }
                state = "Не подключилось. Сопрягите устройства и попробуйте снова."
                return@Thread
            }

            attach(socket)
            state = "Подключено: ${nameOf(device)}"
        }, "zum-bt-connect").apply {
            isDaemon = true
            start()
        }
    }

    // ------------------------------------------------------------- внутреннее

    private fun startServer() {
        val a = adapter ?: return
        if (server != null) return

        Thread({
            val srv = try {
                a.listenUsingRfcommSocketToServiceRecord(SERVICE_UUID)
            } catch (_: Exception) {
                null
            }
            if (srv == null) {
                state = "Не удалось открыть Bluetooth-канал"
                return@Thread
            }
            server = srv

            while (running.get()) {
                val s = try {
                    srv.accept()
                } catch (_: Exception) {
                    break
                }
                attach(s)
                state = "Подключено устройств: ${sockets.size}"
            }
        }, "zum-bt-server").apply {
            isDaemon = true
            start()
        }
    }

    private fun alreadyConnected(address: String): Boolean = sockets.any {
        try {
            it.remoteDevice.address == address
        } catch (_: Exception) {
            false
        }
    }

    private fun attach(socket: BluetoothSocket) {
        val address = try {
            socket.remoteDevice.address
        } catch (_: Exception) {
            null
        }
        if (address == null || alreadyConnected(address)) {
            try {
                socket.close()
            } catch (_: Exception) {
            }
            return
        }

        sockets.add(socket)
        connectedCount = sockets.size

        Thread({
            val input = try {
                socket.inputStream
            } catch (_: Exception) {
                null
            }
            if (input != null) {
                val buf = ByteArray(RadioEngine.PACKET_SIZE)
                while (running.get()) {
                    if (!readFully(input, buf)) break
                    onPacket(buf, buf.size)
                }
            }
            detach(socket)
        }, "zum-bt-reader").apply {
            isDaemon = true
            start()
        }
    }

    private fun detach(socket: BluetoothSocket) {
        sockets.remove(socket)
        try {
            socket.close()
        } catch (_: Exception) {
        }
        connectedCount = sockets.size
        if (sockets.isEmpty() && running.get()) {
            state = "Нет подключений"
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var read = 0
        while (read < buf.size) {
            val n = try {
                input.read(buf, read, buf.size - read)
            } catch (_: Exception) {
                -1
            }
            if (n <= 0) return false
            read += n
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun nameOf(device: BluetoothDevice): String = try {
        device.name ?: device.address
    } catch (_: Exception) {
        device.address
    }

    override fun send(data: ByteArray, len: Int) {
        for (s in sockets) {
            try {
                synchronized(s) {
                    s.outputStream.write(data, 0, len)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun registerReceiver() {
        if (receiver != null) return

        val r = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        @Suppress("DEPRECATION")
                        val device = intent.getParcelableExtra<BluetoothDevice>(
                            BluetoothDevice.EXTRA_DEVICE
                        )
                        if (device != null) addFound(device)
                    }

                    BluetoothAdapter.ACTION_DISCOVERY_STARTED -> {
                        discovering = true
                        state = "Поиск устройств..."
                    }

                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                        discovering = false
                        if (sockets.isEmpty()) state = "Ждём подключения"
                    }

                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                        @Suppress("DEPRECATION")
                        val st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                        when (st) {
                            BluetoothAdapter.STATE_ON -> {
                                state = "Готов к подключению"
                                if (running.get()) startServer()
                            }

                            BluetoothAdapter.STATE_OFF -> {
                                state = "Bluetooth выключен"
                                discovering = false
                            }
                        }
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }

        try {
            ContextCompat.registerReceiver(
                context,
                r,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiver = r
        } catch (_: Exception) {
            receiver = null
        }
    }

    private fun addFound(device: BluetoothDevice) {
        val address = try {
            device.address
        } catch (_: Exception) {
            return
        }
        val name = nameOf(device)
        val bonded = try {
            device.bondState == BluetoothDevice.BOND_BONDED
        } catch (_: Exception) {
            false
        }
        foundDevices.removeAll { it.address == address }
        foundDevices.add(BtDevice(address, name, bonded))
    }
}
