package com.example.ktsadvancedmediaplayer;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ZipMediaManagerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testNaturalOrderSorting() {
        List<String> tracks = Arrays.asList(
                "Track 10.mp3",
                "Track 1.mp3",
                "Track 20.mp3",
                "Track 2.mp3",
                "Track 3.mp3",
                "Track 11.mp3"
        );

        List<String> sorted = new ArrayList<>(tracks);
        sorted.sort(ZipMediaManager.NATURAL_ORDER_COMPARATOR);

        List<String> expected = Arrays.asList(
                "Track 1.mp3",
                "Track 2.mp3",
                "Track 3.mp3",
                "Track 10.mp3",
                "Track 11.mp3",
                "Track 20.mp3"
        );

        assertEquals(expected, sorted);
    }

    @Test
    public void testMultiDiscOrdering() {
        List<String> tracks = Arrays.asList(
                "Disc 2/01 - Song.mp3",
                "Disc 1/10 - Song.mp3",
                "Disc 1/02 - Song.mp3",
                "Disc 1/01 - Song.mp3",
                "Disc 2/02 - Song.mp3"
        );

        List<String> sorted = new ArrayList<>(tracks);
        sorted.sort(ZipMediaManager.NATURAL_ORDER_COMPARATOR);

        List<String> expected = Arrays.asList(
                "Disc 1/01 - Song.mp3",
                "Disc 1/02 - Song.mp3",
                "Disc 1/10 - Song.mp3",
                "Disc 2/01 - Song.mp3",
                "Disc 2/02 - Song.mp3"
        );

        assertEquals(expected, sorted);
    }

    @Test
    public void testAudioAndZipDetection() {
        assertTrue(ZipMediaManager.isZipFile("album.zip"));
        assertTrue(ZipMediaManager.isZipFile("ALBUM.ZIP"));
        assertFalse(ZipMediaManager.isZipFile("album.mp3"));

        assertTrue(ZipMediaManager.isAudioFile("song.mp3"));
        assertTrue(ZipMediaManager.isAudioFile("recording.m4a"));
        assertTrue(ZipMediaManager.isAudioFile("speech.wav"));
        assertTrue(ZipMediaManager.isAudioFile("audiobook.m4b"));
        assertTrue(ZipMediaManager.isAudioFile("track.opus"));
        assertTrue(ZipMediaManager.isAudioFile("track.flac"));
        assertFalse(ZipMediaManager.isAudioFile("cover.jpg"));
        assertFalse(ZipMediaManager.isAudioFile("info.txt"));
    }

    @Test
    public void testFolderZipOrderingAndSequentialNextZip() throws IOException {
        File dir = tempFolder.newFolder("audiobook_zips");
        File z10 = new File(dir, "Part 10.zip");
        File z2 = new File(dir, "Part 2.zip");
        File z1 = new File(dir, "Part 1.zip");
        File txt = new File(dir, "notes.txt");
        File hidden = new File(dir, ".hidden.zip");
        assertTrue(z10.createNewFile());
        assertTrue(z2.createNewFile());
        assertTrue(z1.createNewFile());
        assertTrue(txt.createNewFile());
        assertTrue(hidden.createNewFile());

        List<File> zips = ZipMediaManager.getZipFilesInFolder(dir);
        assertEquals(3, zips.size());
        assertEquals("Part 1.zip", zips.get(0).getName());
        assertEquals("Part 2.zip", zips.get(1).getName());
        assertEquals("Part 10.zip", zips.get(2).getName());

        File after1 = ZipMediaManager.findNextZipInFolder(z1);
        assertNotNull(after1);
        assertEquals("Part 2.zip", after1.getName());

        File after2 = ZipMediaManager.findNextZipInFolder(z2);
        assertNotNull(after2);
        assertEquals("Part 10.zip", after2.getName());

        assertNull(ZipMediaManager.findNextZipInFolder(z10));
    }

    @Test
    public void testCollectZipFilesRecursive() throws IOException {
        File root = tempFolder.newFolder("series");
        File disc1 = new File(root, "Disc 1");
        File disc2 = new File(root, "Disc 2");
        assertTrue(disc1.mkdirs());
        assertTrue(disc2.mkdirs());
        File d2z = new File(disc2, "Chapter 1.zip");
        File d1z2 = new File(disc1, "Chapter 2.zip");
        File d1z1 = new File(disc1, "Chapter 1.zip");
        assertTrue(d2z.createNewFile());
        assertTrue(d1z2.createNewFile());
        assertTrue(d1z1.createNewFile());

        List<File> collected = new ArrayList<>();
        ZipMediaManager.collectZipFilesRecursive(root, collected);
        assertEquals(3, collected.size());
        assertEquals(d1z1.getAbsolutePath(), collected.get(0).getAbsolutePath());
        assertEquals(d1z2.getAbsolutePath(), collected.get(1).getAbsolutePath());
        assertEquals(d2z.getAbsolutePath(), collected.get(2).getAbsolutePath());
    }
}
