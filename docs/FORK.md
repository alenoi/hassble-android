# HA Rapid BLE (fork of HassBle)

This fork adds faster OBD polling, trip logging, road roughness scoring and diagnostics (PID discovery, VAG DIDs, fault codes, clear with report).
It installs next to the original app: `applicationId = "dev.alenoi.harapidble"` (set directly, not as a suffix) and `app_name = "HA Rapid BLE"`.
The `namespace` and the Kotlin package stay `dev.eigger.hassble`, so upstream merges stay easy.
Decision of the project owner (changed in P0 after the first PR push).

## Rules

- New code lives in package `dev.eigger.hassble.ext` (`ext/obd`, `ext/trip`, `ext/sensors`, `ext/diag`).
- Each edit in an upstream file is small and carries a `FORK` comment.
- List all hook points: `git grep -n FORK -- ':!app/src/main/java/dev/eigger/hassble/ext'`.
- Merge upstream with `git fetch upstream && git merge upstream/main`. Conflicts can only occur at the hook points below.

## Hook points into upstream files

Line numbers are for the P4 state. P3 adds no hook in an upstream file: it works through `ExtHost`. The `FORK` comment is the stable marker.

| File | Line | Hook |
|---|---|---|
| `app/build.gradle.kts` | 13 | `applicationId = "dev.alenoi.harapidble"` |
| `app/src/main/AndroidManifest.xml` | 48 | `android:label="@string/app_name"` (was a fixed text) |
| `app/src/main/AndroidManifest.xml` | 36, 73 | P2: permission `FOREGROUND_SERVICE_LOCATION`, service type `connectedDevice\|location` |
| `app/src/main/res/values/strings.xml`, `values-ko/strings.xml` | 3 | `app_name` is "HA Rapid BLE" |
| `.github/workflows/pr-checks.yml` | 3, end | No branch filter. Step "Install Fixed Debug Keystore" (secret `DEBUG_KEYSTORE_B64`). Step "Upload Debug APK" (artifact `ha-rapid-ble-debug-apk`) |
| `config/Config.kt` | 16 | `GatewayConfig.ext: ExtConfig` (the strict YAML parser needs a real field) |
| `config/Config.kt` | 105 | Five new optional keys in `ObdConfig` |
| `service/BleGatewayService.kt` | 92 | Field `ext = ExtHost(this, scope, ::addLocationForegroundType)` |
| `service/BleGatewayService.kt` | 450 | `ext.attach(ws)` |
| `service/BleGatewayService.kt` | 461 | `ext.onBridgeConnected()` |
| `service/BleGatewayService.kt` | 622 | P2: `ext.onLinkStatus(status)` starts and stops the trip |
| `service/BleGatewayService.kt` | 608 | `ext.onConfig(config)` runs on every successful config load (before the `runtime == null` block), so a later reload reaches the controllers |
| `service/BleGatewayService.kt` | 848 | P5: `ext.onNetworkAvailable()` in the default-network `onAvailable` retries the queued trip uploads |
| `service/BleGatewayService.kt` | 649 | `ext.obdMetrics` and (P4) `ext.diag` go to `NordicElm327Source` |
| `service/BleGatewayService.kt` | 668 | P2: `onDecodedValue = ext::onDecodedValue` (BleRuntime parameter) |
| `service/BleGatewayService.kt` | 779 | `ext.stop()` |
| `service/BleGatewayService.kt` | 863 |
| `service/BleGatewayService.kt` | 916 | P4: the notification title is `R.string.app_name` (was the fixed text "HassBle") | P2: `addLocationForegroundType()` adds the location type to the running foreground service |
| `ble/BleRuntime.kt` | 78, 919 | P2: constructor parameter `onDecodedValue`, called in `emit()` before the publish filter |
| `ble/NordicBleSources.kt` | 791, 792 | Constructor parameters `metrics` and (P4) `diag` |
| `ble/NordicBleSources.kt` | 815 | P4: `TxItem.diag` (request of the diagnostic engine) |
| `ble/NordicBleSources.kt` | 887, 953 | Max idle wait. Fast init commands |
| `ble/NordicBleSources.kt` | 988, 1130 | `ObdTuning.timing` for timeout and retry. Retry loop in `sendCommand` |
| `ble/NordicBleSources.kt` | 993, 1018 | `metrics.startSession`, `metrics.record` |
| `ble/NordicBleSources.kt` | 966, 994, 1004 | P4: `diagEngine` opens at the first ready state. The answer of a diagnostic request skips the sensor logic |
| `ble/NordicBleSources.kt` | 1058, 1096, 1100, 1107 | P4: `diagEngine.next` when the queue is empty. Idle wait counts its due time and ends early on a request. `closeSession` in `finally` |
| `net/HaWsClient.kt` | 73 | `pingInterval` 30 s to 10 s (dead socket after a network switch) |
| `net/HaWsClient.kt` | 165, 172, 192 | `reconnectImmediately(delayMs)` and `forceReconnect()`: drop a Connected socket and reconnect after 500 ms. Used on a default-network change |
| `service/BleGatewayService.kt` | 842 | `registerNetworkCallback` uses `registerDefaultNetworkCallback`, `ext/DefaultNetworkTracker` decides when to call `forceReconnect()` |
| `net/HaWsClient.kt` | 216, 222 | P4: `restBaseUrl()` and `freshToken()` for the report upload |
| `ui/MainActivity.kt` | 1774, 1848, 2091 | P6: `DeviceConfigCard(extExpected = ...)` and `ExtSensorsSection` under the template sensors |
| `app/src/main/res/values/strings.xml`, `values-ko/strings.xml` | 86 | P6: `ext_sensors_title` and `ext_gps_*` |
| `ext/ExtHost.kt` | all | P6: `stop` clears `ExtEntityStore` |
| `ext/sensors/RoughnessEstimator.kt`, `ext/sensors/ImuRecorder.kt` | all | P5: `onDropped` callback, one log line (reason, length, speed, no position) for each closed or dropped segment |
| `ext/ExtHost.kt` | all | P5: `TripUploader` joins `attach`, `onConfig`, `onBridgeConnected`, `onNetworkAvailable` |
| `ext/ExtHost.kt` | all | P4: `diag` (`DiagController`) joins `attach`, `onConfig`, `onBridgeConnected`, `onDecodedValue`, `stop` |
| `ble/NordicBleSources.kt` | 1082 | `ObdTuning.pollCommand` (response count digit) |
| `ble/NordicBleSources.kt` | 1096, 1219 | `computeIdleWaitMs` has a `maxWaitMs` parameter (default is the upstream 5 s) |

Upstream constants `SINGLE_FRAME_TIMEOUT_MS` and `MULTIFRAME_TIMEOUT_MS` moved to `ext/obd/ObdTuning.kt`.

## Config keys

All keys are optional. A config without them behaves like upstream.

| Key | Default | Meaning |
|---|---|---|
| `devices[].obd.max_idle_wait` | `5s` | Upper limit of the idle sleep in the poll loop. Use `200ms` for fast sensors |
| `devices[].obd.fast_init` | `false` | Send `ATAT1` and `ATST19` after the base init |
| `devices[].obd.response_count` | `false` | Append `1` to single-PID mode 01 requests (`010C` becomes `010C1`) |
| `devices[].obd.mode01_timeout` | `300ms` | Reply timeout for single-PID mode 01 (20 ms to 5 s). AT keeps 2 s. All other requests keep 5 s |
| `devices[].obd.mode01_retries` | `1` | Retries after a timeout, 0 to 3 |
| `devices[].sensors[].update_interval` | `60s` | Upstream key. Sub-second values such as `200ms` are valid |
| `ext.obd.metrics` | `true` | Publish throughput counters as diagnostic entities |
| `ext.obd.metrics_interval` | `10s` | Time between two publications. Minimum 10 s |
| `ext.trip.enabled` | `false` | Record trips. Off by default |
| `ext.trip.car_id` | `rapid` | Id of the car. Names the HA device and the entity `<car_id>_position` |
| `ext.trip.device` | none | Id of the OBD device whose link and engine speed run the trip. None means any OBD device |
| `ext.trip.publish_position` | `true` | Send the live position to HA as a device tracker |
| `ext.trip.publish_interval` | `10s` | Time between two positions sent to HA. Minimum 1 s |
| `ext.trip.keep_files` | `50` | Number of newest trips that stay on the phone. Minimum 1 |
| `ext.trip.stop_grace` | `30s` | Time the OBD link may stay down before the trip ends |
| `ext.trip.engine_off_grace` | `3m` | Time without an engine speed above 0 before the trip ends. Needs `rpm` in `obd_keys` |
| `ext.trip.obd_keys` | speed, rpm, throttle, load, map | Sensor key in the YAML for each OBD column of the CSV |
| `ext.sensors.enabled` | `false` | Record motion sensors and score road roughness. Runs only during a trip, so `ext.trip.enabled` must be on |
| `ext.sensors.rate_hz` | `50` | Sample rate of the motion sensors. Range 5 to 100 |
| `ext.sensors.segment_m` | `100` | Length of one road segment in metres |
| `ext.sensors.min_speed_kmh` | `15` | Segments slower than this are skipped |
| `ext.sensors.speed_exponent` | `1.0` | Score is `rms / speed^k` (speed in m/s) |
| `ext.sensors.accel_publish_interval` | `1s` | P6: time between two car acceleration values. Minimum 1 s |
| `ext.diag.enabled` | `false` | Turn on the diagnostics (P4). Off by default |
| `ext.diag.device` | none | Id of the OBD device that gets the diagnostics. None means every OBD device |
| `ext.diag.discover_pids` | `true` | Read the mode 01 support bitmaps and publish each supported PID that is not polled fast |
| `ext.diag.pid_interval` | `30s` | Time between two reads of one discovered PID. Minimum 5 s |
| `ext.diag.did_interval` | `60s` | Time between two reads of one DID. Minimum 5 s |
| `ext.diag.min_gap` | `1s` | Smallest time between two slow requests (one PID or one DID each) |
| `ext.diag.dtc_interval` | `5m` | Time between two fault code reads. Minimum 30 s. The first read is at connect |
| `ext.diag.report_dir` | `rapid_reports` | Folder in the HA media source `local`. Letters, digits, `_` and `-` only |
| `ext.diag.keep_reports` | `20` | Number of newest reports that stay on the phone. Minimum 1 |
| `ext.diag.report_vin` | `false` | Put the VIN (mode 09 PID 02) into the report. The log never gets it |
| `ext.upload.enabled` | `true` | P5: send each finished trip to HA (track, roughness segments, done marker). Needs `ext.trip.enabled` to have trips. Any network, mobile data too |
| `ext.upload.dir` | `rapid_trips` | Folder in the HA media source `local`. Letters, digits, `_` and `-` only |
| `ext.diag.dids[]` | empty | List of mode 22 DIDs: `header` (default `7E0`), `did` (hex, 2 bytes), `key` (default `did_<hex>`), `name`, `unit`, `formula` (default `a`, bytes after `62 <did>` are `a`, `b`, ...), `accuracy_decimals` |

HA publishing has its own limit: the default `publish.min_interval` is 10 s. Set a lower value on the device to see fast sensors in HA.

## Diagnostic entities (per OBD device)

`<id>_obd_pid_rate` (PID/s), `<id>_obd_timeouts`, `<id>_obd_no_data`, `<id>_obd_buffer_full`,
and `<id>_obd_rate_<sensor key>` (PID/s). They use `entity_category: diagnostic`.
The live log gets one `obd throughput:` line at each interval in which polls ran.

## Diagnostics (P4)

Everything is on the OBD device (`ext.diag.enabled`). Entity ids are `<device id>_diag_<suffix>`.
A diagnostic request is sent only when the fast poll queue is empty, and at most one per `min_gap`.

| Suffix | Platform | Content |
|---|---|---|
| `dtc_count` | sensor | Number of stored codes (mode 03) |
| `dtc_codes` | text_sensor | `stored: P0171 System too lean bank 1 \| pending: none \| permanent: n/a` (255 characters at most) |
| `mil` | binary_sensor (problem) | MIL from PID 0101 |
| `readiness` | text_sensor | `all complete` or `incomplete: O2 sensor, ...` |
| `dtc_clear` | button | Fault report, upload, then mode 04 |
| `dtc_clear_status` | text_sensor | Last step or error of the clear. `idle` at start |
| `pid_<xx>` | sensor | One per discovered PID. Name `PID <XX> <name>`. Decoders: SAE J1979 table in `ext/diag/StdPids.kt` |
| `<did key>` | sensor | One per DID of the config |

- PID discovery: `0100`, then `0120`, `0140` ... while the last bit of a bitmap is set. A PID without a decoder in `StdPids` is not published.
  The sensors of the YAML (fast poll) are not published again.
- DIDs: `ATSH<header>`, `22<did>`, then the header of the session is set again. One DID per gap, round robin.
  A PID or DID that gets NO DATA or a negative answer 3 times in a row is off until the OBD session ends. The live log names it.
  A timeout or NRC 78 (pending) is not counted.
- DTC: modes 03, 07 and 0A, with 0101, at connect and every `dtc_interval`. Mode 0A is left out for the session after its first refusal.
  A code without a description in `Dtc.kt` shows as `unknown`.
- Clear: the button reads the codes, the freeze frame (mode 02), 0101, `ATRV`, `ATI`, `ATDP`, the VIN only if `report_vin`,
  and takes the newest PID and DID values (fast values up to 60 s old, slow values up to 5 min). It writes
  `fault_report_YYYYMMDD_HHMMSS.md` and `.json` to `Android/data/dev.alenoi.harapidble/files/reports/` (newest `keep_reports` stay),
  uploads both to the HA media folder `media/<report_dir>/`, and sends mode 04 only after both uploads succeed.
  On any failure there is no clear. `dtc_clear_status` says why and the files stay on the phone.
  The clear needs an answer to mode 03. A timed-out request never runs late.
- Upload: `POST /api/media_source/local_source/upload` with the access token of the app. The HA user must be an administrator,
  and the media folder `local` must exist (`media_dirs: local: /media`). The limit is 20 MB.
  HA accepts only parts of type image, video or audio, so the part says `image/png`. The bytes and the name stay as they are.
  A later HA version can refuse this. Then the status says `upload failed (HTTP 4xx)`.
- The HA button press also reaches `BleRuntime`, which logs `HA command ignored: no control registered`. This is harmless.
- The VIN, the raw answers and the values never go to the log. The log gets counts, the DID key of a disabled DID and the clear status.
- Limits: the code answers are read as CAN (ISO 15765-4, with a count byte). Other buses are not handled.
  A DID of another ECU needs only `ATSH`; an ECU that needs `ATCRA` too is not supported. A change of `ext.diag` applies at the next OBD session.
  The DID list in the template of the config repo is a set of unconfirmed guesses for the car. Check each value on the road.

## Trip log (P2)

- A trip runs only while the car engine runs. The dongle stays powered with the engine off, so the link alone starts no trip.
  GPS, motion sensors and upload follow the trip.
- The trip starts when the OBD link is up and an engine speed above 0 arrives. The sensor key is `obd_keys.rpm`.
- The trip ends when no engine speed above 0 arrived for `engine_off_grace` (rpm 0 or a silent ECU),
  or when the link stays down longer than `stop_grace`. The next engine speed above 0 starts a new trip.
- The rpm sensor must be enabled in the app, or no trip starts.
  Keep its `update_interval` well below `engine_off_grace`.
- If `obd_keys` has no `rpm` entry, the link alone runs the trip: it starts when the link comes up.
- GPS comes from `LocationManager` at 1 Hz (no Play Services). Permission `ACCESS_FINE_LOCATION` must be granted.
  Without it no trip starts, and the live log says so.
- The service adds the location type to its foreground service at trip start.
  A partial wake lock (`harapidble:trip`) is held until the trip ends.
- Files: `Android/data/dev.alenoi.harapidble/files/trips/trip_YYYYMMDD_HHMMSS.csv` and `.gpx`.
  The phone keeps the newest `keep_files` trips. Files of later phases rotate with their trip.
- CSV columns: `t_ms` (epoch ms), `lat`, `lon`, `alt`, `speed_mps`, `acc_m`, `bearing`, then
  `obd_speed`, `obd_rpm`, `obd_throttle`, `obd_load`, `obd_map`. An OBD cell is empty when the value is older than 10 s.
- The sensors named in `obd_keys` must be enabled in the app, or their cells stay empty.
- Trip data (positions, file content) never goes to the log. Only start, stop and row count do.
  Keep the files out of any repository.

## Road roughness (P3)

- With `ext.sensors.enabled`, the trip also starts the motion sensors (accelerometer, linear acceleration,
  gravity, rotation vector) on their own thread. The sensor hardware batches the events (200 ms).
- `imu_<trip>.csv`: `t_ms`, raw `ax,ay,az`, `lax,lay,laz`, `gx,gy,gz`, and `az_world`.
  `az_world` is the vertical acceleration in m/s2 (gravity included), found with the rotation vector.
  It does not depend on how the phone lies.
  Rows start after the first rotation vector event.
- The estimator filters `az_world` with a high-pass at 0.5 Hz and a low-pass at 20 Hz (two stages).
  It cuts the trip into segments of `segment_m` metres from the GPS fixes.
  A GPS gap longer than 5 s restarts the segment.
- `segments_<trip>.csv`: `t_start_ms,t_end_ms,lat,lon,len_m,speed_mps,rms,peak_g,rough_idx`.
  `rough_idx = rms / speed^k`. `peak_g` is the largest filtered value in g.
- HA gets the sensor `<car_id>_rough_idx` (state class `measurement`) with the value of the last segment.
  The position of the segment never goes to HA through this entity.
- Both files rotate with their trip (`keep_files`). Sensor values never go to the log.
- Limits: the phone must stay fixed in the car, not in a hand. The first segment of a trip includes the filter warm-up.
  The score has no unit. Compare it only between trips with the same phone and the same mount.

## Car acceleration (P6)

- With `ext.sensors.enabled`, the trip also publishes two entities on the car device (state class `measurement`, `m/s²`).
  HA has no device class for acceleration, so there is none.
  - `<car_id>_accel_long` "Longitudinal acceleration": positive when the car speeds up.
  - `<car_id>_accel_lat` "Lateral acceleration": positive when the acceleration points to the right of the car (a right turn).
- The rotation vector turns the linear acceleration into east and north. The declination from the GPS fix corrects magnetic north.
  The GPS course splits the vector into the two directions. Each value is the mean of one `accel_publish_interval`.
- Only a fix with a course at 3 m/s or faster sets the direction. It holds for 10 s. After that there are no values.
- Without a linear acceleration sensor the app uses accelerometer minus gravity. Without both, the live log says so once.
- Limits: the phone must stay fixed in the car. The values are not in the trip files. A compass error turns part of one value into the other.

## Extra sensors on the device card (P6)

- The card of an OBD device has a collapsed, read-only section "Extra sensors (n)": GPS state, acceleration, road roughness,
  knock, misfire, the other DIDs, discovered PIDs and fault codes. The throughput counters and the clear button are not in it.
- The config promises the rows, with `–` until a value arrives. A discovered PID appears when the car reports it.
  A DID counts as knock or misfire when its key or name has that word.
- The GPS, acceleration and roughness rows go to the card of `ext.trip.device`. If it is not set, they go to the card of
  `ext.diag.device`. If that is not set either, every OBD card has them.
- The GPS row shows the state with accuracy or speed, never a position.
- The values come from `ext/ExtEntityStore.kt` (memory only). They also show while HA is offline. A stopped service shows no values.

## Sample

```yaml
ext:
  obd:
    metrics: true
    metrics_interval: 10s
  trip:
    enabled: true
    car_id: rapid
  sensors:
    enabled: true
devices:
  - id: rapid
    name: "Rapid"
    source: obd
    obd:
      mac: "AA:BB:CC:DD:EE:FF"
      max_idle_wait: 200ms
      fast_init: true
      response_count: true
    sensors:
      - { key: rpm, mode: "01", pid: "0C", update_interval: 200ms, formula: "(a*256+b)/4" }
```

## Known limits

- The CI debug build is signed with a fresh key on each runner. An update over an older CI build fails with a signature mismatch. Uninstall first.
- The OAuth redirect `hassble://oauth-callback` is the same in both apps. With both installed, Android can show an app chooser at HA login.

## Trip upload (P5)

`ext/trip/TripUploader.kt` sends each finished trip to the HA media folder `local/<ext.upload.dir>`.
Files (format v1, `ext/trip/TripExport.kt`):

- `<id>.track.json.gz`: `{v,id,car,start_ms,end_ms,t[],lat[],lon[],spd[],rpm[],thr[]}`. Same-length arrays, missing value is `null`. `spd` is km/h x 10 (integer), `v` is the version only.
- `<id>.segments.json.gz`: `{v,id,cols[],rows[[...]]}`, columns `t0,t1,lat,lon,len_m,v,rms,peak_g,idx`, speed `v` in km/h x 10.
- `<id>.done`: `{v,id,files[]}`. Uploaded last, only after both data files went up.

The upload part header is `image/png`: HA refuses other types (probe 2026-12-22). A queued trip has a marker `<id>.up` in the trips folder. Rotation keeps a queued trip (up to 200). A failed try repeats with a doubling wait (30 s to 30 min), at app start, when the HA bridge connects and when a default network appears. Existing trips are queued once at the first start of this version.
