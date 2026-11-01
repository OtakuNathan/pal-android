package dev.pal.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PalPairingTest {
    @Test fun magicDnsHostKeepsStableNameAndRejectsForeignOrigins() {
        assertEquals("ws://pal.tail123.ts.net:8767",PalHost.parse("pal.tail123.ts.net").origin)
        assertEquals("ws://pal:9000",PalHost.parse("pal:9000").origin)
        for(value in listOf("100.1.2.3","example.com","pal/path","user@pal","pal?token=x","pal:0","pal#fragment")) {
            assertTrue(value,runCatching { PalHost.parse(value) }.isFailure)
        }
    }
    @Test fun receiptPinsPhoneAndPathWithoutAcceptingRedirects() {
        val device=UUID.randomUUID().toString()
        val response=JSONObject().put("v",1).put("type","paired").put("device_id",device).put("channel_path","/v1/channel/$device").put("channel_token","a".repeat(43)).put("phone_host","phone.tail123.ts.net")
        assertEquals("/v1/channel/$device",PalPairingWire.receipt(response.toString(),device).channelPath)
        assertTrue(runCatching { PalPairingWire.receipt(response.toString(),UUID.randomUUID().toString()) }.isFailure)
        response.put("channel_path","ws://foreign-host/v1/channel/$device")
        assertTrue(runCatching { PalPairingWire.receipt(response.toString(),device) }.isFailure)
        assertTrue(runCatching { PalPairingWire.request(device,"phone","12345678","b".repeat(64)) }.isSuccess)
        assertTrue(runCatching { PalPairingWire.request(device,"phone","1234","b".repeat(64)) }.isFailure)
    }
}
