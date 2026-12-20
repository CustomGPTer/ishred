// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;

/**
 * Animated opening screen for View-based apps (2.5 s): the icon settles with a spring, a ring draws round it,
 * a soft glow rises, the name and tagline come in, then everything fades into the app underneath.
 * Added on top of the window on a cold start only; it takes no input and is skipped when animations are off.
 */
public final class OpeningView extends View {
    private static final long TOTAL = 2500, FADE_AT = 2100;
    private final String name, tagline;
    private final int bg, ink, accent, iconBg;
    private final Drawable iconBack, iconFore;
    private final float d;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();
    private float t;
    private Runnable done;

    /** Shows the opening screen over [a]'s window. [iconBackRes] may be 0 to use [iconBg] alone. Returns false if it was skipped. */
    public static boolean show(Activity a, String name, String tagline, int bg, int ink, int accent, int iconBg, int iconBackRes, int iconForeRes, Runnable done) {
        if (!ValueAnimator.areAnimatorsEnabled()) { if (done != null) done.run(); return false; }
        ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
        OpeningView v = new OpeningView(a, name, tagline, bg, ink, accent, iconBg, iconBackRes, iconForeRes);
        v.done = done;
        decor.addView(v, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ValueAnimator anim = ValueAnimator.ofFloat(0f, TOTAL);
        anim.setDuration(TOTAL);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(x -> { v.t = (float) x.getAnimatedValue(); v.invalidate(); });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator x) {
                ViewGroup p = (ViewGroup) v.getParent();
                if (p != null) p.removeView(v);
                if (v.done != null) v.done.run();
            }
        });
        anim.start();
        return true;
    }

    private OpeningView(Context c, String name, String tagline, int bg, int ink, int accent, int iconBg, int iconBackRes, int iconForeRes) {
        super(c);
        this.name = name; this.tagline = tagline; this.bg = bg; this.ink = ink; this.accent = accent; this.iconBg = iconBg;
        this.iconBack = drawable(c, iconBackRes);
        this.iconFore = drawable(c, iconForeRes);
        this.d = c.getResources().getDisplayMetrics().density;
        setContentDescription(name);
        setClickable(true);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    private static Drawable drawable(Context c, int res) {
        if (res == 0) return null;
        try { return c.getDrawable(res); } catch (RuntimeException e) { return null; }
    }

    @Override public boolean onTouchEvent(MotionEvent e) { return true; }

    private static float clamp(float x) { return x < 0 ? 0 : (x > 1 ? 1 : x); }
    /** Material emphasised ease-out, close to cubic-bezier(0.2, 0, 0, 1). */
    private static float ease(float x) { x = clamp(x); return 1f - (float) Math.pow(1f - x, 3.2); }
    private static float fastOutSlowIn(float x) { x = clamp(x); return x * x * (3f - 2f * x); }
    private float part(long start, long len) { return (t - start) / len; }
    private static int alpha(int color, float a) { return (color & 0x00FFFFFF) | (Math.round(255 * clamp(a)) << 24); }

    @Override protected void onDraw(Canvas canvas) {
        float out = clamp((t - FADE_AT) / (TOTAL - FADE_AT));
        float glow = ease(part(160, 900)), ring = fastOutSlowIn(part(120, 780)), title = ease(part(380, 560)), line = ease(part(620, 520));
        // A damped spring from 0.92 to 1.
        float icon = 1f - 0.08f * (float) (Math.exp(-t / 170f) * Math.cos(t / 95f));
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        int fade = Math.round(255 * (1f - out));

        canvas.saveLayerAlpha(0, 0, getWidth(), getHeight(), fade);
        canvas.drawColor(bg);
        float r = 150 * d * (0.6f + 0.4f * glow);
        if (glow > 0) {
            paint.setShader(new RadialGradient(cx, cy, r, alpha(accent, 0.30f * glow), Color.TRANSPARENT, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r, paint);
            paint.setShader(null);
        }
        float grow = 1f + 0.05f * out;
        canvas.save();
        canvas.scale(grow, grow, cx, cy);

        // Ring
        float rs = 132 * d, w = 3 * d;
        if (ring > 0) {
            rect.set(cx - rs / 2 + w, cy - rs / 2 + w, cx + rs / 2 - w, cy + rs / 2 - w);
            SweepGradient sg = new SweepGradient(cx, cy, new int[]{alpha(accent, 0f), accent, accent}, new float[]{0f, 0.6f, 1f});
            android.graphics.Matrix m = new android.graphics.Matrix(); m.setRotate(-90, cx, cy); sg.setLocalMatrix(m);
            paint.setShader(sg); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(w); paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setAlpha(Math.round(255 * (1f - 0.6f * out)));
            canvas.drawArc(rect, -90, 360 * ring, false, paint);
            paint.setShader(null); paint.setStyle(Paint.Style.FILL); paint.setAlpha(255);
        }

        // Icon tile
        float tile = 104 * d * icon;
        rect.set(cx - tile / 2, cy - tile / 2, cx + tile / 2, cy + tile / 2);
        canvas.save();
        clip.reset(); clip.addRoundRect(rect, 30 * d * icon, 30 * d * icon, Path.Direction.CW);
        canvas.clipPath(clip);
        paint.setColor(iconBg); canvas.drawRect(rect, paint);
        int big = Math.round(tile * 1.5f);
        int l = Math.round(cx - big / 2f), tp = Math.round(cy - big / 2f);
        if (iconBack != null) { iconBack.setBounds(l, tp, l + big, tp + big); iconBack.draw(canvas); }
        if (iconFore != null) { iconFore.setBounds(l, tp, l + big, tp + big); iconFore.draw(canvas); }
        canvas.restore();

        // Name, tagline and accent line, under the icon
        float sp = getResources().getDisplayMetrics().scaledDensity;
        float y = cy + 66 * d + 26 * d;
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        text.setTextSize(34 * sp);
        text.setLetterSpacing((0.5f + 2.5f * (1f - title)) / 34f);
        text.setColor(alpha(ink, title));
        float titleY = y + 34 * sp + (1f - title) * 18 * d;
        canvas.drawText(name, cx, titleY, text);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setTextSize(15 * sp);
        text.setLetterSpacing(0);
        text.setColor(alpha(ink, 0.66f * line));
        float tagY = y + 34 * sp + 12 * d + 15 * sp + (1f - line) * 12 * d;
        canvas.drawText(tagline, cx, tagY, text);
        float lw = 56 * d * line;
        if (lw > 0) {
            rect.set(cx - lw / 2, tagY + 18 * d, cx + lw / 2, tagY + 21 * d);
            paint.setColor(accent);
            canvas.drawRoundRect(rect, 2 * d, 2 * d, paint);
        }
        canvas.restore();
        canvas.restore();
    }
}
