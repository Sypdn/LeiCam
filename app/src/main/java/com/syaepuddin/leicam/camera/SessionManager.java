package com.syaepuddin.leicam.camera;

import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.syaepuddin.leicam.util.RangefinderLogger;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;

public final class SessionManager {
    public interface SessionCallback {
        void onSessionReady(@NonNull CameraCaptureSession session, boolean reused);
        void onSessionFailed(@NonNull String reason);
    }

    public static final class SessionKey {
        public final String cameraId;
        public final String streamSignature;

        public SessionKey(@NonNull String cameraId, @NonNull String streamSignature) {
            this.cameraId = cameraId;
            this.streamSignature = streamSignature;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof SessionKey)) return false;
            SessionKey that = (SessionKey) o;
            return Objects.equals(cameraId, that.cameraId)
                    && Objects.equals(streamSignature, that.streamSignature);
        }

        @Override
        public int hashCode() {
            return Objects.hash(cameraId, streamSignature);
        }
    }

    private final RangefinderLogger logger;
    @Nullable private CameraCaptureSession activeSession;
    @Nullable private SessionKey activeKey;
    private int generation = 0;

    public SessionManager(@NonNull RangefinderLogger logger) {
        this.logger = logger;
    }

    @Nullable
    public CameraCaptureSession getActiveSession() {
        return activeSession;
    }

    public void ensureSession(
            @NonNull CameraDevice device,
            @NonNull SessionKey key,
            @NonNull List<Surface> surfaces,
            @NonNull Executor executor,
            @NonNull SessionCallback callback
    ) {
        if (activeSession != null && key.equals(activeKey)) {
            logger.i("SessionManager", "Reusing existing session for key=" + key.streamSignature);
            callback.onSessionReady(activeSession, true);
            return;
        }

        closeSession();

        final int requestGen = ++generation;
        List<OutputConfiguration> outputs = new ArrayList<>(surfaces.size());
        for (Surface s : surfaces) {
            if (s != null && s.isValid()) {
                outputs.add(new OutputConfiguration(s));
            }
        }
        if (outputs.isEmpty()) {
            callback.onSessionFailed("No valid output surfaces");
            return;
        }

        SessionConfiguration config = new SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                executor,
                new CameraCaptureSession.StateCallback() {
                    @Override
                    public void onConfigured(@NonNull CameraCaptureSession session) {
                        if (requestGen != generation) {
                            logger.w("SessionManager", "Stale session configured, closing");
                            try {
                                session.close();
                            } catch (Exception ignored) {
                            }
                            return;
                        }
                        activeSession = session;
                        activeKey = key;
                        logger.i("SessionManager", "Session configured: " + key.streamSignature);
                        callback.onSessionReady(session, false);
                    }

                    @Override
                    public void onConfigureFailed(@NonNull CameraCaptureSession session) {
                        if (requestGen == generation) {
                            activeSession = null;
                            activeKey = null;
                        }
                        try {
                            session.close();
                        } catch (Exception ignored) {
                        }
                        logger.e("SessionManager", "Session configure failed for " + key.streamSignature, null);
                        callback.onSessionFailed("onConfigureFailed: " + key.streamSignature);
                    }

                    @Override
                    public void onClosed(@NonNull CameraCaptureSession session) {
                        if (activeSession == session) {
                            activeSession = null;
                            activeKey = null;
                        }
                    }
                }
        );

        try {
            device.createCaptureSession(config);
        } catch (CameraAccessException | IllegalStateException | IllegalArgumentException e) {
            logger.e("SessionManager", "createCaptureSession threw", e);
            callback.onSessionFailed("createCaptureSession error: " + e.getMessage());
        }
    }

    public void closeSession() {
        generation++;
        CameraCaptureSession session = activeSession;
        activeSession = null;
        activeKey = null;
        if (session != null) {
            try {
                session.stopRepeating();
            } catch (Exception ignored) {
            } finally {
                try {
                    session.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
