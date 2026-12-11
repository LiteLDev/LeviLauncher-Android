package org.levimc.launcher.ui.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

public final class SnowfallView extends View {
    private static final long FRAME_DELAY_MS = 30L;
    private static final float SPRITE_CENTER = 24f;
    private static final Bitmap[] SPRITES = {
            makeSprite(0), makeSprite(1), makeSprite(2)
    };

    private final float density;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF bounds = new RectF();
    private Flake[] flakes = new Flake[0];
    private long startTime;
    private long elapsedTime;
    private boolean animating;
    private boolean frameScheduled;
    private final Runnable drawNextFrame = () -> {
        frameScheduled = false;
        invalidate();
    };

    public SnowfallView(Context context, long elapsedTime) {
        super(context);
        this.elapsedTime = elapsedTime;
        density = getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public boolean isAnimating() {
        return animating;
    }

    public void startAnimation(long lastFrameTime) {
        if (animating) return;
        elapsedTime = lastFrameTime;
        startTime = -1L;
        animating = true;
        invalidate();
    }

    public long pauseAnimation() {
        animating = false;
        cancelNextFrame();
        return elapsedTime;
    }

    private void scheduleNextFrame(long delay) {
        if (animating && !frameScheduled) {
            frameScheduled = true;
            postDelayed(drawNextFrame, delay);
        }
    }

    private void cancelNextFrame() {
        removeCallbacks(drawNextFrame);
        frameScheduled = false;
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelNextFrame();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (width <= 0 || height <= 0) {
            flakes = new Flake[0];
            return;
        }
        int count = Math.max(20, Math.min(82, Math.round((width / density) * (height / density) / 4900f)));
        Random random = new Random(91327L);
        flakes = new Flake[count];
        for (int i = 0; i < count; i++) {
            flakes[i] = new Flake(random, density, i < 7);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!isShown() || getWindowVisibility() != VISIBLE || flakes.length == 0) return;

        if (animating) {
            long now = SystemClock.uptimeMillis();
            if (startTime < 0) startTime = now - elapsedTime;
            elapsedTime = now - startTime;
        }
        if (elapsedTime < 0) {
            scheduleNextFrame(-elapsedTime);
            return;
        }
        double time = elapsedTime / 1000.0;
        double breeze = density * (14 * Math.sin(time * 0.10) + 9 * Math.sin(time * 0.037));
        float width = getWidth();
        float height = getHeight();
        for (Flake flake : flakes) {
            double age = time - flake.delay;
            if (age < 0) continue;
            float radius = flake.radius;
            float margin = 2 * radius;
            double y = (age * flake.speed) % (height + 2 * margin) - margin;
            float span = width + 2 * margin;
            double x = flake.origin * span + age * flake.drift + breeze * flake.breezeEffect
                    + Math.sin(age * flake.frequency + flake.phase) * flake.sway;
            x -= span * Math.floor(x / span);
            float centerX = (float) x - margin;
            float centerY = (float) y;
            bounds.set(centerX - radius, centerY - radius, centerX + radius, centerY + radius);
            paint.setAlpha(flake.alpha);
            canvas.drawBitmap(SPRITES[flake.sprite], null, bounds, paint);
        }
        scheduleNextFrame(FRAME_DELAY_MS);
    }

    private static Bitmap makeSprite(int variant) {
        Bitmap bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float c = SPRITE_CENTER;
        paint.setShader(new RadialGradient(c, c, 22f,
                new int[]{0xfff9fdff, 0xecf3faff, 0x947a96ac, 0x007a96ac},
                new float[]{0f, 0.32f, 0.62f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(c, c, 22f, paint);
        if (variant != 0) {
            float offset = variant == 1 ? -6f : 6f;
            paint.setShader(new RadialGradient(c + offset, c - 5f, 11f,
                    0xeefcfeff, 0x00fcfeff, Shader.TileMode.CLAMP));
            canvas.drawCircle(c + offset, c - 5f, 11f, paint);
            paint.setShader(new RadialGradient(c - offset, c + 5f, 9f,
                    0xbbf9fdff, 0x00f9fdff, Shader.TileMode.CLAMP));
            canvas.drawCircle(c - offset, c + 5f, 9f, paint);
        }
        return bitmap;
    }

    private static final class Flake {
        final float origin;
        final float radius;
        final float speed;
        final float drift;
        final float sway;
        final float frequency;
        final float phase;
        final float breezeEffect;
        final float delay;
        final int alpha;
        final int sprite;

        Flake(Random random, float density, boolean arrivesEarly) {
            float depth = random.nextFloat() * random.nextFloat();
            origin = random.nextFloat();
            radius = density * (0.85f + 3.2f * depth);
            speed = density * (12f + 25f * depth + 6f * random.nextFloat());
            drift = density * (random.nextFloat() * 10f - 3f);
            sway = density * (1.2f + 8f * depth + 3f * random.nextFloat());
            frequency = 0.65f + 0.8f * random.nextFloat();
            phase = 6.28f * random.nextFloat();
            breezeEffect = 0.3f + depth;
            delay = random.nextFloat() * (arrivesEarly ? 1.6f : 13f);
            alpha = 90 + Math.round(107f * depth + 38f * random.nextFloat());
            sprite = depth > 0.45f ? 1 + random.nextInt(2) : 0;
        }
    }
}
