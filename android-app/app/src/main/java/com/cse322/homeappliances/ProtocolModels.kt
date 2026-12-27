package com.cse322.homeappliances

/**
 * Represents the Door state reported by the TM4C123GH6PM board.
 */
enum class DoorState {
    UNKNOWN,
    OPEN,
    CLOSED
}

/**
 * Timestamped door event stored by the mobile app using the phone's clock (Requirement R6).
 */
data class DoorLogEntry(
    val timestamp: String,
    val state: DoorState
) {
    fun serialize(): String = "$timestamp|${state.name}"

    companion object {
        fun deserialize(raw: String): DoorLogEntry? {
            val parts = raw.split("|")
            if (parts.size != 2) return null
            val st = runCatching { DoorState.valueOf(parts[1]) }.getOrNull() ?: return null
            if (st == DoorState.UNKNOWN) return null
            return DoorLogEntry(parts[0], st)
        }
    }
}

/**
 * Structured representation of every ASCII message received from the TM4C123GH6PM board.
 */
sealed class BoardMessage {
    data class Temperature(val celsius: Double, val rawText: String) : BoardMessage()
    data class Door(val state: DoorState) : BoardMessage()
    data class Alarm(val active: Boolean) : BoardMessage()
    data class LampState(val on: Boolean, val isAck: Boolean) : BoardMessage()
    data class PlugState(val on: Boolean, val isAck: Boolean) : BoardMessage()
    data class LimitAck(val limitC: Int) : BoardMessage()
    data class ErrorReply(val rejectedLine: String) : BoardMessage()
    data class Unknown(val rawLine: String) : BoardMessage()
}

/**
 * Pure Kotlin parser and formatter for the CSE322 Home Appliances Bluetooth ASCII protocol.
 */
object ProtocolCodec {

    private val TEMP_REGEX = Regex("""^TEMP:(-?\d+(?:\.\d+)?)$""")
    private val DOOR_REGEX = Regex("""^DOOR:(OPEN|CLOSED)$""")
    private val ALARM_REGEX = Regex("""^ALARM:([01])$""")
    private val ACK_LAMP_REGEX = Regex("""^ACK:LAMP:([01])$""")
    private val ACK_PLUG_REGEX = Regex("""^ACK:PLUG:([01])$""")
    private val LAMP_REGEX = Regex("""^LAMP:([01])$""")
    private val PLUG_REGEX = Regex("""^PLUG:([01])$""")
    private val ACK_LIMIT_REGEX = Regex("""^ACK:LIMIT:(-?\d+)$""")

    fun parseBoardLine(rawLine: String): BoardMessage {
        val line = rawLine.trimEnd('\r', '\n')

        TEMP_REGEX.matchEntire(line)?.let { m ->
            val tempStr = m.groupValues[1]
            val value = tempStr.toDoubleOrNull()
            if (value != null) return BoardMessage.Temperature(value, tempStr)
        }

        DOOR_REGEX.matchEntire(line)?.let { m ->
            val st = if (m.groupValues[1] == "OPEN") DoorState.OPEN else DoorState.CLOSED
            return BoardMessage.Door(st)
        }

        ALARM_REGEX.matchEntire(line)?.let { m ->
            return BoardMessage.Alarm(m.groupValues[1] == "1")
        }

        ACK_LAMP_REGEX.matchEntire(line)?.let { m ->
            return BoardMessage.LampState(on = m.groupValues[1] == "1", isAck = true)
        }

        ACK_PLUG_REGEX.matchEntire(line)?.let { m ->
            return BoardMessage.PlugState(on = m.groupValues[1] == "1", isAck = true)
        }

        LAMP_REGEX.matchEntire(line)?.let { m ->
            return BoardMessage.LampState(on = m.groupValues[1] == "1", isAck = false)
        }

        PLUG_REGEX.matchEntire(line)?.let { m ->
            return BoardMessage.PlugState(on = m.groupValues[1] == "1", isAck = false)
        }

        ACK_LIMIT_REGEX.matchEntire(line)?.let { m ->
            val lim = m.groupValues[1].toIntOrNull()
            if (lim != null) return BoardMessage.LimitAck(lim)
        }

        if (line.startsWith("ERR:")) {
            return BoardMessage.ErrorReply(line.removePrefix("ERR:"))
        }

        return BoardMessage.Unknown(line)
    }

    fun cmdLamp(on: Boolean): String = if (on) "LAMP:1" else "LAMP:0"
    fun cmdPlug(on: Boolean): String = if (on) "PLUG:1" else "PLUG:0"
    fun cmdLimit(limitCelsius: Int): String = "LIMIT:$limitCelsius"
    fun cmdStatus(): String = "STATUS?"
}
