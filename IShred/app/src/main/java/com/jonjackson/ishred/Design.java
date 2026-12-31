// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.animation.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;

final class Design {
  static final int GREEN = Color.rgb(98, 233, 174), DARK = Color.rgb(11, 20, 23);

  static int dp(Context c, float n) {
    return (int) (n * c.getResources().getDisplayMetrics().density + .5f);
  }

  static GradientDrawable shape(int color, float radius, Context c) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(c, radius));
    return d;
  }

  static Drawable surface(Context c, int color, int stroke, float radius) {
    GradientDrawable d = shape(color, radius, c);
    d.setStroke(dp(c, 1), stroke);
    return d;
  }

  static Drawable ripple(Context c, int color, int stroke, float radius) {
    return new RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x2562E9AE),
        surface(c, color, stroke, radius),
        shape(Color.WHITE, radius, c));
  }

  static class Icon extends View {
    final String type;
    final int color;
    final Paint p = new Paint(3);

    Icon(Context c, String type, int color) {
      super(c);
      this.type = type;
      this.color = color;
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    protected void onDraw(Canvas original) {
      super.onDraw(original);
      Canvas c = original;
      int save = c.save();
      float s = Math.min(getWidth(), getHeight()) / 24f;
      c.translate((getWidth() - 24 * s) / 2, (getHeight() - 24 * s) / 2);
      c.scale(s, s);
      p.setColor(color);
      p.setStrokeWidth(1.7f);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeCap(Paint.Cap.ROUND);
      p.setStrokeJoin(Paint.Join.ROUND);
      Path path = new Path();
      switch (type) {
        case "home":
          path.moveTo(3, 10);
          path.lineTo(12, 3);
          path.lineTo(21, 10);
          path.moveTo(5, 9);
          path.lineTo(5, 21);
          path.lineTo(10, 21);
          path.lineTo(10, 14);
          path.lineTo(14, 14);
          path.lineTo(14, 21);
          path.lineTo(19, 21);
          path.lineTo(19, 9);
          c.drawPath(path, p);
          break;
        case "shield":
        case "erase":
          path.moveTo(12, 2);
          path.lineTo(21, 6);
          path.lineTo(20, 14);
          path.quadTo(18, 20, 12, 23);
          path.quadTo(6, 20, 4, 14);
          path.lineTo(3, 6);
          path.close();
          c.drawPath(path, p);
          c.drawLine(9, 8, 9, 14, p);
          c.drawLine(12, 7, 12, 17, p);
          c.drawLine(15, 8, 15, 14, p);
          c.drawLine(7, 12, 17, 12, p);
          break;
        case "file":
        case "reports":
          path.moveTo(6, 2);
          path.lineTo(14, 2);
          path.lineTo(20, 8);
          path.lineTo(20, 22);
          path.lineTo(5, 22);
          path.lineTo(5, 2);
          path.moveTo(14, 2);
          path.lineTo(14, 8);
          path.lineTo(20, 8);
          c.drawPath(path, p);
          c.drawLine(9, 13, 16, 13, p);
          c.drawLine(9, 17, 15, 17, p);
          break;
        case "folder":
          path.moveTo(3, 6);
          path.lineTo(10, 6);
          path.lineTo(12, 8);
          path.lineTo(21, 8);
          path.lineTo(21, 20);
          path.lineTo(3, 20);
          path.close();
          c.drawPath(path, p);
          break;
        case "settings":
        case "tools":
          c.drawCircle(12, 12, 7, p);
          c.drawCircle(12, 12, 2.5f, p);
          for (int a = 0; a < 360; a += 45) {
            double rad = Math.toRadians(a);
            c.drawLine(
                12 + (float) Math.cos(rad) * 9,
                12 + (float) Math.sin(rad) * 9,
                12 + (float) Math.cos(rad) * 11,
                12 + (float) Math.sin(rad) * 11,
                p);
          }
          break;
        case "lock":
          c.drawRoundRect(5, 10, 19, 21, 3, 3, p);
          c.drawArc(8, 3, 16, 16, 180, 180, false, p);
          c.drawLine(12, 14, 12, 17, p);
          break;
        case "media":
          c.drawRoundRect(3, 4, 21, 20, 3, 3, p);
          c.drawCircle(16, 9, 2, p);
          path.moveTo(4, 18);
          path.lineTo(10, 11);
          path.lineTo(14, 16);
          path.lineTo(17, 13);
          path.lineTo(21, 17);
          c.drawPath(path, p);
          break;
        case "check":
          path.moveTo(5, 12);
          path.lineTo(10, 17);
          path.lineTo(20, 6);
          c.drawPath(path, p);
          break;
        case "back":
          path.moveTo(14, 4);
          path.lineTo(6, 12);
          path.lineTo(14, 20);
          c.drawPath(path, p);
          break;
        case "arrow":
          path.moveTo(9, 6);
          path.lineTo(15, 12);
          path.lineTo(9, 18);
          c.drawPath(path, p);
          break;
        case "plus":
          c.drawLine(4, 12, 20, 12, p);
          c.drawLine(12, 4, 12, 20, p);
          break;
        case "search":
          c.drawCircle(10, 10, 6, p);
          c.drawLine(15, 15, 21, 21, p);
          break;
        case "storage":
          c.drawRoundRect(4, 3, 20, 21, 3, 3, p);
          c.drawLine(8, 8, 16, 8, p);
          c.drawLine(8, 12, 16, 12, p);
          c.drawCircle(16, 17, 0.8f, p);
          break;
        case "grid":
          c.drawRoundRect(4, 4, 11, 11, 2, 2, p);
          c.drawRoundRect(13, 4, 20, 11, 2, 2, p);
          c.drawRoundRect(4, 13, 11, 20, 2, 2, p);
          c.drawRoundRect(13, 13, 20, 20, 2, 2, p);
          break;
        case "globe":
          c.drawCircle(12, 12, 9, p);
          c.drawOval(8, 3, 16, 21, p);
          c.drawLine(3, 12, 21, 12, p);
          break;
        case "offline":
          c.drawCircle(12, 12, 9, p);
          c.drawLine(5, 5, 19, 19, p);
          c.drawArc(6, 8, 18, 17, 220, 100, false, p);
          break;
        default:
          c.drawCircle(12, 12, 9, p);
          c.drawLine(12, 10, 12, 17, p);
          c.drawPoint(12, 7, p);
      }
      c.restoreToCount(save);
    }
  }

  static class Shield extends View {
    final Paint p = new Paint(3);
    float phase = 0;
    ValueAnimator animator;
    boolean motion;

    Shield(Context c, boolean motion) {
      super(c);
      this.motion = motion;
      setContentDescription(Str.t(R.string.shield));
    }

    protected void onAttachedToWindow() {
      super.onAttachedToWindow();
      if (motion && ValueAnimator.areAnimatorsEnabled()) {
        animator = ValueAnimator.ofFloat(0, 1);
        animator.setDuration(5000);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.addUpdateListener(
            a -> {
              phase = (float) a.getAnimatedValue();
              invalidate();
            });
        animator.start();
      }
    }

    /** Stops drawing while the app is in the background. */
    protected void onWindowVisibilityChanged(int visibility) {
      super.onWindowVisibilityChanged(visibility);
      if (animator == null) return;
      if (visibility == VISIBLE) animator.resume();
      else animator.pause();
    }

    protected void onDetachedFromWindow() {
      if (animator != null) animator.cancel();
      super.onDetachedFromWindow();
    }

    protected void onDraw(Canvas c) {
      float size = Math.min(getWidth(), getHeight());
      c.save();
      c.translate(getWidth() / 2f, getHeight() / 2f);
      float scale = size / 200;
      c.scale(scale, scale);
      p.setStyle(Paint.Style.FILL);
      p.setShader(
          new RadialGradient(
              0,
              0,
              96,
              new int[] {0x2462E9AE, 0x0962E9AE, 0x0062E9AE},
              null,
              Shader.TileMode.CLAMP));
      c.drawCircle(0, 0, 96, p);
      p.setShader(null);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(1);
      p.setColor(0x2562E9AE);
      c.drawCircle(0, 0, 79, p);
      c.drawCircle(0, 0, 94, p);
      p.setColor(GREEN);
      p.setStrokeWidth(2);
      c.drawArc(-79, -79, 79, 79, phase * 360, 40, false, p);
      c.drawArc(-94, -94, 94, 94, 180 - phase * 360, 24, false, p);
      Path shield = new Path();
      shield.moveTo(0, -51);
      shield.lineTo(43, -33);
      shield.lineTo(38, 10);
      shield.quadTo(30, 39, 0, 56);
      shield.quadTo(-30, 39, -38, 10);
      shield.lineTo(-43, -33);
      shield.close();
      p.setStyle(Paint.Style.FILL);
      p.setShader(
          new LinearGradient(-43, -51, 43, 56, 0xFF15392F, 0xFF0D2423, Shader.TileMode.CLAMP));
      c.drawPath(shield, p);
      p.setShader(null);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(2);
      p.setColor(GREEN);
      c.drawPath(shield, p);
      p.setStrokeWidth(5);
      p.setStrokeCap(Paint.Cap.ROUND);
      c.drawLine(-14, -19, -14, 16, p);
      c.drawLine(0, -26, 0, 30, p);
      c.drawLine(14, -19, 14, 16, p);
      p.setColor(0xFF102C27);
      p.setStrokeWidth(6);
      c.drawLine(-25, 1, 25, 1, p);
      c.restore();
    }
  }

  static class Ring extends View {
    final Paint p = new Paint(3);
    float fraction;
    int color;

    Ring(Context c, int color) {
      super(c);
      this.color = color;
      set(0);
    }

    void set(float f) {
      fraction = Math.max(0, Math.min(1, f));
      setContentDescription(Str.f(R.string.percent_done, Math.round(fraction * 100)));
      invalidate();
    }

    protected void onDraw(Canvas c) {
      float cx = getWidth() / 2f,
          cy = getHeight() / 2f,
          r = Math.min(cx, cy) - dp(getContext(), 14);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(dp(getContext(), 8));
      p.setColor(0x2662E9AE);
      c.drawCircle(cx, cy, r, p);
      p.setColor(color);
      p.setStrokeCap(Paint.Cap.ROUND);
      c.drawArc(cx - r, cy - r, cx + r, cy + r, -90, Math.max(1, 360 * fraction), false, p);
      p.setStyle(Paint.Style.FILL);
      p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
      p.setTextSize(dp(getContext(), 38));
      p.setTextAlign(Paint.Align.CENTER);
      c.drawText(
          Str.f(
              R.string.ring_percent, String.format(Str.locale(), "%.1f", fraction * 100)),
          cx,
          cy + dp(getContext(), 12),
          p);
    }
  }
}
