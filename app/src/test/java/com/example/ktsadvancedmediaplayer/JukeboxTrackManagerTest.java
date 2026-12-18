package com.example.ktsadvancedmediaplayer;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class JukeboxTrackManagerTest {

    @Test
    public void testDetectsTwelveTracksFromJukeboxSilenceGaps() {
        // Simulate a 24-minute (1440s = 14,400 buckets of 100ms) jukebox with 12 songs (2 min each)
        // separated by 1.5-second silence gaps
        int totalBuckets = 14400;
        long totalDurationMs = totalBuckets * 100L;
        double[] sumSq = new double[totalBuckets];
        int[] samples = new int[totalBuckets];

        int songCount = 12;
        int bucketsPerSong = totalBuckets / songCount; // 1200 buckets (120s per song)

        for (int s = 0; s < songCount; s++) {
            int start = s * bucketsPerSong;
            int end = start + bucketsPerSong;
            for (int b = start; b < end; b++) {
                samples[b] = 1000;
                // Place 1.5s silence (15 buckets) at the end of tracks 0..10
                if (s < songCount - 1 && b >= end - 15) {
                    sumSq[b] = 1000 * (0.004 * 0.004);
                } else {
                    sumSq[b] = 1000 * (0.20 * 0.20);
                }
            }
        }

        List<JukeboxTrackManager.JukeboxTrack> tracks =
                JukeboxTrackManager.detectTracksFromEnergy(sumSq, samples, totalBuckets, totalDurationMs, JukeboxTrackManager.SENSITIVITY_NORMAL);

        assertEquals(12, tracks.size());
        assertEquals(0L, tracks.get(0).startMs);
        assertEquals(totalDurationMs, tracks.get(11).endMs);
        for (int i = 1; i < tracks.size(); i++) {
            assertTrue("Track " + (i + 1) + " should start near expected boundary",
                    Math.abs(tracks.get(i).startMs - (i * 120_000L)) <= 300L);
        }
    }

    @Test
    public void testDoesNotSplitWhenSilenceIsUnderOneSecond() {
        // 4-minute audio with a 0.9-second (9 buckets) silence gap at 2:00 -> MUST stay 1 track
        int totalBuckets = 2400;
        long totalDurationMs = 240_000L;
        double[] sumSq = new double[totalBuckets];
        int[] samples = new int[totalBuckets];

        for (int b = 0; b < totalBuckets; b++) {
            samples[b] = 1000;
            if (b >= 1200 && b < 1209) {
                sumSq[b] = 1000 * (0.001 * 0.001);
            } else {
                sumSq[b] = 1000 * (0.25 * 0.25);
            }
        }

        List<JukeboxTrackManager.JukeboxTrack> tracksNormal =
                JukeboxTrackManager.detectTracksFromEnergy(sumSq, samples, totalBuckets, totalDurationMs, JukeboxTrackManager.SENSITIVITY_NORMAL);
        List<JukeboxTrackManager.JukeboxTrack> tracksHigh =
                JukeboxTrackManager.detectTracksFromEnergy(sumSq, samples, totalBuckets, totalDurationMs, JukeboxTrackManager.SENSITIVITY_HIGH);

        assertEquals("0.9s silence must not split in Normal mode", 1, tracksNormal.size());
        assertEquals("0.9s silence must not split in High mode", 1, tracksHigh.size());
    }

    @Test
    public void testSplitsExactlyAtOneSecondSilence() {
        // 4-minute audio with exact 1.0s (10 buckets) silence gap at 2:00 -> MUST split into 2 tracks
        int totalBuckets = 2400;
        long totalDurationMs = 240_000L;
        double[] sumSq = new double[totalBuckets];
        int[] samples = new int[totalBuckets];

        for (int b = 0; b < totalBuckets; b++) {
            samples[b] = 1000;
            if (b >= 1200 && b < 1210) {
                sumSq[b] = 1000 * (0.001 * 0.001);
            } else {
                sumSq[b] = 1000 * (0.25 * 0.25);
            }
        }

        List<JukeboxTrackManager.JukeboxTrack> tracks =
                JukeboxTrackManager.detectTracksFromEnergy(sumSq, samples, totalBuckets, totalDurationMs, JukeboxTrackManager.SENSITIVITY_NORMAL);

        assertEquals(2, tracks.size());
        assertTrue(tracks.get(1).startMs >= 120_500L && tracks.get(1).startMs <= 121_000L);
    }

    @Test
    public void testBridgesSingleMicroClickInSilenceGap() {
        // 2 songs of 90s each, separated by 1.2s silence (12 buckets) with 11 quiet + 1 slight click
        int totalBuckets = 1800;
        long totalDurationMs = 180_000L;
        double[] sumSq = new double[totalBuckets];
        int[] samples = new int[totalBuckets];

        for (int b = 0; b < totalBuckets; b++) {
            samples[b] = 1000;
            if (b >= 890 && b < 902) {
                if (b == 895) {
                    sumSq[b] = 1000 * (0.015 * 0.015);
                } else {
                    sumSq[b] = 1000 * (0.002 * 0.002);
                }
            } else {
                sumSq[b] = 1000 * (0.25 * 0.25);
            }
        }

        List<JukeboxTrackManager.JukeboxTrack> tracks =
                JukeboxTrackManager.detectTracksFromEnergy(sumSq, samples, totalBuckets, totalDurationMs, JukeboxTrackManager.SENSITIVITY_NORMAL);

        assertEquals(2, tracks.size());
    }
}
