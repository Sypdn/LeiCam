package com.syaepuddin.leicam.camera;

import android.content.Context;
import android.os.PowerManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.syaepuddin.leicam.model.ThermalLevel;
import com.syaepuddin.leicam.util.RangefinderLogger;

import java.util.concurrent.Executor;

public final class ThermalGuard {
    public interface Listener {
        void onThermalLevelChanged(@NonNull ThermalLevel level);
    }

    private final PowerManager powerManager;
    private final RangefinderLogger logger;
    private final PowerManager.OnThermalStatusChangedListener systemListener;
    private volatile ThermalLevel currentLevel = ThermalLevel.NORMAL;
    @Nullable private Listener listener;
    private boolean registered = false;

    public ThermalGuard(@NonNull Context context, @NonNull RangefinderLogger logger) {
        this.powerManager = (PowerManager) context.getApplicationContext().getSystemService(Context.POWER_SERVICE);
        this.logger = logger;
        this.systemListener = status -> {
            ThermalLevel mapped = mapStatus(status);
            if (mapped != currentLevel) {
                currentLevel = mapped;
                this.logger.w("ThermalGuard", "Thermal status changed -> " + mapped.name() + " (raw=" + status + ")");
                Listener l = this.listener;
                if (l != null) {
                    l.onThermalLevelChanged(mapped);
                }
            }
        };
    }

    public void start(@NonNull Executor executor, @NonNull Listener listener) {
        this.listener = listener;
        if (powerManager != null && !registered) {
            currentLevel = mapStatus(powerManager.getCurrentThermalStatus());
            powerManager.addThermalStatusListener(executor, systemListener);
            registered = true;
            logger.i("ThermalGuard", "Registered thermal listener, initial=" + currentLevel.name());
        }
    }

    public void stop() {
        if (powerManager != null && registered) {
            powerManager.removeThermalStatusListener(systemListener);
            registered = false;
            logger.i("ThermalGuard", "Unregistered thermal listener");
        }
        this.listener = null;
    }

    @NonNull
    public ThermalLevel getCurrentLevel() {
        return currentLevel;
    }

    @NonNull
    private static ThermalLevel mapStatus(int status) {
        if (status >= PowerManager.THERMAL_STATUS_CRITICAL) {
            return ThermalLevel.CRITICAL;
        }
        if (status == PowerManager.THERMAL_STATUS_SEVERE) {
            return ThermalLevel.SEVERE;
        }
        if (status == PowerManager.THERMAL_STATUS_MODERATE) {
            return ThermalLevel.MODERATE;
        }
        return ThermalLevel.NORMAL;
    }
}
