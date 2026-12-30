package org.lineageos.ctwo.energy;

import android.app.Application;
import android.content.*;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.media.AudioManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.widget.Toast;
import java.util.ArrayList;

public class Energy extends Application {
    static final String[] NAMES = {"Normal", "Ahorro inteligente", "Ahorro extremo"};
    static final String PROP = "sys.ctwo.energy";
    final ArrayList<Runnable> listeners = new ArrayList<>();
    final Handler handler = new Handler(Looper.getMainLooper());
    PowerManager power;
    SharedPreferences prefs;
    int active, whileCharging;
    boolean plugged;
    static final String REST = "rest_cpu";
    static final String VOTE = "sys.ctwo.fmax";
    private AudioManager audio;
    private boolean armed, elapsed;
    private final Runnable restReady = () -> {
        elapsed = true;
        refreshVote();
    };

    private void refreshVote() {
        boolean normalAudio = false;
        try {
            normalAudio = audio != null && audio.getMode() == AudioManager.MODE_NORMAL;
        } catch (RuntimeException e) {
            Log.w("CtwoEnergy", "Audio state unavailable", e);
        }
        boolean eligible = RestPolicy.eligible(active, prefs.getBoolean(REST, true),
                plugged, power.isInteractive(), normalAudio);
        if (!eligible) {
            handler.removeCallbacks(restReady);
            armed = elapsed = false;
        } else if (!armed) {
            // Handler uses uptime. Do not wake a suspended phone to change a limit.
            armed = handler.postDelayed(restReady, RestPolicy.GRACE_MS);
        }
        int vote = RestPolicy.vote(active, eligible, elapsed);
        try {
            if (SystemProperties.getInt(VOTE, -1) != vote) {
                SystemProperties.set(VOTE, Integer.toString(vote));
                Log.i("CtwoEnergy", "profile=" + active + " fmax=" + vote);
            }
        } catch (RuntimeException e) {
            Log.e("CtwoEnergy", "Cannot publish CPU vote", e);
        }
    }

    void setRestEnabled(boolean enabled) {
        prefs.edit().putBoolean(REST, enabled).apply();
        refreshVote();
    }

    public void onCreate() {
        super.onCreate();
        prefs = createDeviceProtectedStorageContext().getSharedPreferences("energy", MODE_PRIVATE);
        power = getSystemService(PowerManager.class);
        if (UserHandle.myUserId() != UserHandle.USER_SYSTEM) return;
        plugged = connected();
        if (plugged) whileCharging = SystemProperties.getInt("sys.ctwo.charging", 0);
        IntentFilter events = new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        // Only subscribe to power transitions, not every level or temperature update.
        events.addAction(Intent.ACTION_SCREEN_ON);
        events.addAction(Intent.ACTION_SCREEN_OFF);
        events.addAction(Intent.ACTION_POWER_CONNECTED);
        events.addAction(Intent.ACTION_POWER_DISCONNECTED);
        events.addAction(Intent.ACTION_LOCKED_BOOT_COMPLETED);
        events.addAction(Intent.ACTION_BOOT_COMPLETED);
        events.addAction(Intent.ACTION_USER_UNLOCKED);
        registerReceiver(new BroadcastReceiver() {
            public void onReceive(Context c, Intent intent) {
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())
                        || Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    refreshVote();
                    return;
                }
                if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) ||
                        Intent.ACTION_USER_UNLOCKED.equals(intent.getAction())) handler.postDelayed(Energy.this::addTileOnce,1500);
                sync();
            }
        }, events);
        try {
            audio = getSystemService(AudioManager.class);
            audio.addOnModeChangedListener(getMainExecutor(), mode -> refreshVote());
        } catch (RuntimeException e) {
            audio = null;
            Log.w("CtwoEnergy", "Idle CPU vote disabled without call monitoring", e);
        }
        sync();
    }

    private boolean connected() {
        Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return battery != null && battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }
    private void addTileOnce() {
        if (prefs.getBoolean("tileAdded", false)) return;
        String key = "sysui_qs_tiles";
        String tiles = Settings.Secure.getString(getContentResolver(), key);
        ComponentName component = new ComponentName(this, EnergyTile.class);
        if (tiles == null || tiles.isEmpty()) return;
        if (tiles.contains(getPackageName())) {
            prefs.edit().putBoolean("tileAdded",true).apply();
            return;
        }
        try {
            com.android.internal.statusbar.IStatusBarService.Stub.asInterface(
                ServiceManager.getService(Context.STATUS_BAR_SERVICE)).addTile(component);
        } catch (RemoteException | RuntimeException e) {
            Log.w("CtwoEnergy","Cannot add quick setting",e);
        }
        handler.postDelayed(() -> {
            String current=Settings.Secure.getString(getContentResolver(),key);
            if (current!=null && current.contains(getPackageName()))
                prefs.edit().putBoolean("tileAdded",true).apply();
        },2000);
    }
    void choose(int target) {
        if (UserHandle.myUserId() != UserHandle.USER_SYSTEM || target < 0 || target > 2) return;
        if (connected()) {
            plugged = true;
            whileCharging = target;
            try { SystemProperties.set("sys.ctwo.charging", Integer.toString(target)); }
            catch (RuntimeException e) { Log.e("CtwoEnergy","Cannot remember charging profile",e); }
        } else {
            if (power.isPowerSaveMode() != (target != 0) && !power.setPowerSaveModeEnabled(target != 0)) {
                Toast.makeText(this,"No se pudo cambiar el ahorro. Volvé a intentarlo.",Toast.LENGTH_SHORT).show();
                return;
            }
        }
        if (target > 0) prefs.edit().putInt("level",target).apply();
        sync();
    }
    void sync() {
        try { update(); }
        catch (RuntimeException e) { Log.e("CtwoEnergy","Cannot synchronize profile",e); }
    }
    private void update() {
        if (UserHandle.myUserId() != UserHandle.USER_SYSTEM) return;
        boolean now = connected();
        if (plugged && !now && whileCharging != 0) {
            whileCharging = 0;
            SystemProperties.set("sys.ctwo.charging", "0");
            if (!power.setPowerSaveModeEnabled(true)) handler.postDelayed(() -> {
                if (!connected() && !power.isPowerSaveMode()) power.setPowerSaveModeEnabled(true);
            }, 500);
        }
        plugged = now;
        boolean nativeSaver = power.isPowerSaveMode();
        int profile = plugged ? whileCharging : (nativeSaver ? prefs.getInt("level", 1) : 0);
        if (profile < 0 || profile > 2) profile = 0;
        if (nativeSaver && !plugged) {
            float factor = profile == 2 ? 0.65f : 0.85f;
            BatterySaverPolicyConfig policy = power.getFullPowerSavePolicy();
            if (policy.getAdjustBrightnessFactor() != factor) {
                power.setFullPowerSavePolicy(new BatterySaverPolicyConfig.Builder(policy)
                        .setEnableAdjustBrightness(true).setAdjustBrightnessFactor(factor).build());
            }
        }
        // CtwoDisplay owns the native saver vote. Only add our vote while plugged in.
        getSystemService(DisplayManager.class).requestMaxRefreshRate(Display.DEFAULT_DISPLAY,
                plugged && profile != 0 ? 60f : 0f);
        if (SystemProperties.getInt(PROP,-1) != profile)
            SystemProperties.set(PROP,Integer.toString(profile));
        active = profile;
        refreshVote();
        Log.i("CtwoEnergy","profile="+active+" plugged="+plugged+" native="+nativeSaver);
        for (Runnable r : new ArrayList<>(listeners)) r.run();
    }
}
