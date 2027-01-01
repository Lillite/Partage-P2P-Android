package fr.lillite.partage.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** BU-78: any folder of a memory card or a USB key. */
class RemovableStorageTest {
    private val mounts = listOf(
        "/dev/block/dm-50 /data f2fs rw,lazytime,seclabel 0 0",
        "/dev/fuse /storage/emulated fuse rw,lazytime,nosuid 0 0",
        "/dev/block/vold/public:179,1 /mnt/media_rw/1A2B-3C4D vfat rw,dirsync,nosuid 0 0",
        "/dev/fuse /storage/1A2B-3C4D fuse rw,lazytime,nosuid 0 0",
        "/dev/block/vold/public:8,1 /mnt/media_rw/6B1C-88F0 exfat rw,dirsync,nosuid 0 0",
        "/dev/block/vold/public:8,17 /mnt/media_rw/77AA-0001 vfat rw,dirsync,nosuid 0 0",
        "coupée",
    )

    @Test fun aFolderOfACardIsToldFromOneOfThePhone() {
        assertEquals(RemovablePath("/storage/1A2B-3C4D", "1A2B-3C4D", "Films/Été"), RemovablePath.of("/storage/1A2B-3C4D/Films/Été"))
        assertEquals(RemovablePath("/mnt/media_rw/6B1C-88F0", "6B1C-88F0", ""), RemovablePath.of("/mnt/media_rw/6B1C-88F0"))
        listOf("/storage/emulated/0/Download", "/storage/self/primary", "/storage", "/data/user/0/app", "").forEach { assertNull(it, RemovablePath.of(it)) }
    }

    @Test fun theGroupThatReadsTheKeysIsSeen() {
        assertTrue(RemovablePath.readable(listOf("Name:\tpartage", "Groups:\t1077 3002 3003 9997 20123 ")))
        assertFalse(RemovablePath.readable(listOf("Groups:\t3002 10771 ")))
        assertFalse(RemovablePath.readable(emptyList()))
    }

    @Test fun onlyAFat32StorageStopsAtFourGigabytes() {
        assertEquals("card", FileLimit.FAT32, FileLimit.of("/storage/1A2B-3C4D/Films", mounts))
        assertEquals("key", FileLimit.FAT32, FileLimit.of("/mnt/media_rw/77AA-0001", mounts))
        assertNull("exFAT", FileLimit.of("/mnt/media_rw/6B1C-88F0/Films", mounts))
        assertNull("phone", FileLimit.of("/storage/emulated/0/Download", mounts))
        assertNull("not known", FileLimit.of("/storage/1A2B-3C4D", emptyList()))
    }
}
