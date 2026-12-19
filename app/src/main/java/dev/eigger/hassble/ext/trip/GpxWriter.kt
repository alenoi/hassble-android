package dev.eigger.hassble.ext.trip

import java.time.Instant

/** Builds a GPX 1.1 track from the CSV lines of one trip. */
object GpxWriter {
    /**
     * [lines] is the whole CSV with its header line. Columns are found by name.
     * A row without a valid time or position is skipped.
     */
    fun fromCsv(lines: Sequence<String>, name: String): String {
        val it = lines.iterator()
        val header = if (it.hasNext()) it.next().split(',') else emptyList()
        val iT = header.indexOf("t_ms")
        val iLat = header.indexOf("lat")
        val iLon = header.indexOf("lon")
        val iAlt = header.indexOf("alt")
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"HA Rapid BLE\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("<trk><name>").append(escape(name)).append("</name><trkseg>\n")
        if (iT >= 0 && iLat >= 0 && iLon >= 0) {
            while (it.hasNext()) {
                val c = it.next().split(',')
                val t = c.getOrNull(iT)?.toLongOrNull() ?: continue
                val lat = c.getOrNull(iLat)?.toDoubleOrNull() ?: continue
                val lon = c.getOrNull(iLon)?.toDoubleOrNull() ?: continue
                sb.append("<trkpt lat=\"").append(TripCsv.num(lat, 7))
                    .append("\" lon=\"").append(TripCsv.num(lon, 7)).append("\">")
                val alt = if (iAlt >= 0) c.getOrNull(iAlt)?.toDoubleOrNull() else null
                if (alt != null) sb.append("<ele>").append(TripCsv.num(alt, 1)).append("</ele>")
                sb.append("<time>").append(Instant.ofEpochMilli(t)).append("</time></trkpt>\n")
            }
        }
        sb.append("</trkseg></trk>\n</gpx>\n")
        return sb.toString()
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
