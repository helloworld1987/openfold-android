package dev.openfold.app.sync

import dev.openfold.app.data.FolderPairEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IgnoreMatcherTest {

    @Test
    fun obsidianPresetIgnoresWorkspaceAndTrashButKeepsNotesAndConfig() {
        val matcher = IgnoreMatcher(FolderPairEntity.OBSIDIAN_IGNORE_PATTERNS)

        assertTrue(matcher.isIgnored(".obsidian/workspace.json", isDirectory = false))
        assertTrue(matcher.isIgnored(".obsidian/workspace-mobile.json", isDirectory = false))
        assertTrue(matcher.isIgnored(".trash", isDirectory = true))
        assertTrue(matcher.isIgnored(".trash/deleted-note.md", isDirectory = false))
        assertTrue(matcher.isIgnored("Notes/.openfold.tmp.1234", isDirectory = false))
        assertTrue(matcher.isIgnored("Notes/draft.tmp", isDirectory = false))
        assertTrue(matcher.isIgnored(".sync_journal.db-wal", isDirectory = false))

        assertFalse(matcher.isIgnored(".obsidian/app.json", isDirectory = false))
        assertFalse(matcher.isIgnored("Notes/Daily/2026-12-30.md", isDirectory = false))
        assertFalse(matcher.isIgnored("Attachments/photo.png", isDirectory = false))
    }
}
