/*
 * Copyright 2024 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modified 2026 for FaceTiles Pointer.
 */

package com.google.projectgameface;

import static java.lang.Math.max;
import static java.lang.Math.round;

import android.accessibilityservice.AccessibilityService;
import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Point;
import android.os.Build.VERSION;
import android.os.Build.VERSION_CODES;
import android.os.Handler;
import android.os.Message;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.NonNull;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The cursor service of GameFace app. */
@SuppressLint("UnprotectedReceiver") // All of the broadcasts can only be sent by system.
public class CursorAccessibilityService extends AccessibilityService implements LifecycleOwner {
    private static final String TAG = "CursorAccessibilityService";

    /** Limit UI update rate to 60 fps */
    public static final int UI_UPDATE = 16;

    /** Limit the FaceLandmark detect rate. */
    private static final int MIN_PROCESS = 30;




    private static final int IMAGE_ANALYZER_WIDTH = 300;
    private static final int IMAGE_ANALYZER_HEIGHT = 400;
    ServiceUiManager serviceUiManager;
    public CursorController cursorController;
    private FaceLandmarkerHelper facelandmarkerHelper;
    public WindowManager windowManager;
    private Handler tickFunctionHandler;
    public Point screenSize;

    private ProcessCameraProvider cameraProvider;

    /** Blocking ML operations are performed using this executor */
    private ExecutorService backgroundExecutor;

    private LifecycleRegistry lifecycleRegistry;
    private ListenableFuture<ProcessCameraProvider> cameraProviderFuture;
    private long lastSendMessage = 0;
    private BroadcastReceiver changeServiceStateReceiver;
    private BroadcastReceiver requestServiceStateReceiver;
    private BroadcastReceiver loadSharedConfigBasicReceiver;
    private BroadcastReceiver loadSharedConfigGestureReceiver;
    private BroadcastReceiver enableScorePreviewReceiver;

    /** This is state of cursor. */
    public enum ServiceState {
        ENABLE,
        DISABLE,
        /** User cannot move cursor but can still perform event from face gesture. */
        PAUSE,
        /**
         * For user to see themself in config page. Remove buttons and make camera feed static.
         */
        GLOBAL_STICK
    }

    private ServiceState serviceState = ServiceState.DISABLE;

    /** The setting app may request the float blendshape score. */
    private String requestedScoreBlendshapeName = "";

    /** Should we send blendshape score to front-end or not. */
    private boolean shouldSendScore = false;

    // ---- FaceTiles Pointer additions ----
    private SimpleConfig simple;
    private int simpleReloadTicks = 0;
    private long shutSince = 0;
    private boolean blinkFired = false;
    private long winkSince = 0;
    private boolean winkFired = false;
    private float dwellX = 0f;
    private float dwellY = 0f;
    private long dwellSince = 0;
    private boolean dwellArmed = false;
    private boolean dwellInit = false;
    private float dwellRadiusPx = 60f;

    // Set centre / calibrate requests from the settings screen.
    private BroadcastReceiver simpleReceiver;

    // Sticky hover.
    private android.os.HandlerThread stickThread;
    private Handler stickHandler;
    private volatile android.graphics.Rect stickTarget = null;
    private volatile boolean stickBusy = false;
    private long stickLastLookup = 0;
    private int stickLookX = -9999;
    private int stickLookY = -9999;
    private android.graphics.Rect lastStuck = null;
    private long stuckUntil = 0;

    // Calibration.
    private static final int CAL_READY_MS = 1800;
    private static final int CAL_SAMPLE_MS = 1500;
    private int calStep = -1;
    private long calStepStart = 0;
    private boolean calEyes = false;
    private final float[][] calPoint = new float[5][2];
    private float calSumX = 0f;
    private float calSumY = 0f;
    private int calCount = 0;
    private String calDoneMsg = "";

    /** Paused by a helper's finger on the camera picture: only that button starts it again. */
    private boolean helperPaused = false;
    private long calLostSince = 0;

    @SuppressLint({"UnspecifiedRegisterReceiverFlag", "ObsoleteSdkInt"})
    private void defineAndRegisterBroadcastMessageReceivers() {

        // Initialize the broadcast receiver
        loadSharedConfigBasicReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String configName = intent.getStringExtra("configName");
                    cursorController.cursorMovementConfig.updateOneConfigFromSharedPreference(configName);
                }
            };

        loadSharedConfigGestureReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String configName = intent.getStringExtra("configName");
                    cursorController.blendshapeEventTriggerConfig.updateOneConfigFromSharedPreference(
                        configName);
                }
            };

        changeServiceStateReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    int receivedEnumValue = intent.getIntExtra("state", -1);
                    Log.i(TAG, "changeServiceStateReceiver: " + ServiceState.values()[receivedEnumValue]);

                    // Target state to be changing.
                    switch (ServiceState.values()[receivedEnumValue]) {
                        case ENABLE:
                            // A paused pointer stays paused; only its own pause controls start it.
                            if (serviceState != ServiceState.PAUSE) {
                                enableService();
                            }
                            break;
                        case DISABLE:
                            disableService();
                            break;
                        case PAUSE:
                            togglePause();
                            break;
                        case GLOBAL_STICK:
                            enterGlobalStickState();
                            break;
                    }
                }
            };

        requestServiceStateReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String state = intent.getStringExtra("state");
                    sendBroadcastServiceState(state);
                }
            };

        enableScorePreviewReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    shouldSendScore = intent.getBooleanExtra("enable", false);
                    requestedScoreBlendshapeName = intent.getStringExtra("blendshapesName");
                }
            };

        if (VERSION.SDK_INT >= VERSION_CODES.TIRAMISU) {
            registerReceiver(
                changeServiceStateReceiver, new IntentFilter("ftp.CHANGE_SERVICE_STATE"), RECEIVER_NOT_EXPORTED);
            registerReceiver(
                requestServiceStateReceiver,
                new IntentFilter("ftp.REQUEST_SERVICE_STATE"),
                RECEIVER_NOT_EXPORTED);
            registerReceiver(
                loadSharedConfigBasicReceiver,
                new IntentFilter("ftp.LOAD_SHARED_CONFIG_BASIC"),
                RECEIVER_NOT_EXPORTED);
            registerReceiver(
                loadSharedConfigGestureReceiver,
                new IntentFilter("ftp.LOAD_SHARED_CONFIG_GESTURE"),
                RECEIVER_NOT_EXPORTED);
            registerReceiver(
                enableScorePreviewReceiver, new IntentFilter("ftp.ENABLE_SCORE_PREVIEW"), RECEIVER_NOT_EXPORTED);
            registerReceiver(
                serviceUiManager.flyInWindowReceiver,
                new IntentFilter("ftp.FLY_IN_FLOAT_WINDOW"),
                RECEIVER_NOT_EXPORTED);
            registerReceiver(
                serviceUiManager.flyOutWindowReceiver,
                new IntentFilter("ftp.FLY_OUT_FLOAT_WINDOW"),
                RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(changeServiceStateReceiver, new IntentFilter("ftp.CHANGE_SERVICE_STATE"));
            registerReceiver(requestServiceStateReceiver, new IntentFilter("ftp.REQUEST_SERVICE_STATE"));
            registerReceiver(loadSharedConfigBasicReceiver, new IntentFilter("ftp.LOAD_SHARED_CONFIG_BASIC"));
            registerReceiver(
                loadSharedConfigGestureReceiver, new IntentFilter("ftp.LOAD_SHARED_CONFIG_GESTURE"));
            registerReceiver(enableScorePreviewReceiver, new IntentFilter("ftp.ENABLE_SCORE_PREVIEW"));
            registerReceiver(
                serviceUiManager.flyInWindowReceiver, new IntentFilter("ftp.FLY_IN_FLOAT_WINDOW"));
            registerReceiver(
                serviceUiManager.flyOutWindowReceiver, new IntentFilter("ftp.FLY_OUT_FLOAT_WINDOW"));
        }
    }

    /** Get current service state. */
    public ServiceState getServiceState() {
        return serviceState;
    }

    /**
     * One-time service setup. This will run immediately after user toggle grant Accessibility
     *
     * <p>permission.
     */
    @SuppressLint("ClickableViewAccessibility")
    @Override
    public void onCreate() {
        super.onCreate();
        Log.d(TAG, "onCreate");
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);

        windowManager = ContextCompat.getSystemService(this, WindowManager.class);

        cursorController = new CursorController(this);
        simple = new SimpleConfig(this);
        cursorController.simple = simple;
        stickThread = new android.os.HandlerThread("ftpSticky");
        stickThread.start();
        stickHandler = new Handler(stickThread.getLooper());
        dwellRadiusPx = 28f * getResources().getDisplayMetrics().density;
        serviceUiManager = new ServiceUiManager(this, windowManager);

        screenSize = new Point();
        windowManager.getDefaultDisplay().getRealSize(screenSize);

        lifecycleRegistry = new LifecycleRegistry(this::getLifecycle);
        lifecycleRegistry.setCurrentState(Lifecycle.State.CREATED);
        lifecycleRegistry.setCurrentState(Lifecycle.State.STARTED);

        defineAndRegisterBroadcastMessageReceivers();
        simpleReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if ("ftp.SET_CENTRE".equals(intent.getAction())) {
                        setCentre();
                    } else if ("ftp.CALIBRATE".equals(intent.getAction())) {
                        startCalibration();
                    } else if ("ftp.CAL_BLINK".equals(intent.getAction())) {
                        tcAfterBlink = false;
                        startBlinkCal();
                    } else if ("ftp.CAL_CLEARED".equals(intent.getAction())) {
                        simple.load();
                    }
                }
            };
        IntentFilter simpleFilter = new IntentFilter();
        simpleFilter.addAction("ftp.SET_CENTRE");
        simpleFilter.addAction("ftp.CALIBRATE");
        simpleFilter.addAction("ftp.CAL_BLINK");
        simpleFilter.addAction("ftp.CAL_CLEARED");
        ContextCompat.registerReceiver(this, simpleReceiver, simpleFilter, ContextCompat.RECEIVER_NOT_EXPORTED);

        // Initialize our background executor
        backgroundExecutor = Executors.newSingleThreadExecutor();

        backgroundExecutor.execute(
            () -> {
                facelandmarkerHelper = new FaceLandmarkerHelper();
                facelandmarkerHelper.setFrontCameraOrientation(CameraHelper.checkFrontCameraOrientation(this));
                facelandmarkerHelper.setRotation(windowManager.getDefaultDisplay().getRotation());
                facelandmarkerHelper.start();
                facelandmarkerHelper.init(this);
            });

        setImageAnalyzer();

        // Initialize the Handler
        tickFunctionHandler = new Handler();
        tickFunctionHandler.postDelayed(tick, 0);
    }

    /** Set image property to match the MediaPipe model. - Using RGBA 8888. - Lowe the resolution. */
    private ImageAnalysis imageAnalyzer =
        new ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setResolutionSelector(
                new ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        new ResolutionStrategy(
                            new Size(IMAGE_ANALYZER_WIDTH, IMAGE_ANALYZER_HEIGHT),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build())
            .build();

    /**
     * Tick function of the service. This function runs every {@value UI_UPDATE}
     *
     * <p>Milliseconds. 1. Update cursor location on screen. 2. Dispatch event. 2. Change status icon.
     */
    private final Runnable tick =
        new Runnable() {
            @Override
            public void run() {
                if (facelandmarkerHelper == null) {
                    // Back-off.
                    tickFunctionHandler.postDelayed(this, CursorAccessibilityService.UI_UPDATE);
                }

                if (facelandmarkerHelper == null) {
                    return;
                }
                if (++simpleReloadTicks >= 30) {
                    simpleReloadTicks = 0;
                    boolean wasEyes = simple.eyesMode;
                    simple.load();
                    if (simple.eyesMode && !wasEyes) {
                        cursorController.resetEyeCentre();
                    }
                }
                syncCalCancel();
                switch (serviceState) {
                    case GLOBAL_STICK:
                        if (shouldSendScore) {
                            sendBroadcastScore();
                        }
                    case ENABLE:
                        // Drag drag line if in drag mode.
                        if (cursorController.isDragging) {
                            serviceUiManager.updateDragLine(cursorController.getCursorPositionXY());
                        }

                        // Use for smoothing.
                        int gapFrames =
                            round(max(((float) facelandmarkerHelper.gapTimeMs / (float) UI_UPDATE), 1.0f));

                        if (tcStep >= 0) {
                            tapChoiceStep(gapFrames);
                            serviceUiManager.updateCursorImagePositionOnScreen(
                                cursorController.getCursorPositionXY());
                            break;
                        }
                        if (bcStep >= 0) {
                            blinkCalStep();
                            serviceUiManager.updateCursorImagePositionOnScreen(
                                cursorController.getCursorPositionXY());
                            break;
                        }
                        if (calStep >= 0) {
                            calibrationStep();
                            serviceUiManager.updateCursorImagePositionOnScreen(
                                cursorController.getCursorPositionXY());
                            break;
                        }
                        moveCursor(gapFrames);


                        // Actually update the UI cursor image.
                        serviceUiManager.updateCursorImagePositionOnScreen(
                            cursorController.getCursorPositionXY()
                            );

                        dispatchEvent();
                        simpleStep();
                        serviceUiManager.drawHeadCenter(
                            facelandmarkerHelper.getHeadCoordXY(),
                            facelandmarkerHelper.mpInputWidth,
                            facelandmarkerHelper.mpInputHeight);
                        drawTrackMarks();
                        serviceUiManager.updateDebugTextOverlay(
                            facelandmarkerHelper.preprocessTimeMs,
                            facelandmarkerHelper.mediapipeTimeMs,
                            serviceState == ServiceState.PAUSE);
                        break;

                    case PAUSE:
                        // In PAUSE state user cannot move cursor
                        // but still can perform some event from face gesture.
                        dispatchEvent();
                        pausedStep();

                        serviceUiManager.drawHeadCenter(
                            facelandmarkerHelper.getHeadCoordXY(),
                            facelandmarkerHelper.mpInputWidth,
                            facelandmarkerHelper.mpInputHeight);
                        drawTrackMarks();

                        serviceUiManager.updateDebugTextOverlay(
                            facelandmarkerHelper.preprocessTimeMs,
                            facelandmarkerHelper.mediapipeTimeMs,
                            getServiceState() == ServiceState.PAUSE);
                        break;

                    default:
                        break;
                }

                serviceUiManager.updateStatusIcon(
                    serviceState == ServiceState.PAUSE, checkFaceVisibleInFrame());

                tickFunctionHandler.postDelayed(this, CursorAccessibilityService.UI_UPDATE);
            }
        };

    /** Assign function to image analyzer to send it to MediaPipe */
    private void setImageAnalyzer() {
        imageAnalyzer.setAnalyzer(
            backgroundExecutor,
            imageProxy -> {
                if ((SystemClock.uptimeMillis() - lastSendMessage) > MIN_PROCESS) {

                    // Create a new message and attach image.
                    Message msg = Message.obtain();
                    msg.obj = imageProxy;

                    if ((facelandmarkerHelper != null) && (facelandmarkerHelper.getHandler() != null)) {
                        // Send message to the thread to process.
                        facelandmarkerHelper.getHandler().sendMessage(msg);
                        lastSendMessage = SystemClock.uptimeMillis();
                    }

                } else {
                    // It will be closed by FaceLandmarkHelper.
                    imageProxy.close();
                }
            });
    }

    /** Send out blendshape score for visualize in setting page.*/
    private void sendBroadcastScore() {
        if (!shouldSendScore) {
            return;
        }

        // Get float score of the requested blendshape.
        try {
            BlendshapeEventTriggerConfig.Blendshape enumValue =
                BlendshapeEventTriggerConfig.Blendshape.valueOf(requestedScoreBlendshapeName);

            float score = cursorController.shapeScore(enumValue, facelandmarkerHelper.getBlendshapes());
            Intent intent = new Intent(requestedScoreBlendshapeName);
            intent.putExtra("score", score);
            sendBroadcast(intent.setPackage(getPackageName()));
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "No Blendshape named " + requestedScoreBlendshapeName);
        }
    }

    private void sendBroadcastServiceState(String state) {
        Intent intent;
        if (state.equals("main")) {
            intent = new Intent("ftp.SERVICE_STATE");
        } else {
            intent = new Intent("ftp.SERVICE_STATE_GESTURE");
        }
        intent.putExtra("state", serviceState.ordinal());
        sendBroadcast(intent.setPackage(getPackageName()));
    }

    /** Called from startService in MainActivity. After user click the "Start" button. */
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Log.d(TAG, "onStartCommand");

        return START_STICKY;
    }

    // ---- "Cancel" button shown in the corner while calibration is running (touch only).
    private android.widget.Button calCancelBtn;
    private boolean calCancelShown = false;

    /** Stop calibration where it is; nothing measured so far in the unfinished part is saved. */
    public void cancelCalibration() {
        calStep = -1;
        bcStep = -1;
        tcStep = -1;
        serviceUiManager.fullScreenCanvas.setChoices(null, null, -1, 0f, 0f, 0f);
        serviceUiManager.fullScreenCanvas.setCal(null, null, FullScreenCanvas.ARROW_NONE, 0f);
        serviceUiManager.fullScreenCanvas.setProgress(0, 0, 0f);
        Log.i(TAG, "calibration cancelled");
    }

    /** Show the Cancel button while any part of calibration is running, hide it otherwise. */
    private void syncCalCancel() {
        boolean want = (calStep >= 0 || bcStep >= 0 || tcStep >= 0)
            && serviceState == ServiceState.ENABLE;
        if (want == calCancelShown) {
            return;
        }
        try {
            if (want) {
                if (calCancelBtn == null) {
                    calCancelBtn = new android.widget.Button(this);
                    calCancelBtn.setText("✕  Cancel");
                    calCancelBtn.setAllCaps(false);
                    calCancelBtn.setTextSize(18);
                    calCancelBtn.setOnClickListener(v -> cancelCalibration());
                }
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    android.graphics.PixelFormat.TRANSLUCENT);
                lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
                float d = getResources().getDisplayMetrics().density;
                lp.x = (int) (12 * d);
                lp.y = (int) (40 * d);
                windowManager.addView(calCancelBtn, lp);
            } else if (calCancelBtn != null) {
                windowManager.removeView(calCancelBtn);
            }
            calCancelShown = want;
        } catch (RuntimeException e) {
            Log.w(TAG, "cancel button: " + e);
            calCancelShown = want;
        }
    }

    /** Toggle between Pause <-> ENABLE. */
    /** The pause button on the camera picture, for someone else who needs the tablet. */
    public void helperPause() {
        if (serviceState == ServiceState.ENABLE) {
            helperPaused = true;
            calStep = -1;
            bcStep = -1;
            tcStep = -1;
            serviceUiManager.fullScreenCanvas.setChoices(null, null, -1, 0f, 0f, 0f);
            serviceUiManager.fullScreenCanvas.setCal(null, null, FullScreenCanvas.ARROW_NONE, 0f);
            serviceUiManager.fullScreenCanvas.setProgress(0, 0, 0f);
            serviceUiManager.fullScreenCanvas.setStick(null);
            togglePause();
        } else if (serviceState == ServiceState.PAUSE) {
            helperPaused = false;
            shutSince = 0;
            dwellInit = false;
            togglePause();
        }
    }

    public void togglePause() {
        if (serviceState == ServiceState.PAUSE) {
            helperPaused = false;
        }
        serviceUiManager.showPaused(serviceState == ServiceState.ENABLE);
        switch (serviceState) {
            case ENABLE:
                // Already enable, goto pause mode.
                serviceState = ServiceState.PAUSE;
                serviceUiManager.hideCursor();
                break;

            case PAUSE:
                // In pause mode, enable it.
                serviceState = ServiceState.ENABLE;
                serviceUiManager.showCursor();
                break;
            default:
        }
        serviceUiManager.setCameraBoxDraggable(true);
    }

    /**
     * Enter {@link ServiceState#GLOBAL_STICK} state.
     * For binding gesture size page.
     * Remove buttons and make camera feed static.
     */
    public void enterGlobalStickState() {
        Log.i(TAG, "enterGlobalStickState");
        switch (serviceState) {
            case PAUSE:
                togglePause();
                break;
            case DISABLE:
                enableService();
                break;
            default:
                break;
        }
        serviceState = ServiceState.GLOBAL_STICK;
        serviceUiManager.setCameraBoxDraggable(false);
    }

    /** Enable GameFace service. */
    public void enableService() {
        Log.i(TAG, "enableService, current: "+serviceState);

        switch (serviceState) {
            case ENABLE:
                return;


            case DISABLE:
                //Start camera.
                cameraProviderFuture = ProcessCameraProvider.getInstance(this);
                cameraProviderFuture.addListener(
                        () -> {
                            try {
                                cameraProvider = cameraProviderFuture.get();
                                CameraHelper.bindPreview(
                                        cameraProvider, serviceUiManager.innerCameraImageView, imageAnalyzer, this);
                            } catch (ExecutionException | InterruptedException e) {
                                Log.e(TAG, "cameraProvider failed to get provider future: " + e.getMessage());
                            }
                        },
                        ContextCompat.getMainExecutor(this));

                facelandmarkerHelper.resumeThread();
                setImageAnalyzer();
                windowManager.getDefaultDisplay().getRealSize(screenSize);
                cursorController.centreCursor(screenSize.x, screenSize.y);
                cursorController.resetEyeCentre();
                cursorController.clearAnchor();
                calStep = -1;
                bcStep = -1;
                tcStep = -1;
                serviceUiManager.fullScreenCanvas.setChoices(null, null, -1, 0f, 0f, 0f);
                serviceUiManager.fullScreenCanvas.setCal(null, null, FullScreenCanvas.ARROW_NONE, 0f);
                dwellInit = false;
                shutSince = 0;
                winkSince = 0;

            case PAUSE:
            case GLOBAL_STICK:

                break;
            default:
        }

        serviceUiManager.showAllWindows();
        serviceUiManager.fitCameraBoxToScreen();
        serviceUiManager.setCameraBoxDraggable(true);


        helperPaused = false;
        serviceUiManager.showPaused(false);
        serviceState = ServiceState.ENABLE;

    }

    /** Disable GameFace service. */
    public void disableService() {
        Log.i(TAG, "disableService");
        switch (serviceState) {
            case ENABLE:
            case GLOBAL_STICK:
            case PAUSE:
                serviceUiManager.hideAllWindows();
                serviceUiManager.setCameraBoxDraggable(true);

                // stop the service functions.
                facelandmarkerHelper.pauseThread();
                imageAnalyzer.clearAnalyzer();

                // Stop camera.
                cameraProviderFuture = ProcessCameraProvider.getInstance(this);
                cameraProviderFuture.addListener(
                    () -> {
                        try {
                            cameraProvider = cameraProviderFuture.get();
                            cameraProvider.unbindAll();
                        } catch (ExecutionException | InterruptedException e) {
                            Log.e(TAG, "cameraProvider failed to get provider future: " + e.getMessage());
                        }
                    },
                    ContextCompat.getMainExecutor(this));
                serviceState = ServiceState.DISABLE;

                break;
            default:
                break;
        }
    }

    /** Destroy GameFace service and unregister broadcasts. */
    @Override
    public void onDestroy() {
        Log.i(TAG, "onDestroy");
        disableService();
        disableSelf();
        // Unregister when the service is destroyed
        unregisterReceiver(simpleReceiver);
        stickThread.quitSafely();
        unregisterReceiver(changeServiceStateReceiver);
        unregisterReceiver(loadSharedConfigBasicReceiver);
        unregisterReceiver(loadSharedConfigGestureReceiver);
        unregisterReceiver(requestServiceStateReceiver);
        unregisterReceiver(enableScorePreviewReceiver);
        unregisterReceiver(serviceUiManager.flyInWindowReceiver);
        unregisterReceiver(serviceUiManager.flyOutWindowReceiver);

        super.onDestroy();
    }



    /** Function for perform {@link BlendshapeEventTriggerConfig.EventType} actions. */
    private void dispatchEvent() {
        // Check what event to dispatch.
        cursorController.setBrows(facelandmarkerHelper.browGeoA, facelandmarkerHelper.browGeoB);
        BlendshapeEventTriggerConfig.EventType event =
            cursorController.createCursorEvent(facelandmarkerHelper.getBlendshapes());
        if (SimpleConfig.gesturesPaused) {
            // Setting up gestures: trying one out must not go Home, Back and so on.
            return;
        }



        switch (event) {
            case NONE:
                return;
            case DRAG_TOGGLE:
                break;
            default:
                // Cancel drag if user perform any other event.
                cursorController.prepareDragEnd(0, 0);
                serviceUiManager.fullScreenCanvas.clearDragLine();
                break;
        }



        switch (serviceState) {
            case GLOBAL_STICK:
            case ENABLE:
                // Check event type and dispatch it.
                DispatchEventHelper.checkAndDispatchEvent(
                    this,
                    cursorController,
                    serviceUiManager,
                    event);
                break;

            case PAUSE:
                // In PAUSE state user can only perform togglePause
                // with face gesture.
                if (event == BlendshapeEventTriggerConfig.EventType.CURSOR_PAUSE) {
                    togglePause();
                }
                if (cursorController.isDragging) {
                    serviceUiManager.fullScreenCanvas.clearDragLine();
                    cursorController.prepareDragEnd(0, 0);
                }
                break;
            default:
                break;
        }
    }

    // ================= FaceTiles Pointer additions =================

    /**
     * What the calibrated pointer measures: the direction of the head (default), or, with the
     * "fixed point" setting, where the nose is in the camera picture.
     */
    private float[] absPose() {
        return simple != null && simple.fixedRef
            ? facelandmarkerHelper.getHeadCoordXY() : facelandmarkerHelper.getPoseXY();
    }

    private boolean lastFixedRef = false;

    private void drawTrackMarks() {
        boolean show = facelandmarkerHelper.isFaceVisible;
        String text = "";
        if (show) {
            float[] pose = absPose();
            float[] a = cursorController.getAnchor();
            text = a == null
                ? String.format(java.util.Locale.UK, "turn %.0f  tip %.0f", pose[0], pose[1])
                : String.format(java.util.Locale.UK, "turn %+.0f  tip %+.0f", pose[0] - a[0], pose[1] - a[1]);
        }
        float[] fixed = simple != null && simple.fixedRef ? cursorController.getAnchor() : null;
        serviceUiManager.drawTrackMarks(show, fixed != null ? fixed : facelandmarkerHelper.getMidXY(),
            facelandmarkerHelper.mpInputWidth, facelandmarkerHelper.mpInputHeight, text);
    }

    private int diagTick = 0;
    private boolean freeOn = false;
    private double freeX = 0;
    private double freeY = 0;
    private double shownX = 0;
    private double shownY = 0;

    private void moveCursor(int gapFrames) {
        float[] head = facelandmarkerHelper.getHeadCoordXY();
        // Sticky: while the pointer rests on a button, the place it would have reached without
        // sticking is still worked out ("free"), and the pointer jumps there when it lets go.
        if (simple.fixedRef != lastFixedRef) {
            // The two ways of measuring use different units: start again from "middle is here".
            lastFixedRef = simple.fixedRef;
            cursorController.clearAnchor();
        }
        boolean stuck = SystemClock.uptimeMillis() < stuckUntil;
        if (freeOn && stuckUntil == 0) {
            freeOn = false;   // sticking was cancelled (centre, calibrate): stay where put
        }
        if (freeOn) {
            cursorController.setPositionExact(freeX, freeY);
        }
        boolean still = !facelandmarkerHelper.isFaceVisible
            || facelandmarkerHelper.eyesClosed()
            || (simple.winkTap && !simple.faceMode && facelandmarkerHelper.winking());
        if (++diagTick % 8 == 0) {
            int[] dp = cursorController.getCursorPositionXY();
            android.util.Log.i("FTPdiag", String.format(java.util.Locale.UK,
                "face=%b still=%b shut=%b wink=%b u=%.1f w=%.1f ear=%.2f open=%.2f e1=%.2f e2=%.2f bl=%.2f br=%.2f fs=%.2f fm=%.3f fu=%.2f fg=%.2f fd=%.2f pos=%d,%d brow=%.2f,%.2f lift=%.3f",
                facelandmarkerHelper.isFaceVisible, still, facelandmarkerHelper.eyesClosed(),
                facelandmarkerHelper.winking(), cursorController.diagU, cursorController.diagW,
                facelandmarkerHelper.ear, facelandmarkerHelper.earOpen,
                facelandmarkerHelper.ear1 / Math.max(facelandmarkerHelper.ear1Open, 0.0001f),
                facelandmarkerHelper.ear2 / Math.max(facelandmarkerHelper.ear2Open, 0.0001f),
                facelandmarkerHelper.blinkLeft, facelandmarkerHelper.blinkRight,
                cursorController.diagSide, cursorController.diagMouth, cursorController.diagUp, cursorController.diagGeo, cursorController.diagDown, dp[0], dp[1],
                facelandmarkerHelper.getBlendshapes()[4], facelandmarkerHelper.getBlendshapes()[5],
                cursorController.diagBrowLift));
        }
        if (still) {
            cursorController.holdStill(head, screenSize.x, screenSize.y);
        } else if (simple.faceMode) {
            cursorController.holdStill(head, screenSize.x, screenSize.y);
            cursorController.browGeo = facelandmarkerHelper.browGeo;
            cursorController.mouthGeo = facelandmarkerHelper.mouthGeo;
            cursorController.updateWithFace(
                facelandmarkerHelper.getBlendshapes(), screenSize.x, screenSize.y);
        } else if (simple.eyesMode) {
            cursorController.holdStill(head, screenSize.x, screenSize.y);
            cursorController.updateWithEyes(
                facelandmarkerHelper.getBlendshapes(), simple.swapLR, simple.swapUD, screenSize.x, screenSize.y);
        } else if (simple.hasHeadCal()) {
            cursorController.holdStill(head, screenSize.x, screenSize.y);
            cursorController.updateAbsolute(absPose(), screenSize.x, screenSize.y);
        } else {
            cursorController.updateInternalCursorPosition(head, gapFrames, screenSize.x, screenSize.y);
        }
        if (freeOn) {
            double[] free = cursorController.getPositionExact();
            freeX = free[0];
            freeY = free[1];
            if (stuck) {
                cursorController.setPositionExact(shownX, shownY);
            } else {
                freeOn = false;   // let go: the pointer is now at its free place
            }
        }
    }

    private void simpleTapNow() {
        serviceUiManager.wakePointer();

        DispatchEventHelper.checkAndDispatchEvent(
            this, cursorController, serviceUiManager, BlendshapeEventTriggerConfig.EventType.CURSOR_TOUCH);
    }

    /** Long blink, wink and hold-still tapping, the ring that shows them counting, and the bar. */
    private long dbShutStart = 0;
    private long dbLastEnd = 0;

    // No blink or wink tap while the head is turning: the pointer must have been still for a
    // moment first. (A turning face is easily misread as a wink.)
    private static final long STILL_BEFORE_TAP_MS = 200;
    private float mvPoseX = 0f;
    private float mvPoseY = 0f;
    private long shutEndAt = 0;
    private int mvX = -1;
    private int mvY = -1;
    private long mvCheck = 0;
    private long mvLast = 0;

    private void simpleStep() {
        long now = SystemClock.uptimeMillis();
        int[] pos = cursorController.getCursorPositionXY();
        float[] hp = facelandmarkerHelper.getPoseXY();
        if (mvX < 0) {
            mvX = pos[0];
            mvY = pos[1];
            mvPoseX = hp[0];
            mvPoseY = hp[1];
            mvCheck = now;
        } else if (now - mvCheck >= 100) {
            // The head itself turning counts too (a wink holds the pointer still, so the
            // pointer alone cannot tell): more than 1.2 degrees in a tenth of a second.
            if (Math.hypot(hp[0] - mvPoseX, hp[1] - mvPoseY) > 1.2) {
                mvLast = now;
            }
            mvPoseX = hp[0];
            mvPoseY = hp[1];
            // Moving = more than about 1.5% of the screen width in a tenth of a second.
            if (Math.hypot(pos[0] - mvX, pos[1] - mvY) > screenSize.x * 0.015f) {
                mvLast = now;
            }
            mvX = pos[0];
            mvY = pos[1];
            mvCheck = now;
        }
        boolean moving = now - mvLast < STILL_BEFORE_TAP_MS;
        boolean face = facelandmarkerHelper.isFaceVisible;
        boolean shut = face && facelandmarkerHelper.eyesClosed();
        // Gesture setup screens: trying out a face gesture tips the head and screws up an eye,
        // so there only a full blink taps. No wink taps, edge actions or double blink.
        boolean setup = SimpleConfig.gesturesPaused;
        // The eyes opening again after a blink can look like a wink for a moment: no wink
        // counts until 0.4 seconds after the eyes were last both shut.
        if (shut) {
            shutEndAt = now;
        }
        boolean wink = face && !shut && !setup && now - shutEndAt >= 400
            && facelandmarkerHelper.winking();
        float frac = 0f;

        // Double blink: two short, deliberate blinks close together put the pointer back in the
        // middle (for when it has drifted or lost its calibration).
        if (shut) {
            if (dbShutStart == 0) {
                dbShutStart = now;
            }
        } else if (dbShutStart != 0) {
            long len = now - dbShutStart;
            dbShutStart = 0;
            if (face && len >= 100 && len <= 500) {
                if (simple.doubleBlink && !setup && dbLastEnd != 0 && now - len - dbLastEnd <= 600) {
                    dbLastEnd = 0;
                    Log.i(TAG, "double blink: centre");
                    setCentre();
                } else {
                    dbLastEnd = now;
                }
            } else {
                dbLastEnd = 0;
            }
        }

        if (simple.blinkTap && shut && !moving) {
            if (shutSince == 0) {
                shutSince = now;
                blinkFired = false;
            }
            if (!blinkFired) {
                frac = (now - shutSince) / (float) SimpleConfig.BLINK_MS;
                if (frac >= 1f) {
                    blinkFired = true;
                    frac = 0f;
                    simpleTapNow();
                }
            }
        } else {
            shutSince = 0;
            blinkFired = false;
        }

        if (moving) {
            winkSince = 0;
            winkFired = false;
        }
        if (simple.winkTap && wink && !moving) {
            if (winkSince == 0) {
                winkSince = now;
                winkFired = false;
            }
            if (!winkFired) {
                frac = Math.max(frac, (now - winkSince) / (float) SimpleConfig.WINK_MS);
                if (frac >= 1f) {
                    winkFired = true;
                    frac = 0f;
                    simpleTapNow();
                }
            }
        } else if (!wink) {
            winkSince = 0;
            winkFired = false;
        }

        if (!dwellInit) {
            dwellInit = true;
            dwellX = pos[0];
            dwellY = pos[1];
            dwellSince = now;
            dwellArmed = false;
        }
        if (simple.dwellTap && face && !shut && !wink && !cursorController.isDragging) {
            double d = Math.hypot(pos[0] - dwellX, pos[1] - dwellY);
            if (d > dwellRadiusPx) {
                // Moved on: start counting again from here.
                dwellX = pos[0];
                dwellY = pos[1];
                dwellSince = now;
                dwellArmed = true;
            } else if (dwellArmed) {
                long held = now - dwellSince;
                if (held > 300) {
                    frac = Math.max(frac, held / (float) simple.dwellMs);
                }
                if (held >= simple.dwellMs) {
                    dwellArmed = false;
                    frac = 0f;
                    simpleTapNow();
                }
            }
        } else {
            dwellSince = now;
        }

        FullScreenCanvas canvas = serviceUiManager.fullScreenCanvas;
        canvas.setProgress(pos[0], pos[1], frac);
        canvas.setBar(simple.showBar, false, simple.showBar ? canvas.barHit(pos[0], pos[1]) : -1);
        stickyStep(pos, now);
        if (setup) {
            edgeDir = 0;
            return;
        }
        edgeScrollStep(pos, now);
        sideEdgeStep(pos, now);
    }

    /** Pointer to the middle, and "middle" for the eyes is wherever they look now. */
    public void setCentre() {
        if (serviceState != ServiceState.ENABLE && serviceState != ServiceState.GLOBAL_STICK) {
            return;
        }
        windowManager.getDefaultDisplay().getRealSize(screenSize);
        cursorController.centreCursor(screenSize.x, screenSize.y);
        cursorController.resetEyeCentre();
        if (facelandmarkerHelper != null) {
            float[] head = facelandmarkerHelper.getHeadCoordXY();
            cursorController.holdStill(head, screenSize.x, screenSize.y);
            if (facelandmarkerHelper.isFaceVisible) {
                float[] pose = absPose();
                cursorController.setAnchor(pose[0], pose[1]);
            } else {
                cursorController.clearAnchor();
            }
        }
        lastStuck = null;
        stuckUntil = 0;
        dwellInit = false;
        serviceUiManager.drawTouchDot(cursorController.getCursorPositionXY());
    }

    // ---------- sticky hover ----------

    /** The smallest pressable thing on screen under this point, or null. Runs off the main thread. */
    private volatile String stickInfo = "";

    /**
     * Something a person can see to press: it has words or a description, or something just
     * inside it does, or it is a plain button or box to type in. Empty press areas with nothing
     * to see (the home screen has several) are left out.
     */
    private boolean hasLabel(android.view.accessibility.AccessibilityNodeInfo node, int depth) {
        if (node == null) {
            return false;
        }
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        if ((text != null && text.length() > 0) || (desc != null && desc.length() > 0)) {
            return true;
        }
        if (depth == 0 && node.getClassName() != null) {
            String c = node.getClassName().toString();
            if (c.endsWith("EditText") || c.endsWith("Switch") || c.endsWith("CheckBox")) {
                return true;
            }
            if (c.endsWith("Button") || c.endsWith("ImageView")) {
                // With nothing to say what it is, only a small one counts (a big one is
                // something like a picture card).
                android.graphics.Rect r = new android.graphics.Rect();
                node.getBoundsInScreen(r);
                if ((long) r.width() * r.height() < (long) screenSize.x * screenSize.y / 25) {
                    return true;
                }
            }
        }
        if (depth >= 2) {
            return false;
        }
        int n = Math.min(node.getChildCount(), 12);
        for (int i = 0; i < n; i++) {
            android.view.accessibility.AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && child.isVisibleToUser() && hasLabel(child, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    private android.graphics.Rect findClickableAt(int x, int y) {
        java.util.List<android.view.accessibility.AccessibilityWindowInfo> windows = getWindows();
        if (windows == null) {
            return null;
        }
        long screenArea = (long) screenSize.x * screenSize.y;
        android.graphics.Rect bounds = new android.graphics.Rect();
        for (android.view.accessibility.AccessibilityWindowInfo window : windows) {
            if (window.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                continue;
            }
            window.getBoundsInScreen(bounds);
            if (!bounds.contains(x, y)) {
                continue;
            }
            android.view.accessibility.AccessibilityNodeInfo root = window.getRoot();
            if (root == null) {
                continue;
            }
            android.graphics.Rect best = null;
            android.view.accessibility.AccessibilityNodeInfo bestNode = null;
            long bestArea = Long.MAX_VALUE;
            java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo> stack = new java.util.ArrayDeque<>();
            stack.push(root);
            int visited = 0;
            while (!stack.isEmpty() && visited < 500) {
                android.view.accessibility.AccessibilityNodeInfo node = stack.pop();
                visited++;
                node.getBoundsInScreen(bounds);
                if (!bounds.contains(x, y) || !node.isVisibleToUser()) {
                    continue;
                }
                long area = (long) bounds.width() * bounds.height();
                if (node.isClickable() && area > 0 && area <= bestArea && area < screenArea / 4
                    && hasLabel(node, 0)) {
                    best = new android.graphics.Rect(bounds);
                    bestNode = node;
                    bestArea = area;
                    stickInfo = node.getClassName() + " '" + node.getText() + "' '"
                        + node.getContentDescription() + "' " + node.getViewIdResourceName()
                        + " in " + window.getTitle();
                }
                int n = node.getChildCount();
                for (int i = 0; i < n; i++) {
                    android.view.accessibility.AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) {
                        stack.push(child);
                    }
                }
            }
            if (bestNode != null) {
                // Android can hand back a remembered copy of the screen (after the home screen
                // has turned to another page, say). Ask again for this one item: if it has gone
                // or moved, it is not really there, so forget everything remembered.
                boolean real = false;
                try {
                    if (bestNode.refresh() && bestNode.isVisibleToUser()) {
                        bestNode.getBoundsInScreen(bounds);
                        real = bounds.equals(best);
                    }
                } catch (Exception ignored) {
                }
                if (!real) {
                    Log.i(TAG, "outline: stale item dropped " + stickInfo);
                    best = null;
                    try {
                        android.accessibilityservice.AccessibilityServiceInfo info = getServiceInfo();
                        if (info != null) {
                            setServiceInfo(info);   // this also empties the remembered copy
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            // The top window under the pointer decides, even if nothing in it can be pressed.
            return best;
        }
        return null;
    }

    // Holding the pointer on the top or bottom edge scrolls a page that is taller than the screen.
    private int edgeDir = 0;
    private long edgeSince = 0;
    private long edgeLastScroll = 0;
    private volatile boolean edgeBusy = false;

    // On the home screen, holding the pointer on the left or right edge turns to the next screen.
    private int sideDir = 0;
    private long sideSince = 0;
    private long sideLast = 0;

    private void sideEdgeStep(int[] pos, long now) {
        int w = screenSize.x;
        int zone = Math.max((int) (w * 0.02f), 12);
        int dir = !simple.edgeScroll ? 0 : pos[0] <= zone ? -1 : pos[0] >= w - 1 - zone ? 1 : 0;
        if (dir == 0 || dir != sideDir) {
            sideDir = dir;
            sideSince = now;
            return;
        }
        if (now - sideSince < 700 || now - sideLast < 1300 || edgeBusy) {
            return;
        }
        sideLast = now;
        edgeBusy = true;
        stickTarget = null;   // what was under the pointer is about to move away
        final boolean next = dir > 0;
        final int rowY = pos[1];
        stickHandler.post(() -> {
            try {
                if (!onHomeScreen()) {
                    // In an app: move the sideways row the pointer is level with (film rows etc.).
                    scrollRowAt(rowY, next);
                } else {
                    float cx = screenSize.x / 2f;
                    float cy = screenSize.y / 2f;
                    float reach = screenSize.x * 0.3f;
                    Log.i(TAG, "home screen: " + (next ? "next" : "previous"));
                    // Next screen: the finger goes from right to left.
                    new android.os.Handler(getMainLooper()).post(() -> dispatchGesture(
                        CursorUtils.createSwipe(next ? cx + reach : cx - reach, cy,
                            next ? -2 * reach : 2 * reach, 0, 250), null, null));
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "home screen turn failed: " + e.getMessage());
            }
            edgeBusy = false;
        });
    }

    /**
     * Moves a sideways-scrolling row along. First asks the row itself (the smallest sideways
     * scroller level with the pointer); if the app does not offer that, drags the row like a finger.
     */
    private void scrollRowAt(int y, boolean next) {
        int px = screenSize.x / 2;
        int wantId = next
            ? android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.getId()
            : android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.getId();
        android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
        android.view.accessibility.AccessibilityNodeInfo best = null;
        long bestArea = Long.MAX_VALUE;
        if (root != null) {
            java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo> queue = new java.util.ArrayDeque<>();
            queue.add(root);
            android.graphics.Rect r = new android.graphics.Rect();
            int seen = 0;
            while (!queue.isEmpty() && seen < 1200) {
                android.view.accessibility.AccessibilityNodeInfo n = queue.poll();
                seen++;
                if (n == null) {
                    continue;
                }
                n.getBoundsInScreen(r);
                if (!n.isVisibleToUser() || !r.contains(px, y)) {
                    continue;
                }
                boolean has = false;
                for (android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction a : n.getActionList()) {
                    if (a.getId() == wantId) {
                        has = true;
                        break;
                    }
                }
                long area = (long) r.width() * r.height();
                if (has && area < bestArea) {
                    bestArea = area;
                    best = n;
                }
                for (int i = 0; i < n.getChildCount(); i++) {
                    queue.add(n.getChild(i));
                }
            }
        }
        if (best != null && best.performAction(wantId)) {
            Log.i(TAG, "row " + (next ? "right" : "left") + " on " + best.getClassName());
            return;
        }
        Log.i(TAG, "row " + (next ? "right" : "left") + " by drag at y=" + y);
        final float cx = screenSize.x / 2f;
        final float reach = screenSize.x * 0.3f;
        final float fy = Math.max(60, Math.min(screenSize.y - 60, y));
        new android.os.Handler(getMainLooper()).post(() -> dispatchGesture(
            CursorUtils.createSwipe(next ? cx + reach : cx - reach, fy,
                next ? -2 * reach : 2 * reach, 0, 300), null, null));
    }

    /** Is the tablet's home screen (its launcher) the app in front? */
    private boolean onHomeScreen() {
        android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) {
            return false;
        }
        String pkg = root.getPackageName().toString();
        android.content.Intent home = new android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_HOME);
        android.content.pm.ResolveInfo info = getPackageManager().resolveActivity(
            home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        if (info != null && info.activityInfo != null && pkg.equals(info.activityInfo.packageName)) {
            return true;
        }
        return pkg.contains("launcher");
    }

    private void edgeScrollStep(int[] pos, long now) {
        int h = screenSize.y;
        int zone = Math.max((int) (h * 0.025f), 12);
        int dir = !simple.edgeScroll ? 0 : pos[1] <= zone ? -1 : pos[1] >= h - 1 - zone ? 1 : 0;
        if (dir == 0 || dir != edgeDir) {
            edgeDir = dir;
            edgeSince = now;
            return;
        }
        if (now - edgeSince < 700 || now - edgeLastScroll < 600 || edgeBusy) {
            return;
        }
        edgeLastScroll = now;
        edgeBusy = true;
        stickTarget = null;   // what was under the pointer is about to move away
        final boolean down = dir > 0;
        stickHandler.post(() -> {
            try {
                scrollPage(down);
            } catch (RuntimeException e) {
                Log.w(TAG, "edge scroll failed: " + e.getMessage());
            }
            edgeBusy = false;
        });
    }

    /** Scrolls the biggest up-and-down scrolling area on the screen, if there is one. */
    private void scrollPage(boolean down) {
        android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return;
        }
        int want = down
            ? android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.getId()
            : android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.getId();
        int fallback = down
            ? android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            : android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo> queue = new java.util.ArrayDeque<>();
        queue.add(root);
        android.view.accessibility.AccessibilityNodeInfo best = null;
        int bestAction = 0;
        long bestArea = 0;
        int seen = 0;
        android.graphics.Rect r = new android.graphics.Rect();
        while (!queue.isEmpty() && seen < 800) {
            android.view.accessibility.AccessibilityNodeInfo n = queue.poll();
            seen++;
            if (n == null || !n.isVisibleToUser()) {
                continue;
            }
            int action = 0;
            for (android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction a : n.getActionList()) {
                if (a.getId() == want) {
                    action = want;
                    break;
                }
            }
            if (action == 0 && n.isScrollable() && n.getClassName() != null) {
                // Older lists only say "forward/backward". Leave out the ones that go sideways.
                String c = n.getClassName().toString();
                boolean sideways = c.contains("Horizontal") || c.contains("ViewPager") || c.contains("Workspace");
                boolean list = c.contains("ScrollView") || c.contains("RecyclerView") || c.contains("ListView")
                    || c.contains("GridView") || c.contains("WebView");
                if (list && !sideways) {
                    for (android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction a : n.getActionList()) {
                        if (a.getId() == fallback) {
                            action = fallback;
                            break;
                        }
                    }
                }
            }
            if (action != 0) {
                n.getBoundsInScreen(r);
                long area = (long) r.width() * r.height();
                if (area > bestArea) {
                    bestArea = area;
                    best = n;
                    bestAction = action;
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                queue.add(n.getChild(i));
            }
        }
        if (best != null) {
            boolean ok = best.performAction(bestAction);
            Log.i(TAG, "edge scroll " + (down ? "down" : "up") + " on " + best.getClassName() + " ok=" + ok);
        } else {
            Log.i(TAG, "edge scroll: nothing here scrolls up and down");
        }
    }

    private void stickyStep(int[] pos, long now) {
        FullScreenCanvas canvas = serviceUiManager.fullScreenCanvas;
        // The yellow outline always shows what the pointer is over; resting there (sticky) is
        // only done when that switch is on.
        if (!simple.sticky) {
            lastStuck = null;
            stuckUntil = 0;
        }
        int moved = Math.abs(pos[0] - stickLookX) + Math.abs(pos[1] - stickLookY);
        if (!stickBusy && now - stickLastLookup > 120 && (moved > 6 || now - stickLastLookup > 250)) {
            stickBusy = true;
            stickLastLookup = now;
            stickLookX = pos[0];
            stickLookY = pos[1];
            final int x = pos[0];
            final int y = pos[1];
            stickHandler.post(() -> {
                android.graphics.Rect found = null;
                try {
                    found = findClickableAt(x, y);
                } catch (RuntimeException e) {
                    Log.w(TAG, "sticky lookup failed: " + e.getMessage());
                }
                stickTarget = found;
                stickBusy = false;
            });
        }
        android.graphics.Rect target = null;
        int hit = simple.showBar ? canvas.barHit(pos[0], pos[1]) : -1;
        if (hit >= 0) {
            target = canvas.barRect(hit);
        } else {
            android.graphics.Rect found = stickTarget;
            if (found != null && found.contains(pos[0], pos[1])) {
                target = found;
            }
        }
        if (lastStuck != null && !lastStuck.contains(pos[0], pos[1])) {
            lastStuck = null;
        }
        if (simple.sticky && target != null && lastStuck == null) {
            // Just arrived on something pressable: rest here for half a second.
            lastStuck = new android.graphics.Rect(target);
            stuckUntil = now + SimpleConfig.STICK_MS;
            Log.i(TAG, "stick " + target.toShortString() + " " + stickInfo);
            double[] free = cursorController.getPositionExact();
            freeX = free[0];
            freeY = free[1];
            int small = (int) (Math.min(screenSize.x, screenSize.y) * 0.4f);
            if (target.width() < small && target.height() < small) {
                cursorController.setPosition(target.centerX(), target.centerY());
            }
            double[] shown = cursorController.getPositionExact();
            shownX = shown[0];
            shownY = shown[1];
            freeOn = true;
        }
        if (target != null && !target.equals(lastOutline)) {
            Log.i(TAG, "outline " + target.toShortString() + " at " + pos[0] + "," + pos[1] + " " + stickInfo);
        }
        lastOutline = target == null ? null : new android.graphics.Rect(target);
        canvas.setStick(target);
    }

    private android.graphics.Rect lastOutline = null;

    // ---------- calibration ----------

    public void startCalibration() {
        if (serviceState != ServiceState.ENABLE || facelandmarkerHelper == null) {
            return;
        }
        simple.load();
        tcAfterBlink = true;
        tcStep = -1;
        serviceUiManager.fullScreenCanvas.setChoices(null, null, -1, 0f, 0f, 0f);
        if (simple.faceMode) {
            // Nothing to measure: face movements steer the pointer, they do not point at the screen.
            startBlinkCal();
            return;
        }
        calEyes = simple.eyesMode;
        calStep = 0;
        calStepStart = SystemClock.uptimeMillis();
        calSumX = 0f;
        calSumY = 0f;
        calCount = 0;
        windowManager.getDefaultDisplay().getRealSize(screenSize);
        cursorController.centreCursor(screenSize.x, screenSize.y);
        serviceUiManager.fullScreenCanvas.setProgress(0, 0, 0f);
        serviceUiManager.fullScreenCanvas.setStick(null);
    }

    private static final String[] CAL_HEAD_WORDS = {
        "Look at the middle of the screen and keep still",
        "Point your nose at the yellow dot on the LEFT edge",
        "Point your nose at the yellow dot on the RIGHT edge",
        "Point your nose at the yellow dot on the TOP edge",
        "Point your nose at the yellow dot on the BOTTOM edge"
    };
    private static final String[] CAL_EYE_WORDS = {
        "Look at the middle of the screen and keep still",
        "Head still: look at the yellow dot on the LEFT edge",
        "Head still: look at the yellow dot on the RIGHT edge",
        "Head still: look at the yellow dot on the TOP edge",
        "Head still: look at the yellow dot on the BOTTOM edge"
    };
    private static final int[] CAL_ARROWS = {
        FullScreenCanvas.ARROW_MIDDLE, FullScreenCanvas.ARROW_LEFT, FullScreenCanvas.ARROW_RIGHT,
        FullScreenCanvas.ARROW_UP, FullScreenCanvas.ARROW_DOWN
    };

    // ---------- blink and wink calibration ----------
    private static final int BC_READY_MS = 2500;
    private static final int BC_SAMPLE_MS = 2500;
    private static final String[] BC_WORDS = {
        "Look at the screen with both eyes OPEN",
        "Close BOTH eyes, count slowly to five, then open them",
        "WINK: close ONE eye and keep it closed until these words change"
    };
    private int bcStep = -1;
    private int bcOffset = 0;
    private long bcStepStart = 0;
    private long bcLostSince = 0;
    private String bcDoneMsg = "";
    private final java.util.ArrayList<java.util.ArrayList<float[]>> bcData = new java.util.ArrayList<>();

    public void startBlinkCal() {
        if (serviceState != ServiceState.ENABLE || facelandmarkerHelper == null) {
            return;
        }
        calStep = -1;
        bcData.clear();
        for (int i = 0; i < 3; i++) {
            bcData.add(new java.util.ArrayList<>());
        }
        bcOffset = 0;
        bcStep = 0;
        bcStepStart = SystemClock.uptimeMillis();
        bcLostSince = 0;
        shutSince = 0;
        winkSince = 0;
        serviceUiManager.fullScreenCanvas.setProgress(0, 0, 0f);
    }

    private void blinkCalStep() {
        long now = SystemClock.uptimeMillis();
        long t = now - bcStepStart;
        FullScreenCanvas canvas = serviceUiManager.fullScreenCanvas;
        cursorController.holdStill(facelandmarkerHelper.getHeadCoordXY(), screenSize.x, screenSize.y);
        if (bcStep >= 3) {
            canvas.setCal(bcDoneMsg, tcAfterBlink ? "Next: try the ways of tapping" : "", FullScreenCanvas.ARROW_NONE, 0f);
            if (t > (tcAfterBlink ? 3500 : 5000)) {
                bcStep = -1;
                dwellInit = false;
                lastStuck = null;
                if (tcAfterBlink) {
                    startTapChoice();
                } else {
                    canvas.setCal(null, null, FullScreenCanvas.ARROW_NONE, 0f);
                }
            }
            return;
        }
        if (!facelandmarkerHelper.isFaceVisible) {
            if (bcLostSince == 0) {
                bcLostSince = now;
            }
            if (now - bcLostSince > 15000) {
                bcStep = -1;
                canvas.setCal(null, null, FullScreenCanvas.ARROW_NONE, 0f);
                return;
            }
            if (now - bcLostSince > 1000) {
                bcStepStart = now;
                bcData.get(bcStep).clear();
                canvas.setCal("I can't see a face",
                    "Move so the whole face is in the small camera picture", FullScreenCanvas.ARROW_NONE, 0f);
            }
            return;
        }
        bcLostSince = 0;
        if (t >= BC_READY_MS) {
            bcData.get(bcStep).add(facelandmarkerHelper.getEyeRatios());
        }
        canvas.setCal(BC_WORDS[bcStep], "Step " + (bcStep + 1 + bcOffset) + " of " + (3 + bcOffset), FullScreenCanvas.ARROW_NONE,
            (t - BC_READY_MS) / (float) BC_SAMPLE_MS);
        if (t >= BC_READY_MS + BC_SAMPLE_MS) {
            bcStep++;
            bcStepStart = now;
            if (bcStep == 3) {
                finishBlinkCal();
            }
        }
    }

    // ---------- trying each way of tapping, then picking the one that felt best ----------

    private static final int TC_TRY_MS = 9000;
    private static final int TC_PICK_MS = 2000;
    private static final int TC_PICK_LIMIT_MS = 60000;
    private static final String[] TC_NAMES = {
        "Long blink", "Wink", "Open mouth", "Both eyebrows up", "Hold still", "Keep as it is"
    };
    private static final String[] TC_WORDS = {
        "Try it: close both eyes for half a second",
        "Try it: wink, one eye shut for half a second",
        "Try it: open your mouth wide, then close it",
        "Try it: lift both eyebrows, then relax"
    };
    private boolean tcAfterBlink = false;
    /** 0-3 trying each way, 4 picking, 5 the closing words, -1 not running. */
    private int tcStep = -1;
    private long tcStepStart = 0;
    private long tcLastTick = 0;
    private long tcLostSince = 0;
    private final int[] tcSeen = new int[4];
    private final java.util.ArrayList<Float> tcMouthPeaks = new java.util.ArrayList<>();
    private final java.util.ArrayList<Float> tcBrowPeaks = new java.util.ArrayList<>();
    private long tcHoldSince = 0;
    private boolean tcCounted = false;
    private boolean tcAbove = false;
    private float tcEventPeak = 0f;
    private long tcShutEnd = 0;
    private int tcHover = -1;
    private long tcHoverSince = 0;
    private String tcDoneMsg = "";

    private void tcBeginStep(int step) {
        // Face movements mode steers with the mouth and eyebrows, so those two can't also tap.
        if (simple.faceMode && (step == 2 || step == 3)) {
            step = 4;
        }
        tcStep = step;
        tcStepStart = SystemClock.uptimeMillis();
        tcHoldSince = 0;
        tcCounted = false;
        tcAbove = false;
        tcEventPeak = 0f;
        tcHover = -1;
        if (step == 4) {
            windowManager.getDefaultDisplay().getRealSize(screenSize);
            cursorController.centreCursor(screenSize.x, screenSize.y);
            stuckUntil = 0;
        }
    }

    public void startTapChoice() {
        if (serviceState != ServiceState.ENABLE || facelandmarkerHelper == null) {
            serviceUiManager.fullScreenCanvas.setCal(null, null, FullScreenCanvas.ARROW_NONE, 0f);
            return;
        }
        simple.load();
        java.util.Arrays.fill(tcSeen, 0);
        tcMouthPeaks.clear();
        tcBrowPeaks.clear();
        tcLostSince = 0;
        tcShutEnd = 0;
        tcLastTick = SystemClock.uptimeMillis();
        tcBeginStep(0);
    }

    private void endTapChoice() {
        tcStep = -1;
        FullScreenCanvas canvas = serviceUiManager.fullScreenCanvas;
        canvas.setChoices(null, null, -1, 0f, 0f, 0f);
        canvas.setCal(null, null, FullScreenCanvas.ARROW_NONE, 0f);
        dwellInit = false;
        lastStuck = null;
        shutSince = 0;
        winkSince = 0;
    }

    private static String times(int n) {
        return n == 0 ? "not seen yet" : n == 1 ? "seen once" : "seen " + n + " times";
    }

    private void tapChoiceStep(int gapFrames) {
        long now = SystemClock.uptimeMillis();
        long tick = now - tcLastTick;
        tcLastTick = now;
        FullScreenCanvas canvas = serviceUiManager.fullScreenCanvas;
        float[] head = facelandmarkerHelper.getHeadCoordXY();

        if (tcStep >= 5) {
            cursorController.holdStill(head, screenSize.x, screenSize.y);
            canvas.setChoices(null, null, -1, 0f, 0f, 0f);
            canvas.setCal(tcDoneMsg, simple.doubleBlink
                    ? "Tip: blink twice quickly to put the pointer back in the middle"
                    : "You can change this any time in the app's settings",
                FullScreenCanvas.ARROW_NONE, 0f);
            if (now - tcStepStart > 7000) {
                endTapChoice();
            }
            return;
        }
        if (!facelandmarkerHelper.isFaceVisible) {
            if (tcLostSince == 0) {
                tcLostSince = now;
            }
            // The clock for this step waits while nobody is in view.
            tcStepStart += tick;
            tcHoldSince = 0;
            tcAbove = false;
            tcHover = -1;
            cursorController.holdStill(head, screenSize.x, screenSize.y);
            if (now - tcLostSince > 20000) {
                endTapChoice();
                return;
            }
            if (now - tcLostSince > 1000) {
                canvas.setChoices(null, null, -1, 0f, 0f, 0f);
                canvas.setCal("I can't see a face",
                    "Move so the whole face is in the small camera picture", FullScreenCanvas.ARROW_NONE, 0f);
            }
            return;
        }
        tcLostSince = 0;
        long t = now - tcStepStart;

        if (tcStep < 4) {
            cursorController.holdStill(head, screenSize.x, screenSize.y);
            cursorController.setBrows(facelandmarkerHelper.browGeoA, facelandmarkerHelper.browGeoB);
            float frac = 0f;
            if (tcStep < 2) {
                boolean shut = facelandmarkerHelper.eyesClosed();
                if (shut) {
                    tcShutEnd = now;
                }
                boolean on = tcStep == 0
                    ? shut
                    : (!shut && now - tcShutEnd >= 400 && facelandmarkerHelper.winking());
                int need = tcStep == 0 ? SimpleConfig.BLINK_MS : SimpleConfig.WINK_MS;
                if (on) {
                    if (tcHoldSince == 0) {
                        tcHoldSince = now;
                        tcCounted = false;
                    }
                    frac = Math.min(1f, (now - tcHoldSince) / (float) need);
                    if (!tcCounted && frac >= 1f) {
                        tcCounted = true;
                        tcSeen[tcStep]++;
                    }
                } else {
                    tcHoldSince = 0;
                }
            } else {
                BlendshapeEventTriggerConfig.Blendshape shape = tcStep == 2
                    ? BlendshapeEventTriggerConfig.Blendshape.OPEN_MOUTH
                    : BlendshapeEventTriggerConfig.Blendshape.RAISE_BOTH_EYEBROWS;
                float s = cursorController.shapeScore(shape, facelandmarkerHelper.getBlendshapes());
                frac = s;
                if (tcAbove) {
                    tcEventPeak = Math.max(tcEventPeak, s);
                    if (s < 0.2f) {
                        tcAbove = false;
                        tcHoldSince = 0;
                        tcSeen[tcStep]++;
                        (tcStep == 2 ? tcMouthPeaks : tcBrowPeaks).add(tcEventPeak);
                    }
                } else if (s > 0.3f) {
                    if (tcHoldSince == 0) {
                        tcHoldSince = now;
                    }
                    if (now - tcHoldSince >= 150) {
                        tcAbove = true;
                        tcEventPeak = s;
                    }
                } else {
                    tcHoldSince = 0;
                }
            }
            int ways = simple.faceMode ? 2 : 4;
            canvas.setChoices(null, null, -1, 0f, 0f, 0f);
            canvas.setCal(TC_WORDS[tcStep],
                "Way " + (tcStep + 1) + " of " + ways + "  -  " + times(tcSeen[tcStep])
                    + "  -  do it a few times",
                FullScreenCanvas.ARROW_NONE, frac);
            if (t >= TC_TRY_MS) {
                if (tcAbove) {
                    tcSeen[tcStep]++;
                    (tcStep == 2 ? tcMouthPeaks : tcBrowPeaks).add(tcEventPeak);
                }
                Log.i(TAG, "tap choice: " + TC_NAMES[tcStep] + " " + times(tcSeen[tcStep]));
                tcBeginStep(tcStep + 1);
            }
            return;
        }

        // Picking: the pointer moves as usual, and resting it on a tile for two seconds chooses it.
        moveCursor(gapFrames);
        int[] pos = cursorController.getCursorPositionXY();
        String[] labels = new String[6];
        boolean[] enabled = new boolean[6];
        for (int i = 0; i < 4; i++) {
            boolean offered = !(simple.faceMode && i >= 2);
            enabled[i] = offered && tcSeen[i] > 0;
            labels[i] = TC_NAMES[i] + "\n" + (offered ? times(tcSeen[i]).replace("not seen yet", "not seen")
                : "steers the pointer");
        }
        labels[4] = TC_NAMES[4] + "\n" + "rest the pointer to tap";
        enabled[4] = true;
        labels[5] = TC_NAMES[5] + "\n" + "no change";
        enabled[5] = true;
        canvas.setCal("Which felt best for tapping?", "Move the yellow dot onto it and hold still",
            FullScreenCanvas.ARROW_NONE, 0f);
        canvas.setChoices(labels, enabled, tcHover, 0f, pos[0], pos[1]);
        int hit = canvas.choiceAt(pos[0], pos[1]);
        if (hit != tcHover) {
            tcHover = hit;
            tcHoverSince = now;
        }
        float frac = hit >= 0 ? (now - tcHoverSince) / (float) TC_PICK_MS : 0f;
        canvas.setChoices(labels, enabled, tcHover, frac, pos[0], pos[1]);
        if (hit >= 0 && frac >= 1f) {
            applyTapChoice(hit);
            tcStep = 5;
            tcStepStart = now;
        } else if (t > TC_PICK_LIMIT_MS) {
            tcDoneMsg = "Nothing chosen. Tapping stays as it was.";
            tcStep = 5;
            tcStepStart = now;
        }
    }

    private void applyTapChoice(int choice) {
        if (choice == 5) {
            tcDoneMsg = "No change. Tapping stays as it was.";
            return;
        }
        BlendshapeEventTriggerConfig.Blendshape none = BlendshapeEventTriggerConfig.Blendshape.NONE;
        BlendshapeEventTriggerConfig.Blendshape shape = choice == 2
            ? BlendshapeEventTriggerConfig.Blendshape.OPEN_MOUTH
            : choice == 3 ? BlendshapeEventTriggerConfig.Blendshape.RAISE_BOTH_EYEBROWS : none;
        android.content.SharedPreferences prefs = getSharedPreferences(SimpleConfig.PREFS, MODE_PRIVATE);
        prefs.edit()
            .putBoolean(SimpleConfig.K_BLINK, choice == 0)
            .putBoolean(SimpleConfig.K_WINK, choice == 1)
            .putBoolean(SimpleConfig.K_DWELL, choice == 4)
            .apply();
        int size = 50;
        if (shape != none) {
            // The tap level sits a bit over half of what this person's own tries reached.
            float peak = pct(choice == 2 ? tcMouthPeaks : tcBrowPeaks, 0.5f);
            size = Math.round(100f * Math.max(0.2f, Math.min(0.7f, peak * 0.6f)));
            // One gesture, one job: take it off any other action it was set to.
            int idx = BlendshapeEventTriggerConfig.BLENDSHAPE_FROM_ORDER_IN_UI.indexOf(shape);
            for (BlendshapeEventTriggerConfig.EventType et : BlendshapeEventTriggerConfig.EventType.values()) {
                if (et != BlendshapeEventTriggerConfig.EventType.CURSOR_TOUCH
                    && et != BlendshapeEventTriggerConfig.EventType.NONE
                    && prefs.getInt(et.toString(), -1) == idx) {
                    BlendshapeEventTriggerConfig.writeBindingConfig(this, none, et, 50);
                }
            }
        }
        BlendshapeEventTriggerConfig.writeBindingConfig(
            this, shape, BlendshapeEventTriggerConfig.EventType.CURSOR_TOUCH, size);
        simple.load();
        Log.i(TAG, "tap choice: picked " + TC_NAMES[choice] + " size " + size);
        tcDoneMsg = "Tapping is now: " + TC_NAMES[choice];
    }

    private static float pct(java.util.ArrayList<Float> v, float q) {
        if (v.isEmpty()) {
            return 0f;
        }
        java.util.Collections.sort(v);
        return v.get(Math.min(v.size() - 1, Math.max(0, (int) (q * (v.size() - 1)))));
    }

    private void finishBlinkCal() {
        java.util.ArrayList<Float> openMax = new java.util.ArrayList<>();
        java.util.ArrayList<Float> openMin = new java.util.ArrayList<>();
        for (float[] s : bcData.get(0)) {
            openMax.add(Math.max(s[0], s[1]));
            openMin.add(Math.min(s[0], s[1]));
        }
        java.util.ArrayList<Float> shutMax = new java.util.ArrayList<>();
        for (float[] s : bcData.get(1)) {
            shutMax.add(Math.max(s[0], s[1]));
        }
        java.util.ArrayList<Float> winkMin = new java.util.ArrayList<>();
        for (float[] s : bcData.get(2)) {
            winkMin.add(Math.min(s[0], s[1]));
        }
        float oMax = pct(openMax, 0.5f);
        float oMin = pct(openMin, 0.5f);
        float sMax = pct(shutMax, 0.2f);
        float wMin = pct(winkMin, 0.2f);
        java.util.ArrayList<Float> diffs = new java.util.ArrayList<>();
        for (float[] s : bcData.get(2)) {
            float mn = Math.min(s[0], s[1]);
            if (mn <= wMin + 0.1f) {
                diffs.add(Math.max(s[0], s[1]) - mn);
            }
        }
        float wDiff = pct(diffs, 0.5f);
        Log.i(TAG, String.format(java.util.Locale.UK,
            "blink cal: openMax=%.2f openMin=%.2f shutMax=%.2f winkMin=%.2f winkDiff=%.2f n=%d,%d,%d",
            oMax, oMin, sMax, wMin, wDiff, bcData.get(0).size(), bcData.get(1).size(), bcData.get(2).size()));
        float shut = 0f;
        float wink = 0f;
        float winkDiff = 0f;
        StringBuilder missed = new StringBuilder();
        if (oMax > 0.3f && sMax < oMax * 0.7f) {
            shut = Math.max(0.25f, Math.min(0.8f, (oMax + sMax) / 2f));
        } else {
            missed.append("both eyes closing");
        }
        if (oMin > 0.3f && wMin < oMin * 0.75f && wDiff > 0.1f) {
            wink = Math.max(0.3f, Math.min(0.85f, (oMin + wMin) / 2f));
            winkDiff = Math.max(0.08f, Math.min(0.4f, wDiff * 0.5f));
        } else {
            missed.append(missed.length() == 0 ? "" : ", ").append("a wink");
        }
        simple.saveBlinkCal(shut, wink, winkDiff);
        bcDoneMsg = missed.length() == 0
            ? "All set. Blink and wink are now set to your eyes."
            : "Saved what I could, but I did not see: " + missed + ". Try again for that.";
    }

    private void calibrationStep() {
        long now = SystemClock.uptimeMillis();
        long t = now - calStepStart;
        FullScreenCanvas canvas = serviceUiManager.fullScreenCanvas;
        float[] head = facelandmarkerHelper.getHeadCoordXY();
        cursorController.holdStill(head, screenSize.x, screenSize.y);

        if (calStep >= 5) {
            canvas.setCal(calDoneMsg, "Next: blink and wink", FullScreenCanvas.ARROW_NONE, 0f);
            if (t > 3000) {
                calStep = -1;
                dwellInit = false;
                lastStuck = null;
                startBlinkCal();
                bcOffset = 5;
            }
            return;
        }
        if (!facelandmarkerHelper.isFaceVisible) {
            if (calLostSince == 0) {
                calLostSince = now;
            }
            if (now - calLostSince > 15000) {
                // Nobody there: give up rather than cover the screen for ever.
                calStep = -1;
                calLostSince = 0;
                canvas.setCal(null, null, FullScreenCanvas.ARROW_NONE, 0f);
                return;
            }
            calStepStart = now;
            calSumX = 0f;
            calSumY = 0f;
            calCount = 0;
            canvas.setCal("I can't see a face",
                "Move so the whole face is in the small camera picture", FullScreenCanvas.ARROW_NONE, 0f);
            return;
        }
        calLostSince = 0;
        float[] bs = facelandmarkerHelper.getBlendshapes();
        if (t >= CAL_READY_MS) {
            if (!calEyes) {
                float[] pose = absPose();
                calSumX += pose[0];
                calSumY += pose[1];
                calCount++;
            } else if (bs != null && Math.min(bs[9], bs[10]) < 0.4f) {
                float[] hv = CursorController.eyeHV(bs);
                calSumX += hv[0];
                calSumY += hv[1];
                calCount++;
            }
        }
        String[] words = calEyes ? CAL_EYE_WORDS : CAL_HEAD_WORDS;
        String second = "Step " + (calStep + 1) + " of 8" +  (t >= CAL_READY_MS ? "  -  hold it there" : "");
        canvas.setCal(words[calStep], second, CAL_ARROWS[calStep],
            (t - CAL_READY_MS) / (float) CAL_SAMPLE_MS);
        if (t >= CAL_READY_MS + CAL_SAMPLE_MS) {
            if (calCount >= 5) {
                calPoint[calStep][0] = calSumX / calCount;
                calPoint[calStep][1] = calSumY / calCount;
                calStep++;
            }
            calStepStart = now;
            calSumX = 0f;
            calSumY = 0f;
            calCount = 0;
            if (calStep == 5) {
                finishCalibration();
            }
        }
    }

    private void finishCalibration() {
        float cx = calPoint[0][0];
        float cy = calPoint[0][1];
        // Signed movement along the right axis for each direction.
        float left = calPoint[1][0] - cx;
        float right = calPoint[2][0] - cx;
        float up = calPoint[3][1] - cy;
        float down = calPoint[4][1] - cy;
        float[] reach = {Math.abs(left), Math.abs(right), Math.abs(up), Math.abs(down)};
        String[] names = {"left", "right", "up", "down"};
        float least = calEyes ? 0.05f : 0.8f;
        StringBuilder missed = new StringBuilder();
        float[] values = new float[4];
        for (int i = 0; i < 4; i++) {
            if (reach[i] < least) {
                missed.append(missed.length() == 0 ? "" : ", ").append(names[i]);
                values[i] = 0f;
            } else if (calEyes) {
                values[i] = reach[i];
            } else {
                // Facing an edge = the pointer at that edge.
                values[i] = reach[i];
            }
        }
        if (calEyes) {
            simple.saveCalibration(SimpleConfig.K_EYE_EXT, values);
            // If "left" read as right, the swap switches are set for you.
            boolean swapLR = reach[0] >= least && reach[1] >= least ? (left > 0f && right < 0f) : simple.swapLR;
            boolean swapUD = reach[2] >= least && reach[3] >= least ? (up > 0f && down < 0f) : simple.swapUD;
            simple.setSwaps(swapLR, swapUD);
            cursorController.setEyeBase(cx, cy);
        } else {
            simple.saveCalibration(simple.headKeys(), values);
            // Which way the nose travels in the camera picture for right and for down.
            simple.saveHeadDirs(right - left >= 0f ? 1f : -1f, down - up >= 0f ? 1f : -1f);
            cursorController.setAnchor(cx, cy);
        }
        cursorController.centreCursor(screenSize.x, screenSize.y);
        calDoneMsg = missed.length() == 0
            ? "All set. The pointer is in the middle."
            : "Saved, but I saw too little movement: " + missed + ". Try again for those.";
    }

    /** While paused: eyes shut for two seconds starts the pointer again. */
    private void pausedStep() {
        long now = SystemClock.uptimeMillis();
        int[] pos = cursorController.getCursorPositionXY();
        boolean shut = facelandmarkerHelper.isFaceVisible && facelandmarkerHelper.eyesClosed();
        float frac = 0f;
        FullScreenCanvas canvas = serviceUiManager.fullScreenCanvas;
        canvas.setPausedNote(helperPaused
            ? "Paused. Press the play button on the camera picture to start again."
            : "Paused. Close your eyes for 2 seconds to start again.");
        if (helperPaused) {
            shutSince = 0;
            canvas.setProgress(pos[0], pos[1], 0f);
            canvas.setBar(simple.showBar, true, -1);
            return;
        }
        if (shut) {
            if (shutSince == 0) {
                shutSince = now;
                blinkFired = false;
            }
            if (!blinkFired) {
                frac = (now - shutSince) / (float) SimpleConfig.RESUME_MS;
                if (frac >= 1f) {
                    // Stays "fired" until the eyes open, so starting again does not also tap.
                    blinkFired = true;
                    canvas.setProgress(pos[0], pos[1], 0f);
                    canvas.setBar(simple.showBar, false, -1);
                    cursorController.holdStill(facelandmarkerHelper.getHeadCoordXY(), screenSize.x, screenSize.y);
                    dwellInit = false;
                    togglePause();
                    return;
                }
            }
        } else {
            shutSince = 0;
            blinkFired = false;
        }
        canvas.setProgress(pos[0], pos[1], frac);
        canvas.setBar(simple.showBar, true, -1);
    }

    /** A tap that lands on one of our own bar buttons does that button's job instead. */
    public boolean handleBarTap(int[] pos) {
        // Any tap: hold-still must see the pointer move before it counts again.
        dwellArmed = false;
        dwellX = pos[0];
        dwellY = pos[1];
        // Held on the top or bottom edge, then a click: go back one step.
        if (simple != null && simple.edgeScroll && edgeDir != 0
            && SystemClock.uptimeMillis() - edgeSince >= 700) {
            Log.i(TAG, "edge click: back");
            edgeSince = SystemClock.uptimeMillis();
            performGlobalAction(GLOBAL_ACTION_BACK);
            return true;
        }
        if (simple == null || !simple.showBar) {
            return false;
        }
        int hit = serviceUiManager.fullScreenCanvas.barHit(pos[0], pos[1]);
        if (hit < 0) {
            return false;
        }
        float cx = screenSize.x / 2f;
        float cy = screenSize.y / 2f;
        float reach = screenSize.y * 0.22f;
        switch (hit) {
            case FullScreenCanvas.BAR_BACK:
                performGlobalAction(GLOBAL_ACTION_BACK);
                break;
            case FullScreenCanvas.BAR_HOME:
                performGlobalAction(GLOBAL_ACTION_HOME);
                break;
            case FullScreenCanvas.BAR_UP:
                // See what is above: the finger moves down the screen.
                dispatchGesture(CursorUtils.createSwipe(cx, cy - reach, 0, 2 * reach, 350), null, null);
                break;
            case FullScreenCanvas.BAR_DOWN:
                dispatchGesture(CursorUtils.createSwipe(cx, cy + reach, 0, -2 * reach, 350), null, null);
                break;
            case FullScreenCanvas.BAR_PAUSE:
                shutSince = 0;
                togglePause();
                break;
            case FullScreenCanvas.BAR_CENTRE:
                setCentre();
                return true;
            default:
                return false;
        }
        serviceUiManager.drawTouchDot(pos);
        return true;
    }

    private Boolean checkFaceVisibleInFrame() {
        if (facelandmarkerHelper == null) {
            return false;
        }
        return facelandmarkerHelper.isFaceVisible;
    }




    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        Log.d(TAG, "onConfigurationChanged");
        super.onConfigurationChanged(newConfig);


        // Temporary hide UIs while screen is rotating.
        serviceUiManager.hideAllWindows();

        windowManager.getDefaultDisplay().getRealSize(screenSize);


        // Rotate mediapipe input.
        if (windowManager != null && facelandmarkerHelper != null) {
            int newRotation = windowManager.getDefaultDisplay().getRotation();
            facelandmarkerHelper.setRotation(newRotation);
        }

        // On-going drag event will be cancel when screen is rotate.
        cursorController.prepareDragEnd(0, 0);
        serviceUiManager.fullScreenCanvas.clearDragLine();

        switch (serviceState)  {
            case ENABLE:
            case GLOBAL_STICK:
                serviceUiManager.showAllWindows();
            case PAUSE:
                serviceUiManager.showCameraBox();
                break;
            case DISABLE:
                break;

        }


    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}

    @NonNull
    @Override
    public Lifecycle getLifecycle() {
        return lifecycleRegistry;
    }
}
