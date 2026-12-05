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

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Message;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import androidx.annotation.NonNull;
import androidx.camera.core.ImageProxy;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.core.Delegate;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult;

/** The helper of camera feed. */
class FaceLandmarkerHelper extends HandlerThread {

    public static final String TAG = "FaceLandmarkerHelper";

    // number of allowed multiple detection works at the sametime.
    private static final int N_WORKS_LIMIT = 1;

    // Indicates if have new face landmarks detected.

    // Internal resolution for MediaPipe
    // this highly effect the performance.
    private static final float MP_WIDTH = 426.0f;
    private static final float MP_HEIGHT = 320.0f;
    // FaceTiles Pointer: the picture given to MediaPipe is twice Gameface's size so the eyes
    // are clear enough to read blinks; head positions are divided back so speeds stay the same.
    private static final int MP_SCALE = 2;
    private static final int EYE_BLINK_LEFT = 9;
    private static final int EYE_BLINK_RIGHT = 10;
    public volatile float blinkLeft = 0f;
    public volatile float blinkRight = 0f;
    /** How far both eyes are looking down (0 to 1). */
    public volatile float lookDown = 0f;
    public volatile float ear = 1f;
    public volatile float earOpen = 0f;
    public volatile float browGeo = 0f;
    /** Each eyebrow's height above its own eye, in eye-to-eye widths. */
    public volatile float browGeoA = 0f;
    public volatile float browGeoB = 0f;
    public volatile float mouthGeo = 0f;
    // Each eye on its own, for winks.
    public volatile float ear1 = 1f;
    public volatile float ear2 = 1f;
    public volatile float ear1Open = 0f;
    public volatile float ear2Open = 0f;

    private static final int TOTAL_BLENDSHAPES = 52;
    // FaceTiles Pointer: follow the tip of the nose (landmark 1), not the forehead (8). It moves
    // further for the same turn of the head, so small movements do more.
    private static final int FOREHEAD_INDEX = 1;

    public volatile boolean isRunning = false;

    // Configs for FaceLandmarks model.
    private static final float MIN_FACE_DETECTION_CONFIDENCE = 0.5f;
    private static final float MIN_FACE_TRACKING_CONFIDENCE = 0.5f;
    private static final float MIN_FACE_PRESENCE_CONFIDENCE = 0.5f;
    private static final int MAX_NUM_FACES = 1;
    private static final RunningMode RUNNING_MODE = RunningMode.LIVE_STREAM;

    private Context context;

    private FaceLandmarker faceLandmarker = null;

    public int frameWidth = 0;
    public int frameHeight = 0;

    float currHeadX = 0.f;
    float currHeadY = 0.f;

    public long mediapipeTimeMs = 0;
    public long preprocessTimeMs = 0;


    // tracking how many works in process.
    private int currentInWorks = 0;

    private Handler handler;
    public int mpInputWidth;
    public int mpInputHeight;
    private float[] currBlendshapes;

    /** How many milliseconds passed after previous image. */
    public long gapTimeMs = 1;

    public long prevCallbackTimeMs = 0;

    public long timeSinceLastMeasurement = 0;
    private long lastMeasurementTsMs;

    FaceLandmarker.FaceLandmarkerOptions options;
    public boolean isFaceVisible;
    public int frontCameraOrientation = 270;



    // Frame rotation state for MediaPipe graph.
    private int currentRotationState = Surface.ROTATION_0;

    public FaceLandmarkerHelper() {
        super(TAG);
    }


    public void setFrontCameraOrientation(int orientation) {
        frontCameraOrientation = orientation;
    }



    /**
     * Sets internal frame rotation state for the MediaPipe graph.
     *
     * @param rotationValue Current rotation of the device screen, the value should be {@link
     *     Surface#ROTATION_0}, {@link Surface#ROTATION_90}, {@link Surface#ROTATION_180} or {@link
     *     Surface#ROTATION_180}.
     */
    public void setRotation(int rotationValue) {
        currentRotationState = rotationValue;
        Log.i(TAG, "setRotation: " + rotationValue);
    }

    @SuppressLint("HandlerLeak")
    @Override
    protected void onLooperPrepared() {
        handler =
            new Handler() {
                @Override
                public void handleMessage(@NonNull Message msg) {
                    // Function for handle message from main thread.
                    detectLiveStream((ImageProxy) msg.obj);

                }
            };
    }

    public Handler getHandler() {
        return handler;
    }

    /**
     * Create and configure the {@link FaceLandmarker}.
     *
     * @param context context for assets file loading.
     */
    public void init(Context context) {

        Log.i(TAG, "init : " + Thread.currentThread());
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY);
        isRunning = true;

        currBlendshapes = new float[TOTAL_BLENDSHAPES];

        this.context = context;

        // Set general FaceLandmarker options.
        Log.i(TAG, "Init MediaPipe");
        BaseOptions.Builder baseOptionBuilder = BaseOptions.builder();
        baseOptionBuilder.setDelegate(Delegate.GPU);
        baseOptionBuilder.setModelAssetPath("face_landmarker.task");

        try {
            BaseOptions baseOptions = baseOptionBuilder.build();
            // Create an option builder with base options and specific
            // options only use for Face Landmarker.
            FaceLandmarker.FaceLandmarkerOptions.Builder optionsBuilder =
                FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(baseOptions)
                    .setMinFaceDetectionConfidence(MIN_FACE_DETECTION_CONFIDENCE)
                    .setMinTrackingConfidence(MIN_FACE_TRACKING_CONFIDENCE)
                    .setMinFacePresenceConfidence(MIN_FACE_PRESENCE_CONFIDENCE)
                    .setNumFaces(MAX_NUM_FACES)
                    .setOutputFaceBlendshapes(true)
                    .setOutputFacialTransformationMatrixes(true)
                    .setRunningMode(RUNNING_MODE);

            optionsBuilder.setResultListener(this::postProcessLandmarks);

            options = optionsBuilder.build();
            faceLandmarker = FaceLandmarker.createFromOptions(this.context, options);

        } catch (IllegalStateException e) {
            Log.e(TAG, "MediaPipe failed to load the task with error: " + e.getMessage());
        } catch (RuntimeException e) {
            Log.e(TAG, "Face Landmarker failed to load model with error: " + e.getMessage());
        }
    }


    /**
     * Converts the ImageProxy to MP Image and feed it to Mediapipe Graph.
     * @param imageProxy An image proxy from camera feed
     */
    public void detectLiveStream(ImageProxy imageProxy) {

        // Reject new work if exceed limit.
        if (currentInWorks >= N_WORKS_LIMIT) {
            imageProxy.close();
            return;
        }

        // Reject new work if not ready.
        if (!isRunning || (faceLandmarker == null) || (imageProxy == null)) {
            return;
        }

        currentInWorks += 1;
        long startPreprocessTimeMs = SystemClock.uptimeMillis();

        frameWidth = imageProxy.getWidth();
        frameHeight = imageProxy.getHeight();


        Bitmap bitmap = Bitmap.createBitmap(frameWidth, frameHeight, Bitmap.Config.ARGB_8888);

        bitmap.copyPixelsFromBuffer(imageProxy.getPlanes()[0].getBuffer());

        // Handle rotations.
        Matrix rotationMatrix = getRotationMatrix(imageProxy);

        Bitmap rotatedBitmap =
            Bitmap.createBitmap(
                bitmap, 0, 0, imageProxy.getWidth(), imageProxy.getHeight(), rotationMatrix, true);

        // Convert the input Bitmap object to an MPImage object to run inference.
        MPImage mpImage = new BitmapImageBuilder(rotatedBitmap).build();

        try {
            faceLandmarker.detectAsync(mpImage, SystemClock.uptimeMillis());
        } catch (RuntimeException e) {
            Log.e(TAG, "Face Landmarker failed to detect async: " + e.getMessage());
        }

        imageProxy.close();

        // True input resolution for post.
        mpInputWidth = mpImage.getWidth() / MP_SCALE;
        mpInputHeight = mpImage.getHeight() / MP_SCALE;

        preprocessTimeMs = SystemClock.uptimeMillis() - startPreprocessTimeMs;

    }

    @NonNull
    private Matrix getRotationMatrix(ImageProxy imageProxy) {
        Matrix matrix = new Matrix();

        // Front camera rotation constant is 270 degrees.
        int matrixRotDegrees = frontCameraOrientation;
        int widthCorrected = imageProxy.getWidth();
        int heightCorrected = imageProxy.getHeight();
        float mpWidthCorrected = MP_WIDTH;
        float mpHeightCorrected = MP_HEIGHT;
        switch (currentRotationState) {
            case Surface.ROTATION_0:
                break;
            case Surface.ROTATION_90:
                matrixRotDegrees = frontCameraOrientation + 90;
                widthCorrected = imageProxy.getHeight();
                heightCorrected = imageProxy.getWidth();
                mpWidthCorrected = MP_HEIGHT;
                mpHeightCorrected = MP_WIDTH;
                break;
            case Surface.ROTATION_180:
                matrixRotDegrees = frontCameraOrientation + 180;
                widthCorrected = imageProxy.getWidth();
                heightCorrected = imageProxy.getHeight();
                mpWidthCorrected = MP_HEIGHT;
                mpHeightCorrected = MP_WIDTH;
                break;
            case Surface.ROTATION_270:
                matrixRotDegrees = frontCameraOrientation - 90;
                widthCorrected = imageProxy.getHeight();
                heightCorrected = imageProxy.getWidth();
                mpWidthCorrected = MP_HEIGHT;
                mpHeightCorrected = MP_WIDTH;
                break;
            default: // fall out
        }
        matrix.postRotate(matrixRotDegrees);
        matrix.postScale(-mpWidthCorrected / widthCorrected, mpHeightCorrected / heightCorrected);
        return matrix;
    }

    /**
     * Gets result landmarks and blendshapes then apply some scaling and save the value.
     *
     * @param result The result of face landmarker.
     * @param input The input image of face landmarker.
     */
    private void postProcessLandmarks(FaceLandmarkerResult result, MPImage input) {
        currentInWorks -= 1;
        mediapipeTimeMs = SystemClock.uptimeMillis() - result.timestampMs();
        input.close();

        if (!isRunning) {
            ensurePauseThread();
        }

        if (!result.faceLandmarks().isEmpty()) {
            isFaceVisible = true;
            currHeadX = result.faceLandmarks().get(0).get(FOREHEAD_INDEX).x() * mpInputWidth;
            currHeadY = result.faceLandmarks().get(0).get(FOREHEAD_INDEX).y() * mpInputHeight;

            if (result.faceBlendshapes().isPresent()) {
                // Convert from Category to simple float array.
                for (int i = 0; i < TOTAL_BLENDSHAPES; i++) {
                    currBlendshapes[i] = result.faceBlendshapes().get().get(0).get(i).score();
                }
                blinkLeft = currBlendshapes[EYE_BLINK_LEFT];
                blinkRight = currBlendshapes[EYE_BLINK_RIGHT];
                // 11 and 12 are "eye look down" left and right.
                lookDown = Math.min(currBlendshapes[11], currBlendshapes[12]);
            }
            // How open the eyes are, from the eyelid points (same check as FaceTiles).
            java.util.List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> p =
                result.faceLandmarks().get(0);
            if (p.size() > 454) {
                // Where the nose points, measured against the head itself: the nose tip's offset
                // from the middle of the head (halfway between the two sides of the face, by the
                // ears), in face-widths. Moving the whole head, the chair or the tablet does not
                // change it; only turning or tipping the head does.
                float sx = (p.get(234).x() + p.get(454).x()) / 2f * mpInputWidth;
                float sy = (p.get(234).y() + p.get(454).y()) / 2f * mpInputHeight;
                float fw = (float) Math.hypot(
                    (p.get(234).x() - p.get(454).x()) * mpInputWidth,
                    (p.get(234).y() - p.get(454).y()) * mpInputHeight);
                midX = sx;
                midY = sy;
                // Which way the head faces, in degrees, from the 3D fit of the whole face (all
                // the face points together, so it stays steady when one side of the face turns
                // out of sight). Sideways turn and up/down tip.
                boolean fromFit = false;
                if (result.facialTransformationMatrixes().isPresent()
                    && !result.facialTransformationMatrixes().get().isEmpty()) {
                    float[] m = result.facialTransformationMatrixes().get().get(0);
                    if (m != null && m.length >= 11) {
                        // Third column = the way the face points (column-major 4x4).
                        double fx = m[8];
                        double fy = m[9];
                        double fz = m[10];
                        double len = Math.sqrt(fx * fx + fy * fy + fz * fz);
                        if (len > 0.0001) {
                            poseX = (float) Math.toDegrees(Math.atan2(fx, fz));
                            poseY = (float) -Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, fy / len))));
                            fromFit = true;
                        }
                    }
                }
                if (!fromFit && fw > 1f) {
                    poseX = (float) Math.toDegrees(Math.atan(2.0 * (currHeadX - sx) / fw));
                    poseY = (float) Math.toDegrees(Math.atan(2.0 * (currHeadY - sy) / fw));
                }
            }
            if (p.size() > 386) {
                // How high the eyebrows sit above the eyes, in eye-to-eye widths. A real raise
                // lifts the brow away from the eye; only looking up does not.
                float eyeSpan = lidGap(p, 33, 263);
                if (eyeSpan > 0.0001f) {
                    // Brow to the corners of the same eye (corners stay put when the eye looks about).
                    float bl = (lidGap(p, 105, 33) + lidGap(p, 105, 133)) / 2f;
                    float br = (lidGap(p, 334, 362) + lidGap(p, 334, 263)) / 2f;
                    browGeo = (bl + br) / 2f / eyeSpan;
                    // For gestures: the same distances measured in depth as well, so that
                    // tipping the head back or forward does not change them.
                    float span3 = gap3(p, 33, 263);
                    if (span3 > 0.0001f) {
                        browGeoA = (gap3(p, 105, 33) + gap3(p, 105, 133)) / 2f / span3;
                        browGeoB = (gap3(p, 334, 362) + gap3(p, 334, 263)) / 2f / span3;
                    }
                    // How far the middle of the mouth sits to one side of the line from under
                    // the nose to the chin, in eye-to-eye widths. Pulling the mouth sideways
                    // moves it off that line; turning the head or the eyes does not.
                    float w = Math.max(mpInputWidth, 1);
                    float h = Math.max(mpInputHeight, 1);
                    float ax = p.get(2).x() * w;
                    float ay = p.get(2).y() * h;
                    float bx = p.get(152).x() * w;
                    float by = p.get(152).y() * h;
                    float mx = (p.get(61).x() + p.get(291).x()) / 2f * w;
                    float my = (p.get(61).y() + p.get(291).y()) / 2f * h;
                    float len = (float) Math.hypot(bx - ax, by - ay);
                    if (len > 0.0001f) {
                        mouthGeo = ((bx - ax) * (my - ay) - (by - ay) * (mx - ax)) / len / eyeSpan;
                    }
                }
            }
            if (p.size() > 386) {
                float e =   (lidGap(p, 159, 145) / Math.max(lidGap(p, 33, 133), 0.0001f)
                    + lidGap(p, 386, 374) / Math.max(lidGap(p, 362, 263), 0.0001f)) / 2f;
                ear = e;
                float e1 = lidGap(p, 159, 145) / Math.max(lidGap(p, 33, 133), 0.0001f);
                float e2 = lidGap(p, 386, 374) / Math.max(lidGap(p, 362, 263), 0.0001f);
                ear1 = e1;
                ear2 = e2;
                if (earOpen <= 0f) {
                    earOpen = e;
                    ear1Open = e1;
                    ear2Open = e2;
                }
                if (Math.max(blinkLeft, blinkRight) < 0.4f) {
                    ear1Open = ear1Open * 0.98f + e1 * 0.02f;
                    ear2Open = ear2Open * 0.98f + e2 * 0.02f;
                }
                if (Math.min(blinkLeft, blinkRight) < 0.3f) {
                    earOpen = earOpen * 0.98f + e * 0.02f;
                }
            }

            timeSinceLastMeasurement = SystemClock.uptimeMillis() - lastMeasurementTsMs;
            lastMeasurementTsMs = SystemClock.uptimeMillis();
        } else {
            isFaceVisible = false;
        }

        long ts = SystemClock.uptimeMillis();
        gapTimeMs = ts - prevCallbackTimeMs;
        prevCallbackTimeMs = ts;
    }

    /** Get user's head X, Y coordinate in image space. */
    private float lidGap(
        java.util.List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> p, int a, int b) {
        float dx = (p.get(a).x() - p.get(b).x()) * Math.max(mpInputWidth, 1);
        float dy = (p.get(a).y() - p.get(b).y()) * Math.max(mpInputHeight, 1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /** Distance between two face points in three dimensions (depth is in picture-width units). */
    private float gap3(
        java.util.List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> p, int a, int b) {
        float w = Math.max(mpInputWidth, 1);
        float dx = (p.get(a).x() - p.get(b).x()) * w;
        float dy = (p.get(a).y() - p.get(b).y()) * Math.max(mpInputHeight, 1);
        float dz = (p.get(a).z() - p.get(b).z()) * w;
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Both eyes properly shut (not just looking down). */
    public boolean eyesClosed() {
        // Mostly the eyelid points: the blink score only reaches about 0.7 for some faces and
        // camera angles, so it is a helper, not the judge.
        float r = ear / Math.max(earOpen, 0.0001f);
        float r1 = ear1 / Math.max(ear1Open, 0.0001f);
        float r2 = ear2 / Math.max(ear2Open, 0.0001f);
        // Looking down at a phone held below the face drops the top eyelids, which looks like
        // closed eyes to the eyelid points. While the eyes look down, only a firm blink counts.
        if (lookDown > 0.45f && Math.min(blinkLeft, blinkRight) < 0.6f) {
            return false;
        }
        if (SimpleConfig.sShut > 0f) {
            // Measured for this person: both eyes closed past their own half-way point.
            return Math.max(r1, r2) < SimpleConfig.sShut;
        }
        if (Math.max(r1, r2) > 0.6f) {
            return false;   // one eye is still open: that is a wink, not a blink
        }
        return r < 0.35f || (Math.min(blinkLeft, blinkRight) > 0.4f && r < 0.55f);
    }

    /** One eye shut and the other clearly open. */
    public boolean winking() {
        if (SimpleConfig.sWink > 0f) {
            // Measured for this person: one eye closed as far as their own wink, the other
            // clearly more open, and not both shut.
            float c1 = ear1 / Math.max(ear1Open, 0.0001f);
            float c2 = ear2 / Math.max(ear2Open, 0.0001f);
            float mn = Math.min(c1, c2);
            float mx = Math.max(c1, c2);
            float shutAt = SimpleConfig.sShut > 0f ? SimpleConfig.sShut : 0.4f;
            return mn < SimpleConfig.sWink && (mx - mn) > SimpleConfig.sWinkDiff && mx >= shutAt;
        }
        float hi = Math.max(blinkLeft, blinkRight);
        float lo = Math.min(blinkLeft, blinkRight);
        if ((hi - lo) < 0.2f || hi < 0.4f) {
            return false;
        }
        // The eyelid points must agree: one eye really shut, the other really open. (The blink
        // score alone reads high for one eye when the camera sees the face from below or the side.)
        float a = ear1 / Math.max(ear1Open, 0.0001f);
        float b = ear2 / Math.max(ear2Open, 0.0001f);
        // (Winking squeezes the open eye a bit too, so it only has to be clearly more open.)
        return Math.min(a, b) < 0.5f && (Math.max(a, b) - Math.min(a, b)) > 0.18f;
    }

    private volatile float midX = 0f;
    private volatile float midY = 0f;

    /** The middle of the head in the camera picture (same units as the head position). */
    public float[] getMidXY() {
        return new float[] {midX, midY};
    }

    private volatile float poseX = 0f;
    private volatile float poseY = 0f;

    /** Nose direction relative to the head's own middle (see above). */
    /** How open each eye is against its own open value: {eye one, eye two}. */
    public float[] getEyeRatios() {
        return new float[] {
            ear1 / Math.max(ear1Open, 0.0001f), ear2 / Math.max(ear2Open, 0.0001f)};
    }

    public float[] getPoseXY() {
        return new float[] {poseX, poseY};
    }

    public float[] getHeadCoordXY() {
        return new float[] {currHeadX, currHeadY};
    }

    public float[] getBlendshapes() {

        return currBlendshapes;
    }

    /** Recreates {@link FaceLandmarker} and resume the process. */
    public void resumeThread() {
        faceLandmarker = FaceLandmarker.createFromOptions(this.context, options);
        isRunning = true;
    }


    /**
     * Completely pause the detection process.
     */
    public void pauseThread() {
        Log.i(TAG, "pauseThread");

        // There might be some image processing.
        isRunning = false;
        if (currentInWorks < 0) {
            ensurePauseThread();
        }
    }

    private void ensurePauseThread() {
        if (faceLandmarker != null) {
            faceLandmarker.close();
            faceLandmarker = null;
        }
    }

    /** Destroys {@link FaceLandmarker} and stop. */
    public void destroy() {
        Log.i(TAG, "destroy");
        isRunning = false;
        ensurePauseThread();
    }
}