package run.jianyun.coplay.ui.home

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Log
import run.jianyun.coplay.CarPlayNightMode
import run.jianyun.coplay.port.SettingsRepository
import run.jianyun.coplay.R
import run.jianyun.coplay.hud.EcarxCapabilities
import run.jianyun.coplay.hud.EcarxVehicleSignalProbe
import run.jianyun.coplay.hud.EcarxVehicleSignalProbe.Door
import run.jianyun.coplay.hud.EcarxVehicleSpeedSource
import run.jianyun.coplay.transport.VehicleGear
import java.lang.reflect.Proxy
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

internal class HomeVehicleTelemetry(
    context: Context,
    private val loadGearClass: (String) -> Class<*> = { Class.forName(it) },
    private val onSnapshot: (Snapshot) -> Unit,
) {
    internal enum class Tone { NEUTRAL, ACCENT, SUCCESS, WARNING, DANGER }

    internal data class TileDisplay(
        val metric: HomeVehicleMetric,
        val value: String,
        val detail: String,
        val tone: Tone = Tone.NEUTRAL,
    )

    internal enum class TirePosition(val sensorId: Int, val labelRes: Int) {
        FRONT_LEFT(1, R.string.home_vehicle_wheel_fl),
        FRONT_RIGHT(3, R.string.home_vehicle_wheel_fr),
        REAR_LEFT(2, R.string.home_vehicle_wheel_rl),
        REAR_RIGHT(4, R.string.home_vehicle_wheel_rr),
    }

    internal enum class TireAlert(val labelRes: Int, val tone: Tone) {
        PRESSURE(R.string.home_vehicle_tire_alarm, Tone.DANGER),
        CHECK(R.string.home_vehicle_tire_attention, Tone.WARNING),
        SENSOR(R.string.home_vehicle_tire_fault, Tone.WARNING),
    }

    internal data class TireReading(
        val pressureKpa: Float?,
        val warningLevel: Int?,
        val pressureWarning: Boolean?,
    ) {
        val kpa: Int? get() = pressureKpa?.roundToInt()
        val alert: TireAlert? get() = when {
            warningLevel == TIRE_WARN_HARD || pressureWarning == true -> TireAlert.PRESSURE
            warningLevel == TIRE_WARN_FAULT -> TireAlert.SENSOR
            warningLevel == TIRE_WARN_SOFT -> TireAlert.CHECK
            else -> null
        }
    }

    internal data class Snapshot(
        val fuelLiters: Float? = null,
        val rangeKm: Float? = null,
        val odometerKm: Float? = null,
        val speedKmh: Float? = null,
        val gear: VehicleGear? = null,
        val usageMode: Int? = null,
        val doorsOpen: Map<Door, Boolean> = emptyMap(),
        val tires: Map<Int, TireReading> = emptyMap(),
        val lowFuelWarning: Boolean = false,
        val serviceDistanceKm: Float? = null,
    )

    internal class Worker(val handler: Handler, val quit: () -> Unit)

    private enum class GearProperty(val id: Int) {
        GEAR_SELECTION(0x11400400),
        CURRENT_GEAR(0x11400401);

        val label = "$name(0x${id.toString(16)})"
    }

    internal var newWorker: (String) -> Worker = { name ->
        val thread = HandlerThread(name).apply { start() }
        Worker(Handler(thread.looper), thread::quitSafely)
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var run: Run? = null

    private class Run(worker: Worker) {
        val handler = worker.handler
        val quit = worker.quit
        var car: Any? = null
        var sensors: Any? = null
        var sensorListener: Any? = null
        var carConnected = false
        var tpms: Any? = null
        var tpmsMonitor: Any? = null
        var tpmsConnected = false
        var propertyCar: Any? = null
        var properties: Any? = null
        var propertyListener: Any? = null
        var gearListenerRegistered = false
        var signalProbe: EcarxVehicleSignalProbe? = null
        var snapshot = Snapshot()
    }

    @Synchronized
    fun start() {
        if (run != null) return
        if (!EcarxCapabilities.detect(appContext).identified) {
            return
        }
        val active = Run(newWorker("coplay-home-vehicle"))
        run = active
        active.handler.post {
            if (!isCurrent(active)) return@post
            openSensors(active)
            openTpms(active)
            openGearProperty(active)
            openDoorsAndPower(active)
        }
    }

    @Synchronized
    fun stop() {
        val previous = run ?: return
        run = null
        previous.handler.post {
            release(previous)
            previous.quit()
        }
    }

    @Synchronized
    private fun isCurrent(candidate: Run): Boolean = run === candidate

    private fun post(candidate: Run, block: () -> Unit) {
        candidate.handler.post {
            if (isCurrent(candidate)) block()
        }
    }

    private fun publish(active: Run, transform: (Snapshot) -> Snapshot) {
        if (!isCurrent(active)) return
        val next = transform(active.snapshot)
        if (next == active.snapshot) return
        active.snapshot = next
        mainHandler.post {
            if (isCurrent(active)) onSnapshot(next)
        }
    }

    private fun openSensors(active: Run) {
        if (appContext.checkSelfPermission(VENDOR_EXTENSION_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            Log.i(TAG, "AdaptAPI sensors skipped: $VENDOR_EXTENSION_PERMISSION not granted")
            return
        }
        runCatching {
            val carType = Class.forName(ADAPT_CAR)
            val vehicle = carType.getMethod("create", Context::class.java).invoke(null, appContext) ?: return
            active.car = vehicle
            val sensorManager = Class.forName(ICAR).getMethod("getSensorManager").invoke(vehicle) ?: return
            active.sensors = sensorManager
            val listenerType = Class.forName("$SENSOR\$ISensorListener")
            val listener = proxy(listenerType, "CoPlayHomeVehicleSensor") { method, args ->
                val sensorType = args?.firstOrNull() as? Int
                if (sensorType != null && sensorType in WATCHED_SENSORS &&
                    (method == "onSensorValueChanged" || method == "onSensorSupportChanged" || method == "onSensorEventChanged")
                ) {
                    post(active) { if (active.carConnected) readSensors(active, sensorType) }
                }
                null
            }
            active.sensorListener = listener
            val sensorInterface = Class.forName(SENSOR)
            val register = sensorInterface.getMethod("registerListener", listenerType, INT)
            for (sensorType in WATCHED_SENSORS) {
                runCatching { register.invoke(sensorManager, listener, sensorType) }
            }
            val connectType = Class.forName(CONNECT)
            if (connectType.isInstance(vehicle)) {
                val watcherType = Class.forName("$CONNECT\$IConnectWatcher")
                val watcher = proxy(watcherType, "CoPlayHomeVehicleConn") { method, _ ->
                    post(active) {
                        active.carConnected = method == "onConnected"
                        if (active.carConnected) readSensors(active)
                        else publish(active) {
                            it.copy(fuelLiters = null, rangeKm = null, odometerKm = null, speedKmh = null,
                                lowFuelWarning = false, serviceDistanceKm = null)
                        }
                    }
                    null
                }
                connectType.getMethod("registerConnectWatcher", watcherType).invoke(vehicle, watcher)
            } else {
                active.carConnected = true
                readSensors(active)
            }
        }.onFailure {
            Log.i(TAG, "AdaptAPI sensors unavailable: ${it.cause?.message ?: it.message}")
        }
    }

    private fun readSensors(active: Run, changedType: Int? = null) {
        val sensors = active.sensors ?: return
        val sensorInterface = runCatching { Class.forName(SENSOR) }.getOrNull() ?: return
        val isSupported = runCatching { sensorInterface.getMethod("isSensorSupported", INT) }.getOrNull() ?: return
        val latestValue = runCatching { sensorInterface.getMethod("getSensorLatestValue", INT) }.getOrNull() ?: return
        var next = active.snapshot
        for (type in WATCHED_SENSORS) {
            if (changedType != null && changedType != type) continue
            val supported = runCatching { isSupported.invoke(sensors, type)?.toString() == "active" }.getOrDefault(false)
            if (type == SENSOR_TYPE_WARN_FUEL_RED) {
                val warning = supported && runCatching {
                    sensorInterface.getMethod("getSensorEvent", INT).invoke(sensors, type) == WARNING_ON
                }.getOrDefault(false)
                next = next.copy(lowFuelWarning = warning)
                continue
            }
            val raw = if (supported) runCatching { (latestValue.invoke(sensors, type) as? Number)?.toFloat() }.getOrNull() else null
            next = when (type) {
                SENSOR_TYPE_FUEL_LEVEL -> next.copy(fuelLiters = parseFuelLiters(raw))
                SENSOR_TYPE_ENDURANCE_MILEAGE -> next.copy(rangeKm = parseNonNegativeFloat(raw))
                SENSOR_TYPE_ODOMETER -> next.copy(odometerKm = parseNonNegativeFloat(raw))
                SENSOR_TYPE_CAR_SPEED -> next.copy(speedKmh = parseSpeedKmh(raw))
                TYPE_MAINTENANCE_MILEAGE -> next.copy(serviceDistanceKm = parseNonNegativeFloat(raw)?.takeIf { it > 0f && it <= 32_000f })
                else -> next
            }
        }
        publish(active) { next }
    }

    private fun openTpms(active: Run) {
        if (appContext.checkSelfPermission(VENDOR_EXTENSION_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            Log.i(TAG, "AdaptAPI TPMS skipped: $VENDOR_EXTENSION_PERMISSION not granted")
            return
        }
        runCatching {
            val tpmsType = Class.forName(TPMS_CLASS)
            val tpms = tpmsType.getMethod("create", Context::class.java).invoke(null, appContext) ?: return
            active.tpms = tpms
            val monitorType = Class.forName("$TPMS_CLASS\$ITireStateMonitor")
            val monitor = proxy(monitorType, "CoPlayHomeTpms") { method, _ ->
                if (method == "onTireStateChanged") post(active) { if (active.tpmsConnected) readTpms(active) }
                null
            }
            active.tpmsMonitor = monitor
            runCatching { tpmsType.getMethod("registerTireStateMonitor", monitorType).invoke(tpms, monitor) }
            val connectType = Class.forName(CONNECT)
            if (connectType.isInstance(tpms)) {
                val watcherType = Class.forName("$CONNECT\$IConnectWatcher")
                val watcher = proxy(watcherType, "CoPlayHomeTpmsConn") { method, _ ->
                    post(active) {
                        active.tpmsConnected = method == "onConnected"
                        if (active.tpmsConnected) readTpms(active)
                        else publish(active) { it.copy(tires = emptyMap()) }
                    }
                    null
                }
                connectType.getMethod("registerConnectWatcher", watcherType).invoke(tpms, watcher)
            } else {
                active.tpmsConnected = true
                readTpms(active)
            }
        }.onFailure {
            Log.i(TAG, "AdaptAPI TPMS unavailable: ${it.cause?.message ?: it.message}")
        }
    }

    private fun readTpms(active: Run) {
        val tpms = active.tpms ?: return
        val tpmsType = runCatching { Class.forName(TPMS_CLASS) }.getOrNull() ?: return
        val supported = runCatching {
            tpmsType.getMethod("isTirePressureCalibrationSupported", INT)
                .invoke(tpms, TPMS_MODE_DTPMS)?.toString() == "active"
        }.getOrDefault(false)
        if (!supported) {
            publish(active) { it.copy(tires = emptyMap()) }
            return
        }
        val getTireState = runCatching { tpmsType.getMethod("getTireState", INT) }.getOrNull() ?: return
        val readings = linkedMapOf<Int, TireReading>()
        for (position in TirePosition.entries) {
            val tireId = position.sensorId
            val state = runCatching { getTireState.invoke(tpms, tireId) }.getOrNull() ?: continue
            val stateClass = state.javaClass
            val pressure = parseNonNegativeFloat(
                runCatching { (stateClass.getMethod("getPressure").invoke(state) as? Number)?.toFloat() }.getOrNull(),
            )
            val warnLevel = runCatching {
                (stateClass.getMethod("getTireWarning").invoke(state) as? Number)?.toInt()
            }.getOrNull()
            val pressureWarn = runCatching {
                stateClass.getMethod("hasPressureWarning").invoke(state) as? Boolean
            }.getOrNull()
            readings[tireId] = TireReading(pressure, warnLevel, pressureWarn)
        }
        publish(active) { it.copy(tires = readings) }
    }

    private fun openGearProperty(active: Run) {
        if (appContext.checkSelfPermission(POWERTRAIN_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            recordGearDiagnostic("observer skipped permission=$POWERTRAIN_PERMISSION")
            return
        }
        runCatching {
            val listenerType = loadGearClass(PROPERTY_LISTENER)
            active.propertyListener = proxy(listenerType, "CoPlayHomeGear") { method, args ->
                when (method) {
                    "onChangeEvent" -> args?.firstOrNull()?.let { event ->
                        post(active) {
                            if (active.properties != null) parseGearEvent(active, event, "callback")
                        }
                    }
                    "onErrorEvent" -> args?.let { values ->
                        GearProperty.entries.firstOrNull { it.id == values.firstOrNull() }?.let { property ->
                            post(active) {
                                recordGearDiagnostic("callback property=${property.label} error area=${values.getOrNull(1)}")
                                if (property == GearProperty.GEAR_SELECTION) publish(active) { it.copy(gear = null) }
                            }
                        }
                    }
                }
                null
            }
            fun attach() {
                if (!isCurrent(active) || active.properties != null) return
                val car = active.propertyCar ?: return
                val properties = runCatching {
                    car.javaClass.getMethod("getCarManager", String::class.java)
                        .invoke(car, "property")
                }.getOrElse {
                    recordGearDiagnostic("property manager failed=${(it.cause ?: it).javaClass.simpleName}")
                    return
                }
                if (properties == null) {
                    recordGearDiagnostic("property manager unavailable")
                    return
                }
                active.properties = properties
                for (property in GearProperty.entries) {
                    val registered = runCatching {
                        properties.javaClass.getMethod("registerListener", listenerType, INT, Float::class.javaPrimitiveType)
                            .invoke(properties, active.propertyListener, property.id, 0f) == true
                    }.fold(
                        {
                            recordGearDiagnostic("listen property=${property.label} rate=0 registered=$it")
                            it
                        },
                        {
                            recordGearDiagnostic("listen property=${property.label} failed=${(it.cause ?: it).javaClass.simpleName}")
                            false
                        },
                    )
                    if (property == GearProperty.GEAR_SELECTION) active.gearListenerRegistered = registered
                    runCatching {
                        properties.javaClass.getMethod("getProperty", Class::class.java, INT, INT)
                            .invoke(properties, Int::class.javaObjectType, property.id, 0)
                    }.fold(
                        { event ->
                            if (event == null) recordGearDiagnostic("initial property=${property.label} area=0 unavailable")
                            else parseGearEvent(active, event, "initial")
                        },
                        { recordGearDiagnostic("initial property=${property.label} failed=${(it.cause ?: it).javaClass.simpleName}") },
                    )
                }
            }
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) =
                    post(active) { attach() }

                override fun onServiceDisconnected(name: ComponentName?) =
                    post(active) {
                        active.properties = null
                        active.gearListenerRegistered = false
                        recordGearDiagnostic("property service disconnected")
                        publish(active) { it.copy(gear = null) }
                    }
            }
            val propertyCar = loadGearClass(ANDROID_CAR)
                .getMethod("createCar", Context::class.java, ServiceConnection::class.java, Handler::class.java)
                .invoke(null, appContext, connection, active.handler)
            if (propertyCar == null) {
                recordGearDiagnostic("property service unavailable")
                return
            }
            active.propertyCar = propertyCar
            recordGearDiagnostic("observer connecting")
            propertyCar.javaClass.getMethod("connect").invoke(propertyCar)
            if (propertyCar.javaClass.getMethod("isConnected").invoke(propertyCar) == true) attach()
        }.onFailure {
            recordGearDiagnostic("property service failed=${(it.cause ?: it).javaClass.simpleName}")
        }
    }

    private fun parseGearEvent(active: Run, event: Any, source: String) {
        val type = event.javaClass
        val propertyId = runCatching { type.getMethod("getPropertyId").invoke(event) }.getOrElse {
            recordGearDiagnostic("$source property id failed=${(it.cause ?: it).javaClass.simpleName}")
            return
        }
        val property = GearProperty.entries.firstOrNull { it.id == propertyId } ?: return
        val status = runCatching { type.getMethod("getStatus").invoke(event) as? Int }.getOrNull()
        val raw = runCatching { type.getMethod("getValue").invoke(event) as? Int }.getOrNull()
        val area = runCatching { type.getMethod("getAreaId").invoke(event) as? Int }.getOrNull()
        val timestamp = runCatching { type.getMethod("getTimestamp").invoke(event) as? Long }.getOrNull()
        val displayGear = if (property == GearProperty.GEAR_SELECTION && active.gearListenerRegistered && status == 0) {
            decodeGear(raw)
        } else null
        recordGearDiagnostic(
            "$source property=${property.label} area=$area status=$status raw=$raw timestampNs=$timestamp" +
                if (property == GearProperty.GEAR_SELECTION) " display=${displayGear?.letter ?: "unavailable"}" else "",
        )
        if (property == GearProperty.GEAR_SELECTION) publish(active) { it.copy(gear = displayGear) }
    }

    private fun openDoorsAndPower(active: Run) {
        if (!EcarxVehicleSignalProbe.supported(appContext)) return
        val probe = EcarxVehicleSignalProbe(
            context = appContext,
            diagnostic = {},
            onUsageMode = { mode ->
                post(active) {
                    if (mode != active.snapshot.usageMode) {
                        publish(active) { it.copy(usageMode = mode) }
                        if (active.tpmsConnected) readTpms(active)
                    }
                }
            },
            onDoor = { door, open ->
                post(active) {
                    publish(active) { prev ->
                        prev.copy(doorsOpen = if (open == null) prev.doorsOpen - door
                            else prev.doorsOpen + (door to open))
                    }
                }
            },
        )
        active.signalProbe = probe
        probe.start()
    }

    private fun release(active: Run) {
        active.signalProbe?.stop()
        active.signalProbe = null
        active.propertyListener?.let { listener ->
            active.properties?.let { props ->
                runCatching {
                    props.javaClass.getMethod("unregisterListener", loadGearClass(PROPERTY_LISTENER))
                        .invoke(props, listener)
                }
            }
        }
        active.propertyCar?.let { car ->
            runCatching { car.javaClass.getMethod("disconnect").invoke(car) }
            recordGearDiagnostic("observer stopped")
        }
        active.tpmsMonitor?.let { monitor ->
            active.tpms?.let { tpms ->
                runCatching {
                    Class.forName(TPMS_CLASS)
                        .getMethod("unregisterTireStateMonitor", Class.forName("$TPMS_CLASS\$ITireStateMonitor"))
                        .invoke(tpms, monitor)
                }
            }
        }
        active.tpms?.let { tpms ->
            runCatching { Class.forName(CONNECT).getMethod("unregisterConnectWatcher").invoke(tpms) }
        }
        active.sensorListener?.let { listener ->
            active.sensors?.let { sensors ->
                runCatching {
                    Class.forName(SENSOR)
                        .getMethod("unregisterListener", Class.forName("$SENSOR\$ISensorListener"))
                        .invoke(sensors, listener)
                }
            }
        }
        active.car?.let { car ->
            runCatching { Class.forName(CONNECT).getMethod("unregisterConnectWatcher").invoke(car) }
        }
    }

    companion object {
        private val gearDiagnosticEntries = ArrayDeque<String>()

        private fun recordGearDiagnostic(message: String) {
            Log.i(TAG, "Home gear $message")
            synchronized(gearDiagnosticEntries) {
                if (gearDiagnosticEntries.size == 64) gearDiagnosticEntries.removeFirst()
                gearDiagnosticEntries.addLast("atEpochMs=${System.currentTimeMillis()} $message")
            }
        }

        internal fun gearDiagnosticReport(): String = synchronized(gearDiagnosticEntries) {
            "--- Home gear (CarPropertyManager, area 0) ---\n" +
                gearDiagnosticEntries.joinToString("\n").ifEmpty { "No readings or subscription results recorded." }
        }

        private fun proxy(
            type: Class<*>,
            label: String,
            handler: (String, Array<out Any?>?) -> Any?,
        ): Any = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
            when (method.name) {
                "toString" -> label
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args?.firstOrNull()
                else -> handler(method.name, args)
            }
        }

        private const val TAG = "CoPlay-VehicleHome"
        private const val ADAPT_CAR = "com.ecarx.xui.adaptapi.car.Car"
        private const val ICAR = "com.ecarx.xui.adaptapi.car.ICar"
        private const val SENSOR = "com.ecarx.xui.adaptapi.car.sensor.ISensor"
        private const val TPMS_CLASS = "com.ecarx.xui.adaptapi.tpms.TPMS"
        private const val CONNECT = "com.ecarx.xui.adaptapi.binder.IConnectable"
        private const val ANDROID_CAR = "android.car.Car"
        private const val PROPERTY_LISTENER =
            "android.car.hardware.property.CarPropertyManager\$CarPropertyEventListener"
        private const val POWERTRAIN_PERMISSION = "android.car.permission.CAR_POWERTRAIN"
        private const val VENDOR_EXTENSION_PERMISSION = "android.car.permission.CAR_VENDOR_EXTENSION"
        private val INT = Int::class.javaPrimitiveType!!

        internal const val SENSOR_TYPE_CAR_SPEED = 1048832
        internal const val SENSOR_TYPE_FUEL_LEVEL = 1050112
        internal const val SENSOR_TYPE_ODOMETER = 1050368
        internal const val SENSOR_TYPE_ENDURANCE_MILEAGE = 1050624
        private const val SENSOR_TYPE_WARN_FUEL_RED = 3145984
        private const val WARNING_ON = 3145729
        private const val TYPE_MAINTENANCE_MILEAGE = 4206592
        internal const val TPMS_MODE_DTPMS = 1
        internal const val TIRE_WARN_NONE = 0
        internal const val TIRE_WARN_SOFT = 1
        internal const val TIRE_WARN_HARD = 2
        internal const val TIRE_WARN_FAULT = 3

        private val WATCHED_SENSORS = intArrayOf(
            SENSOR_TYPE_FUEL_LEVEL,
            SENSOR_TYPE_ENDURANCE_MILEAGE,
            SENSOR_TYPE_ODOMETER,
            SENSOR_TYPE_CAR_SPEED,
            SENSOR_TYPE_WARN_FUEL_RED,
            TYPE_MAINTENANCE_MILEAGE,
        )

        internal fun parseFuelLiters(rawMl: Float?): Float? =
            parseNonNegativeFloat(rawMl)?.div(1000f)

        internal fun parseSpeedKmh(rawMetersPerSec: Float?): Float? =
            parseNonNegativeFloat(rawMetersPerSec)?.times(3.6f)

        internal fun parseNonNegativeFloat(raw: Float?): Float? {
            if (raw == null || raw.isNaN() || raw.isInfinite() || raw == Float.MIN_VALUE || raw < 0f) {
                return null
            }
            return raw
        }

        internal fun decodeGear(raw: Int?): VehicleGear? = when (raw) {
            4 -> VehicleGear.PARK
            2 -> VehicleGear.REVERSE
            1 -> VehicleGear.NEUTRAL
            8 -> VehicleGear.DRIVE
            else -> null
        }

        internal fun formatTile(
            settings: SettingsRepository,
            context: Context,
            metric: HomeVehicleMetric,
            snapshot: Snapshot,
            nightNow: Boolean,
        ): TileDisplay = when (metric) {
            HomeVehicleMetric.FUEL_LEVEL -> {
                val liters = snapshot.fuelLiters
                val detail = when {
                    snapshot.lowFuelWarning -> context.getString(R.string.home_vehicle_fuel_low)
                    liters == null -> context.getString(R.string.home_vehicle_signal_unavailable)
                    else -> ""
                }
                TileDisplay(metric, liters?.let { String.format(Locale.getDefault(), "%.1f L", it) } ?: "-- L", detail,
                    tone = when {
                        snapshot.lowFuelWarning -> Tone.WARNING
                        liters != null -> Tone.ACCENT
                        else -> Tone.NEUTRAL
                    })
            }

            HomeVehicleMetric.RANGE -> {
                val km = snapshot.rangeKm
                if (km == null) TileDisplay(metric, "-- km", context.getString(R.string.home_vehicle_signal_unavailable))
                else TileDisplay(metric, context.getString(R.string.home_vehicle_km_value, km.roundToInt()), "")
            }

            HomeVehicleMetric.SPEED_GEAR -> {
                val speed = snapshot.speedKmh
                val gear = snapshot.gear
                val speedText = if (speed == null) "-- km/h"
                else context.getString(R.string.home_vehicle_kmh_value, speed.roundToInt())
                val value = if (gear != null) "$speedText · ${gear.letter}" else speedText
                val detail = when {
                    speed != null && gear != null -> ""
                    gear != null -> context.getString(R.string.home_vehicle_wait_speed)
                    speed != null -> context.getString(R.string.home_vehicle_wait_gear)
                    else -> context.getString(R.string.home_vehicle_signal_unavailable)
                }
                TileDisplay(
                    metric = metric,
                    value = value,
                    detail = detail,
                    tone = Tone.NEUTRAL,
                )
            }

            HomeVehicleMetric.DOORS -> {
                val doors = snapshot.doorsOpen
                val openDoors = doors.filterValues { it }.keys
                when {
                    openDoors.isNotEmpty() -> TileDisplay(
                        metric,
                        if (openDoors.size == 1) context.getString(R.string.home_vehicle_door_one_open, doorName(context, openDoors.first()))
                        else context.resources.getQuantityString(R.plurals.home_vehicle_door_many_open, openDoors.size, openDoors.size),
                        if (openDoors.size == 1) "" else openDoors.joinToString(" · ") { doorName(context, it) },
                        tone = Tone.WARNING,
                    )
                    doors.size == Door.entries.size -> TileDisplay(
                        metric, context.getString(R.string.home_vehicle_doors_all_closed), "", tone = Tone.SUCCESS,
                    )
                    else -> TileDisplay(
                        metric, "--", if (doors.isEmpty()) context.getString(R.string.home_vehicle_signal_unavailable)
                        else context.resources.getQuantityString(
                            R.plurals.home_vehicle_doors_reported,
                            Door.entries.size,
                            doors.size,
                            Door.entries.size,
                        ),
                    )
                }
            }

            HomeVehicleMetric.ODOMETER -> {
                val km = snapshot.odometerKm
                val numbers = NumberFormat.getIntegerInstance(Locale.getDefault())
                val service = snapshot.serviceDistanceKm
                val detail = when {
                    service != null -> context.getString(R.string.home_vehicle_service_distance, numbers.format(service.roundToInt()))
                    km == null -> context.getString(R.string.home_vehicle_signal_unavailable)
                    else -> ""
                }
                TileDisplay(metric, km?.let { numbers.format(it.roundToInt()) + " km" } ?: "-- km", detail)
            }

            HomeVehicleMetric.TIRE_PRESSURE -> formatTireTile(context, metric, snapshot.tires)

            HomeVehicleMetric.DAY_NIGHT -> {
                val mode = settings.loadCarPlayNightMode(context)
                val value = context.getString(
                    if (nightNow) R.string.home_vehicle_night_active else R.string.home_vehicle_day_active,
                )
                val detail = context.getString(
                    when (mode) {
                        CarPlayNightMode.SYSTEM -> R.string.home_vehicle_night_system
                        CarPlayNightMode.AMBIENT -> R.string.home_vehicle_night_ambient
                        CarPlayNightMode.VEHICLE -> R.string.home_vehicle_night_vehicle
                        CarPlayNightMode.DAY -> R.string.carplay_night_day
                        CarPlayNightMode.NIGHT -> R.string.carplay_night_night
                        CarPlayNightMode.SCHEDULE -> R.string.carplay_night_schedule
                    },
                )
                TileDisplay(metric, value, detail, tone = Tone.ACCENT)
            }

            HomeVehicleMetric.LOCATION_SOURCE -> {
                val enabled = settings.loadLocationReportingEnabled(context)
                val hasFine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
                val hasSpeed = EcarxVehicleSpeedSource.supported(context)
                when {
                    !enabled -> TileDisplay(
                        metric = metric,
                        value = context.getString(R.string.home_vehicle_location_off),
                        detail = context.getString(R.string.home_vehicle_location_off_desc),
                    )
                    !hasFine -> TileDisplay(
                        metric = metric,
                        value = context.getString(R.string.home_vehicle_location_permission),
                        detail = context.getString(R.string.home_vehicle_location_permission_desc),
                        tone = Tone.WARNING,
                    )
                    else -> TileDisplay(
                        metric = metric,
                        value = context.getString(R.string.home_vehicle_location_on),
                        detail = context.getString(
                            if (hasSpeed) R.string.home_vehicle_location_gps_speed
                            else R.string.home_vehicle_location_gps_only,
                        ),
                        tone = Tone.SUCCESS,
                    )
                }
            }
        }

        private fun formatTireTile(
            context: Context,
            metric: HomeVehicleMetric,
            tires: Map<Int, TireReading>,
        ): TileDisplay {
            val positions = TirePosition.entries
            val description = positions.joinToString(", ") { position ->
                val tire = tires[position.sensorId]
                val pressure = tire?.kpa?.let { "$it kPa" } ?: context.getString(R.string.home_vehicle_signal_unavailable)
                val alert = tire?.alert?.let { " " + context.getString(it.labelRes) }.orEmpty()
                "${context.getString(position.labelRes)} $pressure$alert"
            }
            val warnings = positions.mapNotNull { position ->
                tires[position.sensorId]?.alert?.let { position to it }
            }
            val warning = warnings.firstOrNull { it.second.tone == Tone.DANGER } ?: warnings.firstOrNull()
            if (warning != null) {
                val (wheel, alert) = warning
                val detail = context.getString(wheel.labelRes) + " · " + context.getString(alert.labelRes)
                return TileDisplay(metric, description, detail, alert.tone)
            }
            val reported = tires.values.count { it.kpa != null }
            val normal = reported == positions.size &&
                tires.values.all { it.warningLevel == TIRE_WARN_NONE && it.pressureWarning == false }
            val detail = when {
                normal -> context.getString(R.string.home_vehicle_tire_normal)
                reported == 0 -> context.getString(R.string.home_vehicle_tires_unavailable)
                else -> context.getString(R.string.home_vehicle_tires_reported, reported)
            }
            return TileDisplay(metric, description, detail, if (normal) Tone.SUCCESS else Tone.NEUTRAL)
        }

        internal fun usageModeLabel(context: Context, mode: Int?): String? = when (mode) {
            0 -> context.getString(R.string.home_vehicle_power_abandon)
            1 -> context.getString(R.string.home_vehicle_power_inactive)
            2 -> context.getString(R.string.home_vehicle_power_convenience)
            11 -> context.getString(R.string.home_vehicle_power_active)
            13 -> context.getString(R.string.home_vehicle_power_driving)
            else -> null
        }

        private fun doorName(context: Context, door: Door): String = when (door) {
            Door.DRIVER -> context.getString(R.string.home_vehicle_door_driver)
            Door.DRIVER_REAR -> context.getString(R.string.home_vehicle_door_rear_left)
            Door.PASSENGER -> context.getString(R.string.home_vehicle_door_passenger)
            Door.PASSENGER_REAR -> context.getString(R.string.home_vehicle_door_rear_right)
            Door.TAILGATE -> context.getString(R.string.home_vehicle_door_tailgate)
        }
    }
}
