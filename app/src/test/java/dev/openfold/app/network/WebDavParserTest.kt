package dev.openfold.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

class WebDavParserTest {

    @Test
    fun parsesOpenCloudSpacePropfindWithEncodedNamesAndChecksums() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
              <d:response>
                <d:href>/dav/spaces/11111111-2222-3333-4444-555555555555%24aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee/Obsidian/</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype><d:collection/></d:resourcetype>
                    <d:getetag>"root-etag-123"</d:getetag>
                    <oc:id>space-root-id</oc:id>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/spaces/11111111-2222-3333-4444-555555555555%24aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee/Obsidian/Daily/</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype><d:collection/></d:resourcetype>
                    <d:getetag>"dir-etag-456"</d:getetag>
                    <oc:id>dir-id-1</oc:id>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/spaces/11111111-2222-3333-4444-555555555555%24aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee/Obsidian/Notizen%20%C3%9Cbersicht+2026.md</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype/>
                    <d:getetag>"file-etag-789"</d:getetag>
                    <d:getcontentlength>4096</d:getcontentlength>
                    <d:getlastmodified>Wed, 30 Dec 2026 10:15:00 GMT</d:getlastmodified>
                    <oc:id>file-id-2</oc:id>
                    <oc:checksums><oc:checksum>SHA1:a94a8fe5ccb19ba61c4c0873d391e987982fbbd3 MD5:098f6bcd4621d373cade4e832627b4f6</oc:checksum></oc:checksums>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()

        val queriedUrl = "https://cloud.example.com/dav/spaces/11111111-2222-3333-4444-555555555555\$aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee/Obsidian"
        val result = WebDavParser.parsePropfind(StringReader(xml), queriedUrl)

        assertEquals("root-etag-123", result.root.etag)
        assertTrue(result.root.isDirectory)
        assertEquals(2, result.children.size)

        val dir = result.children[0]
        assertTrue(dir.isDirectory)
        assertEquals("Daily", dir.relativePath)
        assertEquals("dir-etag-456", dir.etag)

        val file = result.children[1]
        assertFalse(file.isDirectory)
        assertEquals("Notizen Übersicht+2026.md", file.relativePath)
        assertEquals("file-etag-789", file.etag)
        assertEquals(4096L, file.contentLength)
        assertEquals("a94a8fe5ccb19ba61c4c0873d391e987982fbbd3", file.sha1Checksum)
        assertTrue(file.lastModifiedEpochMs > 0L)
    }
}
