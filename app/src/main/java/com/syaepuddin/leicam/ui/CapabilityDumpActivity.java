package com.syaepuddin.leicam.ui;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.syaepuddin.leicam.camera.CapabilityRepository;
import com.syaepuddin.leicam.databinding.ActivityCapabilityDumpBinding;
import com.syaepuddin.leicam.util.RangefinderLogger;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CapabilityDumpActivity extends AppCompatActivity {
    private ActivityCapabilityDumpBinding binding;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private CapabilityRepository capabilityRepository;
    @Nullable private File lastDumpFile;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        binding = ActivityCapabilityDumpBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootCaps, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        RangefinderLogger logger = new RangefinderLogger(this);
        capabilityRepository = new CapabilityRepository(this, logger);

        binding.btnBack.setOnClickListener(v -> finish());
        binding.btnRefresh.setOnClickListener(v -> runDump());
        binding.btnShareJson.setOnClickListener(v -> shareDump());
        binding.btnOpenSoak.setOnClickListener(v ->
                startActivity(new Intent(this, DebugTestActivity.class))
        );

        runDump();
    }

    private void runDump() {
        binding.tvDumpPath.setText("Inspecting Camera2 + CamcorderProfile...");
        binding.tvDumpContent.setText("");
        executor.execute(() -> {
            try {
                CapabilityRepository.DumpResult result = capabilityRepository.exportCapabilityDumpJson();
                runOnUiThread(() -> {
                    lastDumpFile = result.file;
                    binding.tvDumpPath.setText("Saved: " + result.file.getAbsolutePath());
                    binding.tvDumpContent.setText(result.jsonContent);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    binding.tvDumpPath.setText("Dump failed: " + e.getMessage());
                    binding.tvDumpContent.setText(e.toString());
                });
            }
        });
    }

    private void shareDump() {
        File file = lastDumpFile;
        if (file == null || !file.exists()) {
            Toast.makeText(this, "Dump file not ready yet", Toast.LENGTH_SHORT).show();
            return;
        }
        Uri uri = FileProvider.getUriForFile(
                this,
                getPackageName() + ".fileprovider",
                file
        );
        Intent shareIntent = new Intent(Intent.ACTION_SEND);
        shareIntent.setType("application/json");
        shareIntent.putExtra(Intent.EXTRA_STREAM, uri);
        shareIntent.putExtra(Intent.EXTRA_SUBJECT, "capability_dump.json");
        shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(shareIntent, "Share capability_dump.json"));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
