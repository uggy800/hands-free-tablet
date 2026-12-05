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
 * Modified 2026 for FaceTiles Pointer: progress ring, button bar, paused note.
 */

package com.google.projectgameface;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** The full screen canvas for drawing drag line, touch feedback, the tap ring and the button bar. */
public class FullScreenCanvas extends View {

    public static final int BAR_BACK = 0;
    public static final int BAR_HOME = 1;
    public static final int BAR_UP = 2;
    public static final int BAR_DOWN = 3;
    public static final int BAR_PAUSE = 4;
    public static final int BAR_CENTRE = 5;
    private static final int BAR_COUNT = 6;

    public static final int ARROW_NONE = -1;
    public static final int ARROW_LEFT = 0;
    public static final int ARROW_RIGHT = 1;
    public static final int ARROW_UP = 2;
    public static final int ARROW_DOWN = 3;
    public static final int ARROW_MIDDLE = 4;

    private String pausedNote = "";

    public void setPausedNote(String note) {
        if (!note.equals(pausedNote)) {
            pausedNote = note;
            invalidate();
        }
    }

    private String calLine1 = null;
    private String calLine2 = "";
    private int calArrow = ARROW_NONE;
    private float calFrac = 0f;
    private android.graphics.Rect stickRect = null;
    private boolean stickHidden = false;

    /** Hide the yellow outline while the pointer has faded away (watching a video). */
    public void setStickHidden(boolean hidden) {
        if (hidden != stickHidden) {
            stickHidden = hidden;
            invalidate();
        }
    }
    private Paint stickPaint;
    private Paint calBackPaint;
    private Paint calTextPaint;
    private Paint edgeDotPaint;

    private int holdRadius = 75;
    private float drawX = 500.f;
    private float drawY = 500.f;

    private final Paint touchCirclePaint;
    private final Paint dragLinePaint;
    private final Paint holdCirclePaint;
    private final Paint ringPaint;
    private final Paint ringBackPaint;
    private final Paint barPaint;
    private final Paint barHoverPaint;
    private final Paint barSolidPaint;
    private final Paint glyphPaint;
    private final Paint textPaint;

    private boolean isShowingDrag = false;
    private float dragStartX = 0;
    private float dragStartY = 0;
    private float dragEndX = 0;
    private float dragEndY = 0;
    private boolean isShowingTouch = false;

    private final float density;
    private float ringX = 0;
    private float ringY = 0;
    private float ringFrac = 0;

    private boolean showBar = false;
    private boolean paused = false;
    private int hover = -1;
    private final RectF[] barRects = new RectF[BAR_COUNT];
    private final Path glyph = new Path();

    public FullScreenCanvas(Context context, AttributeSet attributeSet) {
        super(context, attributeSet);
        density = context.getResources().getDisplayMetrics().density;

        touchCirclePaint = new Paint();
        touchCirclePaint.setStyle(Paint.Style.FILL);
        touchCirclePaint.setColor(Color.parseColor("#04DE71"));

        dragLinePaint = new Paint();
        dragLinePaint.setStrokeWidth(15);
        dragLinePaint.setColor(Color.parseColor("#04DE71"));

        holdCirclePaint = new Paint();
        holdCirclePaint.setStyle(Paint.Style.STROKE);
        holdCirclePaint.setColor(Color.parseColor("#4285f4"));
        holdCirclePaint.setStrokeWidth(10);

        ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);
        ringPaint.setColor(Color.parseColor("#FFD400"));
        ringPaint.setStrokeWidth(8 * density);

        ringBackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringBackPaint.setStyle(Paint.Style.STROKE);
        ringBackPaint.setColor(Color.parseColor("#66000000"));
        ringBackPaint.setStrokeWidth(8 * density);

        barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        barPaint.setStyle(Paint.Style.FILL);
        barPaint.setColor(Color.parseColor("#B3202124"));

        barHoverPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        barHoverPaint.setStyle(Paint.Style.FILL);
        barHoverPaint.setColor(Color.parseColor("#E61A73E8"));

        barSolidPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        barSolidPaint.setStyle(Paint.Style.FILL);
        barSolidPaint.setColor(Color.parseColor("#FF202124"));

        glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        glyphPaint.setStyle(Paint.Style.FILL);
        glyphPaint.setColor(Color.WHITE);

        textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(18 * density);

        for (int i = 0; i < BAR_COUNT; i++) {
            barRects[i] = new RectF();
        }

        stickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        stickPaint.setStyle(Paint.Style.STROKE);
        stickPaint.setColor(Color.parseColor("#FFD400"));
        stickPaint.setStrokeWidth(4 * density);

        calBackPaint = new Paint();
        calBackPaint.setStyle(Paint.Style.FILL);
        calBackPaint.setColor(Color.parseColor("#F2101418"));

        calTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        calTextPaint.setColor(Color.WHITE);
        calTextPaint.setTextAlign(Paint.Align.CENTER);

        edgeDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        edgeDotPaint.setStyle(Paint.Style.FILL);
        edgeDotPaint.setColor(Color.parseColor("#FFD400"));
    }

    /** Where bar button i is on the screen. */
    public android.graphics.Rect barRect(int i) {
        layoutBar();
        android.graphics.Rect out = new android.graphics.Rect();
        barRects[i].round(out);
        return out;
    }

    /** Yellow outline round the button or icon the pointer is on. Null hides it. */
    public void setStick(android.graphics.Rect rect) {
        if (rect == null ? stickRect == null : rect.equals(stickRect)) {
            return;
        }
        stickRect = rect == null ? null : new android.graphics.Rect(rect);
        invalidate();
    }

    /** Calibration words over the whole screen. A null first line hides them. */
    public void setCal(String line1, String line2, int arrow, float fraction) {
        if (line1 == null && calLine1 == null) {
            return;
        }
        calLine1 = line1;
        calLine2 = line2 == null ? "" : line2;
        calArrow = arrow;
        calFrac = Math.max(0f, Math.min(1f, fraction));
        invalidate();
    }

    // ---- "which way of tapping felt best": six big tiles, picked by resting the pointer on one
    private String[] choiceLabels = null;
    private boolean[] choiceEnabled = null;
    private int choiceHover = -1;
    private float choiceFrac = 0f;
    private float choicePx = 0f;
    private float choicePy = 0f;
    private final android.graphics.RectF choiceRect = new android.graphics.RectF();
    private Paint choicePaint;

    /** Tiles under the calibration words. Null labels takes them away. */
    public void setChoices(String[] labels, boolean[] enabled, int hover, float fraction, float px, float py) {
        if (labels == null && choiceLabels == null) {
            return;
        }
        choiceLabels = labels;
        choiceEnabled = enabled;
        choiceHover = hover;
        choiceFrac = Math.max(0f, Math.min(1f, fraction));
        choicePx = px;
        choicePy = py;
        invalidate();
    }

    private void choiceBox(int i, int n) {
        float w = getWidth();
        float h = getHeight();
        int rows = (n + 1) / 2;
        float gap = 14 * density;
        float top = h * 0.24f;
        float tileW = (w - gap * 3) / 2f;
        float tileH = (h * 0.97f - top - gap * (rows - 1)) / rows;
        float left = gap + (i % 2) * (tileW + gap);
        float y = top + (i / 2) * (tileH + gap);
        choiceRect.set(left, y, left + tileW, y + tileH);
    }

    /** Which tile the point is on, or -1 (also -1 for a greyed tile). */
    public int choiceAt(int x, int y) {
        if (choiceLabels == null) {
            return -1;
        }
        for (int i = 0; i < choiceLabels.length; i++) {
            choiceBox(i, choiceLabels.length);
            if (choiceRect.contains(x, y)) {
                return choiceEnabled != null && choiceEnabled[i] ? i : -1;
            }
        }
        return -1;
    }

    private void drawChoices(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (choicePaint == null) {
            choicePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        }
        float big = Math.min(30 * density, w / Math.max(calLine1.length(), 1) * 1.9f);
        calTextPaint.setTextSize(big);
        canvas.drawText(calLine1, w / 2f, h * 0.10f, calTextPaint);
        calTextPaint.setTextSize(18 * density);
        canvas.drawText(calLine2, w / 2f, h * 0.17f, calTextPaint);
        float round = 16 * density;
        for (int i = 0; i < choiceLabels.length; i++) {
            choiceBox(i, choiceLabels.length);
            boolean on = choiceEnabled == null || choiceEnabled[i];
            choicePaint.setStyle(Paint.Style.FILL);
            choicePaint.setColor(Color.parseColor(on ? "#1A73E8" : "#3A3F45"));
            canvas.drawRoundRect(choiceRect, round, round, choicePaint);
            if (i == choiceHover) {
                // Fills from the left while the pointer rests here.
                choicePaint.setColor(Color.parseColor("#0B8043"));
                canvas.save();
                canvas.clipRect(choiceRect.left, choiceRect.top,
                    choiceRect.left + choiceRect.width() * choiceFrac, choiceRect.bottom);
                canvas.drawRoundRect(choiceRect, round, round, choicePaint);
                canvas.restore();
                choicePaint.setStyle(Paint.Style.STROKE);
                choicePaint.setStrokeWidth(5 * density);
                choicePaint.setColor(Color.parseColor("#FFD400"));
                canvas.drawRoundRect(choiceRect, round, round, choicePaint);
            }
            String[] lines = choiceLabels[i].split("\n");
            calTextPaint.setColor(on ? Color.WHITE : Color.parseColor("#9AA0A6"));
            float name = Math.min(26 * density, choiceRect.width() / Math.max(lines[0].length(), 1) * 1.7f);
            calTextPaint.setTextSize(name);
            float cy = choiceRect.centerY();
            canvas.drawText(lines[0], choiceRect.centerX(), lines.length > 1 ? cy - 4 * density : cy + name * 0.35f, calTextPaint);
            if (lines.length > 1) {
                calTextPaint.setTextSize(Math.min(16 * density, choiceRect.width() / Math.max(lines[1].length(), 1) * 1.7f));
                canvas.drawText(lines[1], choiceRect.centerX(), cy + 22 * density, calTextPaint);
            }
            calTextPaint.setColor(Color.WHITE);
        }
        // The pointer, drawn here so it shows on top of the tiles.
        choicePaint.setStyle(Paint.Style.FILL);
        choicePaint.setColor(Color.parseColor("#FFD400"));
        canvas.drawCircle(choicePx, choicePy, 13 * density, choicePaint);
        choicePaint.setStyle(Paint.Style.STROKE);
        choicePaint.setStrokeWidth(3 * density);
        choicePaint.setColor(Color.BLACK);
        canvas.drawCircle(choicePx, choicePy, 13 * density, choicePaint);
    }

    private void drawCal(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        canvas.drawRect(0, 0, w, h, calBackPaint);
        if (choiceLabels != null) {
            drawChoices(canvas);
            return;
        }
        float cx = w / 2f;
        float cy = h / 2f;
        float size = Math.min(w, h);
        float big = Math.min(34 * density, w / Math.max(calLine1.length(), 1) * 1.9f);
        calTextPaint.setTextSize(big);
        canvas.drawText(calLine1, cx, cy - size * 0.24f, calTextPaint);
        calTextPaint.setTextSize(20 * density);
        canvas.drawText(calLine2, cx, cy + size * 0.32f, calTextPaint);
        float u = size * 0.09f;
        // The thing to face: a yellow dot right on that edge of the screen.
        float dot = 26 * density;
        if (calArrow == ARROW_LEFT) {
            canvas.drawCircle(dot, cy, dot, edgeDotPaint);
        } else if (calArrow == ARROW_RIGHT) {
            canvas.drawCircle(w - dot, cy, dot, edgeDotPaint);
        } else if (calArrow == ARROW_UP) {
            canvas.drawCircle(cx, dot, dot, edgeDotPaint);
        } else if (calArrow == ARROW_DOWN) {
            canvas.drawCircle(cx, h - dot, dot, edgeDotPaint);
        } else if (calArrow == ARROW_MIDDLE) {
            canvas.drawCircle(cx, cy, dot, edgeDotPaint);
        }
        switch (calArrow) {
            case ARROW_LEFT:
                triangle(canvas, cx - u * 1.2f, cy, cx + u, cy - u, cx + u, cy + u);
                break;
            case ARROW_RIGHT:
                triangle(canvas, cx + u * 1.2f, cy, cx - u, cy - u, cx - u, cy + u);
                break;
            case ARROW_UP:
                triangle(canvas, cx, cy - u * 1.2f, cx - u, cy + u, cx + u, cy + u);
                break;
            case ARROW_DOWN:
                triangle(canvas, cx, cy + u * 1.2f, cx - u, cy - u, cx + u, cy - u);
                break;
            case ARROW_MIDDLE:
                break;
            default:
                break;
        }
        if (calFrac > 0f) {
            float r = u * 1.9f;
            canvas.drawCircle(cx, cy, r, ringBackPaint);
            canvas.drawArc(cx - r, cy - r, cx + r, cy + r, -90, 360 * calFrac, false, ringPaint);
        }
    }

    private void layoutBar() {
        float size = 56 * density;
        float gap = 8 * density;
        float margin = 10 * density;
        // Shrink the buttons if the screen is short (a phone on its side).
        float room = getHeight() - 2 * margin;
        float total = BAR_COUNT * size + (BAR_COUNT - 1) * gap;
        if (room > 0 && total > room) {
            float k = room / total;
            size *= k;
            gap *= k;
            total = room;
        }
        float top = (getHeight() - total) / 2f;
        // Keep clear of the camera picture, which starts in the top-left corner.
        float clear = ServiceUiManager.DEFAULT_FLOATING_CAMERA_HEIGHT + margin;
        if (top < clear && clear + total <= getHeight() - margin) {
            top = clear;
        }
        for (int i = 0; i < BAR_COUNT; i++) {
            float t = top + i * (size + gap);
            barRects[i].set(margin, t, margin + size, t + size);
        }
    }

    /** Which bar button is under this screen point, or -1. */
    public int barHit(float x, float y) {
        if (!showBar || getWidth() == 0 || getHeight() == 0) {
            return -1;
        }
        layoutBar();
        float slack = 5 * density;
        for (int i = 0; i < BAR_COUNT; i++) {
            RectF r = barRects[i];
            if (x >= r.left - slack && x <= r.right + slack && y >= r.top - slack && y <= r.bottom + slack) {
                return i;
            }
        }
        return -1;
    }

    public void setBar(boolean show, boolean isPaused, int hoverIndex) {
        if (show == showBar && isPaused == paused && hoverIndex == hover) {
            return;
        }
        showBar = show;
        paused = isPaused;
        hover = hoverIndex;
        invalidate();
    }

    /** Ring that fills round the pointer while a blink or a hold is counting. 0 hides it. */
    public void setProgress(float x, float y, float fraction) {
        if (fraction <= 0f && ringFrac <= 0f) {
            return;
        }
        ringX = x;
        ringY = y;
        ringFrac = Math.max(0f, Math.min(1f, fraction));
        invalidate();
    }

    private void triangle(Canvas canvas, float ax, float ay, float bx, float by, float cx, float cy) {
        glyph.reset();
        glyph.moveTo(ax, ay);
        glyph.lineTo(bx, by);
        glyph.lineTo(cx, cy);
        glyph.close();
        canvas.drawPath(glyph, glyphPaint);
    }

    private void drawBar(Canvas canvas) {
        layoutBar();
        for (int i = 0; i < BAR_COUNT; i++) {
            RectF r = barRects[i];
            float round = r.width() * 0.25f;
            canvas.drawRoundRect(r, round, round, i == hover ? barHoverPaint : barPaint);
            float cx = r.centerX();
            float cy = r.centerY();
            float u = r.width() * 0.22f;
            switch (i) {
                case BAR_BACK:
                    triangle(canvas, cx - u, cy, cx + u * 0.8f, cy - u, cx + u * 0.8f, cy + u);
                    break;
                case BAR_HOME:
                    // A small house.
                    triangle(canvas, cx, cy - u * 1.1f, cx - u * 1.1f, cy, cx + u * 1.1f, cy);
                    canvas.drawRect(cx - u * 0.7f, cy, cx + u * 0.7f, cy + u, glyphPaint);
                    break;
                case BAR_UP:
                    triangle(canvas, cx, cy - u, cx - u, cy + u * 0.8f, cx + u, cy + u * 0.8f);
                    break;
                case BAR_DOWN:
                    triangle(canvas, cx, cy + u, cx - u, cy - u * 0.8f, cx + u, cy - u * 0.8f);
                    break;
                case BAR_PAUSE:
                    if (paused) {
                        triangle(canvas, cx + u, cy, cx - u * 0.8f, cy - u, cx - u * 0.8f, cy + u);
                    } else {
                        canvas.drawRect(cx - u * 0.8f, cy - u, cx - u * 0.2f, cy + u, glyphPaint);
                        canvas.drawRect(cx + u * 0.2f, cy - u, cx + u * 0.8f, cy + u, glyphPaint);
                    }
                    break;
                case BAR_CENTRE:
                    // A target: ring with a dot.
                    canvas.drawCircle(cx, cy, u * 1.1f, glyphPaint);
                    canvas.drawCircle(cx, cy, u * 0.75f, i == hover ? barHoverPaint : barSolidPaint);
                    canvas.drawCircle(cx, cy, u * 0.35f, glyphPaint);
                    break;
                default:
                    break;
            }
        }
    }

    private void drawPausedNote(Canvas canvas) {
        String note = pausedNote;
        float pad = 12 * density;
        float w = textPaint.measureText(note);
        float h = textPaint.getTextSize();
        float left = Math.max(pad, (getWidth() - w) / 2f - pad);
        float top = 40 * density;
        RectF box = new RectF(left, top, left + w + 2 * pad, top + h + 2 * pad);
        canvas.drawRoundRect(box, pad, pad, barPaint);
        canvas.drawText(note, left + pad, top + pad + h * 0.85f, textPaint);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (showBar) {
            drawBar(canvas);
        }
        if (paused) {
            drawPausedNote(canvas);
        }
        if (stickRect != null && !stickHidden) {
            float round = 10 * density;
            canvas.drawRoundRect(stickRect.left, stickRect.top, stickRect.right, stickRect.bottom, round, round, stickPaint);
        }
        if (calLine1 != null) {
            drawCal(canvas);
            return;
        }
        if (ringFrac > 0f) {
            float r = 46 * density;
            canvas.drawCircle(ringX, ringY, r, ringBackPaint);
            canvas.drawArc(ringX - r, ringY - r, ringX + r, ringY + r, -90, 360 * ringFrac, false, ringPaint);
        }
        if (isShowingTouch) {
            canvas.drawCircle(drawX, drawY, 25, touchCirclePaint);
            isShowingTouch = false;
            postInvalidateDelayed(30);
        }

        if (isShowingDrag) {
            canvas.drawLine(dragStartX, dragStartY, dragEndX, dragEndY, dragLinePaint);
            canvas.drawCircle(dragStartX, dragStartY, holdRadius, holdCirclePaint);
        }
    }

    public void drawTouchCircle(float x, float y) {
        drawX = x;
        drawY = y;
        invalidate();
        isShowingTouch = true;
    }

    public void setDragLineStart(float x, float y) {
        dragStartX = x;
        dragStartY = y;
        isShowingDrag = true;
    }

    public void updateDragLine(float x, float y) {
        dragEndX = x;
        dragEndY = y;
        invalidate();
    }

    public void clearDragLine() {
        isShowingDrag = false;
        invalidate();
    }

    public void setHoldRadius(float holdRadius) {
        this.holdRadius = (int) holdRadius;
    }
}
