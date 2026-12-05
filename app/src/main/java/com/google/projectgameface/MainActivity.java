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


import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.WindowManager.LayoutParams;
import android.widget.Button;
import android.widget.Switch;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.app.ActivityCompat;
import androidx.core.splashscreen.SplashScreen;

public class MainActivity extends AppCompatActivity {

    private static final int CAMERA_PERMISSION_CODE = 200;
    private static final String KEY_FIRST_RUN = "GameFaceFirstRun";

    private final String TAG = "MainActivity";

    private Intent cursorServiceIntent;

    private SharedPreferences preferences;
    private boolean isServiceBound = false;
    private boolean keep = true;



    @Override
    protected void onCreate(Bundle savedInstanceState) {

        // Handle the splash screen transition.
        SplashScreen splashScreen = SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);


        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        setContentView(R.layout.activity_main);
        getWindow().addFlags(LayoutParams.FLAG_KEEP_SCREEN_ON);

        preferences = getSharedPreferences("GameFaceLocalConfig", Context.MODE_PRIVATE);
        try {
            TextView versionNumber = findViewById(R.id.versionNumber);
            String versionName = getApplicationContext().getPackageManager().getPackageInfo(getApplicationContext().getPackageName(), 0 ).versionName;
            versionNumber.setText(versionName);
        } catch (NameNotFoundException e) {
            throw new RuntimeException(e);
        }



        if (getSupportActionBar() != null) {
            getSupportActionBar().hide();
        }


        findViewById(R.id.speedRow).setOnClickListener(v -> {
            Intent intent = new Intent(this, CursorSpeed.class);
            startActivity(intent);
        });

        findViewById(R.id.bindingRow).setOnClickListener(v -> {
            Intent intent = new Intent(this, CursorBinding.class);
            startActivity(intent);
        });

        findViewById(R.id.bindingRow).setOnClickListener(v -> {
            Intent intent = new Intent(this, CursorBinding.class);
            startActivity(intent);
        });


        findViewById(R.id.helpButton).setOnClickListener(v -> {
            Intent intent = new Intent(this, TutorialActivity.class);
            startActivity(intent);
        });


        Switch gameFaceToggleSwitch = findViewById(R.id.gameFaceToggleSwitch);


        //Check if service is enabled.
        checkIfServiceEnabled();

        // Receive service state message and force toggle the switch accordingly
        BroadcastReceiver toggleStateReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                Log.i(TAG, "toggleStateReceiver onReceive");
                if (intent.getAction().equals("ftp.SERVICE_STATE")) {
                    int stateIndex = intent.getIntExtra("state", CursorAccessibilityService.ServiceState.DISABLE.ordinal());
                    // Only showing the pointer's state here: this must not switch the pointer
                    // on (it used to un-pause a paused pointer).
                    switchFromService = true;
                    try {
                    switch (CursorAccessibilityService.ServiceState.values()[stateIndex]) {
                        case ENABLE:
                            gameFaceToggleSwitch.setChecked(true);
                        case PAUSE:
                            gameFaceToggleSwitch.setChecked(true);
                        case GLOBAL_STICK:
                            gameFaceToggleSwitch.setChecked(true);
                            break;
                        case DISABLE:
                            gameFaceToggleSwitch.setChecked(false);
                            break;
                    }
                    } finally {
                        switchFromService = false;
                    }

                }
            }

        };
        registerReceiver(toggleStateReceiver, new IntentFilter("ftp.SERVICE_STATE"), RECEIVER_NOT_EXPORTED);


        // Toggle switch interaction.
        gameFaceToggleSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (switchFromService) {
                return;
            }
            if(!checkAccessibilityPermission()){
                gameFaceToggleSwitch.setChecked(false);
                CameraDialog();
            }
            else if(isChecked){
                wakeUpService();
            }
            else {
                sleepCursorService();
            }

        });


        setupSimpleSettings();

        if(isFirstLaunch()){
            // Hands-Free Tablet: no mouth gestures to begin with (a long blink taps),
            // and no Gameface tutorial video.
            preferences.edit().putBoolean(KEY_FIRST_RUN, false).apply();
        }

    }



    // ---- Hands-Free Tablet: the simple settings on the main screen ----
    private void bindSwitch(int id, String key, boolean def) {
        Switch sw = findViewById(id);
        sw.setChecked(preferences.getBoolean(key, def));
        sw.setOnCheckedChangeListener((v, on) -> preferences.edit().putBoolean(key, on).apply());
    }

    private void sendToPointer(String action, String said) {
        Switch on = findViewById(R.id.gameFaceToggleSwitch);
        if (!on.isChecked()) {
            android.widget.Toast.makeText(this, "Turn the pointer on first.", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        sendBroadcast(new Intent(action).setPackage(getPackageName()));
        android.widget.Toast.makeText(this, said, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void setSpeed(int value) {
        String[] names = {"UP_SPEED", "DOWN_SPEED", "RIGHT_SPEED", "LEFT_SPEED"};
        SharedPreferences.Editor editor = preferences.edit();
        for (String name : names) {
            editor.putInt(name, value);
        }
        editor.apply();
        for (String name : names) {
            Intent intent = new Intent("ftp.LOAD_SHARED_CONFIG_BASIC");
            intent.putExtra("configName", name);
            sendBroadcast(intent.setPackage(getPackageName()));
        }
    }

    private void setupSimpleSettings() {
        bindSwitch(R.id.ftBlink, SimpleConfig.K_BLINK, true);
        bindSwitch(R.id.ftWink, SimpleConfig.K_WINK, false);
        bindSwitch(R.id.ftDwell, SimpleConfig.K_DWELL, false);
        bindSwitch(R.id.ftSwapLR, SimpleConfig.K_SWAP_LR, false);
        bindSwitch(R.id.ftSwapUD, SimpleConfig.K_SWAP_UD, false);
        bindSwitch(R.id.ftBar, SimpleConfig.K_BAR, true);
        bindSwitch(R.id.ftSticky, SimpleConfig.K_STICKY, true);
        bindSwitch(R.id.ftFixedRef, SimpleConfig.K_FIXED_REF, false);
        bindSwitch(R.id.ftEdgeScroll, SimpleConfig.K_EDGE_SCROLL, true);
        bindSwitch(R.id.ftDoubleBlink, SimpleConfig.K_DOUBLE_BLINK, true);

        findViewById(R.id.ftCentre).setOnClickListener(v -> sendToPointer("ftp.SET_CENTRE", "The pointer is back in the middle."));
        // Each switch: its name in bold, then what it does in ordinary letters on the lines below.
        android.view.ViewGroup simpleRow = findViewById(R.id.simpleRow);
        for (int i = 0; i < simpleRow.getChildCount(); i++) {
            android.view.View child = simpleRow.getChildAt(i);
            if (!(child instanceof android.widget.Switch)) {
                continue;
            }
            android.widget.Switch s = (android.widget.Switch) child;
            String text = s.getText().toString();
            int cut = text.indexOf(": ");
            if (cut <= 0) {
                continue;
            }
            String rest = text.substring(cut + 2);
            rest = rest.substring(0, 1).toUpperCase(java.util.Locale.UK) + rest.substring(1);
            android.text.SpannableString styled = new android.text.SpannableString(text.substring(0, cut) + "\n" + rest);
            styled.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, cut,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            styled.setSpan(new android.text.style.RelativeSizeSpan(0.88f), cut + 1, styled.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            s.setText(styled);
        }

        // Updates: the app has no internet permission, so the button hands over to the web browser.
        long ftCode = 0;
        String ftName = "";
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            ftCode = pi.getLongVersionCode();
            ftName = pi.versionName;
        } catch (Exception ignored) { }
        final long ftVersionCode = ftCode;
        ((android.widget.TextView) findViewById(R.id.ftVersion)).setText("This is version " + ftName + ".");
        findViewById(R.id.ftUpdate).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://facetiles.co.uk/app.html#v=" + ftVersionCode)));
            } catch (Exception e) {
                android.widget.Toast.makeText(this,
                    "No web browser found. Go to facetiles.co.uk/app.html", android.widget.Toast.LENGTH_LONG).show();
            }
        });

        findViewById(R.id.ftCalibrate).setOnClickListener(v -> sendToPointer("ftp.CALIBRATE", "Follow the words on the screen."));
        
        findViewById(R.id.ftCalClear).setOnClickListener(v -> {
            SimpleConfig.clearCalibration(this);
            sendBroadcast(new Intent("ftp.CAL_CLEARED").setPackage(getPackageName()));
            android.widget.Toast.makeText(this, "Calibration cleared.", android.widget.Toast.LENGTH_SHORT).show();
        });

        android.widget.RadioGroup dwellTime = findViewById(R.id.ftDwellTime);
        int ms = preferences.getInt(SimpleConfig.K_DWELL_MS, 1500);
        dwellTime.check(ms <= 1000 ? R.id.ftDwell1 : ms <= 1500 ? R.id.ftDwell15 : ms <= 2000 ? R.id.ftDwell2 : R.id.ftDwell3);
        dwellTime.setOnCheckedChangeListener((group, id) -> {
            int value = id == R.id.ftDwell1 ? 1000 : id == R.id.ftDwell15 ? 1500 : id == R.id.ftDwell2 ? 2000 : 3000;
            preferences.edit().putInt(SimpleConfig.K_DWELL_MS, value).apply();
        });

        android.widget.RadioGroup move = findViewById(R.id.ftMove);
        move.check(false ? R.id.ftMoveFace
            : preferences.getBoolean(SimpleConfig.K_EYES, false) ? R.id.ftMoveEyes : R.id.ftMoveHead);
        move.setOnCheckedChangeListener((group, id) ->
            preferences.edit()
                .putBoolean(SimpleConfig.K_EYES, id == R.id.ftMoveEyes)
                .putBoolean(SimpleConfig.K_FACE, id == R.id.ftMoveFace)
                .apply());

        android.widget.RadioGroup speed = findViewById(R.id.ftSpeed);
        int now = preferences.getInt("RIGHT_SPEED", CursorMovementConfig.InitialRawValue.DEFAULT_SPEED);
        speed.check(now <= 2 ? R.id.ftSpeedSlow : now <= 4 ? R.id.ftSpeedMed : R.id.ftSpeedFast);
        speed.setOnCheckedChangeListener((group, id) ->
            setSpeed(id == R.id.ftSpeedSlow ? 2 : id == R.id.ftSpeedMed ? 3 : 6));
    }

    private void setupUi(){


    }

    /**Send broadcast to service request service enable state
     * Service should send back its state via SERVICE_STATE message*/
    public void checkIfServiceEnabled() {
        // send broadcast to service to check its state.
        Intent intent = new Intent("ftp.REQUEST_SERVICE_STATE");
        intent.putExtra("state", "main");
        sendBroadcast(intent.setPackage(getPackageName()));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if(!isFirstLaunch()){
            CameraDialog();
        }

        checkIfServiceEnabled();

    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

    }

    private void CameraDialog() {
        // Check Camera Permission
        if(!checkCameraPermission()){
            AlertDialog.Builder builder = new AlertDialog.Builder(this);
            String alertMsg = "Allow Hands-Free Tablet to access \nthe camera?";
            builder.setTitle("Access Camera");
            builder.setMessage(alertMsg);
            builder.setPositiveButton("Allow", (dialog, which) -> {
                RequestCameraPermission();
                dialog.dismiss();
            });
            builder.setNegativeButton("Deny", (dialog, which) -> {
                dialog.cancel();
                Intent intent = new Intent(getBaseContext(), GrantPermissionActivity.class);
                intent.putExtra("permission", "grantCamera");
                startActivity(intent);
            });
            AlertDialog alertDialog = builder.create();
            alertDialog.setOnShowListener(dialogInterface -> {
                Button positiveButton = alertDialog.getButton(AlertDialog.BUTTON_POSITIVE);
                positiveButton.setTextColor(getResources().getColor(R.color.blue));
                Button negativeButton = alertDialog.getButton(AlertDialog.BUTTON_NEGATIVE);
                negativeButton.setTextColor(getResources().getColor(R.color.blue));
            });
            alertDialog.setCanceledOnTouchOutside(false);
            alertDialog.show();
            Button positiveButton = alertDialog.getButton(DialogInterface.BUTTON_POSITIVE);
            positiveButton.setTransformationMethod(null);
            Button negativeButton = alertDialog.getButton(DialogInterface.BUTTON_NEGATIVE);
            negativeButton.setTransformationMethod(null);
        } else {
            AccessibilityDialog();
        }
    }

    public void AccessibilityDialog(){
        // Check Accessibility Permission
        if(!checkAccessibilityPermission()){
            AlertDialog.Builder builder = new AlertDialog.Builder(this);
            String alertMsg = "Full control is appropriate for apps \nthat help you with accessibility \nneeds, but not for most apps.";
            builder.setTitle("Allow Hands-Free Tablet to have full control of your device?");
            builder.setMessage(alertMsg);
            builder.setPositiveButton("Allow", (dialog, which) -> {
                RequestAccessibilityPermission();
                dialog.dismiss();
            });
            builder.setNegativeButton("Deny", (dialog, which) -> {
                dialog.cancel();
                Intent intent = new Intent(getBaseContext(), GrantPermissionActivity.class);
                intent.putExtra("permission", "grantAccessibility");
                startActivity(intent);
            });
            AlertDialog alertDialog = builder.create();
            alertDialog.setOnShowListener(dialogInterface -> {
                Button positiveButton = alertDialog.getButton(AlertDialog.BUTTON_POSITIVE);
                positiveButton.setTextColor(getResources().getColor(R.color.blue));
                Button negativeButton = alertDialog.getButton(AlertDialog.BUTTON_NEGATIVE);
                negativeButton.setTextColor(getResources().getColor(R.color.blue));
            });
            alertDialog.setCanceledOnTouchOutside(false);
            alertDialog.show();
            Button positiveButton = alertDialog.getButton(DialogInterface.BUTTON_POSITIVE);
            positiveButton.setTransformationMethod(null);
            Button negativeButton = alertDialog.getButton(DialogInterface.BUTTON_NEGATIVE);
            negativeButton.setTransformationMethod(null);
        }
    }

    /**
     * Check the local preferences if this is the first time user launch the app.
     * @return boolean flag
     */
    private boolean isFirstLaunch() {
        return preferences.getBoolean(KEY_FIRST_RUN , true);
    }



    private boolean switchFromService = false;

    public void wakeUpService(){
        Log.i(TAG, "MainActivity wakeUpService");
        findViewById(R.id.gameFaceToggleSwitch).setEnabled(false);
        if (!checkAccessibilityPermission()){
            Log.i(TAG, "MainActivity RequestAccessibilityPermission");
            RequestAccessibilityPermission();
            return;
        }
        if (!checkCameraPermission()){
            Log.i(TAG, "MainActivity RequestCameraPermission");
            RequestCameraPermission();
            return;
        }


        // Run onStartCommand in service, currently doing nothing.
        cursorServiceIntent = new Intent(this, CursorAccessibilityService.class);
        startService(cursorServiceIntent);

        // Send broadcast to wake up service.
        Intent intent = new Intent("ftp.CHANGE_SERVICE_STATE");
        intent.putExtra("state", CursorAccessibilityService.ServiceState.ENABLE.ordinal());
        sendBroadcast(intent.setPackage(getPackageName()));

        Intent intentFlyOut = new Intent("ftp.FLY_OUT_FLOAT_WINDOW");
        sendBroadcast(intentFlyOut.setPackage(getPackageName()));
        findViewById(R.id.gameFaceToggleSwitch).setEnabled(true);
    }
    public void sleepCursorService(){
        Log.i(TAG, "sleepCursorService");
        findViewById(R.id.gameFaceToggleSwitch).setEnabled(false);
        // Send broadcast to stop service (sleep mode).
        Intent intent = new Intent("ftp.CHANGE_SERVICE_STATE");
        intent.putExtra("state", CursorAccessibilityService.ServiceState.DISABLE.ordinal());
        sendBroadcast(intent.setPackage(getPackageName()));
        if (isServiceBound) {
            isServiceBound = false;
        }
        cursorServiceIntent = null;
        findViewById(R.id.gameFaceToggleSwitch).setEnabled(true);

    }

    public boolean checkAccessibilityPermission() {
        int enabled = 0;
        final android.content.ComponentName gamefaceService =
            new android.content.ComponentName(this, CursorAccessibilityService.class);
        try {
            enabled = Settings.Secure.getInt(
                    this.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED
            );
        } catch (Settings.SettingNotFoundException e) {
            // Handle the exception
        }

        TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
        if (enabled == 1) {
            String allAccessibilityServices = Settings.Secure.getString(
                    this.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            );

            if (allAccessibilityServices != null) {
                splitter.setString(allAccessibilityServices);
                while (splitter.hasNext()) {
                    String accessibilityService = splitter.next();
                    if (gamefaceService.equals(android.content.ComponentName.unflattenFromString(accessibilityService))) {
                        return true;
                    }
                }
            }
        }

        return false;
    }

    // Request accessibility permission using intent
    public void RequestAccessibilityPermission()
    {
        Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }


    public boolean checkCameraPermission()
    {
        return ActivityCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }


    // Request camera permission using basic requestPermissions method
    public void RequestCameraPermission()
    {

        ActivityCompat.requestPermissions(this, new String[]{
                Manifest.permission.CAMERA
        },CAMERA_PERMISSION_CODE);
    }









}




