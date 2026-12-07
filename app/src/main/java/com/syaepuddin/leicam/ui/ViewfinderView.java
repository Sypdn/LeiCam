package com.syaepuddin.leicam.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.util.AttributeSet;
import android.util.Size;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.syaepuddin.leicam.R;

public final class ViewfinderView extends FrameLayout {
    public interface SurfaceListener {
        void onSurfaceReady(@NonNull SurfaceTexture texture);
        void onSurfaceDestroyed();
    }

    public interface TapFocusListener {
        void onTapFocus(float normX, float normY);
    }

    private final TextureView textureView;
    private final PreviewView emergencyPreviewView;
    private final Paint borderPaint;
    private final Paint reticlePaint;

    @Nullable private SurfaceListener surfaceListener;
    @Nullable private TapFocusListener tapFocusListener;

    private float focusX = -1f;
    private float focusY = -1f;
    private float focusAlpha = 0f;
    private final Runnable hideReticleTask = () -> {
        focusAlpha = 0f;
        invalidate();
    };

    public ViewfinderView(@NonNull Context context) {
        this(context, null);
    }

    public ViewfinderView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public ViewfinderView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setWillNotDraw(false);
        setBackgroundColor(ContextCompat.getColor(context, R.color.rf_bg));

        textureView = new TextureView(context);
        textureView.setLayoutParams(new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
        addView(textureView);

        emergencyPreviewView = new PreviewView(context);
        emergencyPreviewView.setLayoutParams(new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
        emergencyPreviewView.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        emergencyPreviewView.setVisibility(GONE);
        addView(emergencyPreviewView);

        float density = context.getResources().getDisplayMetrics().density;
        borderPaint = new Paint();
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1f * density);
        borderPaint.setColor(ContextCompat.getColor(context, R.color.rf_border));

        reticlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        reticlePaint.setStyle(Paint.Style.STROKE);
        reticlePaint.setStrokeWidth(1.5f * density);
        reticlePaint.setColor(ContextCompat.getColor(context, R.color.rf_accent));

        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(@NonNull SurfaceTexture surface, int width, int height) {
                if (surfaceListener != null) {
                    surfaceListener.onSurfaceReady(surface);
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture surface, int width, int height) {}

            @Override
            public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surface) {
                if (surfaceListener != null) {
                    surfaceListener.onSurfaceDestroyed();
                }
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surface) {}
        });
    }

    public void setSurfaceListener(@Nullable SurfaceListener listener) {
        this.surfaceListener = listener;
    }

    public void setTapFocusListener(@Nullable TapFocusListener listener) {
        this.tapFocusListener = listener;
    }

    @Nullable
    public SurfaceTexture getSurfaceTextureIfAvailable() {
        return textureView.isAvailable() ? textureView.getSurfaceTexture() : null;
    }

    @NonNull
    public PreviewView getEmergencyPreviewView() {
        return emergencyPreviewView;
    }

    public void setEmergencyMode(boolean emergency) {
        textureView.setVisibility(emergency ? GONE : VISIBLE);
        emergencyPreviewView.setVisibility(emergency ? VISIBLE : GONE);
    }

    public void configureTransform(@NonNull Size bufferSize, int sensorOrientation, int displayRotation, boolean front) {
        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW == 0 || viewH == 0) {
            return;
        }
        Matrix matrix = new Matrix();
        float centerX = viewW / 2f;
        float centerY = viewH / 2f;

        boolean sensorSwapped = (sensorOrientation == 90 || sensorOrientation == 270);
        boolean displayPortrait = (displayRotation == Surface.ROTATION_0 || displayRotation == Surface.ROTATION_180);
        float uprightW = (sensorSwapped == displayPortrait) ? bufferSize.getHeight() : bufferSize.getWidth();
        float uprightH = (sensorSwapped == displayPortrait) ? bufferSize.getWidth() : bufferSize.getHeight();

        float bufferAspect = uprightW / uprightH;
        float viewAspect = (float) viewW / (float) viewH;

        float scaleX = 1f;
        float scaleY = 1f;
        if (bufferAspect > viewAspect) {
            scaleX = bufferAspect / viewAspect;
        } else if (bufferAspect < viewAspect) {
            scaleY = viewAspect / bufferAspect;
        }
        matrix.setScale(scaleX, scaleY, centerX, centerY);

        if (displayRotation == Surface.ROTATION_90 || displayRotation == Surface.ROTATION_270) {
            int rotDeg = displayRotation == Surface.ROTATION_90 ? 90 : 270;
            matrix.postRotate(rotDeg - 180f, centerX, centerY);
        } else if (displayRotation == Surface.ROTATION_180) {
            matrix.postRotate(180f, centerX, centerY);
        }

        textureView.setTransform(matrix);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_UP && getWidth() > 0 && getHeight() > 0) {
            performClick();
            focusX = event.getX();
            focusY = event.getY();
            showReticle();
            if (tapFocusListener != null) {
                float normX = Math.max(0f, Math.min(1f, focusX / getWidth()));
                float normY = Math.max(0f, Math.min(1f, focusY / getHeight()));
                tapFocusListener.onTapFocus(normX, normY);
            }
            return true;
        }
        return event.getAction() == MotionEvent.ACTION_DOWN || super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void showReticle() {
        removeCallbacks(hideReticleTask);
        if (ValueAnimator.areAnimatorsEnabled()) {
            ValueAnimator anim = ValueAnimator.ofFloat(0.2f, 1.0f);
            anim.setDuration(140L);
            anim.addUpdateListener(a -> {
                focusAlpha = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        } else {
            focusAlpha = 1.0f;
            invalidate();
        }
        postDelayed(hideReticleTask, 900L);
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        super.dispatchDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        canvas.drawRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, borderPaint);

        if (focusAlpha > 0f && focusX >= 0f && focusY >= 0f) {
            reticlePaint.setAlpha(Math.round(focusAlpha * 255f));
            float half = 24f * getResources().getDisplayMetrics().density;
            float corner = 8f * getResources().getDisplayMetrics().density;
            float l = focusX - half;
            float t = focusY - half;
            float r = focusX + half;
            float b = focusY + half;

            // Sharp technical corner brackets
            canvas.drawLine(l, t, l + corner, t, reticlePaint);
            canvas.drawLine(l, t, l, t + corner, reticlePaint);

            canvas.drawLine(r - corner, t, r, t, reticlePaint);
            canvas.drawLine(r, t, r, t + corner, reticlePaint);

            canvas.drawLine(l, b - corner, l, b, reticlePaint);
            canvas.drawLine(l, b, l + corner, b, reticlePaint);

            canvas.drawLine(r - corner, b, r, b, reticlePaint);
            canvas.drawLine(r, b - corner, r, b, reticlePaint);
        }
    }
}
