package com.syaepuddin.leicam.camera;

import androidx.annotation.NonNull;

import com.syaepuddin.leicam.model.CameraFallbackState;
import com.syaepuddin.leicam.util.RangefinderLogger;

public final class FallbackController {
    private static final int FAILURES_BEFORE_DOWNGRADE = 2;

    private final RangefinderLogger logger;
    private CameraFallbackState currentState = CameraFallbackState.FULL_CAMERA2;
    private int consecutiveFailures = 0;

    public FallbackController(@NonNull RangefinderLogger logger) {
        this.logger = logger;
    }

    @NonNull
    public synchronized CameraFallbackState getCurrentState() {
        return currentState;
    }

    public synchronized void recordSuccess() {
        consecutiveFailures = 0;
    }

    /**
     * Records a pipeline failure. After 2 consecutive failures in the current tier,
     * automatically downgrades: FULL_CAMERA2 -> SAFE_CAMERA2 -> CAMERAX_EMERGENCY.
     *
     * @return true if the tier changed.
     */
    public synchronized boolean recordFailure(@NonNull String reason) {
        consecutiveFailures++;
        logger.w("FallbackCtrl", "Failure #" + consecutiveFailures
                + " in tier " + currentState.name() + ": " + reason);
        if (consecutiveFailures < FAILURES_BEFORE_DOWNGRADE) {
            return false;
        }
        consecutiveFailures = 0;
        if (currentState == CameraFallbackState.FULL_CAMERA2) {
            currentState = CameraFallbackState.SAFE_CAMERA2;
            logger.w("FallbackCtrl", "Downgrading tier -> SAFE_CAMERA2");
            return true;
        } else if (currentState == CameraFallbackState.SAFE_CAMERA2) {
            currentState = CameraFallbackState.CAMERAX_EMERGENCY;
            logger.e("FallbackCtrl", "Downgrading tier -> CAMERAX_EMERGENCY", null);
            return true;
        }
        return false;
    }

    public synchronized void resetToFull() {
        consecutiveFailures = 0;
        currentState = CameraFallbackState.FULL_CAMERA2;
    }
}
