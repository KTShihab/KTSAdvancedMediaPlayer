package com.example.ktsadvancedmediaplayer;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * High-speed parallel & progressive silence detector for splitting long single-file
 * audio (such as YouTube Jukeboxes) into individual tracks when silence >= 1.0s occurs.
 */
public class JukeboxTrackManager {
    private static final String TAG = "JukeboxTrackManager";
    private static final String PREFS_NAME = "KTS_Jukebox_Tracks";
    private static final String KEY_AUTO_DETECT = "auto_jukebox_split_enabled";
    private static final String KEY_SENSITIVITY = "jukebox_sensitivity";
    private static final int BUCKET_MS = 100;
    private static final int SCANNER_VERSION = 3;

    public static final int SENSITIVITY_LOW = 0;    // 1.5s+ deep silence
    public static final int SENSITIVITY_NORMAL = 1; // 1.0s+ silence (recommended default)
    public static final int SENSITIVITY_HIGH = 2;   // 1.0s+ softer silence threshold

    public static class JukeboxTrack {
        public int index;
        public String title;
        public long startMs;
        public long endMs;

        public JukeboxTrack(int index, String title, long startMs, long endMs) {
            this.index = index;
            this.title = title;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    public interface ScanCallback {
        void onProgress(int percent, long scannedMs, long totalMs);
        default void onPartialTracks(List<JukeboxTrack> tracks, long totalDurationMs) {}
        void onCompleted(List<JukeboxTrack> tracks, long totalDurationMs);
        void onError(String message);
    }

    public static boolean isAutoDetectEnabled(Context context) {
        if (context == null) return true;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.getBoolean(KEY_AUTO_DETECT, true);
    }

    public static void setAutoDetectEnabled(Context context, boolean enabled) {
        if (context == null) return;
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_DETECT, enabled)
                .apply();
    }

    public static int getDefaultSensitivity(Context context) {
        if (context == null) return SENSITIVITY_NORMAL;
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_SENSITIVITY, SENSITIVITY_NORMAL);
    }

    public static void setDefaultSensitivity(Context context, int sensitivity) {
        if (context == null) return;
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_SENSITIVITY, sensitivity)
                .apply();
    }

    public static boolean hasAnalyzedMarker(Context context, String filePath) {
        if (context == null || filePath == null || filePath.isEmpty()) return false;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = prefs.getString("tracks_" + filePath, null);
        if (raw == null || raw.isEmpty()) return false;
        try {
            JSONObject wrapper = new JSONObject(raw);
            if (wrapper.optBoolean("manual", false)) return true;
            int ver = wrapper.optInt("ver", 1);
            return ver >= SCANNER_VERSION;
        } catch (Exception e) {
            return false;
        }
    }

    public static List<JukeboxTrack> getSavedTracks(Context context, String filePath) {
        List<JukeboxTrack> list = new ArrayList<>();
        if (context == null || filePath == null || filePath.isEmpty()) return list;
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String raw = prefs.getString("tracks_" + filePath, null);
            if (raw == null || raw.isEmpty()) return list;

            JSONObject wrapper = new JSONObject(raw);
            boolean isManual = wrapper.optBoolean("manual", false);
            int ver = wrapper.optInt("ver", 1);
            if (!isManual && ver < SCANNER_VERSION) {
                // Invalidate old pre-v3 auto-detected results so >= 1.0s engine re-scans cleanly
                return list;
            }

            File f = new File(filePath);
            if (f.exists()) {
                long savedLen = wrapper.optLong("size", -1);
                if (savedLen > 0 && savedLen != f.length()) {
                    return list;
                }
            }

            JSONArray arr = wrapper.optJSONArray("tracks");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    list.add(new JukeboxTrack(
                            i + 1,
                            obj.optString("title", "Track " + (i + 1)),
                            obj.optLong("startMs", 0L),
                            obj.optLong("endMs", 0L)
                    ));
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to read saved jukebox tracks", e);
        }
        return list;
    }

    public static void saveTracks(Context context, String filePath, List<JukeboxTrack> tracks) {
        saveTracks(context, filePath, tracks, false);
    }

    public static void saveTracks(Context context, String filePath, List<JukeboxTrack> tracks, boolean isManual) {
        if (context == null || filePath == null || filePath.isEmpty()) return;
        try {
            JSONObject wrapper = new JSONObject();
            wrapper.put("ver", SCANNER_VERSION);
            wrapper.put("manual", isManual);
            File f = new File(filePath);
            if (f.exists()) {
                wrapper.put("size", f.length());
            }
            JSONArray arr = new JSONArray();
            if (tracks != null) {
                for (int i = 0; i < tracks.size(); i++) {
                    JukeboxTrack t = tracks.get(i);
                    t.index = i + 1;
                    JSONObject obj = new JSONObject();
                    obj.put("title", t.title);
                    obj.put("startMs", t.startMs);
                    obj.put("endMs", t.endMs);
                    arr.put(obj);
                }
            }
            wrapper.put("tracks", arr);
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString("tracks_" + filePath, wrapper.toString())
                    .apply();
        } catch (Exception e) {
            Log.e(TAG, "Failed to save jukebox tracks", e);
        }
    }

    public static void saveEmptyScanResult(Context context, String filePath) {
        saveTracks(context, filePath, new ArrayList<>(), false);
    }

    public static void clearTracks(Context context, String filePath) {
        if (context == null || filePath == null || filePath.isEmpty()) return;
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove("tracks_" + filePath)
                .apply();
    }

    public static int getTrackIndexAtPosition(List<JukeboxTrack> tracks, long positionMs) {
        if (tracks == null || tracks.isEmpty()) return -1;
        int matched = 0;
        for (int i = 0; i < tracks.size(); i++) {
            if (positionMs >= tracks.get(i).startMs) {
                matched = i;
            } else {
                break;
            }
        }
        return matched;
    }

    public static void scanAudioSilenceAsync(
            Context context,
            String filePath,
            int sensitivity,
            AtomicBoolean cancelledFlag,
            ScanCallback callback
    ) {
        final Context appCtx = context.getApplicationContext();
        final Handler mainHandler = new Handler(Looper.getMainLooper());

        new Thread(() -> {
            try {
                if (filePath == null || filePath.isEmpty()) {
                    mainHandler.post(() -> callback.onError("Invalid audio path"));
                    return;
                }
                if (filePath.startsWith("http://") || filePath.startsWith("https://")) {
                    mainHandler.post(() -> callback.onError("Auto silence scan works on downloaded/local audio files."));
                    return;
                }

                // Step 1: Probe duration & seekability
                MediaExtractor probe = new MediaExtractor();
                long totalDurationMs = 0L;
                int audioTrackIdx = -1;
                boolean canUseParallelSeek = false;
                try {
                    if (!configureExtractorDataSource(appCtx, probe, filePath)) {
                        mainHandler.post(() -> callback.onError("Unable to open audio file for analysis."));
                        return;
                    }
                    MediaFormat format = null;
                    for (int i = 0; i < probe.getTrackCount(); i++) {
                        MediaFormat mf = probe.getTrackFormat(i);
                        String mime = mf.getString(MediaFormat.KEY_MIME);
                        if (mime != null && mime.startsWith("audio/")) {
                            audioTrackIdx = i;
                            format = mf;
                            break;
                        }
                    }
                    if (audioTrackIdx == -1 || format == null) {
                        mainHandler.post(() -> callback.onError("No audio stream found in this file."));
                        return;
                    }
                    long durUs = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : 0L;
                    if (durUs <= 0) durUs = probeDurationUsFallback(appCtx, filePath);
                    totalDurationMs = Math.max(1000L, durUs / 1000L);

                    if (totalDurationMs >= 120_000L) {
                        probe.selectTrack(audioTrackIdx);
                        long testTargetUs = (totalDurationMs / 2L) * 1000L;
                        probe.seekTo(testTargetUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        long actualUs = probe.getSampleTime();
                        if (actualUs > 0 && Math.abs(actualUs - testTargetUs) < 10_000_000L) {
                            canUseParallelSeek = true;
                        }
                    }
                } finally {
                    try { probe.release(); } catch (Exception ignored) {}
                }

                final long estDurationMs = totalDurationMs;
                final int totalBuckets = Math.max(16, (int) (estDurationMs / BUCKET_MS) + 128);
                final double[] bucketSumSq = new double[totalBuckets];
                final int[] bucketSamples = new int[totalBuckets];

                // Step 2: Parallel worker threads (4 workers for >= 2min seekable audio)
                // Strictly non-overlapping slices prevent concurrent write races on bucket arrays.
                int numWorkers = canUseParallelSeek ? 4 : 1;
                // 320ms step ensures every >= 1.0s silence gap hits 2-3 clean probes.
                long probeStepMs = 320L;
                boolean useSkipBurst = estDurationMs >= 90_000L;

                CountDownLatch latch = new CountDownLatch(numWorkers);
                AtomicInteger[] workerProgressPct = new AtomicInteger[numWorkers];
                for (int w = 0; w < numWorkers; w++) {
                    workerProgressPct[w] = new AtomicInteger(0);
                }
                AtomicBoolean anyWorkerFailed = new AtomicBoolean(false);
                AtomicBoolean partialEmitted = new AtomicBoolean(false);

                final int finalTrackIdx = audioTrackIdx;
                for (int w = 0; w < numWorkers; w++) {
                    final int workerId = w;
                    final long sliceStartMs = (estDurationMs * workerId) / numWorkers;
                    final long sliceEndMs = (workerId == numWorkers - 1)
                            ? estDurationMs + 5000L
                            : (estDurationMs * (workerId + 1)) / numWorkers;

                    new Thread(() -> {
                        try {
                            scanSliceFast(
                                    appCtx,
                                    filePath,
                                    finalTrackIdx,
                                    sliceStartMs,
                                    sliceEndMs,
                                    useSkipBurst,
                                    probeStepMs,
                                    bucketSumSq,
                                    bucketSamples,
                                    cancelledFlag,
                                    pct -> {
                                        workerProgressPct[workerId].set(pct);
                                        if (workerId == 0) {
                                            int sum = 0;
                                            for (AtomicInteger p : workerProgressPct) sum += p.get();
                                            int avgPct = Math.min(95, (sum * 95) / (numWorkers * 100));
                                            long scannedMs = (estDurationMs * avgPct) / 100L;
                                            mainHandler.post(() -> callback.onProgress(avgPct, scannedMs, estDurationMs));
                                        }
                                    }
                            );

                            // Emit progressive tracks after refining first quarter if > 1 track found
                            if (workerId == 0 && numWorkers > 1 && (cancelledFlag == null || !cancelledFlag.get())
                                    && partialEmitted.compareAndSet(false, true)) {
                                int sliceBuckets = Math.min(totalBuckets, (int) (sliceEndMs / BUCKET_MS) + 1);
                                List<long[]> earlyDips = findCandidateQuietRegions(
                                        bucketSumSq, bucketSamples, sliceBuckets, sensitivity
                                );
                                for (long[] dip : earlyDips) {
                                    refineWindowExact(appCtx, filePath, finalTrackIdx, bucketSumSq, bucketSamples, dip[0], dip[1], cancelledFlag);
                                }
                                List<JukeboxTrack> earlyTracks = detectTracksFromEnergy(
                                        bucketSumSq, bucketSamples, sliceBuckets, estDurationMs, sensitivity
                                );
                                if (earlyTracks.size() > 1) {
                                    mainHandler.post(() -> callback.onPartialTracks(earlyTracks, estDurationMs));
                                }
                            }
                        } catch (Exception e) {
                            Log.e(TAG, "Worker " + workerId + " error", e);
                            anyWorkerFailed.set(true);
                        } finally {
                            workerProgressPct[workerId].set(100);
                            latch.countDown();
                        }
                    }).start();
                }

                latch.await();

                if (cancelledFlag != null && cancelledFlag.get()) {
                    return;
                }

                int validMaxBucket = 0;
                for (int i = bucketSamples.length - 1; i >= 0; i--) {
                    if (bucketSamples[i] > 0) {
                        validMaxBucket = i;
                        break;
                    }
                }
                int finalBuckets = Math.max(1, validMaxBucket + 1);

                // Phase 2: Exact 100ms frame-by-frame refinement on ALL candidate quiet dips >= ~0.3s
                // Guarantees no false splits (< 1.0s pauses) AND catches every genuine >= 1.0s gap!
                if (useSkipBurst) {
                    List<long[]> candidateDips = findCandidateQuietRegions(bucketSumSq, bucketSamples, finalBuckets, sensitivity);
                    for (long[] dip : candidateDips) {
                        if (cancelledFlag != null && cancelledFlag.get()) return;
                        refineWindowExact(appCtx, filePath, finalTrackIdx, bucketSumSq, bucketSamples, dip[0], dip[1], cancelledFlag);
                    }
                }

                if (cancelledFlag != null && cancelledFlag.get()) {
                    return;
                }

                List<JukeboxTrack> detected = detectTracksFromEnergy(
                        bucketSumSq, bucketSamples, finalBuckets, estDurationMs, sensitivity
                );

                if (anyWorkerFailed.get() && detected.size() <= 1 && validMaxBucket < 5) {
                    mainHandler.post(() -> callback.onError("Audio scan failed. Unsupported codec or unreadable file."));
                    return;
                }

                final List<JukeboxTrack> finalResult = detected;
                saveTracks(appCtx, filePath, finalResult, false);
                mainHandler.post(() -> {
                    callback.onProgress(100, estDurationMs, estDurationMs);
                    callback.onCompleted(finalResult, estDurationMs);
                });

            } catch (Exception e) {
                Log.e(TAG, "Silence detection failed", e);
                mainHandler.post(() -> callback.onError("Audio scan failed: " + e.getMessage()));
            }
        }).start();
    }

    private interface WorkerProgressListener {
        void onSliceProgress(int percent);
    }

    private static void scanSliceFast(
            Context context,
            String filePath,
            int audioTrackIdx,
            long sliceStartMs,
            long sliceEndMs,
            boolean useSkipBurst,
            long probeStepMs,
            double[] bucketSumSq,
            int[] bucketSamples,
            AtomicBoolean cancelledFlag,
            WorkerProgressListener progressListener
    ) throws Exception {
        MediaExtractor extractor = null;
        MediaCodec decoder = null;
        try {
            extractor = new MediaExtractor();
            if (!configureExtractorDataSource(context, extractor, filePath)) {
                throw new IllegalStateException("Cannot open data source");
            }
            extractor.selectTrack(audioTrackIdx);
            MediaFormat format = extractor.getTrackFormat(audioTrackIdx);
            String mime = format.getString(MediaFormat.KEY_MIME);

            if (sliceStartMs > 0) {
                extractor.seekTo(sliceStartMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            }

            decoder = MediaCodec.createDecoderByType(mime);
            decoder.configure(format, null, null, 0);
            decoder.start();

            int pcmEncoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
            int channelCount = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? Math.max(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)) : 2;

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputEOS = false;
            boolean outputEOS = false;

            long sliceSpanMs = Math.max(1000L, sliceEndMs - sliceStartMs);
            int minSliceBucket = (int) (sliceStartMs / BUCKET_MS);
            int maxSliceBucket = Math.min(bucketSumSq.length, (int) (sliceEndMs / BUCKET_MS));

            long nextProbeMs = sliceStartMs;
            int framesQueuedInBurst = 0;
            long lastDecodedPtsMs = -1L;
            long lastProgressReportTime = 0;
            long lastOutputTimeMs = System.currentTimeMillis();

            while (!outputEOS) {
                if (cancelledFlag != null && cancelledFlag.get()) return;

                int inputBurst = 0;
                while (!inputEOS && inputBurst < 8) {
                    int inIndex = decoder.dequeueInputBuffer(0);
                    if (inIndex < 0) break;

                    if (useSkipBurst) {
                        while (true) {
                            long samplePtsUs = extractor.getSampleTime();
                            if (samplePtsUs < 0) {
                                decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputEOS = true;
                                break;
                            }
                            long samplePtsMs = samplePtsUs / 1000L;
                            if (samplePtsMs >= sliceEndMs) {
                                decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputEOS = true;
                                break;
                            }
                            if (samplePtsMs < nextProbeMs && framesQueuedInBurst == 0) {
                                if (!extractor.advance()) {
                                    decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                    inputEOS = true;
                                    break;
                                }
                                continue;
                            }
                            ByteBuffer inBuf = decoder.getInputBuffer(inIndex);
                            if (inBuf == null) break;
                            int sampleSize = extractor.readSampleData(inBuf, 0);
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputEOS = true;
                            } else {
                                decoder.queueInputBuffer(inIndex, 0, sampleSize, Math.max(0L, samplePtsUs), 0);
                                extractor.advance();
                                framesQueuedInBurst++;
                                // Feed 3 packets per probe: packet 1 warms MDCT overlap, packets 2 & 3 measure clean energy
                                if (framesQueuedInBurst >= 3) {
                                    nextProbeMs = samplePtsMs + probeStepMs;
                                    framesQueuedInBurst = 0;
                                }
                            }
                            break;
                        }
                    } else {
                        long samplePtsUs = extractor.getSampleTime();
                        if (samplePtsUs < 0 || (samplePtsUs / 1000L) >= sliceEndMs) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEOS = true;
                        } else {
                            ByteBuffer inBuf = decoder.getInputBuffer(inIndex);
                            if (inBuf != null) {
                                int sampleSize = extractor.readSampleData(inBuf, 0);
                                if (sampleSize < 0) {
                                    decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                    inputEOS = true;
                                } else {
                                    decoder.queueInputBuffer(inIndex, 0, sampleSize, Math.max(0L, samplePtsUs), 0);
                                    extractor.advance();
                                }
                            }
                        }
                    }
                    inputBurst++;
                }

                int drainedCount = 0;
                while (true) {
                    int outIndex = decoder.dequeueOutputBuffer(info, drainedCount == 0 && inputEOS ? 1000 : 0);
                    if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat outFmt = decoder.getOutputFormat();
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING);
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = Math.max(1, outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                        }
                    } else if (outIndex >= 0) {
                        drainedCount++;
                        lastOutputTimeMs = System.currentTimeMillis();
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEOS = true;
                        }
                        if (info.size > 0) {
                            long ptsMs = Math.max(0L, info.presentationTimeUs / 1000L);

                            // Discard first MDCT warmup buffer immediately after a sparse > 120ms jump
                            boolean skipWarmup = useSkipBurst && lastDecodedPtsMs >= 0 && (ptsMs - lastDecodedPtsMs) > 120L;
                            lastDecodedPtsMs = ptsMs;

                            if (!skipWarmup && ptsMs >= sliceStartMs && ptsMs < sliceEndMs) {
                                ByteBuffer outBuf = decoder.getOutputBuffer(outIndex);
                                if (outBuf != null) {
                                    int startBucket = (int) (ptsMs / BUCKET_MS);
                                    if (startBucket >= minSliceBucket && startBucket < maxSliceBucket) {
                                        outBuf.position(info.offset);
                                        outBuf.limit(info.offset + info.size);
                                        outBuf.order(ByteOrder.LITTLE_ENDIAN);

                                        double frameSumSq = 0;
                                        int frameSamples = 0;
                                        int endOffset = info.offset + info.size;

                                        if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                            int strideBytes = Math.max(4, channelCount * 4 * 4);
                                            for (int p = info.offset; p + 4 <= endOffset; p += strideBytes) {
                                                float v = outBuf.getFloat(p);
                                                frameSumSq += (double) v * v;
                                                frameSamples++;
                                            }
                                        } else if (pcmEncoding == AudioFormat.ENCODING_PCM_8BIT) {
                                            int strideBytes = Math.max(1, channelCount * 4);
                                            for (int p = info.offset; p < endOffset; p += strideBytes) {
                                                double v = ((outBuf.get(p) & 0xFF) - 128) / 128.0;
                                                frameSumSq += v * v;
                                                frameSamples++;
                                            }
                                        } else {
                                            int strideBytes = Math.max(2, channelCount * 2 * 4);
                                            for (int p = info.offset; p + 2 <= endOffset; p += strideBytes) {
                                                double v = outBuf.getShort(p) / 32768.0;
                                                frameSumSq += v * v;
                                                frameSamples++;
                                            }
                                        }

                                        if (frameSamples > 0) {
                                            if (useSkipBurst) {
                                                int spanBuckets = Math.max(1, (int) ((probeStepMs + BUCKET_MS - 1) / BUCKET_MS));
                                                int endB = Math.min(maxSliceBucket, startBucket + spanBuckets);
                                                for (int b = startBucket; b < endB; b++) {
                                                    bucketSumSq[b] += frameSumSq;
                                                    bucketSamples[b] += frameSamples;
                                                }
                                            } else {
                                                bucketSumSq[startBucket] += frameSumSq;
                                                bucketSamples[startBucket] += frameSamples;
                                            }
                                        }
                                    }

                                    if (progressListener != null) {
                                        long now = System.currentTimeMillis();
                                        if (now - lastProgressReportTime > 200) {
                                            lastProgressReportTime = now;
                                            int pct = (int) Math.min(99, Math.max(0, ((ptsMs - sliceStartMs) * 100L) / sliceSpanMs));
                                            progressListener.onSliceProgress(pct);
                                        }
                                    }
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outIndex, false);
                    } else {
                        break;
                    }
                }

                if (drainedCount == 0 && inputBurst == 0) {
                    if (System.currentTimeMillis() - lastOutputTimeMs > 8000) {
                        break;
                    }
                    try { Thread.sleep(1); } catch (InterruptedException ignored) {}
                }
            }
        } finally {
            if (decoder != null) {
                try { decoder.stop(); } catch (Exception ignored) {}
                try { decoder.release(); } catch (Exception ignored) {}
            }
            if (extractor != null) {
                try { extractor.release(); } catch (Exception ignored) {}
            }
        }
    }

    /**
     * Collects all intervals where sparse probe energy dipped near or below the silence threshold,
     * expanding each window so Phase 2 decodes the exact gap at full 100ms precision.
     */
    private static List<long[]> findCandidateQuietRegions(
            double[] bucketSumSq,
            int[] bucketSamples,
            int bucketCount,
            int sensitivity
    ) {
        double[] db = new double[bucketCount];
        List<Double> activeDb = new ArrayList<>();
        for (int i = 0; i < bucketCount; i++) {
            if (bucketSamples[i] > 0) {
                double rms = Math.sqrt(bucketSumSq[i] / bucketSamples[i]);
                double v = (rms > 1e-5) ? (20.0 * Math.log10(rms)) : -90.0;
                db[i] = v;
                if (v > -55.0) activeDb.add(v);
            } else {
                db[i] = (i > 0) ? db[i - 1] : -90.0;
            }
        }

        double medianActiveDb = -18.0;
        if (!activeDb.isEmpty()) {
            Collections.sort(activeDb);
            medianActiveDb = activeDb.get(activeDb.size() / 2);
        }

        // Slightly looser candidate threshold (+5dB) so no borderline 1.0s silence gap misses Phase 2 refinement
        double baseThresh = computeSilenceThresholdDb(medianActiveDb, sensitivity);
        double candThresh = Math.min(-18.0, baseThresh + 5.0);

        List<long[]> windows = new ArrayList<>();
        int idx = 0;
        while (idx < bucketCount) {
            if (db[idx] >= candThresh) {
                idx++;
                continue;
            }
            int runStart = idx;
            while (idx < bucketCount && db[idx] < candThresh) {
                idx++;
            }
            int runEnd = idx - 1;
            // Require at least 4 sparse buckets (400ms) before refining, skipping leading 3s
            if ((runEnd - runStart + 1) >= 4 && runStart >= 30) {
                long wStart = Math.max(0L, (long) runStart * BUCKET_MS - 1200L);
                long wEnd = Math.min((long) bucketCount * BUCKET_MS, (long) (runEnd + 1) * BUCKET_MS + 1200L);
                if (!windows.isEmpty() && wStart <= windows.get(windows.size() - 1)[1]) {
                    windows.get(windows.size() - 1)[1] = Math.max(windows.get(windows.size() - 1)[1], wEnd);
                } else {
                    windows.add(new long[]{wStart, wEnd});
                }
            }
        }
        return windows;
    }

    private static void refineWindowExact(
            Context context,
            String filePath,
            int audioTrackIdx,
            double[] bucketSumSq,
            int[] bucketSamples,
            long winStartMs,
            long winEndMs,
            AtomicBoolean cancelledFlag
    ) {
        int bStart = Math.max(0, (int) (winStartMs / BUCKET_MS));
        int bEnd = Math.min(bucketSumSq.length - 1, (int) (winEndMs / BUCKET_MS));
        for (int b = bStart; b <= bEnd; b++) {
            bucketSumSq[b] = 0;
            bucketSamples[b] = 0;
        }
        try {
            scanSliceFast(context, filePath, audioTrackIdx, winStartMs, winEndMs,
                    false, 100L, bucketSumSq, bucketSamples, cancelledFlag, null);
        } catch (Exception ignored) {}
    }

    private static double computeSilenceThresholdDb(double medianActiveDb, int sensitivity) {
        double dropDb;
        double minClampDb;
        double maxClampDb;
        if (sensitivity == SENSITIVITY_HIGH) {
            dropDb = 18.0;
            minClampDb = -48.0;
            maxClampDb = -22.0;
        } else if (sensitivity == SENSITIVITY_LOW) {
            dropDb = 28.0;
            minClampDb = -56.0;
            maxClampDb = -30.0;
        } else {
            dropDb = 24.0;
            minClampDb = -52.0;
            maxClampDb = -26.0;
        }
        return Math.max(minClampDb, Math.min(maxClampDb, medianActiveDb - dropDb));
    }

    static List<JukeboxTrack> detectTracksFromEnergy(
            double[] bucketSumSq,
            int[] bucketSamples,
            int bucketCount,
            long totalDurationMs,
            int sensitivity
    ) {
        double[] db = new double[bucketCount];
        List<Double> activeDbValues = new ArrayList<>();

        for (int i = 0; i < bucketCount; i++) {
            if (bucketSamples[i] > 0) {
                double rms = Math.sqrt(bucketSumSq[i] / bucketSamples[i]);
                double valDb = (rms > 1e-5) ? (20.0 * Math.log10(rms)) : -90.0;
                db[i] = valDb;
                if (valDb > -55.0) {
                    activeDbValues.add(valDb);
                }
            } else {
                db[i] = (i > 0) ? db[i - 1] : -90.0;
            }
        }

        double medianActiveDb = -18.0;
        if (!activeDbValues.isEmpty()) {
            Collections.sort(activeDbValues);
            medianActiveDb = activeDbValues.get(activeDbValues.size() / 2);
        }

        // Strict minimum silence duration: >= 1.0 second (10 x 100ms buckets) for Normal & High, 1.5s for Low
        int minSilenceBuckets;
        long minTrackMs;
        boolean isShortFile = totalDurationMs < 5 * 60_000L;
        if (sensitivity == SENSITIVITY_HIGH) {
            minSilenceBuckets = 10; // >= 1.0s
            minTrackMs = isShortFile ? 10_000L : 25_000L;
        } else if (sensitivity == SENSITIVITY_LOW) {
            minSilenceBuckets = 15; // >= 1.5s
            minTrackMs = isShortFile ? 20_000L : 45_000L;
        } else {
            minSilenceBuckets = 10; // Strictly >= 1.0s silence required to split
            minTrackMs = isShortFile ? 15_000L : 35_000L;
        }

        double thresholdDb = computeSilenceThresholdDb(medianActiveDb, sensitivity);

        boolean[] isQuiet = new boolean[bucketCount];
        boolean[] trueQuiet = new boolean[bucketCount];
        for (int i = 0; i < bucketCount; i++) {
            boolean q = db[i] < thresholdDb;
            isQuiet[i] = q;
            trueQuiet[i] = q;
        }

        // Bridge isolated 100ms micro-clicks inside a silence gap only if very soft
        for (int i = 1; i < bucketCount - 1; i++) {
            if (!isQuiet[i] && trueQuiet[i - 1] && trueQuiet[i + 1] && db[i] < thresholdDb + 3.0) {
                isQuiet[i] = true;
            }
        }

        List<Long> splitPointsMs = new ArrayList<>();
        splitPointsMs.add(0L);

        int idx = 0;
        while (idx < bucketCount) {
            if (!isQuiet[idx]) {
                idx++;
                continue;
            }
            int runStart = idx;
            int actualQuietCount = 0;
            while (idx < bucketCount && isQuiet[idx]) {
                if (trueQuiet[idx]) actualQuietCount++;
                idx++;
            }
            int runEnd = idx - 1;
            int runLength = runEnd - runStart + 1;

            // Only split if genuine silence lasts >= 1.0s (10+ buckets)
            if (runLength >= minSilenceBuckets && actualQuietCount >= minSilenceBuckets) {
                long silStartMs = (long) runStart * BUCKET_MS;
                long silEndMs = (long) (runEnd + 1) * BUCKET_MS;
                long candidateStartMs = Math.max(silStartMs + 500L, silEndMs - 150L);
                long lastStartMs = splitPointsMs.get(splitPointsMs.size() - 1);

                if (candidateStartMs - lastStartMs >= minTrackMs
                        && (totalDurationMs - candidateStartMs) >= minTrackMs) {
                    splitPointsMs.add(candidateStartMs);
                }
            }
        }

        List<JukeboxTrack> result = new ArrayList<>();
        if (splitPointsMs.size() <= 1) {
            result.add(new JukeboxTrack(1, "Track 1", 0L, totalDurationMs));
            return result;
        }

        for (int i = 0; i < splitPointsMs.size(); i++) {
            long start = splitPointsMs.get(i);
            long end = (i + 1 < splitPointsMs.size()) ? splitPointsMs.get(i + 1) : totalDurationMs;
            result.add(new JukeboxTrack(i + 1, "Track " + (i + 1), start, end));
        }
        return result;
    }

    private static boolean configureExtractorDataSource(Context context, MediaExtractor extractor, String path) {
        try {
            if (path.startsWith("content://")) {
                extractor.setDataSource(context, Uri.parse(path), null);
                return true;
            }
            File f = new File(path);
            if (f.canRead()) {
                extractor.setDataSource(path);
                return true;
            }
            Uri mediaUri = queryMediaStoreUri(context, path);
            if (mediaUri != null) {
                extractor.setDataSource(context, mediaUri, null);
                return true;
            }
            extractor.setDataSource(path);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Extractor setDataSource failed for: " + path, e);
            return false;
        }
    }

    private static Uri queryMediaStoreUri(Context context, String filePath) {
        try {
            ContentResolver cr = context.getContentResolver();
            String[] proj = {MediaStore.Audio.Media._ID};
            String sel = MediaStore.Audio.Media.DATA + "=?";
            String[] args = {filePath};
            try (Cursor c = cr.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj, sel, args, null)) {
                if (c != null && c.moveToFirst()) {
                    return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
                }
            }
            try (Cursor c = cr.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, sel, args, null)) {
                if (c != null && c.moveToFirst()) {
                    return ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static long probeDurationUsFallback(Context context, String path) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            if (path.startsWith("content://")) {
                mmr.setDataSource(context, Uri.parse(path));
            } else {
                mmr.setDataSource(path);
            }
            String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) {
                return Long.parseLong(d) * 1000L;
            }
        } catch (Exception ignored) {
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
        }
        return 0L;
    }
}
