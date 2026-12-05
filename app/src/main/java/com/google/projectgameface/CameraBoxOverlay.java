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
 */

package com.google.projectgameface;


import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import androidx.core.content.ContextCompat;

/** The camera overlay of camera feed. */
public class CameraBoxOverlay extends View {

    private static final int DEBUG_TEXT_LOC_X = 10;
    private static final int DEBUG_TEXT_LOC_Y = 250;

    /** White dot on user head. */
    private float whiteDotX = -100.f;

    private float whiteDotY = -100.f;

    private String preprocessTimeText = "";
    private String mediapipeTimeText = "";
    private String pauseIndicatorText = "";

    private Paint paint;

    public CameraBoxOverlay(Context context, AttributeSet attributeSet) {
        super(context, attributeSet);
        paint = new Paint();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(ContextCompat.getColor(getContext(), android.R.color.white));
        paint.setTextSize(32);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (showMarks) {
            // What the pointer measures from: the middle of the head (green), the nose (white),
            // and the line between them. The numbers are the head's turn and tip in degrees,
            // counted from the calibrated middle.
            canvas.drawLine(midX, midY, whiteDotX, whiteDotY, linePaint);
            canvas.drawCircle(midX, midY, 9, midPaint);
            canvas.drawCircle(midX, midY, 9, ringPaint);
            canvas.drawText(marksText, getWidth() / 2f, getHeight() - 14, textPaint);
        }
        canvas.drawCircle(whiteDotX, whiteDotY, 6, paint);
        canvas.drawText(preprocessTimeText, DEBUG_TEXT_LOC_X, DEBUG_TEXT_LOC_Y, paint);
        canvas.drawText(mediapipeTimeText, DEBUG_TEXT_LOC_X, DEBUG_TEXT_LOC_Y + 50, paint);
        canvas.drawText(pauseIndicatorText, DEBUG_TEXT_LOC_X, DEBUG_TEXT_LOC_Y + 100, paint);
    }

    private boolean showMarks = false;
    private float midX = -100f;
    private float midY = -100f;
    private String marksText = "";
    private final Paint midPaint = makePaint(0xFF2ECC40, Paint.Style.FILL, 0f);
    private final Paint ringPaint = makePaint(0xFF000000, Paint.Style.STROKE, 2f);
    private final Paint linePaint = makePaint(0xFFFFD400, Paint.Style.STROKE, 4f);
    private final Paint textPaint = makeText();

    private static Paint makePaint(int color, Paint.Style style, float width) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(style);
        p.setStrokeWidth(width);
        return p;
    }

    private static Paint makeText() {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFFFFFF);
        p.setTextSize(24);
        p.setTextAlign(Paint.Align.CENTER);
        p.setShadowLayer(4f, 0f, 0f, 0xFF000000);
        return p;
    }

    public void setMarks(boolean show, float x, float y, String text) {
        showMarks = show;
        midX = x;
        midY = y;
        marksText = text == null ? "" : text;
        invalidate();
    }

    public void setWhiteDot(float x, float y) {
        whiteDotX = x;
        whiteDotY = y;
        invalidate();
    }

    public void setOverlayInfo(long preprocessValue, long mediapipeValue) {
        preprocessTimeText = "pre: " + preprocessValue + " ms";
        mediapipeTimeText = "med: " + mediapipeValue + " ms";
        invalidate();
    }

    public void setPauseIndicator(boolean isPause) {
        if (isPause) {
            preprocessTimeText = "";
            mediapipeTimeText = "";
            pauseIndicatorText = "pause";
        } else {
            pauseIndicatorText = "";
        }
    }
}