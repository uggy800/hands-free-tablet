/*
 * FaceTiles Pointer addition (2026). Licensed under the Apache License, Version 2.0.
 * Simple settings kept beside Project Gameface's own, in the same preference file.
 */

package com.google.projectgameface;

import android.content.Context;
import android.content.SharedPreferences;

/** The few settings the FaceTiles Pointer main screen offers. */
class SimpleConfig {
  static final String PREFS = "GameFaceLocalConfig";
  /** Eyes closed this long = tap (same as FaceTiles). */
  static final int BLINK_MS = 500;
  /** Eyes closed this long while paused = start again. */
  static final int RESUME_MS = 2000;
  /** One eye closed this long = tap. */
  static final int WINK_MS = 400;

  static final String K_BLINK = "FT_BLINK_TAP";
  static final String K_WINK = "FT_WINK_TAP";
  static final String K_DWELL = "FT_DWELL_TAP";
  static final String K_DWELL_MS = "FT_DWELL_MS";
  static final String K_EYES = "FT_EYES_MODE";
  static final String K_FACE = "FT_FACE_MODE";
  static final String K_SWAP_LR = "FT_SWAP_LR";
  static final String K_SWAP_UD = "FT_SWAP_UD";
  static final String K_BAR = "FT_SHOW_BAR";
  static final String K_STICKY = "FT_STICKY";
  static final String K_EDGE_SCROLL = "FT_EDGE_SCROLL";
  static final String K_DOUBLE_BLINK = "FT_DOUBLE_BLINK";
  // Blink and wink calibration: how far the eyelids close for this person (0 = not measured).
  static final String K_BC_SHUT = "FT_BC_SHUT";
  static final String K_BC_WINK = "FT_BC_WINK";
  static final String K_BC_WDIFF = "FT_BC_WDIFF";
  /** True while a gesture setup screen is open: the extra face gestures do nothing then. */
  static volatile boolean gesturesPaused = false;
  static volatile float sShut = 0f;
  static volatile float sWink = 0f;
  static volatile float sWinkDiff = 0f;
  /** Calibration: head gain and eye reach for left, right, up, down. 0 = not calibrated. */
  static final String[] K_HEAD_GAIN = {"FT_PM_L", "FT_PM_R", "FT_PM_U", "FT_PM_D"};
  /** +1 or -1: which way the nose moves in the camera picture for "right" and for "down". */
  // "Fixed point" way of measuring: the nose against a point that stays put in the camera picture.
  static final String K_FIXED_REF = "FT_FIXED_REF";
  static final String[] K_FIX_GAIN = {"FT_FX_L", "FT_FX_R", "FT_FX_U", "FT_FX_D"};
  boolean fixedRef = false;

  String[] headKeys() {
    return fixedRef ? K_FIX_GAIN : K_HEAD_GAIN;
  }

  String dirKeyX() {
    return fixedRef ? "FT_FX_XDIR" : K_HEAD_DIR_X;
  }

  String dirKeyY() {
    return fixedRef ? "FT_FX_YDIR" : K_HEAD_DIR_Y;
  }

  static final String K_HEAD_DIR_X = "FT_PM_XDIR";
  static final String K_HEAD_DIR_Y = "FT_PM_YDIR";
  static final String[] K_EYE_EXT = {"FT_EE_L", "FT_EE_R", "FT_EE_U", "FT_EE_D"};
  static final int LEFT = 0;
  static final int RIGHT = 1;
  static final int UP = 2;
  static final int DOWN = 3;
  /** How long the pointer rests on a button or icon it has just reached. */
  static final int STICK_MS = 500;

  private final SharedPreferences prefs;
  boolean blinkTap = true;
  boolean winkTap = false;
  boolean dwellTap = false;
  int dwellMs = 1500;
  boolean eyesMode = false;
  /** Move with face movements (mouth, eyebrows) instead of following the head or eyes. */
  boolean faceMode = false;
  boolean swapLR = false;
  boolean swapUD = false;
  boolean showBar = true;
  boolean sticky = true;
  /** Holding the pointer on the top or bottom edge scrolls the page. */
  boolean edgeScroll = true;
  /** Two quick blinks put the pointer back in the middle. */
  boolean doubleBlink = true;
  /** How far the nose moves (camera units) from the middle to each screen edge. */
  final float[] headGain = new float[4];
  float headDirX = 1f;
  float headDirY = 1f;
  final float[] eyeExt = new float[4];

  SimpleConfig(Context context) {
    prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    load();
  }

  void load() {
    sShut = prefs.getFloat(K_BC_SHUT, 0f);
    sWink = prefs.getFloat(K_BC_WINK, 0f);
    sWinkDiff = prefs.getFloat(K_BC_WDIFF, 0f);
    blinkTap = prefs.getBoolean(K_BLINK, true);
    winkTap = prefs.getBoolean(K_WINK, false);
    dwellTap = prefs.getBoolean(K_DWELL, false);
    dwellMs = Math.max(500, prefs.getInt(K_DWELL_MS, 1500));
    fixedRef = prefs.getBoolean(K_FIXED_REF, false);
    faceMode = false;   // Face movements option removed (4 Dec 2026): it did not work well
    eyesMode = !faceMode && prefs.getBoolean(K_EYES, false);
    swapLR = prefs.getBoolean(K_SWAP_LR, false);
    swapUD = prefs.getBoolean(K_SWAP_UD, false);
    showBar = prefs.getBoolean(K_BAR, true);
    sticky = prefs.getBoolean(K_STICKY, true);
    edgeScroll = prefs.getBoolean(K_EDGE_SCROLL, true);
    doubleBlink = prefs.getBoolean(K_DOUBLE_BLINK, true);
    for (int i = 0; i < 4; i++) {
      headGain[i] = prefs.getFloat(headKeys()[i], 0f);
      eyeExt[i] = prefs.getFloat(K_EYE_EXT[i], 0f);
    }
    if (fixedRef && !(headGain[0] > 0f && headGain[1] > 0f && headGain[2] > 0f && headGain[3] > 0f)) {
      // Fixed point, not calibrated yet: use ordinary reaches so it works (and the green point
      // stays put) straight away. Calibrate replaces them with the person's own.
      headGain[LEFT] = 26f;
      headGain[RIGHT] = 26f;
      headGain[UP] = 16f;
      headGain[DOWN] = 16f;
    }
    headDirX = prefs.getFloat(dirKeyX(), 1f);
    headDirY = prefs.getFloat(dirKeyY(), 1f);
  }

  boolean hasHeadCal() {
    return headGain[0] > 0f && headGain[1] > 0f && headGain[2] > 0f && headGain[3] > 0f;
  }

  boolean hasEyeCal() {
    return eyeExt[0] > 0f && eyeExt[1] > 0f && eyeExt[2] > 0f && eyeExt[3] > 0f;
  }

  void saveHeadDirs(float x, float y) {
    prefs.edit().putFloat(dirKeyX(), x).putFloat(dirKeyY(), y).apply();
    load();
  }

  /** Saves calibration; a value of 0 or less leaves that direction as it was. */
  void saveCalibration(String[] keys, float[] values) {
    SharedPreferences.Editor editor = prefs.edit();
    for (int i = 0; i < 4; i++) {
      if (values[i] > 0f) {
        editor.putFloat(keys[i], values[i]);
      }
    }
    editor.apply();
    load();
  }

  void setSwaps(boolean lr, boolean ud) {
    prefs.edit().putBoolean(K_SWAP_LR, lr).putBoolean(K_SWAP_UD, ud).apply();
    load();
  }

  static void clearCalibration(Context context) {
    SharedPreferences.Editor editor =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
    for (int i = 0; i < 4; i++) {
      editor.remove(K_HEAD_GAIN[i]);
      editor.remove(K_FIX_GAIN[i]);
      editor.remove(K_EYE_EXT[i]);
    }
    editor.remove(K_BC_SHUT).remove(K_BC_WINK).remove(K_BC_WDIFF);
    editor.apply();
  }

  void saveBlinkCal(float shut, float wink, float winkDiff) {
    SharedPreferences.Editor editor = prefs.edit();
    if (shut > 0f) {
      editor.putFloat(K_BC_SHUT, shut);
    }
    if (wink > 0f) {
      editor.putFloat(K_BC_WINK, wink).putFloat(K_BC_WDIFF, winkDiff);
    }
    editor.apply();
    load();
  }
}
