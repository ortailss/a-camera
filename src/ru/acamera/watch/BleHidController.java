package ru.acamera.watch;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * BLE HID over GATT Profile (HOGP, 0x1812) shutter controller.
 * Uses encrypted HID Report Map & Report permissions per Apple HOGP guidelines so iOS
 * discovers and subscribes cleanly over Huawei Watch 3's existing BLE link.
 */
public final class BleHidController {
    private static final String TAG = "ACam.BLE";
    private static final String PREFS = "acamera_ble";
    private static final String KEY_KNOWN_HID_ADDR = "known_hid_addr";

    private static final UUID UUID_DIS_SERVICE = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_MANUFACTURER = UUID.fromString("00002a29-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_PNP_ID = UUID.fromString("00002a50-0000-1000-8000-00805f9b34fb");

    private static final UUID UUID_BATTERY_SERVICE = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_BATTERY_LEVEL = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb");

    private static final UUID UUID_HID_SERVICE = UUID.fromString("00001812-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_HID_INFO = UUID.fromString("00002a4a-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_HID_REPORT_MAP = UUID.fromString("00002a4b-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_HID_CONTROL_POINT = UUID.fromString("00002a4c-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_HID_REPORT = UUID.fromString("00002a4d-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_HID_PROTOCOL_MODE = UUID.fromString("00002a4e-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final UUID UUID_REPORT_REF = UUID.fromString("00002908-0000-1000-8000-00805f9b34fb");

    // Composite HID Report Map:
    // - Report ID 1 (1 byte): Consumer Control -> bit 0 = Volume Up (0xE9), bit 1 = Volume Down (0xEA)
    // - Report ID 2 (3 bytes): Generic Desktop Mouse -> buttons (3 bits + 5 pad), relative X (-127..127), relative Y (-127..127)
    private static final byte[] HID_REPORT_MAP = new byte[] {
            // Collection 1: Consumer Control (Shutter)
            (byte) 0x05, (byte) 0x0C, // Usage Page (Consumer)
            (byte) 0x09, (byte) 0x01, // Usage (Consumer Control)
            (byte) 0xA1, (byte) 0x01, // Collection (Application)
            (byte) 0x85, (byte) 0x01, //   Report ID (1)
            (byte) 0x15, (byte) 0x00, //   Logical Minimum (0)
            (byte) 0x25, (byte) 0x01, //   Logical Maximum (1)
            (byte) 0x75, (byte) 0x01, //   Report Size (1)
            (byte) 0x95, (byte) 0x02, //   Report Count (2)
            (byte) 0x09, (byte) 0xE9, //   Usage (Volume Increment)
            (byte) 0x09, (byte) 0xEA, //   Usage (Volume Decrement)
            (byte) 0x81, (byte) 0x02, //   Input (Data, Variable, Absolute)
            (byte) 0x75, (byte) 0x06, //   Report Size (6) padding
            (byte) 0x95, (byte) 0x01, //   Report Count (1)
            (byte) 0x81, (byte) 0x03, //   Input (Constant)
            (byte) 0xC0,              // End Collection

            // Collection 2: Mouse (Trackpad / Cursor)
            (byte) 0x05, (byte) 0x01, // Usage Page (Generic Desktop)
            (byte) 0x09, (byte) 0x02, // Usage (Mouse)
            (byte) 0xA1, (byte) 0x01, // Collection (Application)
            (byte) 0x85, (byte) 0x02, //   Report ID (2)
            (byte) 0x09, (byte) 0x01, //   Usage (Pointer)
            (byte) 0xA1, (byte) 0x00, //   Collection (Physical)
            (byte) 0x05, (byte) 0x09, //     Usage Page (Button)
            (byte) 0x19, (byte) 0x01, //     Usage Minimum (Button 1)
            (byte) 0x29, (byte) 0x03, //     Usage Maximum (Button 3)
            (byte) 0x15, (byte) 0x00, //     Logical Minimum (0)
            (byte) 0x25, (byte) 0x01, //     Logical Maximum (1)
            (byte) 0x95, (byte) 0x03, //     Report Count (3)
            (byte) 0x75, (byte) 0x01, //     Report Size (1)
            (byte) 0x81, (byte) 0x02, //     Input (Data, Variable, Absolute)
            (byte) 0x95, (byte) 0x01, //     Report Count (1)
            (byte) 0x75, (byte) 0x05, //     Report Size (5) padding
            (byte) 0x81, (byte) 0x03, //     Input (Constant)
            (byte) 0x05, (byte) 0x01, //     Usage Page (Generic Desktop)
            (byte) 0x09, (byte) 0x30, //     Usage (X)
            (byte) 0x09, (byte) 0x31, //     Usage (Y)
            (byte) 0x15, (byte) 0x81, //     Logical Minimum (-127)
            (byte) 0x25, (byte) 0x7F, //     Logical Maximum (127)
            (byte) 0x75, (byte) 0x08, //     Report Size (8)
            (byte) 0x95, (byte) 0x02, //     Report Count (2)
            (byte) 0x81, (byte) 0x06, //     Input (Data, Variable, Relative)
            (byte) 0xC0,              //   End Collection
            (byte) 0xC0               // End Collection
    };

    public interface Listener {
        void onBleStateChanged();
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;

    private BluetoothManager btManager;
    private BluetoothAdapter btAdapter;
    private BluetoothGattServer gattServer;
    private BluetoothGattCharacteristic hidReportChar;
    private BluetoothGattCharacteristic mouseReportChar;
    private BluetoothLeAdvertiser advertiser;

    private final Set<BluetoothDevice> connectedHosts = Collections.synchronizedSet(new HashSet<>());
    private final Set<BluetoothDevice> subscribedHosts = Collections.synchronizedSet(new HashSet<>());
    private final Set<BluetoothDevice> subscribedMouseHosts = Collections.synchronizedSet(new HashSet<>());
    private final Object reportLock = new Object();
    private boolean btReceiverRegistered = false;
    private volatile boolean started = false;
    private volatile boolean hidServiceReady = false;
    private volatile boolean hidEnumerated = false;
    private volatile boolean refreshingBt = false;
    private volatile boolean shutterHeld = false;
    private volatile boolean mouseBtnHeld = false;
    private final Runnable mouseClickReleaseTask = () -> {
        if (!started) return;
        mouseBtnHeld = false;
        if (!sendMouseReport((byte) 0x00, (byte) 0, (byte) 0)) {
            main.postDelayed(() -> { if (started) sendMouseReport((byte) 0x00, (byte) 0, (byte) 0); }, 60L);
        }
    };
    private volatile String connectedName = "";

    private final BroadcastReceiver btStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) {
                int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
                if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                    Log.i(TAG, "Bluetooth turned OFF (state=" + state + ") -> resetting BLE HID GATT");
                    closeGattOnly();
                } else if (state == BluetoothAdapter.STATE_ON) {
                    Log.i(TAG, "Bluetooth turned ON -> starting BLE HID immediately");
                    refreshingBt = false;
                    main.postDelayed(() -> {
                        if (!started) start();
                    }, 250L);
                }
            }
        }
    };

    private synchronized void closeGattOnly() {
        started = false;
        hidServiceReady = false;
        hidEnumerated = false;
        shutterHeld = false;
        mouseBtnHeld = false;
        stopAdvertising();
        if (gattServer != null) {
            try { gattServer.close(); } catch (Throwable ignored) {}
            gattServer = null;
        }
        hidReportChar = null;
        mouseReportChar = null;
        connectedHosts.clear();
        subscribedHosts.clear();
        subscribedMouseHosts.clear();
        notifyChanged();
    }

    private final AdvertiseCallback advCallback = new AdvertiseCallback() {
        @Override
        public void onStartSuccess(AdvertiseSettings settingsInEffect) {
            Log.i(TAG, "BLE HID advertising started");
            notifyChanged();
        }

        @Override
        public void onStartFailure(int errorCode) {
            Log.w(TAG, "BLE HID advertising failed err=" + errorCode);
        }
    };

    private final BluetoothGattServerCallback gattCallback = new BluetoothGattServerCallback() {
        @Override
        public void onServiceAdded(int status, BluetoothGattService service) {
            synchronized (BleHidController.this) {
                if (!started || gattServer == null || service == null) return;
                UUID u = service.getUuid();
                Log.i(TAG, "onServiceAdded status=" + status + " uuid=" + u.toString().substring(4, 8));
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    if (UUID_HID_SERVICE.equals(u)) {
                        hidServiceReady = true;
                        addDisService();
                    } else if (UUID_DIS_SERVICE.equals(u)) {
                        addBatteryService();
                    } else if (UUID_BATTERY_SERVICE.equals(u)) {
                        // Only advertise briefly if no iPhone is already connected (saves big watch battery!)
                        if (connectedHosts.isEmpty()) {
                            startAdvertising();
                        } else {
                            Log.i(TAG, "iPhone already connected via BLE -> skipping continuous advertising");
                        }
                        notifyChanged();
                    }
                }
            }
        }

        @Override
        public void onConnectionStateChange(BluetoothDevice device, int status, int newState) {
            if (device == null || device.getBondState() != BluetoothDevice.BOND_BONDED) {
                return; // Ignore unbonded peers
            }
            Log.i(TAG, "conn dev=" + safeLabel(device) + " state=" + newState + " status=" + status);
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connectedHosts.add(device);
                if (isPhoneCandidate(device)) {
                    connectedName = safeLabel(device);
                    stopAdvertising();
                    String known = prefs.getString(KEY_KNOWN_HID_ADDR, "");
                    if (!known.isEmpty() && known.equals(device.getAddress())) {
                        hidEnumerated = true;
                    }
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connectedHosts.remove(device);
                subscribedHosts.remove(device);
                subscribedMouseHosts.remove(device);
                if (subscribedHosts.isEmpty()) hidEnumerated = false;
                refreshConnectedName();
            }
            notifyChanged();
        }

        @Override
        public void onCharacteristicReadRequest(BluetoothDevice device, int requestId, int offset,
                                                BluetoothGattCharacteristic ch) {
            if (device == null || device.getBondState() != BluetoothDevice.BOND_BONDED) {
                if (gattServer != null) {
                    try { gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION, offset, null); } catch (Throwable ignored) {}
                }
                return;
            }
            UUID u = ch.getUuid();
            byte[] val = new byte[] { 0x00 };
            if (UUID_HID_INFO.equals(u)) {
                val = new byte[] { 0x11, 0x01, 0x00, 0x03 };
            } else if (UUID_HID_REPORT_MAP.equals(u)) {
                val = HID_REPORT_MAP;
                hidEnumerated = true;
                connectedHosts.add(device);
                connectedName = safeLabel(device);
                prefs.edit().putString(KEY_KNOWN_HID_ADDR, device.getAddress()).apply();
                notifyChanged();
            } else if (UUID_HID_PROTOCOL_MODE.equals(u)) {
                val = new byte[] { 0x01 };
            } else if (UUID_HID_REPORT.equals(u)) {
                if (ch == mouseReportChar) {
                    val = new byte[] { mouseBtnHeld ? (byte) 0x01 : (byte) 0x00, 0x00, 0x00 };
                } else {
                    val = new byte[] { shutterHeld ? (byte) 0x01 : (byte) 0x00 };
                }
            } else if (UUID_BATTERY_LEVEL.equals(u)) {
                val = new byte[] { 100 };
            } else if (UUID_PNP_ID.equals(u)) {
                val = new byte[] { 0x02, (byte) 0xAC, 0x05, 0x2C, 0x02, 0x00, 0x01 };
            } else if (UUID_MANUFACTURER.equals(u)) {
                val = "A-Camera".getBytes(StandardCharsets.UTF_8);
            }
            if (offset < 0 || offset > val.length) {
                if (gattServer != null) {
                    try { gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null); } catch (Throwable ignored) {}
                }
                return;
            }
            byte[] slice = offset < val.length ? Arrays.copyOfRange(val, offset, val.length) : new byte[0];
            Log.i(TAG, "GATT READ " + u.toString().substring(4, 8) + " len=" + slice.length);
            if (gattServer != null) {
                try {
                    gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice);
                } catch (Throwable ignored) {}
            }
        }

        @Override
        public void onCharacteristicWriteRequest(BluetoothDevice device, int requestId,
                                                 BluetoothGattCharacteristic ch,
                                                 boolean preparedWrite, boolean responseNeeded,
                                                 int offset, byte[] value) {
            if (device == null || device.getBondState() != BluetoothDevice.BOND_BONDED) {
                if (responseNeeded && gattServer != null) {
                    try { gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION, offset, null); } catch (Throwable ignored) {}
                }
                return;
            }
            if (responseNeeded && gattServer != null) {
                try {
                    gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null);
                } catch (Throwable ignored) {}
            }
        }

        @Override
        public void onDescriptorReadRequest(BluetoothDevice device, int requestId, int offset,
                                            BluetoothGattDescriptor desc) {
            if (device == null || device.getBondState() != BluetoothDevice.BOND_BONDED) {
                if (gattServer != null) {
                    try { gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION, offset, null); } catch (Throwable ignored) {}
                }
                return;
            }
            UUID u = desc.getUuid();
            boolean isMouse = (desc.getCharacteristic() == mouseReportChar);
            byte[] val = new byte[] { 0x00, 0x00 };
            if (UUID_REPORT_REF.equals(u)) {
                val = isMouse ? new byte[] { 0x02, 0x01 } : new byte[] { 0x01, 0x01 };
            } else if (UUID_CCCD.equals(u)) {
                Set<BluetoothDevice> set = isMouse ? subscribedMouseHosts : subscribedHosts;
                val = set.contains(device)
                        ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE;
            }
            if (offset < 0 || offset > val.length) {
                if (gattServer != null) {
                    try { gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null); } catch (Throwable ignored) {}
                }
                return;
            }
            byte[] slice = offset < val.length ? Arrays.copyOfRange(val, offset, val.length) : new byte[0];
            Log.i(TAG, "GATT DESC READ " + u.toString().substring(4, 8) + (isMouse ? " [MOUSE]" : " [SHUTTER]"));
            if (gattServer != null) {
                try {
                    gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice);
                } catch (Throwable ignored) {}
            }
        }

        @Override
        public void onDescriptorWriteRequest(BluetoothDevice device, int requestId,
                                             BluetoothGattDescriptor desc,
                                             boolean preparedWrite, boolean responseNeeded,
                                             int offset, byte[] value) {
            if (device == null || device.getBondState() != BluetoothDevice.BOND_BONDED) {
                if (responseNeeded && gattServer != null) {
                    try { gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION, offset, null); } catch (Throwable ignored) {}
                }
                return;
            }
            if (UUID_CCCD.equals(desc.getUuid())) {
                boolean isMouse = (desc.getCharacteristic() == mouseReportChar);
                boolean enable = Arrays.equals(value, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                if (isMouse) {
                    if (enable) {
                        subscribedMouseHosts.add(device);
                        connectedHosts.add(device);
                        Log.i(TAG, "iPhone SUBSCRIBED to HID MOUSE (Report ID 2)");
                    } else {
                        subscribedMouseHosts.remove(device);
                        Log.i(TAG, "iPhone UNSUBSCRIBED from HID MOUSE (Report ID 2)");
                    }
                } else {
                    if (enable) {
                        subscribedHosts.add(device);
                        connectedHosts.add(device);
                        hidEnumerated = true;
                        connectedName = safeLabel(device);
                        prefs.edit().putString(KEY_KNOWN_HID_ADDR, device.getAddress()).apply();
                        Log.i(TAG, "iPhone SUBSCRIBED to HID SHUTTER (Report ID 1)");
                    } else {
                        subscribedHosts.remove(device);
                        Log.i(TAG, "iPhone UNSUBSCRIBED from HID SHUTTER (Report ID 1)");
                    }
                }
                notifyChanged();
            }
            if (responseNeeded && gattServer != null) {
                try {
                    gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null);
                } catch (Throwable ignored) {}
            }
        }
    };

    public BleHidController(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = this.ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.listener = listener;
    }

    public synchronized void start() {
        if (started) return;
        if (!btReceiverRegistered) {
            try {
                ctx.registerReceiver(btStateReceiver, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
                btReceiverRegistered = true;
            } catch (Throwable ignored) {}
        }
        btManager = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        btAdapter = btManager != null ? btManager.getAdapter() : BluetoothAdapter.getDefaultAdapter();
        if (btManager == null || btAdapter == null || !btAdapter.isEnabled()) {
            Log.w(TAG, "Bluetooth unavailable or disabled (waiting for BT ON)");
            return;
        }
        seedExistingDevices();
        try {
            gattServer = btManager.openGattServer(ctx, gattCallback);
            if (gattServer == null) {
                Log.e(TAG, "openGattServer returned null");
                return;
            }
            started = true;
            addHidService();
            notifyChanged();
        } catch (Throwable t) {
            Log.e(TAG, "BLE HID start failed", t);
            stop();
        }
    }

    public synchronized void stop() {
        main.removeCallbacksAndMessages(null); // Prevent delayed key-up or refresh from resurrecting GATT server!
        started = false;
        refreshingBt = false;
        hidServiceReady = false;
        hidEnumerated = false;
        shutterHeld = false;
        mouseBtnHeld = false;
        if (btReceiverRegistered) {
            try { ctx.unregisterReceiver(btStateReceiver); } catch (Throwable ignored) {}
            btReceiverRegistered = false;
        }
        stopAdvertising();
        if (gattServer != null) {
            try { gattServer.close(); } catch (Throwable ignored) {}
            gattServer = null;
        }
        hidReportChar = null;
        mouseReportChar = null;
        connectedHosts.clear();
        subscribedHosts.clear();
        subscribedMouseHosts.clear();
        notifyChanged();
    }

    public synchronized void refreshBluetoothOnWatch() {
        if (refreshingBt) return;
        refreshingBt = true;
        Log.i(TAG, "Refreshing BLE HID GATT server (cancelConnection + re-advertise)...");
        // Note: HarmonyOS 3 intercepts btAdapter.disable() with a modal dialog and leaves BT off if denied/delayed,
        // so we never call btAdapter.disable(). Instead we cancel GATT links cleanly before closing & re-adding 0x1812.
        if (gattServer != null) {
            Set<BluetoothDevice> snapshot;
            synchronized (connectedHosts) {
                snapshot = new HashSet<>(connectedHosts);
            }
            for (BluetoothDevice d : snapshot) {
                try { gattServer.cancelConnection(d); } catch (Throwable ignored) {}
            }
        }
        closeGattOnly();
        notifyChanged();
        main.postDelayed(() -> {
            synchronized (BleHidController.this) {
                if (!refreshingBt) return;
                refreshingBt = false;
                start();
                notifyChanged();
            }
        }, 700L);
    }

    public boolean isRefreshingBt() { return refreshingBt; }
    public boolean isReady() { return started && hidServiceReady; }
    public boolean isHidActive() { return hidEnumerated || !subscribedHosts.isEmpty(); }
    public boolean isMouseSubscribed() { return !subscribedMouseHosts.isEmpty(); }
    public boolean isConnected() {
        return !subscribedHosts.isEmpty() || !connectedHosts.isEmpty() || findBondedLePhone() != null;
    }

    public String getConnectedName() {
        if (connectedName != null && !connectedName.isEmpty()) return connectedName;
        BluetoothDevice bonded = findBondedLePhone();
        return bonded != null ? safeName(bonded) : "";
    }

    public boolean triggerShutter() {
        if (!sendReport((byte) 0x01)) return false;
        shutterHeld = true;
        main.postDelayed(() -> {
            if (!started) return;
            shutterHeld = false;
            if (!sendReport((byte) 0x00)) {
                // Retry once so iOS never stays stuck holding Volume Up
                main.postDelayed(() -> { if (started) sendReport((byte) 0x00); }, 80L);
            }
        }, 90L);
        return true;
    }

    public boolean startBurst() {
        shutterHeld = true;
        return sendReport((byte) 0x01);
    }

    public void stopBurst() {
        if (shutterHeld) {
            shutterHeld = false;
            if (!sendReport((byte) 0x00)) {
                main.postDelayed(() -> { if (started) sendReport((byte) 0x00); }, 80L);
            }
        }
    }

    public boolean sendMouseMove(int dx, int dy, boolean buttonDown) {
        main.removeCallbacks(mouseClickReleaseTask);
        mouseBtnHeld = buttonDown;
        int cx = Math.max(-127, Math.min(127, dx));
        int cy = Math.max(-127, Math.min(127, dy));
        return sendMouseReport((byte) (buttonDown ? 0x01 : 0x00), (byte) cx, (byte) cy);
    }

    public boolean sendMouseClick() {
        main.removeCallbacks(mouseClickReleaseTask);
        mouseBtnHeld = true;
        if (!sendMouseReport((byte) 0x01, (byte) 0, (byte) 0)) {
            mouseBtnHeld = false;
            return false;
        }
        main.postDelayed(mouseClickReleaseTask, 55L);
        return true;
    }

    public void releaseMouseButton() {
        main.removeCallbacks(mouseClickReleaseTask);
        if (mouseBtnHeld) {
            mouseBtnHeld = false;
            if (!sendMouseReport((byte) 0x00, (byte) 0, (byte) 0)) {
                main.postDelayed(() -> { if (started) sendMouseReport((byte) 0x00, (byte) 0, (byte) 0); }, 60L);
            }
        }
    }

    private boolean sendMouseReport(byte buttons, byte dx, byte dy) {
        synchronized (reportLock) {
            if (!started || gattServer == null || mouseReportChar == null) return false;
            Set<BluetoothDevice> targets;
            synchronized (subscribedMouseHosts) {
                targets = !subscribedMouseHosts.isEmpty() ? new HashSet<>(subscribedMouseHosts) : pickTargets();
            }
            if (targets.isEmpty()) return false;
            boolean anyOk = false;
            mouseReportChar.setValue(new byte[] { buttons, dx, dy });
            for (BluetoothDevice dev : targets) {
                if (dev.getBondState() != BluetoothDevice.BOND_BONDED) continue;
                try {
                    if (gattServer.notifyCharacteristicChanged(dev, mouseReportChar, false)) {
                        anyOk = true;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "mouse notify failed: " + t.getMessage());
                }
            }
            return anyOk;
        }
    }

    private boolean sendReport(byte bits) {
        synchronized (reportLock) {
            if (!started || gattServer == null || hidReportChar == null) {
                return false;
            }
            Set<BluetoothDevice> targets = pickTargets();
            if (targets.isEmpty()) {
                Log.w(TAG, "No bonded BLE target device found for shutter");
                return false;
            }
            boolean anyOk = false;
            hidReportChar.setValue(new byte[] { bits });
            for (BluetoothDevice dev : targets) {
                if (dev.getBondState() != BluetoothDevice.BOND_BONDED) continue;
                try {
                    if (gattServer.notifyCharacteristicChanged(dev, hidReportChar, false)) {
                        anyOk = true;
                        if (!hidEnumerated && isPhoneCandidate(dev)) {
                            hidEnumerated = true;
                            prefs.edit().putString(KEY_KNOWN_HID_ADDR, dev.getAddress()).apply();
                            notifyChanged();
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "notify failed: " + t.getMessage());
                }
            }
            return anyOk;
        }
    }

    private Set<BluetoothDevice> pickTargets() {
        synchronized (subscribedHosts) {
            if (!subscribedHosts.isEmpty()) return new HashSet<>(subscribedHosts);
        }
        synchronized (connectedHosts) {
            if (!connectedHosts.isEmpty()) {
                Set<BluetoothDevice> phones = new HashSet<>();
                for (BluetoothDevice d : connectedHosts) {
                    if (isPhoneCandidate(d)) phones.add(d);
                }
                return phones.isEmpty() ? new HashSet<>(connectedHosts) : phones;
            }
        }
        BluetoothDevice bonded = findBondedLePhone();
        if (bonded != null) {
            Set<BluetoothDevice> one = new HashSet<>();
            one.add(bonded);
            return one;
        }
        return Collections.emptySet();
    }

    private void seedExistingDevices() {
        if (btManager == null) return;
        try {
            for (BluetoothDevice d : btManager.getConnectedDevices(BluetoothProfile.GATT)) {
                if (d != null && d.getBondState() == BluetoothDevice.BOND_BONDED) connectedHosts.add(d);
            }
            for (BluetoothDevice d : btManager.getConnectedDevices(BluetoothProfile.GATT_SERVER)) {
                if (d != null && d.getBondState() == BluetoothDevice.BOND_BONDED) connectedHosts.add(d);
            }
            refreshConnectedName();
            String known = prefs.getString(KEY_KNOWN_HID_ADDR, "");
            if (!known.isEmpty()) {
                for (BluetoothDevice d : connectedHosts) {
                    if (known.equals(d.getAddress())) {
                        hidEnumerated = true;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private BluetoothDevice findBondedLePhone() {
        if (btAdapter == null) return null;
        try {
            Set<BluetoothDevice> bonded = btAdapter.getBondedDevices();
            if (bonded == null) return null;
            BluetoothDevice fallback = null;
            for (BluetoothDevice d : bonded) {
                if (d.getType() == BluetoothDevice.DEVICE_TYPE_LE
                        || d.getType() == BluetoothDevice.DEVICE_TYPE_DUAL) {
                    if (isPhoneCandidate(d)) return d;
                    if (fallback == null) fallback = d;
                }
            }
            return fallback;
        } catch (Throwable t) {
            return null;
        }
    }

    private void refreshConnectedName() {
        synchronized (connectedHosts) {
            for (BluetoothDevice d : connectedHosts) {
                if (isPhoneCandidate(d)) {
                    connectedName = safeName(d);
                    return;
                }
            }
            if (!connectedHosts.isEmpty()) {
                connectedName = safeName(connectedHosts.iterator().next());
                return;
            }
        }
        connectedName = "";
    }

    private boolean isPhoneCandidate(BluetoothDevice d) {
        if (d == null || d.getBondState() != BluetoothDevice.BOND_BONDED) return false;
        if (subscribedHosts.contains(d)) return true;
        String known = prefs.getString(KEY_KNOWN_HID_ADDR, "");
        if (!known.isEmpty() && known.equals(d.getAddress())) return true;
        String raw = null;
        try { raw = d.getName(); } catch (Throwable ignored) {}
        if (raw == null || raw.trim().isEmpty()) return false;
        String n = raw.toLowerCase();
        if (n.contains("buds") || n.contains("airpods") || n.contains("headset")
                || n.contains("ear") || n.contains("polar") || n.contains("garmin")
                || n.contains("band") || n.contains("speaker") || n.contains("hr ")
                || n.contains("watch") || n.contains("pod")) {
            return false;
        }
        // Support both default ("iPhone ...") and user-renamed iPhones paired over LE/Dual
        return true;
    }

    private static String safeLabel(BluetoothDevice d) {
        if (d == null) return "";
        try {
            String n = d.getName();
            return (n != null && !n.trim().isEmpty()) ? n : "BLE";
        } catch (Throwable t) {
            return "BLE";
        }
    }

    private static String safeName(BluetoothDevice d) {
        return safeLabel(d);
    }

    private void addHidService() {
        if (gattServer == null) return;
        BluetoothGattService hidSvc = new BluetoothGattService(
                UUID_HID_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);

        hidSvc.addCharacteristic(new BluetoothGattCharacteristic(
                UUID_HID_INFO,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ));
        hidSvc.addCharacteristic(new BluetoothGattCharacteristic(
                UUID_HID_REPORT_MAP,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED));
        hidSvc.addCharacteristic(new BluetoothGattCharacteristic(
                UUID_HID_CONTROL_POINT,
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED));
        hidSvc.addCharacteristic(new BluetoothGattCharacteristic(
                UUID_HID_PROTOCOL_MODE,
                BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED | BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED));

        hidReportChar = new BluetoothGattCharacteristic(
                UUID_HID_REPORT,
                BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED);
        hidReportChar.addDescriptor(new BluetoothGattDescriptor(
                UUID_CCCD,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED | BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED));
        hidReportChar.addDescriptor(new BluetoothGattDescriptor(
                UUID_REPORT_REF,
                BluetoothGattDescriptor.PERMISSION_READ));
        hidSvc.addCharacteristic(hidReportChar);

        mouseReportChar = new BluetoothGattCharacteristic(
                UUID_HID_REPORT,
                BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED);
        mouseReportChar.addDescriptor(new BluetoothGattDescriptor(
                UUID_CCCD,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED | BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED));
        mouseReportChar.addDescriptor(new BluetoothGattDescriptor(
                UUID_REPORT_REF,
                BluetoothGattDescriptor.PERMISSION_READ));
        hidSvc.addCharacteristic(mouseReportChar);

        gattServer.addService(hidSvc);
    }

    private void addDisService() {
        if (gattServer == null) return;
        BluetoothGattService disSvc = new BluetoothGattService(
                UUID_DIS_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        disSvc.addCharacteristic(new BluetoothGattCharacteristic(
                UUID_PNP_ID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ));
        disSvc.addCharacteristic(new BluetoothGattCharacteristic(
                UUID_MANUFACTURER,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ));
        if (!gattServer.addService(disSvc)) {
            addBatteryService();
        }
    }

    private void addBatteryService() {
        if (gattServer == null) return;
        BluetoothGattService batSvc = new BluetoothGattService(
                UUID_BATTERY_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        batSvc.addCharacteristic(new BluetoothGattCharacteristic(
                UUID_BATTERY_LEVEL,
                BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ));
        if (!gattServer.addService(batSvc)) {
            startAdvertising();
        }
    }

    private synchronized void startAdvertising() {
        if (!started || gattServer == null || btAdapter == null) return;
        try {
            stopAdvertising();
            advertiser = btAdapter.getBluetoothLeAdvertiser();
            if (advertiser == null) return;
            AdvertiseSettings settings = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_LOW)
                    .setConnectable(true)
                    .setTimeout(30000) // Auto-stop after 30s to save battery
                    .build();
            AdvertiseData data = new AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .addServiceUuid(new ParcelUuid(UUID_HID_SERVICE))
                    .build();
            advertiser.startAdvertising(settings, data, advCallback);
        } catch (Throwable t) {
            Log.w(TAG, "startAdvertising error", t);
        }
    }

    private void stopAdvertising() {
        if (advertiser != null) {
            try { advertiser.stopAdvertising(advCallback); } catch (Throwable ignored) {}
            advertiser = null;
        }
    }

    private void notifyChanged() {
        if (listener != null) {
            main.post(listener::onBleStateChanged);
        }
    }
}
