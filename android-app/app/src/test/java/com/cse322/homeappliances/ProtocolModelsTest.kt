package com.cse322.homeappliances

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolModelsTest {

    @Test
    fun parsesAllBoardMessagesAccurately() {
        val temp = ProtocolCodec.parseBoardLine("TEMP:27.5\r\n")
        assertTrue(temp is BoardMessage.Temperature)
        assertEquals(27.5, (temp as BoardMessage.Temperature).celsius, 0.001)

        val doorOpen = ProtocolCodec.parseBoardLine("DOOR:OPEN")
        assertEquals(BoardMessage.Door(DoorState.OPEN), doorOpen)

        val doorClosed = ProtocolCodec.parseBoardLine("DOOR:CLOSED")
        assertEquals(BoardMessage.Door(DoorState.CLOSED), doorClosed)

        assertEquals(BoardMessage.Alarm(true), ProtocolCodec.parseBoardLine("ALARM:1"))
        assertEquals(BoardMessage.Alarm(false), ProtocolCodec.parseBoardLine("ALARM:0"))

        assertEquals(
            BoardMessage.LampState(on = true, isAck = true),
            ProtocolCodec.parseBoardLine("ACK:LAMP:1")
        )
        assertEquals(
            BoardMessage.PlugState(on = false, isAck = false),
            ProtocolCodec.parseBoardLine("PLUG:0")
        )
        assertEquals(
            BoardMessage.LimitAck(30),
            ProtocolCodec.parseBoardLine("ACK:LIMIT:30")
        )
    }

    @Test
    fun formatsOutgoingCommandsAccurately() {
        assertEquals("LAMP:1", ProtocolCodec.cmdLamp(true))
        assertEquals("LAMP:0", ProtocolCodec.cmdLamp(false))
        assertEquals("PLUG:1", ProtocolCodec.cmdPlug(true))
        assertEquals("PLUG:0", ProtocolCodec.cmdPlug(false))
        assertEquals("LIMIT:28", ProtocolCodec.cmdLimit(28))
        assertEquals("STATUS?", ProtocolCodec.cmdStatus())
    }

    @Test
    fun serializesAndDeserializesDoorLogEntry() {
        val entry = DoorLogEntry("2026-12-10 16:45:12", DoorState.OPEN)
        val restored = DoorLogEntry.deserialize(entry.serialize())
        assertEquals(entry, restored)
    }
}
