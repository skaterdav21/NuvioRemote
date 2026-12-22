package dev.nuvioremote.sync

import dev.nuvioremote.party.Dlna
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaTest {
    private val description = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
 <device>
  <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
  <friendlyName>[LG] webOS TV OLED55C1</friendlyName>
  <manufacturer>LG Electronics</manufacturer>
  <modelName>OLED55C1PUB</modelName>
  <UDN>uuid:abc-123</UDN>
  <serviceList>
   <service>
    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
    <controlURL>/RenderingControl/control</controlURL>
   </service>
   <service>
    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
    <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
    <controlURL>/AVTransport/d1e4/control.xml</controlURL>
   </service>
  </serviceList>
 </device>
</root>"""

    @Test
    fun readsTheTvsDescription() {
        val r = Dlna.parseDescription(description, "http://192.168.86.40:1754/desc.xml")!!
        assertEquals("192.168.86.40", r.host)
        assertEquals("[LG] webOS TV OLED55C1", r.name)
        assertEquals("http://192.168.86.40:1754/AVTransport/d1e4/control.xml", r.avTransport)
        assertTrue(r.isLg)
        assertNull(Dlna.parseDescription(description.replace("AVTransport:1", "Other:1"), "http://x/y"))
    }

    @Test
    fun knowsAnIpadAndItsId() {
        val id = "0f8fad5b-d9cb-469f-a165-70867728950e"
        val xml = description.replace("LG Electronics", Dlna.OWN_MAKER).replace("uuid:abc-123", "uuid:$id")
            .replace("/AVTransport/d1e4/control.xml", "/nuvio/$id/av/control")
        val r = Dlna.parseDescription(xml, "http://192.168.86.51:7272/nuvio/description.xml")!!
        assertTrue(r.isOwn)
        assertEquals("http://192.168.86.51:7272/nuvio/$id/av/control", r.avTransport)
        assertEquals("http://192.168.86.51:7272/nuvio/$id/description.xml", Dlna.ownLocation(r))
        assertEquals(id, Dlna.ownId(Dlna.ownLocation(r)))
        assertNull(Dlna.ownId("http://192.168.86.40:1754/desc.xml"))
        assertNull(Dlna.ownId(null))
    }

    @Test
    fun headersGoOnlyWhereAskedFor() {
        assertTrue(Dlna.metadata("http://x/a.mkv", "A", "video/x-matroska", "{}").contains(">e30=</desc>"))
        assertTrue(!Dlna.metadata("http://x/a.mkv", "A", "video/x-matroska").contains("<desc"))
    }

    @Test
    fun discoveryAnswer() {
        val a = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLocation: http://192.168.86.40:1754/\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
        assertEquals("http://192.168.86.40:1754/", Dlna.location(a))
        assertNull(Dlna.location("M-SEARCH * HTTP/1.1\r\n"))
        assertEquals("http://10.0.0.5:49152/d.xml", Dlna.location("HTTP/1.0 200 OK\r\nLOCATION: http://10.0.0.5:49152/d.xml\r\n\r\n"))
        assertEquals("WebOS/4.1.0 UPnP/1.0", Dlna.header("HTTP/1.1 200 OK\r\nServer: WebOS/4.1.0 UPnP/1.0\r\n", "SERVER"))
    }

    @Test
    fun times() {
        assertEquals(3_723_000L, Dlna.parseTime("1:02:03"))
        assertEquals(3_723_500L, Dlna.parseTime("01:02:03.5"))
        assertEquals(5_250L, Dlna.parseTime("0:00:05.250"))
        assertNull(Dlna.parseTime("NOT_IMPLEMENTED"))
        assertEquals("1:02:03", Dlna.formatTime(3_723_400))
        assertEquals("0:01:00.250", Dlna.formatTime(60_250, withMs = true))
    }

    @Test
    fun envelopeEscapesTheMetadata() {
        val meta = Dlna.metadata("https://x/a&b.mkv", "Tom & Jerry", Dlna.mime("a.mkv"))
        val e = Dlna.envelope("SetAVTransportURI", listOf("InstanceID" to "0", "CurrentURIMetaData" to meta))
        assertTrue(e.contains("&lt;dc:title&gt;Tom &amp;amp; Jerry&lt;/dc:title&gt;"))
        assertTrue(e.contains("u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\""))
        assertEquals("video/mp4", Dlna.mime("https://h/v/file.MP4?token=1"))
        assertEquals("video/x-matroska", Dlna.mime("https://h/v/abc"))
    }

    @Test
    fun answerValuesAndFaults() {
        val ok = "<s:Envelope><s:Body><u:GetPositionInfoResponse><Track>1</Track><RelTime>0:10:05</RelTime>" +
            "<TrackDuration>1:30:00</TrackDuration></u:GetPositionInfoResponse></s:Body></s:Envelope>"
        assertEquals("0:10:05", Dlna.value(ok, "RelTime"))
        val fault = "<s:Fault><detail><UPnPError><errorCode>710</errorCode><errorDescription>Seek mode not supported</errorDescription></UPnPError></detail></s:Fault>"
        assertEquals("710 Seek mode not supported", Dlna.fault(fault))
    }

    @Test
    fun phaseFindsTheSecondTick() {
        val p = Dlna.Phase()
        // Playing from 10 s exactly at t = 0; readings every 1000 ms at t = 300, 1300, 2300...
        assertEquals(10_500L, p.estimate(10_000, 300, true))       // unknown phase: mid-second
        // Between 300 and 1300 the second ticked (at 1000): estimate the boundary at 800.
        val a = p.estimate(11_000, 1_300, true)
        assertTrue("got $a", a in 11_400..11_600)
        val b = p.estimate(12_000, 2_300, true)                  // extrapolated from the anchor
        assertTrue("got $b", b in 12_400..12_600)
        // A jump (seek): starts over.
        assertEquals(40_500L, p.estimate(40_000, 3_300, true))
        // Paused: as reported.
        assertEquals(40_000L, p.estimate(40_000, 4_300, false))
        // Milliseconds from the TV: used as they are.
        assertEquals(40_250L, p.estimate(40_250, 5_300, true))
    }
}
