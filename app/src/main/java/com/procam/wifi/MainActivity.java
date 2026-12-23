package com.procam.wifi;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements CameraStreamer.Callback, NetServer.CommandListener {
    private static final int REQ_CAMERA = 101;

    private CameraState state;
    private NetServer netServer;
    private CameraStreamer streamer;

    private TextureView textureView;
    private TextView ipText;
    private TextView statusText;
    private TextView fpsText;
    private View blackoutOverlay;

    private Spinner lensSpinner;
    private Spinner resSpinner;
    private Spinner fpsSpinner;
    private Spinner bitrateSpinner;
    private Spinner wbSpinner;

    private Button aeModeBtn;
    private Button aeLockBtn;
    private Button wbLockBtn;
    private Button afModeBtn;
    private Button torchBtn;
    private Button mirrorBtn;
    private Button rotateBtn;
    private Button blackoutBtn;
    private Button resetBtn;

    private LinearLayout evRow;
    private SeekBar evSeek;
    private TextView evVal;

    private LinearLayout manualAeBox;
    private SeekBar isoSeek;
    private TextView isoVal;
    private SeekBar shutterSeek;
    private TextView shutterVal;

    private LinearLayout focusRow;
    private SeekBar focusSeek;
    private TextView focusVal;

    private SeekBar zoomSeek;
    private TextView zoomVal;

    private boolean updatingUi = false;
    private boolean lensSpinnerReady = false;
    private boolean wbSpinnerReady = false;
    private boolean staticSpinnersReady = false;
    private int[] currentWbValues = new int[]{1};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        state = new CameraState();
        netServer = new NetServer(this);

        buildUi();

        streamer = new CameraStreamer(this, textureView, state, netServer, this);
        setupStaticSpinners();
        populateLensSpinner();

        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                if (hasCameraPermission()) {
                    streamer.start();
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                if (streamer != null) streamer.updateTextureTransform(width, height);
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateIpLabel();
        netServer.start();
        if (!hasCameraPermission()) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        } else if (textureView.isAvailable()) {
            streamer.start();
        }
    }

    @Override
    protected void onPause() {
        if (streamer != null) streamer.stop();
        if (netServer != null) netServer.stop();
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (textureView.isAvailable()) streamer.start();
        } else {
            Toast.makeText(this, "Camera permission zaroori hai.", Toast.LENGTH_LONG).show();
        }
    }

    private boolean hasCameraPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundBg(int color, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private Button makeBtn(String text, int bgColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(11.5f);
        b.setTextColor(Color.WHITE);
        b.setTypeface(null, Typeface.BOLD);
        b.setBackground(roundBg(bgColor, 8));
        b.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout makeRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        row.setLayoutParams(lp);
        return row;
    }

    private Spinner makeSpinner() {
        Spinner s = new Spinner(this);
        s.setBackground(roundBg(Color.parseColor("#233042"), 8));
        s.setPadding(dp(6), dp(2), dp(6), dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        s.setLayoutParams(lp);
        return s;
    }

    private TextView makeLabel(String text, int widthDp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#C7D2DE"));
        tv.setTextSize(12f);
        if (widthDp > 0) {
            tv.setLayoutParams(new LinearLayout.LayoutParams(dp(widthDp), ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return tv;
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout mainCol = new LinearLayout(this);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        root.addView(mainCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top Preview Area
        FrameLayout previewBox = new FrameLayout(this);
        previewBox.setBackgroundColor(Color.BLACK);
        mainCol.addView(previewBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.05f));

        textureView = new TextureView(this);
        previewBox.addView(textureView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top HUD Overlay
        LinearLayout hud = new LinearLayout(this);
        hud.setOrientation(LinearLayout.VERTICAL);
        hud.setPadding(dp(10), dp(10), dp(10), dp(8));
        hud.setBackgroundColor(Color.parseColor("#990B0F14"));
        previewBox.addView(hud, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        ipText = new TextView(this);
        ipText.setTextColor(Color.parseColor("#7CE8A5"));
        ipText.setTextSize(13f);
        ipText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        hud.addView(ipText);

        LinearLayout hudRow2 = new LinearLayout(this);
        hudRow2.setOrientation(LinearLayout.HORIZONTAL);
        statusText = new TextView(this);
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(11.5f);
        statusText.setText("Starting...");
        hudRow2.addView(statusText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        fpsText = new TextView(this);
        fpsText.setTextColor(Color.parseColor("#FFD166"));
        fpsText.setTextSize(11.5f);
        fpsText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        fpsText.setText("-- fps");
        hudRow2.addView(fpsText);
        hud.addView(hudRow2);

        // Scrollable Control Panel
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0F1620"));
        mainCol.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(8), dp(10), dp(18));
        scroll.addView(panel);

        // Row 1: Lens + Resolution
        LinearLayout r1 = makeRow();
        lensSpinner = makeSpinner();
        resSpinner = makeSpinner();
        r1.addView(lensSpinner);
        r1.addView(resSpinner);
        panel.addView(r1);

        // Row 2: FPS + Bitrate + White Balance
        LinearLayout r2 = makeRow();
        fpsSpinner = makeSpinner();
        bitrateSpinner = makeSpinner();
        wbSpinner = makeSpinner();
        r2.addView(fpsSpinner);
        r2.addView(bitrateSpinner);
        r2.addView(wbSpinner);
        panel.addView(r2);

        // Row 3: Quick toggle buttons
        LinearLayout r3 = makeRow();
        aeModeBtn = makeBtn("AE: Auto", Color.parseColor("#1E88E5"));
        aeLockBtn = makeBtn("AE Lock", Color.parseColor("#2A3646"));
        wbLockBtn = makeBtn("WB Lock", Color.parseColor("#2A3646"));
        afModeBtn = makeBtn("AF: Auto", Color.parseColor("#1E88E5"));
        r3.addView(aeModeBtn);
        r3.addView(aeLockBtn);
        r3.addView(wbLockBtn);
        r3.addView(afModeBtn);
        panel.addView(r3);

        // Row 4: Utility buttons
        LinearLayout r4 = makeRow();
        torchBtn = makeBtn("Flash: OFF", Color.parseColor("#2A3646"));
        mirrorBtn = makeBtn("Mirror: OFF", Color.parseColor("#2A3646"));
        rotateBtn = makeBtn("Rot: 0°", Color.parseColor("#2A3646"));
        blackoutBtn = makeBtn("Screen Off", Color.parseColor("#37474F"));
        resetBtn = makeBtn("Auto All", Color.parseColor("#6A1B9A"));
        r4.addView(torchBtn);
        r4.addView(mirrorBtn);
        r4.addView(rotateBtn);
        r4.addView(blackoutBtn);
        r4.addView(resetBtn);
        panel.addView(r4);

        // EV slider (visible in Auto AE)
        evRow = makeRow();
        evRow.addView(makeLabel("EV", 54));
        evSeek = new SeekBar(this);
        evRow.addView(evSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        evVal = makeLabel("0.0", 58);
        evVal.setGravity(Gravity.END);
        evVal.setTextColor(Color.WHITE);
        evRow.addView(evVal);
        panel.addView(evRow);

        // Manual ISO + Shutter (visible in Manual AE)
        manualAeBox = new LinearLayout(this);
        manualAeBox.setOrientation(LinearLayout.VERTICAL);
        manualAeBox.setVisibility(View.GONE);

        LinearLayout isoRow = makeRow();
        isoRow.addView(makeLabel("ISO", 54));
        isoSeek = new SeekBar(this);
        isoSeek.setMax(1000);
        isoRow.addView(isoSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        isoVal = makeLabel("200", 58);
        isoVal.setGravity(Gravity.END);
        isoVal.setTextColor(Color.WHITE);
        isoRow.addView(isoVal);
        manualAeBox.addView(isoRow);

        LinearLayout shRow = makeRow();
        shRow.addView(makeLabel("Shutter", 54));
        shutterSeek = new SeekBar(this);
        shutterSeek.setMax(1000);
        shRow.addView(shutterSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        shutterVal = makeLabel("1/60s", 58);
        shutterVal.setGravity(Gravity.END);
        shutterVal.setTextColor(Color.WHITE);
        shRow.addView(shutterVal);
        manualAeBox.addView(shRow);
        panel.addView(manualAeBox);

        // Manual Focus slider (visible in Manual AF)
        focusRow = makeRow();
        focusRow.setVisibility(View.GONE);
        focusRow.addView(makeLabel("Focus", 54));
        focusSeek = new SeekBar(this);
        focusSeek.setMax(1000);
        focusRow.addView(focusSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        focusVal = makeLabel("Inf", 58);
        focusVal.setGravity(Gravity.END);
        focusVal.setTextColor(Color.WHITE);
        focusRow.addView(focusVal);
        panel.addView(focusRow);

        // Zoom slider
        LinearLayout zoomRow = makeRow();
        zoomRow.addView(makeLabel("Zoom", 54));
        zoomSeek = new SeekBar(this);
        zoomSeek.setMax(1000);
        zoomRow.addView(zoomSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        zoomVal = makeLabel("1.0x", 58);
        zoomVal.setGravity(Gravity.END);
        zoomVal.setTextColor(Color.WHITE);
        zoomRow.addView(zoomVal);
        panel.addView(zoomRow);

        // AMOLED Blackout Overlay
        blackoutOverlay = new LinearLayout(this);
        ((LinearLayout) blackoutOverlay).setOrientation(LinearLayout.VERTICAL);
        ((LinearLayout) blackoutOverlay).setGravity(Gravity.CENTER);
        blackoutOverlay.setBackgroundColor(Color.BLACK);
        blackoutOverlay.setVisibility(View.GONE);
        TextView bt = new TextView(this);
        bt.setText("ProCam Live Active\nTap anywhere to show screen");
        bt.setTextColor(Color.parseColor("#556677"));
        bt.setGravity(Gravity.CENTER);
        bt.setTextSize(15f);
        ((LinearLayout) blackoutOverlay).addView(bt);
        root.addView(blackoutOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        wireListeners();
    }

    private void setupStaticSpinners() {
        String[] resLabels = new String[]{"1080p (1920x1080)", "720p (1280x720)"};
        resSpinner.setAdapter(makeDarkAdapter(resLabels));

        String[] fpsLabels = new String[]{"30 FPS", "60 FPS"};
        fpsSpinner.setAdapter(makeDarkAdapter(fpsLabels));

        String[] brLabels = new String[]{"4 Mbps", "6 Mbps", "8 Mbps", "12 Mbps", "16 Mbps"};
        bitrateSpinner.setAdapter(makeDarkAdapter(brLabels));
        bitrateSpinner.setSelection(2); // 8 Mbps default
        bitrateSpinner.post(() -> staticSpinnersReady = true);
    }

    private ArrayAdapter<String> makeDarkAdapter(String[] items) {
        return new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(11.5f);
                return tv;
            }
            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getDropDownView(position, convertView, parent);
                tv.setBackgroundColor(Color.parseColor("#1B2430"));
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(13f);
                return tv;
            }
        };
    }

    private void populateLensSpinner() {
        List<String> labels = new ArrayList<>();
        int sel = 0;
        synchronized (state) {
            for (int i = 0; i < state.cameras.size(); i++) {
                CameraState.CameraInfoItem item = state.cameras.get(i);
                labels.add(item.label);
                if (item.id.equals(state.cameraId)) sel = i;
            }
        }
        if (labels.isEmpty()) labels.add("Camera 0");
        lensSpinnerReady = false;
        lensSpinner.setAdapter(makeDarkAdapter(labels.toArray(new String[0])));
        lensSpinner.setSelection(sel);
        lensSpinner.post(() -> lensSpinnerReady = true);
    }

    private void populateWbSpinner() {
        int[] modes;
        int current;
        synchronized (state) {
            modes = state.awbModes != null ? state.awbModes : new int[]{1};
            current = state.awbMode;
        }
        currentWbValues = modes;
        String[] labels = new String[modes.length];
        int sel = 0;
        for (int i = 0; i < modes.length; i++) {
            labels[i] = CameraState.awbModeName(modes[i]);
            if (modes[i] == current) sel = i;
        }
        wbSpinnerReady = false;
        wbSpinner.setAdapter(makeDarkAdapter(labels));
        wbSpinner.setSelection(sel);
        wbSpinner.post(() -> wbSpinnerReady = true);
    }

    private void wireListeners() {
        lensSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (!lensSpinnerReady || updatingUi) return;
                synchronized (state) {
                    if (pos >= 0 && pos < state.cameras.size()) {
                        String newId = state.cameras.get(pos).id;
                        if (!newId.equals(state.cameraId)) {
                            state.cameraId = newId;
                            state.torch = false;
                            streamer.restart();
                            broadcastState();
                        }
                    }
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        resSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (!staticSpinnersReady || updatingUi) return;
                int w = (pos == 0) ? 1920 : 1280;
                int h = (pos == 0) ? 1080 : 720;
                boolean changed = false;
                synchronized (state) {
                    if (state.videoWidth != w || state.videoHeight != h) {
                        state.videoWidth = w;
                        state.videoHeight = h;
                        changed = true;
                    }
                }
                if (changed) {
                    streamer.restart();
                    broadcastState();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        fpsSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (!staticSpinnersReady || updatingUi) return;
                int fps = (pos == 0) ? 30 : 60;
                boolean changed = false;
                synchronized (state) {
                    if (fps == 60 && !state.supports60Fps) {
                        Toast.makeText(MainActivity.this, "Yeh lens 60 FPS support nahi karta", Toast.LENGTH_SHORT).show();
                        fps = 30;
                        updatingUi = true;
                        fpsSpinner.setSelection(0);
                        updatingUi = false;
                    }
                    if (state.fps != fps) {
                        state.fps = fps;
                        changed = true;
                    }
                }
                if (changed) {
                    streamer.restart();
                    broadcastState();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        bitrateSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (!staticSpinnersReady || updatingUi) return;
                int[] brs = new int[]{4, 6, 8, 12, 16};
                int newBr = brs[Math.max(0, Math.min(pos, brs.length - 1))];
                boolean changed = false;
                synchronized (state) {
                    if (state.bitrateMbps != newBr) {
                        state.bitrateMbps = newBr;
                        changed = true;
                    }
                }
                if (changed) {
                    streamer.restart();
                    broadcastState();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        wbSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (!wbSpinnerReady || updatingUi) return;
                if (pos >= 0 && pos < currentWbValues.length) {
                    synchronized (state) { state.awbMode = currentWbValues[pos]; }
                    streamer.applyLiveControls();
                    broadcastState();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        aeModeBtn.setOnClickListener(v -> {
            synchronized (state) {
                if (!state.supportsManualSensor) {
                    Toast.makeText(this, "Manual ISO/Shutter is lens par available nahi hai", Toast.LENGTH_SHORT).show();
                    return;
                }
                state.aeManual = !state.aeManual;
            }
            syncUiFromState();
            streamer.applyLiveControls();
            broadcastState();
        });

        aeLockBtn.setOnClickListener(v -> {
            synchronized (state) { state.aeLock = !state.aeLock; }
            syncUiFromState();
            streamer.applyLiveControls();
            broadcastState();
        });

        wbLockBtn.setOnClickListener(v -> {
            synchronized (state) { state.awbLock = !state.awbLock; }
            syncUiFromState();
            streamer.applyLiveControls();
            broadcastState();
        });

        afModeBtn.setOnClickListener(v -> {
            synchronized (state) {
                if (state.minFocusDistance <= 0f) {
                    Toast.makeText(this, "Fixed focus lens (manual focus nahi hai)", Toast.LENGTH_SHORT).show();
                    return;
                }
                state.afManual = !state.afManual;
            }
            syncUiFromState();
            streamer.applyLiveControls();
            broadcastState();
        });

        torchBtn.setOnClickListener(v -> {
            synchronized (state) {
                if (!state.flashAvailable) {
                    Toast.makeText(this, "Flash is camera par available nahi hai", Toast.LENGTH_SHORT).show();
                    return;
                }
                state.torch = !state.torch;
            }
            syncUiFromState();
            streamer.applyLiveControls();
            broadcastState();
        });

        mirrorBtn.setOnClickListener(v -> {
            synchronized (state) { state.mirror = !state.mirror; }
            syncUiFromState();
            broadcastState();
        });

        rotateBtn.setOnClickListener(v -> {
            synchronized (state) { state.extraRotate = (state.extraRotate + 90) % 360; }
            syncUiFromState();
            broadcastState();
        });

        blackoutBtn.setOnClickListener(v -> blackoutOverlay.setVisibility(View.VISIBLE));
        blackoutOverlay.setOnClickListener(v -> blackoutOverlay.setVisibility(View.GONE));

        resetBtn.setOnClickListener(v -> {
            resetToAuto();
            syncUiFromState();
            streamer.applyLiveControls();
            broadcastState();
        });

        evSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser || updatingUi) return;
                synchronized (state) {
                    state.evIndex = state.evMin + progress;
                    evVal.setText(String.format(Locale.US, "%+.1f", state.evIndex * state.evStep));
                }
                streamer.applyLiveControls();
                broadcastState();
            }
        });

        isoSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser || updatingUi) return;
                synchronized (state) {
                    int maxCap = Math.min(state.isoMax, 6400);
                    state.iso = state.isoMin + Math.round((maxCap - state.isoMin) * (progress / 1000f));
                    isoVal.setText(String.valueOf(state.iso));
                }
                streamer.applyLiveControls();
                broadcastState();
            }
        });

        shutterSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser || updatingUi) return;
                synchronized (state) {
                    double minNs = Math.max(10_000.0, state.expMinNs);
                    double maxNs = Math.min(100_000_000.0, Math.max(minNs * 2.0, state.expMaxNs));
                    double ratio = maxNs / minNs;
                    state.exposureNs = Math.round(minNs * Math.pow(ratio, progress / 1000.0));
                    shutterVal.setText(CameraState.formatShutter(state.exposureNs));
                }
                streamer.applyLiveControls();
                broadcastState();
            }
        });

        focusSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser || updatingUi) return;
                synchronized (state) {
                    state.focusDistance = state.minFocusDistance * (progress / 1000f);
                    focusVal.setText(progress < 20 ? "Inf" : String.format(Locale.US, "%.1f", state.focusDistance));
                }
                streamer.applyLiveControls();
                broadcastState();
            }
        });

        zoomSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser || updatingUi) return;
                synchronized (state) {
                    float maxCap = Math.min(state.zoomMax, 8.0f);
                    state.zoom = state.zoomMin + (maxCap - state.zoomMin) * (progress / 1000f);
                    zoomVal.setText(String.format(Locale.US, "%.1fx", state.zoom));
                }
                streamer.applyLiveControls();
                broadcastState();
            }
        });
    }

    private void resetToAuto() {
        synchronized (state) {
            state.aeManual = false;
            state.evIndex = 0;
            state.aeLock = false;
            state.awbMode = 1;
            state.awbLock = false;
            state.afManual = false;
            state.focusDistance = 0f;
            state.zoom = 1.0f;
            state.torch = false;
        }
    }

    private void syncUiFromState() {
        runOnUiThread(() -> {
            updatingUi = true;
            try {
                synchronized (state) {
                    // Buttons
                    aeModeBtn.setText(state.aeManual ? "AE: Manual" : "AE: Auto");
                    aeModeBtn.setBackground(roundBg(Color.parseColor(state.aeManual ? "#E67E22" : "#1E88E5"), 8));

                    aeLockBtn.setText(state.aeLock ? "AE: LOCK" : "AE Lock");
                    aeLockBtn.setBackground(roundBg(Color.parseColor(state.aeLock ? "#27AE60" : "#2A3646"), 8));

                    wbLockBtn.setText(state.awbLock ? "WB: LOCK" : "WB Lock");
                    wbLockBtn.setBackground(roundBg(Color.parseColor(state.awbLock ? "#27AE60" : "#2A3646"), 8));

                    afModeBtn.setText(state.afManual ? "AF: Manual" : "AF: Auto");
                    afModeBtn.setBackground(roundBg(Color.parseColor(state.afManual ? "#E67E22" : "#1E88E5"), 8));

                    torchBtn.setText(state.torch ? "Flash: ON" : "Flash: OFF");
                    torchBtn.setBackground(roundBg(Color.parseColor(state.torch ? "#F39C12" : "#2A3646"), 8));
                    torchBtn.setEnabled(state.flashAvailable);
                    torchBtn.setAlpha(state.flashAvailable ? 1.0f : 0.45f);

                    mirrorBtn.setText(state.mirror ? "Mirror: ON" : "Mirror: OFF");
                    mirrorBtn.setBackground(roundBg(Color.parseColor(state.mirror ? "#27AE60" : "#2A3646"), 8));

                    rotateBtn.setText("Rot: " + state.extraRotate + "°");

                    // Visibility
                    evRow.setVisibility(state.aeManual ? View.GONE : View.VISIBLE);
                    manualAeBox.setVisibility(state.aeManual ? View.VISIBLE : View.GONE);
                    focusRow.setVisibility(state.afManual ? View.VISIBLE : View.GONE);

                    // EV
                    int evSpan = Math.max(0, state.evMax - state.evMin);
                    evSeek.setMax(evSpan);
                    evSeek.setProgress(Math.max(0, Math.min(evSpan, state.evIndex - state.evMin)));
                    evVal.setText(String.format(Locale.US, "%+.1f", state.evIndex * state.evStep));

                    // ISO
                    int maxCapIso = Math.min(state.isoMax, 6400);
                    int isoProg = Math.round(((float) (state.iso - state.isoMin) / Math.max(1, maxCapIso - state.isoMin)) * 1000f);
                    isoSeek.setProgress(Math.max(0, Math.min(1000, isoProg)));
                    isoVal.setText(String.valueOf(state.iso));

                    // Shutter (log scale)
                    double minNs = Math.max(10_000.0, state.expMinNs);
                    double maxNs = Math.min(100_000_000.0, Math.max(minNs * 2.0, state.expMaxNs));
                    double clampedNs = Math.max(minNs, Math.min(maxNs, state.exposureNs));
                    int shProg = (int) Math.round((Math.log(clampedNs / minNs) / Math.log(maxNs / minNs)) * 1000.0);
                    shutterSeek.setProgress(Math.max(0, Math.min(1000, shProg)));
                    shutterVal.setText(CameraState.formatShutter(state.exposureNs));

                    // Focus
                    if (state.minFocusDistance > 0f) {
                        int fProg = Math.round((state.focusDistance / state.minFocusDistance) * 1000f);
                        focusSeek.setProgress(Math.max(0, Math.min(1000, fProg)));
                        focusVal.setText(fProg < 20 ? "Inf" : String.format(Locale.US, "%.1f", state.focusDistance));
                    }

                    // Zoom
                    float maxCapZoom = Math.min(state.zoomMax, 8.0f);
                    int zProg = Math.round(((state.zoom - state.zoomMin) / Math.max(0.1f, maxCapZoom - state.zoomMin)) * 1000f);
                    zoomSeek.setProgress(Math.max(0, Math.min(1000, zProg)));
                    zoomVal.setText(String.format(Locale.US, "%.1fx", state.zoom));

                    // Spinners match
                    for (int i = 0; i < currentWbValues.length; i++) {
                        if (currentWbValues[i] == state.awbMode) {
                            wbSpinner.setSelection(i);
                            break;
                        }
                    }
                    for (int i = 0; i < state.cameras.size(); i++) {
                        if (state.cameras.get(i).id.equals(state.cameraId)) {
                            lensSpinner.setSelection(i);
                            break;
                        }
                    }
                    resSpinner.setSelection(state.videoWidth >= 1920 ? 0 : 1);
                    fpsSpinner.setSelection(state.fps >= 60 ? 1 : 0);
                    int[] brOpts = new int[]{4, 6, 8, 12, 16};
                    for (int i = 0; i < brOpts.length; i++) {
                        if (brOpts[i] == state.bitrateMbps) {
                            bitrateSpinner.setSelection(i);
                            break;
                        }
                    }
                }
            } finally {
                updatingUi = false;
            }
        });
    }

    private void updateIpLabel() {
        String ip = NetServer.getLocalIpv4Address();
        int vc = netServer.getVideoClientCount();
        int cc = netServer.getControlClientCount();
        ipText.setText("IP: " + ip + "  |  V:" + NetServer.VIDEO_PORT + " C:" + NetServer.CONTROL_PORT
                + "  [PC V=" + vc + " C=" + cc + "]");
    }

    private void broadcastState() {
        netServer.broadcastJson(state.toStateJson());
    }

    // ---- CameraStreamer.Callback ----
    @Override
    public void onStatus(String message) {
        runOnUiThread(() -> statusText.setText(message));
    }

    @Override
    public void onCapabilitiesUpdated() {
        runOnUiThread(() -> {
            populateWbSpinner();
            syncUiFromState();
        });
        netServer.broadcastJson(state.toCapsJson());
        netServer.broadcastJson(state.toStateJson());
    }

    @Override
    public void onFpsUpdated(int encodedFps, double mbps) {
        runOnUiThread(() -> fpsText.setText(String.format(Locale.US, "%d fps · %.1f Mbps", encodedFps, mbps)));
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> {
            statusText.setText("ERR: " + message);
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        });
    }

    // ---- NetServer.CommandListener ----
    @Override
    public void onCommand(JSONObject cmd) {
        String type = cmd.optString("cmd", "");
        try {
            switch (type) {
                case "get_caps":
                    netServer.broadcastJson(state.toCapsJson());
                    break;
                case "get_state":
                    netServer.broadcastJson(state.toStateJson());
                    break;
                case "keyframe":
                    streamer.requestKeyFrame();
                    break;
                case "reset_auto":
                    resetToAuto();
                    syncUiFromState();
                    streamer.applyLiveControls();
                    broadcastState();
                    break;
                case "switch_camera": {
                    String newId = cmd.optString("camera_id", "");
                    if (!newId.isEmpty()) {
                        synchronized (state) {
                            state.cameraId = newId;
                            state.torch = false;
                        }
                        streamer.restart();
                        syncUiFromState();
                        broadcastState();
                    }
                    break;
                }
                case "set_video": {
                    boolean changed = false;
                    synchronized (state) {
                        if (cmd.has("width") && cmd.has("height")) {
                            int nw = cmd.optInt("width", state.videoWidth);
                            int nh = cmd.optInt("height", state.videoHeight);
                            if (nw != state.videoWidth || nh != state.videoHeight) {
                                state.videoWidth = nw;
                                state.videoHeight = nh;
                                changed = true;
                            }
                        }
                        if (cmd.has("fps")) {
                            int nf = cmd.optInt("fps", state.fps);
                            if (nf == 60 && !state.supports60Fps) nf = 30;
                            if (nf != state.fps) {
                                state.fps = nf;
                                changed = true;
                            }
                        }
                        if (cmd.has("bitrate_mbps")) {
                            int nb = Math.max(2, Math.min(20, cmd.optInt("bitrate_mbps", state.bitrateMbps)));
                            if (nb != state.bitrateMbps) {
                                state.bitrateMbps = nb;
                                changed = true;
                            }
                        }
                    }
                    if (changed) streamer.restart();
                    broadcastState();
                    break;
                }
                case "set": {
                    synchronized (state) {
                        if (cmd.has("ae_manual") && state.supportsManualSensor) {
                            state.aeManual = cmd.optBoolean("ae_manual", state.aeManual);
                        }
                        if (cmd.has("ev")) {
                            int ev = cmd.optInt("ev", state.evIndex);
                            state.evIndex = Math.max(state.evMin, Math.min(state.evMax, ev));
                        }
                        if (cmd.has("iso")) {
                            int iso = cmd.optInt("iso", state.iso);
                            state.iso = Math.max(state.isoMin, Math.min(state.isoMax, iso));
                        }
                        if (cmd.has("shutter_ns")) {
                            long ns = cmd.optLong("shutter_ns", state.exposureNs);
                            state.exposureNs = Math.max(state.expMinNs, Math.min(state.expMaxNs, ns));
                        }
                        if (cmd.has("ae_lock")) state.aeLock = cmd.optBoolean("ae_lock", state.aeLock);
                        if (cmd.has("awb_mode")) state.awbMode = cmd.optInt("awb_mode", state.awbMode);
                        if (cmd.has("awb_lock")) state.awbLock = cmd.optBoolean("awb_lock", state.awbLock);
                        if (cmd.has("af_manual") && state.minFocusDistance > 0f) {
                            state.afManual = cmd.optBoolean("af_manual", state.afManual);
                        }
                        if (cmd.has("focus") && state.minFocusDistance > 0f) {
                            float f = (float) cmd.optDouble("focus", state.focusDistance);
                            state.focusDistance = Math.max(0f, Math.min(state.minFocusDistance, f));
                        }
                        if (cmd.has("zoom")) {
                            float z = (float) cmd.optDouble("zoom", state.zoom);
                            state.zoom = Math.max(state.zoomMin, Math.min(state.zoomMax, z));
                        }
                        if (cmd.has("torch") && state.flashAvailable) {
                            state.torch = cmd.optBoolean("torch", state.torch);
                        }
                        if (cmd.has("mirror")) state.mirror = cmd.optBoolean("mirror", state.mirror);
                        if (cmd.has("extra_rotate")) {
                            int rot = cmd.optInt("extra_rotate", state.extraRotate) % 360;
                            if (rot == 0 || rot == 90 || rot == 180 || rot == 270) {
                                state.extraRotate = rot;
                            }
                        }
                    }
                    syncUiFromState();
                    streamer.applyLiveControls();
                    broadcastState();
                    break;
                }
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onRequestKeyFrame() {
        if (streamer != null) streamer.requestKeyFrame();
    }

    @Override
    public void onClientsChanged(int videoClients, int controlClients) {
        runOnUiThread(this::updateIpLabel);
    }

    @Override
    public JSONObject onGetCaps() {
        return state.toCapsJson();
    }

    @Override
    public JSONObject onGetState() {
        return state.toStateJson();
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar seekBar) {}
        @Override public void onStopTrackingTouch(SeekBar seekBar) {}
    }
}
