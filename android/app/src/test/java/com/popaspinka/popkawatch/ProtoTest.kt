package com.popaspinka.popkawatch

import com.popaspinka.popkawatch.model.Adpcm
import com.popaspinka.popkawatch.model.Answer
import com.popaspinka.popkawatch.model.Assembler
import com.popaspinka.popkawatch.model.CityWeather
import com.popaspinka.popkawatch.model.DevSettings
import com.popaspinka.popkawatch.model.Link
import com.popaspinka.popkawatch.model.LowBattery
import com.popaspinka.popkawatch.model.Pieces
import com.popaspinka.popkawatch.model.Sky
import com.popaspinka.popkawatch.model.WatchCity
import com.popaspinka.popkawatch.model.WatchReport
import com.popaspinka.popkawatch.model.ByteWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class ProtoTest {
    @Test
    fun piecesSplitAndAssemblerRebuild() {
        val data = ByteArray(517) { ((it * 37 + 11) and 0xFF).toByte() }
        for (size in listOf(20, 23, 66, 244)) {
            val pieces = Pieces.split(data, size)
            val asm = Assembler()
            var out: ByteArray? = null
            for (p in pieces) {
                assertTrue(p.size <= size)
                out = asm.add(p)
            }
            assertNotNull(out)
            assertArrayEquals(data, out)
        }
        // empty data is still one piece
        val one = Pieces.split(ByteArray(0), 20)
        assertEquals(1, one.size)
        assertEquals(2, one[0].size)
        assertArrayEquals(ByteArray(0), Assembler().add(one[0]))
    }

    @Test
    fun skyMapping() {
        assertEquals(Sky.sun, Sky.kind(0))
        assertEquals(Sky.sun, Sky.kind(1))
        assertEquals(Sky.partly, Sky.kind(2))
        assertEquals(Sky.cloud, Sky.kind(3))
        assertEquals(Sky.cloud, Sky.kind(45))
        assertEquals(Sky.cloud, Sky.kind(71))
        assertEquals(Sky.rain, Sky.kind(61))
        assertEquals(Sky.rain, Sky.kind(95))
        assertTrue(Sky.snow(86))
        assertFalse(Sky.snow(61))
    }

    @Test
    fun lowBatteryCrossings() {
        assertEquals(20 to listOf(20), LowBattery.check(20, before = 21, charging = false, told = emptyList()))
        assertEquals(10 to listOf(20, 10), LowBattery.check(9, before = 25, charging = false, told = emptyList()))
        assertEquals(null to emptyList<Int>(), LowBattery.check(20, before = null, charging = true, told = emptyList()))
        // told once; a wobble 20/21 does not tell again, back above by margin it may
        assertEquals(null to listOf(20), LowBattery.check(19, before = 20, charging = false, told = listOf(20)))
        assertEquals(listOf<Int>(), LowBattery.check(20, before = 21, charging = true, told = listOf(20)).second)
        assertEquals(20 to listOf(20), LowBattery.check(20, before = 24, charging = false, told = emptyList()))
    }

    private fun cityBytes(name: String, lat: Float, lon: Float): ByteArray {
        val b = ByteWriter()
        b.f32(lat); b.f32(lon)
        val n = name.toByteArray(StandardCharsets.UTF_8)
        b.bytes(n + ByteArray(24 - n.size))
        return b.toByteArray()
    }

    @Test
    fun parsesWatchReport() {
        val w = ByteWriter()
        w.u8('P'.code); w.u8('W'.code); w.u8(Link.VERSION)
        w.u8(78); w.u16(3980); w.u8(0b010) // onUSB
        w.u8(1)
        w.bytes(cityBytes("Moscow", 55.7522f, 37.6156f))
        // U: unplugged at 1000 s, unpluggedPercent 100
        w.u8('U'.code); w.u32(1000); w.u32(0); w.u8(100)
        // S: steps
        w.u8('S'.code); w.u8(8 + 24 * 2 + 7 * 4)
        w.u32(6233); w.u32(10000)
        for (i in 0 until 24) w.u16(i * 10)
        for (i in 0 until 7) w.u32(1000 + i)
        // V, B, L, M, X
        val ver = "2.10".toByteArray()
        w.u8('V'.code); w.u8(ver.size); w.bytes(ver)
        val board = "amoled175".toByteArray()
        w.u8('B'.code); w.u8(1 + board.size); w.u8(1); w.bytes(board)
        w.u8('L'.code); w.u8(5); w.u8(1); w.u32(0x12345678L)
        w.u8('M'.code); w.u8(1); w.u8(2)
        w.u8('X'.code); w.u8(9)
        w.u8(1); w.u8(2); w.u16(7); w.u8(84); w.u8(12); w.u8(30); w.u16(120)
        // D split in two blocks
        val d1 = "hello ".toByteArray()
        val d2 = "world".toByteArray()
        w.u8('D'.code); w.u8(d1.size); w.bytes(d1)
        w.u8('D'.code); w.u8(d2.size); w.bytes(d2)

        val r = WatchReport.parse(w.toByteArray())
        assertEquals(78, r.percent)
        assertEquals(3980, r.millivolts)
        assertFalse(r.charging)
        assertTrue(r.onUSB)
        assertEquals(1, r.cities.size)
        assertEquals("Moscow", r.cities[0].name)
        assertEquals(55.7522, r.cities[0].lat, 0.0001)
        assertEquals(1000_000L, r.unplugged)
        assertNull(r.plugged)
        assertEquals(100, r.unpluggedPercent)
        assertEquals(6233, r.steps!!.today)
        assertEquals(10000, r.steps!!.goal)
        assertEquals(230, r.steps!!.hours[23])
        assertEquals(1006, r.steps!!.days[6])
        assertEquals("2.10", r.firmware)
        assertEquals(true, r.round)
        assertEquals("amoled175", r.board)
        assertEquals(1, r.linkState)
        assertEquals(0x12345678L, r.linkPhone)
        assertEquals(true, r.lying)
        assertEquals(1, r.vacuum!!.state)
        assertEquals(2, r.vacuum!!.mode)
        assertEquals(7, r.vacuum!!.seq)
        assertEquals("hello world", r.dev)
    }

    @Test
    fun answerHasPlatformAndBlocks() {
        val city = WatchCity("Moscow", 55.7522, 37.6156)
        val wx = CityWeather(
            fetched = 1_800_000_000_000,
            now = 4.6, feels = 2.0, code = 2, pressure = 1012.0, t0 = 1_800_000_000,
            hourCodes = listOf(2), hourTemps = listOf(4.0), hourPressure = listOf(1012.0),
            dayCodes = listOf(0), dayMax = listOf(7.0), dayMin = listOf(-1.0),
        )
        val dev = DevSettings(reports = true, every = 15, whileDark = true)
        val a = Answer.make(Link.Status.OK, now = 1_800_000_123, weatherAt = 1_800_000_000,
            cities = listOf(city to wx), fahrenheit = true, dev = dev)

        assertEquals('P'.code, a[0].toInt())
        assertEquals('S'.code, a[1].toInt())
        assertEquals(Link.VERSION, a[2].toInt())
        assertEquals(0, a[3].toInt()) // status ok
        assertEquals(1, a[12].toInt()) // one city
        assertEquals(24, a[13].toInt())
        assertEquals(7, a[14].toInt())
        assertEquals(0b11, a[15].toInt()) // °F and developer reports
        // 16 + 152 city + 34 N + 7 P + 6 C
        assertEquals(215, a.size)
        assertEquals('N'.code, a[168].toInt())
        assertEquals('P'.code, a[202].toInt())
        assertEquals(5, a[203].toInt())
        // phoneID (Long, LE) — default is 1 in unit tests
        assertEquals(Link.phoneID.toInt().toByte(), a[204])
        assertEquals(1, a[208].toInt()) // Android platform byte
        assertEquals('C'.code, a[209].toInt())
        assertEquals(4, a[210].toInt())
        assertEquals(15, a[211].toInt())
        assertEquals(0, a[212].toInt())
        assertEquals(1, a[213].toInt()) // while dark
        assertEquals(0, a[214].toInt())

        // no weather: still P and C blocks, no N
        val b = Answer.make(Link.Status.NO_WEATHER, now = null, weatherAt = null, cities = emptyList(),
            fahrenheit = false, dev = DevSettings())
        assertEquals(29, b.size)
        assertEquals('P'.code, b[16].toInt())
        assertEquals(1, b[22].toInt()) // Android platform byte
    }

    @Test
    fun adpcmDecodesNibbles() {
        // pred 0, index 0, byte 0x07: nibble 7 → diff = 0 + 7 + 3 + 1 = 11 (PCM 11), index → 8; nibble 0 → +2 (13)
        val p = byteArrayOf(0, 0, 0, 0x07)
        assertArrayEquals(byteArrayOf(11, 0, 13, 0), Adpcm.decode(p, 0))
    }
}
