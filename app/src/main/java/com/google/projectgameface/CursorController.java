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


import static androidx.core.math.MathUtils.clamp;

import android.content.Context;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

public class CursorController {

    private static final String TAG = "CursorController";


    /** How much you need to move the head to trigger teleport */
    private static final int TELEPORT_TRIGGER_THRESHOLD = 200;

    private static final int TELEPORT_MARGIN_TOP = 60;
    private static final int TELEPORT_MARGIN_BOTTOM = 60;

    private static final int TELEPORT_MARGIN_LEFT = 30;
    private static final int TELEPORT_MARGIN_RIGHT = 30;

    /** How fast cursor can go in teleport mode*/
    private static final double TELEPORT_LERP_SPEED = 0.15;


    // Cursor velocity.
    private float velX = 0.f;
    private float velY = 0.f;

    /** Cursor position.*/
    private double cursorPositionX;

    /** Cursor position.*/
    private double cursorPositionY;


    /** Invisible cursor when using teleport mode.*/
    private double teleportShadowX;
    private double teleportShadowY;

    /** Teleport mode helps user quickly jump to screen edge with small head turning.*/
    private boolean isTeleportMode = false;

    public boolean isDragging = false;

    private static final int MAX_BUFFER_SIZE = 100;

    /** Array for storing user face coordinate x coordinate (detected from FaceLandmarks). */
    ArrayList<Float> faceCoordXBuffer;

    /** Array for storing user face coordinate y coordinate (detected from FaceLandmarks). */
    ArrayList<Float> faceCoordYBuffer;

    private float prevX = 0.f;
    private float prevY = 0.f;
    private float prevSmallStepX = 0.0f;
    private float prevSmallStepY = 0.0f;

    public float dragStartX = 0.f;
    public float dragStartY = 0.f;
    public float dragEndX = 0.f;
    public float dragEndY = 0.f;

    private int screenWidth = 0;
    private int screenHeight = 0;

    public CursorMovementConfig cursorMovementConfig;

    /** A Config define which face shape should trigger which event */
    BlendshapeEventTriggerConfig blendshapeEventTriggerConfig;

    /** Keep tracking if any event is triggered. */
    private final HashMap<BlendshapeEventTriggerConfig.EventType, Boolean> blendshapeEventTriggeredTracker = new HashMap<>();

    /**
     * Calculate cursor movement and keeping track of face action events.
     *
     * @param context Context for open SharedPreference
     */
    public CursorController(Context context) {
        faceCoordXBuffer = new ArrayList<>();
        faceCoordYBuffer = new ArrayList<>();

        // Create cursor movement config and initialize;
        cursorMovementConfig = new CursorMovementConfig(context);
        cursorMovementConfig.updateAllConfigFromSharedPreference();

        // Create blendshape event trigger config and initialize;
        blendshapeEventTriggerConfig = new BlendshapeEventTriggerConfig(context);
        blendshapeEventTriggerConfig.updateAllConfigFromSharedPreference();

        // Init blendshape event tracker.
        for (BlendshapeEventTriggerConfig.EventType eventType : BlendshapeEventTriggerConfig.EventType.values()) {
            blendshapeEventTriggeredTracker.put(eventType, false);
        }
    }

    /** Scale cursor velocity X, Y with different multiplier in each axis. */
    private float[] asymmetryScaleXy(float velX, float velY) {
        // Speed multiplier in X axis.
        float multiplierX =
            (velX > 0)
                ? cursorMovementConfig.get(CursorMovementConfig.CursorMovementConfigType.RIGHT_SPEED)
                : cursorMovementConfig.get(CursorMovementConfig.CursorMovementConfigType.LEFT_SPEED);

        // Speed multiplier in Y axis.
        float multiplierY =
            (velY > 0)
                ? cursorMovementConfig.get(CursorMovementConfig.CursorMovementConfigType.DOWN_SPEED)
                : cursorMovementConfig.get(CursorMovementConfig.CursorMovementConfigType.UP_SPEED);

        return new float[] {velX * multiplierX, velY * multiplierY};
    }

    /**
     * Calculate cursor velocity from face coordinate location. Use getVelX() and get getVelY() to
     * receive it.
     */
    private void updateVelocity(float[] faceCoordXy) {
        float faceCoordX = faceCoordXy[0];
        float faceCoordY = faceCoordXy[1];

        faceCoordXBuffer.add(faceCoordX);
        faceCoordYBuffer.add(faceCoordY);

        // Calculate speed
        float tempVelX = faceCoordX - prevX;
        float tempVelY = faceCoordY - prevY;

        float[] result = asymmetryScaleXy(tempVelX, tempVelY);

        this.velX = result[0];
        this.velY = result[1];

        // History
        prevX = faceCoordX;
        prevY = faceCoordY;

        if (faceCoordXBuffer.size() > MAX_BUFFER_SIZE) {
            faceCoordXBuffer.remove(0);
            faceCoordYBuffer.remove(0);
        }
    }

    /**
     * Create performable event from blendshapes array if its threshold value reach the threshold.
     *
     * @param blendshapes The blendshapes array from MediaPipe FaceLandmarks model.
     * @return EventType that should be trigger. Will be {@link BlendshapeEventTriggerConfig.EventType#NONE} if no valid event.
     */
    public BlendshapeEventTriggerConfig.EventType createCursorEvent(float[] blendshapes) {
        // Loop over registered event-blendshape-threshold pairs.
        for (Map.Entry<BlendshapeEventTriggerConfig.EventType, BlendshapeEventTriggerConfig.BlendshapeAndThreshold> entry :
            blendshapeEventTriggerConfig.getAllConfig().entrySet()) {
            BlendshapeEventTriggerConfig.EventType eventType = entry.getKey();
            BlendshapeEventTriggerConfig.BlendshapeAndThreshold blendshapeAndThreshold = entry.getValue();

            if (blendshapeAndThreshold.shape() == BlendshapeEventTriggerConfig.Blendshape.NONE) {
                continue;
            }
            if (blendshapeEventTriggeredTracker.get(eventType) == null) {
                continue;
            }
            BlendshapeEventTriggerConfig.Blendshape shape = blendshapeAndThreshold.shape();
            float score = shapeScore(shape, blendshapes);

            boolean eventTriggered = Boolean.TRUE.equals(blendshapeEventTriggeredTracker.get(eventType));

            if (!eventTriggered && (score > blendshapeAndThreshold.threshold())) {
                blendshapeEventTriggeredTracker.put(eventType, true);
                if (eventType == BlendshapeEventTriggerConfig.EventType.SHOW_APPS) {
                    Log.i(
                        TAG,
                        eventType
                            + " "
                            + blendshapeAndThreshold.shape()
                            + " "
                            + score
                            + " "
                            + blendshapeAndThreshold.threshold());
                }

                // Return the correspond event (te be trigger in Accessibility service).

                if (eventType == BlendshapeEventTriggerConfig.EventType.CURSOR_RESET)
                {
                    isTeleportMode = true;
                    teleportShadowX = (double) this.screenWidth / 2;
                    teleportShadowY = (double) this.screenHeight / 2;
                }

                return eventType;

            } else if (eventTriggered && (score <= blendshapeAndThreshold.threshold())) {
                // Reset the trigger.
                blendshapeEventTriggeredTracker.put(eventType, false);
                if (eventType == BlendshapeEventTriggerConfig.EventType.CURSOR_RESET)
                {
                    isTeleportMode=false;
                }

            } else {
                // check next gesture.
                continue;
            }
        }

        // No action.
        return BlendshapeEventTriggerConfig.EventType.NONE;
    }

    /**
     * Calculate cursor's translation XY and smoothing.
     *
     * @param faceCoordXy User head coordinate x,y from FaceLandmarks tracker.
     * @param gapFrames How many screen frame with no update from FaceLandmarks. Used when calculate
     *     smoothing.
     */
    public float[] getCursorTranslateXY(float[] faceCoordXy, int gapFrames) {
        this.updateVelocity(faceCoordXy);
        int smooth = (int) cursorMovementConfig.get(CursorMovementConfig.CursorMovementConfigType.SMOOTH_POINTER);

        float smallStepX = (smooth * prevSmallStepX + velX / (float) gapFrames) / (smooth + 1);
        float smallStepY = (smooth * prevSmallStepY + velY / (float) gapFrames) / (smooth + 1);

        prevSmallStepX = smallStepX;
        prevSmallStepY = smallStepY;

        return new float[] {smallStepX, smallStepY};
    }

    /**
     * Set start point for drag action.
     *
     * @param x coordinate x of cursor.
     * @param y coordinate y of cursor.
     */
    public void prepareDragStart(float x, float y) {
        dragStartX = x;
        dragStartY = y;
        isDragging = true;
    }

    /**
     * Set end point for drag action.
     *
     * @param x coordinate x of cursor.
     * @param y coordinate y of cursor.
     */
    public void prepareDragEnd(float x, float y) {
        dragEndX = x;
        dragEndY = y;
        isDragging = false;
    }



    private double[] getTeleportLocation()
    {
        double teleportDegrees;
        double screenCenterX = (double) this.screenWidth / 2;
        double screenCenterY = (double) this.screenHeight /2;

        double distanceFromCenter = euclideanDistance(
            screenCenterX,
            screenCenterY,
            teleportShadowX,
            teleportShadowY);

        // Reject, go to screen center.
        if (distanceFromCenter < TELEPORT_TRIGGER_THRESHOLD)
        {
            return new double[]{screenCenterX, screenCenterY};
        }

        // Calculate teleport location.
        double angle1 = Math.atan2(0, 1);
        double angle2 = Math.atan2(
            teleportShadowY - screenCenterY,
            teleportShadowX - screenCenterX
        );

        teleportDegrees =  Math.toDegrees(angle1 - angle2);

        teleportDegrees = (teleportDegrees + 360) % 360;
        double segmentSize = 360.0 / 8;
        int segmentIndex = (int) Math.floor((teleportDegrees + segmentSize / 2 )/ segmentSize);


        // Teleport edges.
        int edgeMinX = TELEPORT_MARGIN_LEFT;
        int edgeCenterX = (int) screenCenterX;
        int edgeMaxX = this.screenWidth - TELEPORT_MARGIN_RIGHT;

        int edgeMinY = TELEPORT_MARGIN_TOP;
        int edgeCenterY = (int) screenCenterY;
        int edgeMaxY = this.screenHeight - TELEPORT_MARGIN_BOTTOM;

        switch (segmentIndex){
            case 0:
            case 8:
                // East.
                return new double[]{edgeMaxX, edgeCenterY};

            case 7:
                // South-East.
                return new double[]{edgeMaxX, edgeMaxY};
            case 1:
                // North-East.
                return new double[]{edgeMaxX, edgeMinY};
            case 2:
                // North.
                return new double[]{edgeCenterX, edgeMinY};
            case 3:
                // North-West.
                return new double[]{edgeMinX, edgeMinY};
            case 4:
                // West.
                return new double[]{edgeMinX, edgeCenterY};
            case 5:
                // South-West.
                return new double[]{edgeMinX, edgeMaxY};
            case 6:
                // South.
                return new double[]{edgeCenterX, edgeMaxY};
            default:
                // Should never be reached.
                return new double[]{edgeCenterX,edgeCenterY};

        }
    }


    private static double euclideanDistance(double vecAX, double vecAY, double vecBX, double vecBY)
    {
        double dx = vecBX - vecAX;
        double dy = vecBY - vecAY;

        double dxSquared = dx * dx;
        double dySquared = dy * dy;

        return Math.sqrt(dxSquared + dySquared);
    }


    /**
     * Update internal cursor position.
     * @param headCoordXY User head coordinate.
     * @param gapFrames How many frames we use to wait for the FaceLandmarks model.
     * @param screenWidth Screen size for prevent cursor move out of of the screen.
     * @param screenHeight Screen size for prevent cursor move out of of the screen.
     */
    public void updateInternalCursorPosition(float[] headCoordXY,int gapFrames,
        int screenWidth, int screenHeight
    ){

        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;

        // How far we should move this frame.
        float[] offsetXY =  this.getCursorTranslateXY(
            headCoordXY,
            gapFrames);


        // In teleport mode, apply offset to shadow cursor
        // but teleport the real cursor.
        if (isTeleportMode) {
            teleportShadowX += offsetXY[0];
            teleportShadowY += offsetXY[1];

            // Clamp x, y to screen.
            teleportShadowX = clamp(teleportShadowX, 0, screenWidth);
            teleportShadowY = clamp(teleportShadowY, 0, screenHeight);

            double[] teleportLocation = getTeleportLocation();
            cursorPositionX = cursorPositionX * (1 - TELEPORT_LERP_SPEED) + teleportLocation[0] * TELEPORT_LERP_SPEED;
            cursorPositionY = cursorPositionY * (1 - TELEPORT_LERP_SPEED) + teleportLocation[1] * TELEPORT_LERP_SPEED;

            return;
        }

        cursorPositionX += offsetXY[0];
        cursorPositionY += offsetXY[1];

        // Clamp x, y to screen.
        cursorPositionX =
            clamp(cursorPositionX,
                0,
                screenWidth);

        cursorPositionY =
            clamp(
                cursorPositionY,
                0,
                screenHeight);

    }



    // ---- FaceTiles Pointer additions ----
    public SimpleConfig simple;
    private static final float DEFAULT_MULTIPLIER =
        CursorMovementConfig.InitialRawValue.DEFAULT_SPEED * CursorMovementConfig.RawConfigMultiplier.RIGHT_SPEED;

    /** Sideways and up/down eye direction from the blendshapes: + = person's right, + = down. */
    public static float[] eyeHV(float[] b) {
        return new float[] {
            (b[15] + b[14]) / 2f - (b[13] + b[16]) / 2f,
            (b[11] + b[12]) / 2f - (b[17] + b[18]) / 2f
        };
    }

    public void setEyeBase(float h, float v) {
        eyeBaseH = h;
        eyeBaseV = v;
        eyeBaseN = EYE_WARM;
        eyeH = 0f;
        eyeV = 0f;
    }

    // After calibration the pointer goes where the nose points: the middle pose is the middle of
    // the screen and the pose measured for each edge is that edge.
    private float anchorX = 0f;
    private float anchorY = 0f;
    private boolean anchorSet = false;
    private float smoothU = 0f;
    private float smoothW = 0f;
    private boolean smoothInit = false;
    public volatile float diagU = 0f;
    public volatile float diagW = 0f;

    /** This head position now means "middle of the screen". */
    public void setAnchor(float x, float y) {
        anchorX = x;
        anchorY = y;
        anchorSet = true;
        smoothInit = false;
    }

    /** The calibrated middle {turn, tip}, or null when there is none yet. */
    public float[] getAnchor() {
        return anchorSet ? new float[] {anchorX, anchorY} : null;
    }

    public void clearAnchor() {
        anchorSet = false;
    }

    private float speedScale() {
        return cursorMovementConfig.get(CursorMovementConfig.CursorMovementConfigType.RIGHT_SPEED)
            / DEFAULT_MULTIPLIER;
    }

    /** Slide towards a target point: quickly when far away, gently when close (steadies jitter). */
    private void glideTo(double targetX, double targetY, double slow, double fast) {
        targetX = clamp(targetX, 0, screenWidth);
        targetY = clamp(targetY, 0, screenHeight);
        double dist = Math.hypot(targetX - cursorPositionX, targetY - cursorPositionY);
        double a = clamp(slow + dist / 400.0, slow, fast);
        cursorPositionX += (targetX - cursorPositionX) * a;
        cursorPositionY += (targetY - cursorPositionY) * a;
    }

    /**
     * Measured reach to an edge. A direction measured much shorter than its opposite (down often
     * is) is lifted to three quarters of the opposite, or the pointer slams into that edge.
     */
    private float reach(int dir) {
        int other = dir == SimpleConfig.LEFT ? SimpleConfig.RIGHT
            : dir == SimpleConfig.RIGHT ? SimpleConfig.LEFT
            : dir == SimpleConfig.UP ? SimpleConfig.DOWN : SimpleConfig.UP;
        return Math.max(simple.headGain[dir], simple.headGain[other] * 0.75f);
    }

    /** Calibrated head mode: nose position maps straight onto the screen. */
    public void updateAbsolute(float[] head, int screenWidth, int screenHeight) {
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        if (!anchorSet) {
            setAnchor(head[0], head[1]);
        }
        float u = (head[0] - anchorX) * simple.headDirX;   // + = right
        float w = (head[1] - anchorY) * simple.headDirY;   // + = down
        // Steady the nose reading: small wobbles are smoothed hard, real movements pass quickly.
        // A direction with a short reach (often down) is steadied more, as each wobble is bigger there.
        float ru = reach(u > 0 ? SimpleConfig.RIGHT : SimpleConfig.LEFT);
        float rw = reach(w > 0 ? SimpleConfig.DOWN : SimpleConfig.UP);
        if (!smoothInit) {
            smoothU = u;
            smoothW = w;
            smoothInit = true;
        }
        float au = (float) clamp(0.12 + Math.abs(u - smoothU) / (ru * 0.25), 0.12, 1.0);
        float aw = (float) clamp(0.12 + Math.abs(w - smoothW) / (rw * 0.25), 0.12, 1.0);
        smoothU += (u - smoothU) * au;
        smoothW += (w - smoothW) * aw;
        u = smoothU;
        w = smoothW;
        diagU = u;
        diagW = w;
        float k = speedScale();
        float nx = u / ru * k;
        float ny = w / rw * k;
        // Like a mouse at the edge of a mat: pushing past an edge moves "middle" along with the
        // nose, so the pointer comes straight back when the nose does (and a change of sitting
        // position sorts itself out).
        // (Only when far past an edge, so the calibrated middle is not nudged by small overshoots.)
        // The middle never moves by itself: past an edge the pointer just waits on the edge, and
        // comes back when the head does. Only Set centre, a double blink or Calibrate move it.
        nx = (float) clamp(nx, -1.0, 1.0);
        ny = (float) clamp(ny, -1.0, 1.0);
        glideTo(screenWidth / 2.0 + nx * screenWidth / 2.0,
            screenHeight / 2.0 + ny * screenHeight / 2.0, 0.08, 0.5);
    }

    // Face-movement mode: the pointer is steered like a joystick by the mouth and eyebrows.
    /** Eyebrow height above the eyes, set by the service each frame. */
    // Eyebrow gestures: looking up fools the camera's eyebrow score, so a "raise eyebrow"
    // gesture also needs the brow to have really lifted away from the eye.
    private final float[] browRest = new float[2];
    private float browLift = 0f;
    /** The smaller of the two eyebrows' lifts: both must be up for "both eyebrows". */
    private float browLiftBoth = 0f;
    public volatile float diagBrowLift = 0f;

    /** Call every tick with each eyebrow's height above its eye. */
    public void setBrows(float a, float b) {
        float[] v = {a, b};
        float lift = 0f;
        float both = Float.MAX_VALUE;
        for (int i = 0; i < 2; i++) {
            if (v[i] <= 0f) {
                continue;
            }
            if (browRest[i] <= 0f) {
                browRest[i] = v[i];
            }
            float d = v[i] / browRest[i] - 1f;
            // The resting height follows slowly; quicker while the brow is not raised.
            browRest[i] += (v[i] - browRest[i]) * (d < 0.03f ? 0.02f : 0.001f);
            lift = Math.max(lift, d);
            both = Math.min(both, d);
        }
        browLiftBoth = both == Float.MAX_VALUE ? 0f : both;
        browLift = lift;
        diagBrowLift = lift;
    }

    /**
     * The score to use for a gesture. For "raise eyebrow" the camera's score is scaled down to
     * nothing unless the brow has really lifted, so tipping the head back does not count.
     */
    public float gestureScore(BlendshapeEventTriggerConfig.Blendshape shape, float raw) {
        if (shape == BlendshapeEventTriggerConfig.Blendshape.RAISE_BOTH_EYEBROWS) {
            float k = (browLiftBoth - 0.03f) / 0.05f;
            return raw * Math.max(0f, Math.min(1f, k));
        }
        if (shape == BlendshapeEventTriggerConfig.Blendshape.RAISE_LEFT_EYEBROW
            || shape == BlendshapeEventTriggerConfig.Blendshape.RAISE_RIGHT_EYEBROW) {
            float k = (browLift - 0.03f) / 0.05f;
            return raw * Math.max(0f, Math.min(1f, k));
        }
        return raw;
    }

    /** A gesture's score from the camera's face scores, with the eyebrow checks applied. */
    public float shapeScore(BlendshapeEventTriggerConfig.Blendshape shape, float[] b) {
        if (b == null || shape == BlendshapeEventTriggerConfig.Blendshape.NONE || shape.value >= b.length) {
            return 0f;
        }
        float raw = b[shape.value];
        if (shape == BlendshapeEventTriggerConfig.Blendshape.RAISE_BOTH_EYEBROWS && b.length > 5) {
            // Inner brows up, or both outer brows up: either way it takes both sides.
            raw = Math.max(b[3], Math.min(b[4], b[5]));
        }
        return gestureScore(shape, raw);
    }

    public volatile float browGeo = 0f;
    public volatile float mouthGeo = 0f;
    private float mouthGeoBase = 0f;
    private boolean mouthGeoSet = false;
    public volatile float diagMouth = 0f;
    private float browGeoBase = 0f;
    public volatile float diagGeo = 0f;
    private float faceSideBase = 0f;
    private float faceUpBase = 0f;
    private float faceDownBase = 0f;
    private boolean faceBaseSet = false;
    public volatile float diagSide = 0f;
    public volatile float diagUp = 0f;
    public volatile float diagDown = 0f;
    private int faceHeldX = 0;
    private int faceHeldY = 0;
    private int faceDirX = 0;
    private int faceDirY = 0;

    /**
     * Mouth to the left or right moves the pointer sideways, eyebrows up moves it up, an open
     * mouth moves it down. It starts slowly, for small corrections, and speeds up while held.
     * (The camera picture is mirrored, so blendshape 39 is the person's own left.)
     */
    public void updateWithFace(float[] b, int screenWidth, int screenHeight) {
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        if (b == null || b.length < 40) {
            return;
        }
        // Each reading is compared with this person's own resting face, which is learnt while
        // the face is at rest, so a small, comfortable movement is enough.
        float side = b[33] - b[39];                       // + = the person's right
        float up = Math.max(b[3], (b[4] + b[5]) / 2f);
        float down = b[25];
        if (!faceBaseSet) {
            faceSideBase = side;
            faceUpBase = up;
            faceDownBase = down;
            faceBaseSet = true;
        }
        float dSide = side - faceSideBase;
        float dUp = up - faceUpBase;
        float dDown = down - faceDownBase;
        if (Math.abs(dSide) < 0.06f) {
            faceSideBase += dSide * 0.02f;
        }
        if (dUp < 0.08f) {
            faceUpBase += dUp * 0.02f;
        }
        if (dDown < 0.05f) {
            faceDownBase += dDown * 0.02f;
        }
        diagSide = dSide;
        diagUp = dUp;
        diagDown = dDown;
        // Sideways also needs the mouth to really move off the middle line of the face (measured
        // from the face points): looking or turning to the side changes the score but not that.
        if (!mouthGeoSet) {
            mouthGeoBase = mouthGeo;
            mouthGeoSet = true;
        }
        float dMouth = mouthGeo - mouthGeoBase;
        if (Math.abs(dMouth) < 0.02f) {
            mouthGeoBase += dMouth * 0.02f;
        }
        diagMouth = dMouth;
        int dx = dSide > 0.12f ? 1 : dSide < -0.12f ? -1 : 0;
        if (Math.abs(dMouth) < 0.035f) {
            dx = 0;
        }
        int dy = 0;
        // "Up" needs the eyebrows to really lift away from the eyes (measured from the face
        // points), as well as the eyebrow score: looking up alone raises the score but not the gap.
        if (browGeoBase <= 0f) {
            browGeoBase = browGeo;
        }
        float dGeo = browGeoBase > 0f ? browGeo / browGeoBase - 1f : 0f;
        if (dGeo < 0.03f) {
            browGeoBase += (browGeo - browGeoBase) * 0.02f;
        }
        diagGeo = dGeo;
        if (dDown > 0.12f) {
            dy = 1;
        } else if (dUp > 0.15f && dGeo > 0.07f) {
            dy = -1;
        }
        if (simple != null && simple.swapLR) {
            dx = -dx;
        }
        if (simple != null && simple.swapUD) {
            dy = -dy;
        }
        faceHeldX = (dx != 0 && dx == faceDirX) ? faceHeldX + 1 : 0;
        faceHeldY = (dy != 0 && dy == faceDirY) ? faceHeldY + 1 : 0;
        faceDirX = dx;
        faceDirY = dy;
        // Pixels a second at full speed; this runs every 16 ms. Full speed after about a second.
        float full = cursorMovementConfig.get(CursorMovementConfig.CursorMovementConfigType.RIGHT_SPEED) * 0.9f;
        float rampX = 0.25f + 0.75f * Math.min(1f, faceHeldX / 60f);
        float rampY = 0.25f + 0.75f * Math.min(1f, faceHeldY / 60f);
        cursorPositionX = clamp(cursorPositionX + dx * full * rampX * 0.016f, 0, screenWidth);
        cursorPositionY = clamp(cursorPositionY + dy * full * rampY * 0.016f, 0, screenHeight);
    }

    /** The pointer's exact place (not rounded to whole pixels). */
    public double[] getPositionExact() {
        return new double[] {cursorPositionX, cursorPositionY};
    }

    public void setPositionExact(double x, double y) {
        cursorPositionX = clamp(x, 0, Math.max(screenWidth, 1));
        cursorPositionY = clamp(y, 0, Math.max(screenHeight, 1));
    }

    public void setPosition(float x, float y) {
        cursorPositionX = clamp(x, 0, Math.max(screenWidth, 1));
        cursorPositionY = clamp(y, 0, Math.max(screenHeight, 1));
    }
    private float eyeBaseH = 0f;
    private float eyeBaseV = 0f;
    private int eyeBaseN = 0;
    private float eyeH = 0f;
    private float eyeV = 0f;
    private static final int EYE_WARM = 45;

    /** Keep the pointer where it is (eyes shut, or no face) without a jump afterwards. */
    public void holdStill(float[] headCoordXY, int screenWidth, int screenHeight) {
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        prevX = headCoordXY[0];
        prevY = headCoordXY[1];
        prevSmallStepX = 0f;
        prevSmallStepY = 0f;
        velX = 0f;
        velY = 0f;
    }

    /** Where the eyes are looking now becomes "middle" again. */
    public void resetEyeCentre() {
        eyeBaseH = 0f;
        eyeBaseV = 0f;
        eyeBaseN = 0;
        eyeH = 0f;
        eyeV = 0f;
    }

    public void centreCursor(int screenWidth, int screenHeight) {
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        resetCursorToCenter();
    }

    /**
     * Eyes mode: looking away from the middle pushes the pointer that way, like a joystick.
     * The camera picture is mirrored, so MediaPipe's "left" eye is the person's right eye.
     */
    public void updateWithEyes(float[] b, boolean swapLR, boolean swapUD, int screenWidth, int screenHeight) {
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        if (b == null || b.length < 19) {
            return;
        }
        // Half-shut eyes give a false "looking down": wait.
        if (Math.min(b[9], b[10]) > 0.4f) {
            return;
        }
        float[] hv = eyeHV(b);
        float h = hv[0];
        float v = hv[1];
        if (eyeBaseN < EYE_WARM) {
            eyeBaseH += h;
            eyeBaseV += v;
            eyeBaseN++;
            if (eyeBaseN == EYE_WARM) {
                eyeBaseH /= EYE_WARM;
                eyeBaseV /= EYE_WARM;
            }
            return;
        }
        h -= eyeBaseH;
        v -= eyeBaseV;
        if (swapLR) {
            h = -h;
        }
        if (swapUD) {
            v = -v;
        }
        eyeH = eyeH * 0.8f + h * 0.2f;
        eyeV = eyeV * 0.8f + v * 0.2f;
        if (simple != null && simple.hasEyeCal()) {
            // Calibrated eyes: the pointer goes where the eyes look (looking at an edge = that edge).
            float k = speedScale();
            float nx = eyeH / simple.eyeExt[eyeH > 0 ? SimpleConfig.RIGHT : SimpleConfig.LEFT] * k;
            float ny = eyeV / simple.eyeExt[eyeV > 0 ? SimpleConfig.DOWN : SimpleConfig.UP] * k;
            glideTo(screenWidth / 2.0 + nx * screenWidth / 2.0,
                screenHeight / 2.0 + ny * screenHeight / 2.0, 0.04, 0.3);
            return;
        }
        // How far the eyes go for "full speed": measured by calibration, or a general guess.
        float fullH = 0.45f;
        float fullV = 0.45f;
        if (simple != null) {
            float eh = simple.eyeExt[eyeH > 0 ? SimpleConfig.RIGHT : SimpleConfig.LEFT];
            float ev = simple.eyeExt[eyeV > 0 ? SimpleConfig.DOWN : SimpleConfig.UP];
            if (eh > 0f) {
                fullH = eh * 0.9f;
            }
            if (ev > 0f) {
                fullV = ev * 0.9f;
            }
        }
        float deadH = fullH * 0.27f;
        float deadV = fullV * 0.27f;
        float mh = clamp((Math.abs(eyeH) - deadH) / (fullH - deadH), 0f, 1.5f);
        float mv = clamp((Math.abs(eyeV) - deadV) / (fullV - deadV), 0f, 1.5f);
        float speedX = cursorMovementConfig.get(eyeH > 0
            ? CursorMovementConfig.CursorMovementConfigType.RIGHT_SPEED
            : CursorMovementConfig.CursorMovementConfigType.LEFT_SPEED);
        float speedY = cursorMovementConfig.get(eyeV > 0
            ? CursorMovementConfig.CursorMovementConfigType.DOWN_SPEED
            : CursorMovementConfig.CursorMovementConfigType.UP_SPEED);
        // Speeds are about pixels a second at full look; this runs every 16 ms.
        cursorPositionX += Math.signum(eyeH) * mh * speedX * 1.5f * 0.016f;
        cursorPositionY += Math.signum(eyeV) * mv * speedY * 1.5f * 0.016f;
        cursorPositionX = clamp(cursorPositionX, 0, screenWidth);
        cursorPositionY = clamp(cursorPositionY, 0, screenHeight);
    }

    public int[] getCursorPositionXY()
    {

        return new int[]{(int) cursorPositionX, (int)cursorPositionY};
    }


    public void resetCursorToCenter()
    {
        cursorPositionX = (double) this.screenWidth / 2;
        cursorPositionY = (double) this.screenHeight / 2;

    }


}
