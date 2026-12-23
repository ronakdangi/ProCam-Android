package com.procam.wifi;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Range;
import android.util.Rational;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class CameraStreamer {

    public interface Callback {
        void onStatus(String message);
        void onCapabilitiesUpdated();
        void onFpsUpdated(int encodedFps, double mbps);
        void onError(String message);
    }

    private final Context context;
    private final CameraManager cameraManager;
    private final TextureView textureView;
    private final CameraState state;
    private final NetServer netServer;
    private final Callback callback;

    private HandlerThread bgThread;
    private Handler bgHandler;

    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private CaptureRequest.Builder previewRequestBuilder;
    private CameraCharacteristics activeCharacteristics;

    private MediaCodec encoder;
    private Surface encoderSurface;
    private Surface previewSurface;
    private Thread drainThread;
    private final AtomicBoolean encodingActive = new AtomicBoolean(false);
    private final AtomicBoolean isOpen = new AtomicBoolean(false);

    private Size chosenPreviewSize = new Size(1280, 720);
    private Size chosenVideoSize = new Size(1920, 1080);

    private volatile int frameCountWindow = 0;
    private volatile long lastStatsTimeMs = 0;

    public CameraStreamer(Context context, TextureView textureView, CameraState state,
                          NetServer netServer, Callback callback) {
        this.context = context.getApplicationContext();
        this.cameraManager = (CameraManager) this.context.getSystemService(Context.CAMERA_SERVICE);
        this.textureView = textureView;
        this.state = state;
        this.netServer = netServer;
        this.callback = callback;
        enumerateCameras();
    }

    public void enumerateCameras() {
        List<CameraState.CameraInfoItem> list = new ArrayList<>();
        try {
            String[] ids = cameraManager.getCameraIdList();
            int backIdx = 0;
            int frontIdx = 0;
            for (String id : ids) {
                CameraCharacteristics cc = cameraManager.getCameraCharacteristics(id);
                Integer facingInt = cc.get(CameraCharacteristics.LENS_FACING);
                Integer orientInt = cc.get(CameraCharacteristics.SENSOR_ORIENTATION);
                float[] focalArr = cc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                float focal = (focalArr != null && focalArr.length > 0) ? focalArr[0] : 0f;
                int orient = orientInt != null ? orientInt : 90;

                String facing;
                String label;
                if (facingInt != null && facingInt == CameraCharacteristics.LENS_FACING_FRONT) {
                    facing = "front";
                    frontIdx++;
                    label = frontIdx == 1 ? "Front" : ("Front " + frontIdx);
                } else if (facingInt != null && facingInt == CameraCharacteristics.LENS_FACING_EXTERNAL) {
                    facing = "external";
                    label = "Ext " + id;
                } else {
                    facing = "back";
                    backIdx++;
                    if (backIdx == 1) {
                        label = focal > 0 ? String.format(java.util.Locale.US, "Back Main (%.1fmm)", focal) : "Back Main";
                    } else {
                        label = focal > 0 ? String.format(java.util.Locale.US, "Back Lens %d (%.1fmm)", backIdx, focal) : ("Back " + backIdx);
                    }
                }
                list.add(new CameraState.CameraInfoItem(id, label, facing, orient, focal));
            }
        } catch (Exception e) {
            callback.onError("Camera list error: " + e.getMessage());
        }
        synchronized (state) {
            state.cameras = list;
            if (!list.isEmpty()) {
                boolean found = false;
                for (CameraState.CameraInfoItem item : list) {
                    if (item.id.equals(state.cameraId)) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    state.cameraId = list.get(0).id;
                }
            }
        }
    }

    private void startBgThread() {
        if (bgThread == null) {
            bgThread = new HandlerThread("ProCamBG");
            bgThread.start();
            bgHandler = new Handler(bgThread.getLooper());
        }
    }

    private void stopBgThread() {
        if (bgThread != null) {
            bgThread.quitSafely();
            try { bgThread.join(1000); } catch (InterruptedException ignored) {}
            bgThread = null;
            bgHandler = null;
        }
    }

    public void start() {
        startBgThread();
        bgHandler.post(this::openCameraAndStream);
    }

    public void stop() {
        if (bgHandler != null) {
            bgHandler.post(() -> {
                closeInternal();
                stopBgThread();
            });
        } else {
            closeInternal();
        }
    }

    public void restart() {
        startBgThread();
        bgHandler.post(() -> {
            closeInternal();
            openCameraAndStream();
        });
    }

    public void applyLiveControls() {
        if (bgHandler == null) return;
        bgHandler.post(this::applyControlsToBuilderAndRepeat);
    }

    public void requestKeyFrame() {
        MediaCodec enc = encoder;
        if (enc != null && encodingActive.get()) {
            try {
                Bundle b = new Bundle();
                b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                enc.setParameters(b);
            } catch (Exception ignored) {
            }
        }
    }

    public void updateTextureTransform(int viewWidth, int viewHeight) {
        if (viewWidth <= 0 || viewHeight <= 0 || textureView == null) return;
        int orient;
        synchronized (state) {
            orient = state.sensorOrientation;
        }
        boolean rotated = (orient == 90 || orient == 270);
        float dispW = rotated ? chosenPreviewSize.getHeight() : chosenPreviewSize.getWidth();
        float dispH = rotated ? chosenPreviewSize.getWidth() : chosenPreviewSize.getHeight();
        if (dispW <= 0 || dispH <= 0) return;

        float viewAspect = (float) viewWidth / (float) viewHeight;
        float dispAspect = dispW / dispH;

        float scaleX = 1.0f;
        float scaleY = 1.0f;
        if (dispAspect < viewAspect) {
            scaleX = dispAspect / viewAspect;
        } else {
            scaleY = viewAspect / dispAspect;
        }
        Matrix matrix = new Matrix();
        matrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f);
        textureView.post(() -> textureView.setTransform(matrix));
    }

    @SuppressLint("MissingPermission")
    private void openCameraAndStream() {
        if (!textureView.isAvailable()) {
            callback.onStatus("Waiting for preview surface...");
            return;
        }
        closeInternal();

        String camId;
        synchronized (state) {
            camId = state.cameraId;
        }

        try {
            activeCharacteristics = cameraManager.getCameraCharacteristics(camId);
            readCapabilities(activeCharacteristics);
            callback.onCapabilitiesUpdated();

            chooseSizesAndEncoder();
            callback.onStatus("Opening camera " + camId + "...");
            isOpen.set(true);

            cameraManager.openCamera(camId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice device) {
                    if (!isOpen.get()) {
                        device.close();
                        return;
                    }
                    cameraDevice = device;
                    createCaptureSession();
                }

                @Override
                public void onDisconnected(CameraDevice device) {
                    device.close();
                    cameraDevice = null;
                    callback.onStatus("Camera disconnected");
                }

                @Override
                public void onError(CameraDevice device, int error) {
                    device.close();
                    cameraDevice = null;
                    callback.onError("Camera error code: " + error);
                }
            }, bgHandler);
        } catch (CameraAccessException | SecurityException e) {
            callback.onError("Cannot open camera: " + e.getMessage());
        } catch (Exception e) {
            callback.onError("Setup error: " + e.getMessage());
        }
    }

    private void readCapabilities(CameraCharacteristics cc) {
        synchronized (state) {
            Integer facingInt = cc.get(CameraCharacteristics.LENS_FACING);
            if (facingInt != null && facingInt == CameraCharacteristics.LENS_FACING_FRONT) {
                state.facing = "front";
            } else if (facingInt != null && facingInt == CameraCharacteristics.LENS_FACING_EXTERNAL) {
                state.facing = "external";
            } else {
                state.facing = "back";
            }

            Integer orient = cc.get(CameraCharacteristics.SENSOR_ORIENTATION);
            state.sensorOrientation = orient != null ? orient : 90;

            Range<Integer> evRange = cc.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
            if (evRange != null) {
                state.evMin = evRange.getLower();
                state.evMax = evRange.getUpper();
            } else {
                state.evMin = 0;
                state.evMax = 0;
            }
            if (state.evIndex < state.evMin) state.evIndex = state.evMin;
            if (state.evIndex > state.evMax) state.evIndex = state.evMax;

            Rational evStepRat = cc.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
            state.evStep = evStepRat != null ? evStepRat.floatValue() : 0.3333f;

            int[] caps = cc.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
            boolean hasManual = false;
            if (caps != null) {
                for (int c : caps) {
                    if (c == CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) {
                        hasManual = true;
                        break;
                    }
                }
            }
            Range<Integer> isoRange = cc.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
            Range<Long> expRange = cc.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
            state.supportsManualSensor = hasManual && isoRange != null && expRange != null;

            if (isoRange != null) {
                state.isoMin = Math.max(25, isoRange.getLower());
                state.isoMax = Math.max(state.isoMin + 1, isoRange.getUpper());
            } else {
                state.isoMin = 100;
                state.isoMax = 3200;
            }
            if (state.iso < state.isoMin) state.iso = state.isoMin;
            if (state.iso > state.isoMax) state.iso = state.isoMax;

            if (expRange != null) {
                state.expMinNs = Math.max(10_000L, expRange.getLower());
                state.expMaxNs = Math.min(250_000_000L, Math.max(state.expMinNs + 100_000L, expRange.getUpper()));
            } else {
                state.expMinNs = 100_000L;
                state.expMaxNs = 100_000_000L;
            }
            if (state.exposureNs < state.expMinNs) state.exposureNs = state.expMinNs;
            if (state.exposureNs > state.expMaxNs) state.exposureNs = state.expMaxNs;

            int[] wbModes = cc.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES);
            state.awbModes = (wbModes != null && wbModes.length > 0) ? wbModes : new int[]{CameraMetadata.CONTROL_AWB_MODE_AUTO};

            Float minFocus = cc.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            state.minFocusDistance = (minFocus != null && minFocus > 0f) ? minFocus : 0f;
            if (state.minFocusDistance <= 0f) {
                state.afManual = false;
                state.focusDistance = 0f;
            } else if (state.focusDistance > state.minFocusDistance) {
                state.focusDistance = state.minFocusDistance;
            }

            int[] afModes = cc.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            boolean hasContAf = false;
            if (afModes != null) {
                for (int m : afModes) {
                    if (m == CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO) {
                        hasContAf = true;
                        break;
                    }
                }
            }
            state.supportsContinuousAf = hasContAf;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Range<Float> zRange = cc.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                if (zRange != null) {
                    state.zoomMin = Math.max(0.5f, zRange.getLower());
                    state.zoomMax = Math.max(1.0f, zRange.getUpper());
                } else {
                    Float maxDigital = cc.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                    state.zoomMin = 1.0f;
                    state.zoomMax = (maxDigital != null && maxDigital > 1f) ? maxDigital : 1.0f;
                }
            } else {
                Float maxDigital = cc.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                state.zoomMin = 1.0f;
                state.zoomMax = (maxDigital != null && maxDigital > 1f) ? maxDigital : 1.0f;
            }
            if (state.zoom < state.zoomMin) state.zoom = state.zoomMin;
            if (state.zoom > state.zoomMax) state.zoom = state.zoomMax;

            Boolean hasFlash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            state.flashAvailable = Boolean.TRUE.equals(hasFlash);
            if (!state.flashAvailable) state.torch = false;

            Range<Integer>[] fpsRanges = cc.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            boolean has60 = false;
            if (fpsRanges != null) {
                for (Range<Integer> r : fpsRanges) {
                    if (r.getUpper() >= 60) {
                        has60 = true;
                        break;
                    }
                }
            }
            state.supports60Fps = has60;
            if (state.fps > 30 && !has60) state.fps = 30;
        }
    }

    private void chooseSizesAndEncoder() throws Exception {
        StreamConfigurationMap map = activeCharacteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) throw new IllegalStateException("Camera stream map unavailable");

        int reqW, reqH, reqFps, reqBitrateMbps;
        synchronized (state) {
            reqW = state.videoWidth;
            reqH = state.videoHeight;
            reqFps = state.fps;
            reqBitrateMbps = state.bitrateMbps;
        }

        Size[] codecSizes = map.getOutputSizes(MediaCodec.class);
        chosenVideoSize = chooseBestSize(codecSizes, reqW, reqH);
        Size[] prevSizes = map.getOutputSizes(SurfaceTexture.class);
        chosenPreviewSize = chooseBestSize(prevSizes, Math.min(1280, chosenVideoSize.getWidth()), Math.min(720, chosenVideoSize.getHeight()));

        synchronized (state) {
            state.videoWidth = chosenVideoSize.getWidth();
            state.videoHeight = chosenVideoSize.getHeight();
        }

        // Configure MediaCodec H.264 hardware encoder
        MediaFormat fmt = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                chosenVideoSize.getWidth(),
                chosenVideoSize.getHeight()
        );
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, reqBitrateMbps * 1_000_000);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, reqFps);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

        encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        encoderSurface = encoder.createInputSurface();
        encoder.start();

        encodingActive.set(true);
        frameCountWindow = 0;
        lastStatsTimeMs = System.currentTimeMillis();
        drainThread = new Thread(this::drainEncoderLoop, "H264Drain");
        drainThread.start();
    }

    private Size chooseBestSize(Size[] sizes, int targetW, int targetH) {
        if (sizes == null || sizes.length == 0) {
            return new Size(targetW, targetH);
        }
        // Prefer exact match
        for (Size s : sizes) {
            if (s.getWidth() == targetW && s.getHeight() == targetH) return s;
        }
        // Next prefer 16:9 sizes closest to target area
        long targetArea = (long) targetW * targetH;
        List<Size> candidates = new ArrayList<>();
        for (Size s : sizes) {
            float ratio = (float) s.getWidth() / (float) s.getHeight();
            if (Math.abs(ratio - (16f / 9f)) < 0.08f && s.getWidth() <= 1920 && s.getHeight() <= 1080) {
                candidates.add(s);
            }
        }
        if (candidates.isEmpty()) {
            candidates.addAll(Arrays.asList(sizes));
        }
        return Collections.min(candidates, Comparator.comparingLong(s -> Math.abs((long) s.getWidth() * s.getHeight() - targetArea)));
    }

    private void createCaptureSession() {
        try {
            SurfaceTexture st = textureView.getSurfaceTexture();
            if (st == null || cameraDevice == null || encoderSurface == null) return;
            st.setDefaultBufferSize(chosenPreviewSize.getWidth(), chosenPreviewSize.getHeight());
            updateTextureTransform(textureView.getWidth(), textureView.getHeight());
            previewSurface = new Surface(st);

            previewRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            previewRequestBuilder.addTarget(previewSurface);
            previewRequestBuilder.addTarget(encoderSurface);

            cameraDevice.createCaptureSession(
                    Arrays.asList(previewSurface, encoderSurface),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (cameraDevice == null || !isOpen.get()) return;
                            captureSession = session;
                            applyControlsToBuilderAndRepeat();
                            int curFps;
                            synchronized (state) { curFps = state.fps; }
                            callback.onStatus("Live H.264: " + chosenVideoSize.getWidth() + "x" + chosenVideoSize.getHeight() + " @ " + curFps + "fps");
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            callback.onError("Capture session failed for this lens/resolution.");
                        }
                    },
                    bgHandler
            );
        } catch (Exception e) {
            callback.onError("Session error: " + e.getMessage());
        }
    }


    private boolean isContinuousAfSupported() {
        synchronized (state) { return state.supportsContinuousAf; }
    }

    private Range<Integer> pickBestFpsRange(int targetFps) {
        Range<Integer>[] ranges = activeCharacteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null || ranges.length == 0) {
            return new Range<>(targetFps, targetFps);
        }
        // Prefer exact [target, target]
        for (Range<Integer> r : ranges) {
            if (r.getLower() == targetFps && r.getUpper() == targetFps) return r;
        }
        // Prefer highest lower bound with matching upper
        Range<Integer> best = null;
        for (Range<Integer> r : ranges) {
            if (r.getUpper() == targetFps) {
                if (best == null || r.getLower() > best.getLower()) best = r;
            }
        }
        if (best != null) return best;
        return new Range<>(targetFps, targetFps);
    }

    private void applyControlsToBuilderAndRepeat() {
        if (captureSession == null || previewRequestBuilder == null || activeCharacteristics == null) return;
        try {
            CaptureRequest.Builder b = previewRequestBuilder;
            b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);

            boolean aeManual, aeLock, awbLock, afManual, torch;
            int evIndex, iso, awbMode, targetFps;
            long exposureNs;
            float focusDist, zoom;
            synchronized (state) {
                aeManual = state.aeManual && state.supportsManualSensor;
                aeLock = state.aeLock;
                awbLock = state.awbLock;
                afManual = state.afManual && state.minFocusDistance > 0f;
                torch = state.torch && state.flashAvailable;
                evIndex = state.evIndex;
                iso = state.iso;
                awbMode = state.awbMode;
                targetFps = state.fps;
                exposureNs = state.exposureNs;
                focusDist = state.focusDistance;
                zoom = state.zoom;
            }

            // Exposure (Auto vs Manual ISO + Shutter)
            if (aeManual) {
                b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
                b.set(CaptureRequest.CONTROL_AE_LOCK, false);
                b.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureNs);
                long minFrameDur = 1_000_000_000L / Math.max(1, targetFps);
                b.set(CaptureRequest.SENSOR_FRAME_DURATION, Math.max(exposureNs, minFrameDur));
            } else {
                b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
                if (state.evMin < state.evMax) {
                    b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIndex);
                }
                b.set(CaptureRequest.CONTROL_AE_LOCK, aeLock);
                b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, pickBestFpsRange(targetFps));
            }

            // White Balance
            int safeWb = awbMode;
            boolean wbOk = false;
            int[] availWb;
            synchronized (state) { availWb = state.awbModes; }
            if (availWb != null) {
                for (int m : availWb) {
                    if (m == awbMode) { wbOk = true; break; }
                }
                if (!wbOk && availWb.length > 0) safeWb = availWb[0];
            }
            b.set(CaptureRequest.CONTROL_AWB_MODE, safeWb);
            b.set(CaptureRequest.CONTROL_AWB_LOCK, awbLock);

            // Focus
            if (afManual) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDist);
            } else if (isContinuousAfSupported()) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            } else {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            }

            // Flash / Torch
            boolean hasFlash;
            synchronized (state) { hasFlash = state.flashAvailable; }
            if (hasFlash) {
                b.set(CaptureRequest.FLASH_MODE, torch ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
            }

            // Zoom
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
            } else {
                Rect activeRect = activeCharacteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                if (activeRect != null) {
                    float z = Math.max(1.0f, zoom);
                    int cropW = (int) (activeRect.width() / z);
                    int cropH = (int) (activeRect.height() / z);
                    int cropX = (activeRect.width() - cropW) / 2;
                    int cropY = (activeRect.height() - cropH) / 2;
                    b.set(CaptureRequest.SCALER_CROP_REGION,
                            new Rect(activeRect.left + cropX, activeRect.top + cropY,
                                    activeRect.left + cropX + cropW, activeRect.top + cropY + cropH));
                }
            }

            captureSession.setRepeatingRequest(b.build(), null, bgHandler);
        } catch (Exception e) {
            callback.onError("Control error: " + e.getMessage());
        }
    }

    private void drainEncoderLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        byte[] lastConfig = null;

        while (encodingActive.get()) {
            MediaCodec enc = encoder;
            if (enc == null) break;
            int outIndex;
            try {
                outIndex = enc.dequeueOutputBuffer(info, 15_000);
            } catch (Exception e) {
                break;
            }

            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                continue;
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                try {
                    MediaFormat outFmt = enc.getOutputFormat();
                    ByteBuffer csd0 = outFmt.getByteBuffer("csd-0");
                    ByteBuffer csd1 = outFmt.getByteBuffer("csd-1");
                    if (csd0 != null) {
                        byte[] sps = copyWithStartCode(csd0);
                        byte[] pps = csd1 != null ? copyWithStartCode(csd1) : new byte[0];
                        byte[] combined = new byte[sps.length + pps.length];
                        System.arraycopy(sps, 0, combined, 0, sps.length);
                        System.arraycopy(pps, 0, combined, sps.length, pps.length);
                        lastConfig = combined;
                        netServer.setCodecConfig(combined);
                    }
                } catch (Exception ignored) {
                }
            } else if (outIndex >= 0) {
                try {
                    ByteBuffer outBuf = enc.getOutputBuffer(outIndex);
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        byte[] chunk = new byte[info.size];
                        outBuf.get(chunk);

                        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            lastConfig = ensureAnnexB(chunk);
                            netServer.setCodecConfig(lastConfig);
                        } else {
                            boolean isKey = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                            if (isKey && lastConfig != null) {
                                byte[] withCfg = new byte[lastConfig.length + chunk.length];
                                System.arraycopy(lastConfig, 0, withCfg, 0, lastConfig.length);
                                System.arraycopy(chunk, 0, withCfg, lastConfig.length, chunk.length);
                                netServer.broadcastVideo(withCfg, true);
                            } else {
                                netServer.broadcastVideo(chunk, isKey);
                            }

                            frameCountWindow++;
                            long now = System.currentTimeMillis();
                            long elapsed = now - lastStatsTimeMs;
                            if (elapsed >= 1000) {
                                int encFps = (int) Math.round(frameCountWindow * 1000.0 / elapsed);
                                long bytes = netServer.consumeBytesSent();
                                double mbps = (bytes * 8.0) / (elapsed * 1000.0);
                                frameCountWindow = 0;
                                lastStatsTimeMs = now;
                                callback.onFpsUpdated(encFps, mbps);
                            }
                        }
                    }
                } finally {
                    try { enc.releaseOutputBuffer(outIndex, false); } catch (Exception ignored) {}
                }
            }
        }
    }

    private static byte[] ensureAnnexB(byte[] data) {
        if (data.length >= 4 && data[0] == 0 && data[1] == 0 &&
                ((data[2] == 0 && data[3] == 1) || data[2] == 1)) {
            return data;
        }
        byte[] prefixed = new byte[data.length + 4];
        prefixed[0] = 0;
        prefixed[1] = 0;
        prefixed[2] = 0;
        prefixed[3] = 1;
        System.arraycopy(data, 0, prefixed, 4, data.length);
        return prefixed;
    }

    private static byte[] copyWithStartCode(ByteBuffer buf) {
        ByteBuffer dup = buf.duplicate();
        byte[] data = new byte[dup.remaining()];
        dup.get(data);
        return ensureAnnexB(data);
    }

    private void closeInternal() {
        isOpen.set(false);
        encodingActive.set(false);

        if (captureSession != null) {
            try { captureSession.stopRepeating(); } catch (Exception ignored) {}
            try { captureSession.abortCaptures(); } catch (Exception ignored) {}
            try { captureSession.close(); } catch (Exception ignored) {}
            captureSession = null;
        }
        if (cameraDevice != null) {
            try { cameraDevice.close(); } catch (Exception ignored) {}
            cameraDevice = null;
        }
        if (drainThread != null) {
            try { drainThread.join(1000); } catch (InterruptedException ignored) {}
            drainThread = null;
        }
        if (encoder != null) {
            try { encoder.stop(); } catch (Exception ignored) {}
            try { encoder.release(); } catch (Exception ignored) {}
            encoder = null;
        }
        if (encoderSurface != null) {
            try { encoderSurface.release(); } catch (Exception ignored) {}
            encoderSurface = null;
        }
        if (previewSurface != null) {
            try { previewSurface.release(); } catch (Exception ignored) {}
            previewSurface = null;
        }
    }
}
