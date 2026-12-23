package com.procam.wifi;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class CameraState {
    public static class CameraInfoItem {
        public final String id;
        public final String label;
        public final String facing;
        public final int sensorOrientation;
        public final float focalLength;

        public CameraInfoItem(String id, String label, String facing, int sensorOrientation, float focalLength) {
            this.id = id;
            this.label = label;
            this.facing = facing;
            this.sensorOrientation = sensorOrientation;
            this.focalLength = focalLength;
        }
    }

    // Active camera / stream selection
    public String cameraId = "0";
    public String facing = "back";
    public int sensorOrientation = 90;
    public int videoWidth = 1920;
    public int videoHeight = 1080;
    public int fps = 30;
    public int bitrateMbps = 8;

    // Live camera controls
    public boolean aeManual = false;
    public int evIndex = 0;
    public int iso = 200;
    public long exposureNs = 16_666_666L; // 1/60s default
    public boolean aeLock = false;

    public int awbMode = 1; // CONTROL_AWB_MODE_AUTO
    public boolean awbLock = false;

    public boolean afManual = false;
    public float focusDistance = 0.0f; // 0 = infinity

    public float zoom = 1.0f;
    public boolean torch = false;

    // Transform hints for PC receiver
    public boolean mirror = false;
    public int extraRotate = 0; // 0, 90, 180, 270

    // Capabilities of currently selected lens
    public List<CameraInfoItem> cameras = new ArrayList<>();
    public int evMin = 0;
    public int evMax = 0;
    public float evStep = 0.3333f;
    public boolean supportsManualSensor = false;
    public int isoMin = 100;
    public int isoMax = 3200;
    public long expMinNs = 100_000L;
    public long expMaxNs = 100_000_000L;
    public int[] awbModes = new int[]{1};
    public float minFocusDistance = 0.0f;
    public boolean supportsContinuousAf = true;
    public float zoomMin = 1.0f;
    public float zoomMax = 4.0f;
    public boolean flashAvailable = false;
    public boolean supports60Fps = false;

    public synchronized JSONObject toCapsJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("type", "caps");
            o.put("camera_id", cameraId);
            o.put("facing", facing);
            o.put("sensor_orientation", sensorOrientation);
            o.put("video_width", videoWidth);
            o.put("video_height", videoHeight);
            o.put("fps", fps);
            o.put("bitrate_mbps", bitrateMbps);
            o.put("ev_min", evMin);
            o.put("ev_max", evMax);
            o.put("ev_step", evStep);
            o.put("supports_manual_sensor", supportsManualSensor);
            o.put("iso_min", isoMin);
            o.put("iso_max", isoMax);
            o.put("exp_min_ns", expMinNs);
            o.put("exp_max_ns", expMaxNs);
            o.put("min_focus_distance", minFocusDistance);
            o.put("supports_continuous_af", supportsContinuousAf);
            o.put("zoom_min", zoomMin);
            o.put("zoom_max", zoomMax);
            o.put("flash_available", flashAvailable);
            o.put("supports_60fps", supports60Fps);

            JSONArray wbArr = new JSONArray();
            if (awbModes != null) {
                for (int m : awbModes) wbArr.put(m);
            }
            o.put("awb_modes", wbArr);

            JSONArray camArr = new JSONArray();
            for (CameraInfoItem item : cameras) {
                JSONObject c = new JSONObject();
                c.put("id", item.id);
                c.put("label", item.label);
                c.put("facing", item.facing);
                c.put("sensor_orientation", item.sensorOrientation);
                c.put("focal_length", item.focalLength);
                camArr.put(c);
            }
            o.put("cameras", camArr);
        } catch (JSONException ignored) {
        }
        return o;
    }

    public synchronized JSONObject toStateJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("type", "state");
            o.put("camera_id", cameraId);
            o.put("facing", facing);
            o.put("sensor_orientation", sensorOrientation);
            o.put("video_width", videoWidth);
            o.put("video_height", videoHeight);
            o.put("fps", fps);
            o.put("bitrate_mbps", bitrateMbps);
            o.put("ae_manual", aeManual);
            o.put("ev", evIndex);
            o.put("iso", iso);
            o.put("shutter_ns", exposureNs);
            o.put("ae_lock", aeLock);
            o.put("awb_mode", awbMode);
            o.put("awb_lock", awbLock);
            o.put("af_manual", afManual);
            o.put("focus", focusDistance);
            o.put("zoom", zoom);
            o.put("torch", torch);
            o.put("mirror", mirror);
            o.put("extra_rotate", extraRotate);
        } catch (JSONException ignored) {
        }
        return o;
    }

    public static String awbModeName(int mode) {
        switch (mode) {
            case 0: return "OFF";
            case 1: return "Auto";
            case 2: return "Incandescent";
            case 3: return "Fluorescent";
            case 4: return "Warm Fluor";
            case 5: return "Daylight";
            case 6: return "Cloudy";
            case 7: return "Twilight";
            case 8: return "Shade";
            default: return "WB " + mode;
        }
    }

    public static String formatShutter(long ns) {
        if (ns <= 0) return "Auto";
        if (ns >= 1_000_000_000L) {
            return String.format(java.util.Locale.US, "%.1fs", ns / 1_000_000_000.0);
        }
        long denom = Math.max(1L, Math.round(1_000_000_000.0 / ns));
        return "1/" + denom + "s";
    }
}
