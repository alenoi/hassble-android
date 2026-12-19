# HA Rapid BLE (fork of HassBle)

This fork adds faster OBD polling, trip logging and road roughness scoring.
It installs next to the original app: `applicationId = "dev.alenoi.harapidble"` (set directly, not as a suffix) and `app_name = "HA Rapid BLE"`.
The `namespace` and the Kotlin package stay `dev.eigger.hassble`, so upstream merges stay easy.
Decision of the project owner (changed in P0 after the first PR push).

## Rules

- New code lives in package `dev.eigger.hassble.ext` (`ext/obd`, `ext/trip`, `ext/sensors`).
- Each edit in an upstream file is small and carries a `FORK` comment.
- List all hook points: `git grep -n FORK -- ':!app/src/main/java/dev/eigger/hassble/ext'`.
- Merge upstream with `git fetch upstream && git merge upstream/main`. Conflicts can only occur at the hook points below.

## Hook points into upstream files

Line numbers are for the P2 state. P3 adds no hook in an upstream file: it works through `ExtHost`. The `FORK` comment is the stable marker.

| File | Line | Hook |
|---|---|---|
| `app/build.gradle.kts` | 13 | `applicationId = "dev.alenoi.harapidble"` |
| `app/src/main/AndroidManifest.xml` | 48 | `android:label="@string/app_name"` (was a fixed text) |
| `app/src/main/AndroidManifest.xml` | 36, 73 | P2: permission `FOREGROUND_SERVICE_LOCATION`, service type `connectedDevice\|location` |
| `app/src/main/res/values/strings.xml`, `values-ko/strings.xml` | 3 | `app_name` is "HA Rapid BLE" |
| `.github/workflows/pr-checks.yml` | 3, end | No branch filter. Step "Upload Debug APK" (artifact `ha-rapid-ble-debug-apk`) |
| `config/Config.kt` | 16 | `GatewayConfig.ext: ExtConfig` (the strict YAML parser needs a real field) |
| `config/Config.kt` | 105 | Five new optional keys in `ObdConfig` |
| `service/BleGatewayService.kt` | 92 | Field `ext = ExtHost(this, scope, ::addLocationForegroundType)` |
| `service/BleGatewayService.kt` | 450 | `ext.attach(ws)` |
| `service/BleGatewayService.kt` | 461 | `ext.onBridgeConnected()` |
| `service/BleGatewayService.kt` | 622 | P2: `ext.onLinkStatus(status)` starts and stops the trip |
| `service/BleGatewayService.kt` | 645, 647 | `ext.onConfig(config)`. `ext.obdMetrics` goes to `NordicElm327Source` |
| `service/BleGatewayService.kt` | 669 | P2: `onDecodedValue = ext::onDecodedValue` (BleRuntime parameter) |
| `service/BleGatewayService.kt` | 780 | `ext.stop()` |
| `service/BleGatewayService.kt` | 864 | P2: `addLocationForegroundType()` adds the location type to the running foreground service |
| `ble/BleRuntime.kt` | 78, 919 | P2: constructor parameter `onDecodedValue`, called in `emit()` before the publish filter |
| `ble/NordicBleSources.kt` | 789 | Constructor parameter `metrics` |
| `ble/NordicBleSources.kt` | 883, 942 | Max idle wait. Fast init commands |
| `ble/NordicBleSources.kt` | 976, 1087 | `ObdTuning.timing` for timeout and retry. Retry loop in `sendCommand` |
| `ble/NordicBleSources.kt` | 981, 994 | `metrics.startSession`, `metrics.record` |
| `ble/NordicBleSources.kt` | 1046 | `ObdTuning.pollCommand` (response count digit) |
| `ble/NordicBleSources.kt` | 1059, 1181 | `computeIdleWaitMs` has a `maxWaitMs` parameter (default is the upstream 5 s) |

Upstream constants `SINGLE_FRAME_TIMEOUT_MS` and `MULTIFRAME_TIMEOUT_MS` moved to `ext/obd/ObdTuning.kt`.

## Config keys

All keys are optional. A config without them behaves like upstream.

| Key | Default | Meaning |
|---|---|---|
| `devices[].obd.max_idle_wait` | `5s` | Upper limit of the idle sleep in the poll loop. Use `200ms` for fast sensors |
| `devices[].obd.fast_init` | `false` | Send `ATAT1` and `ATST19` after the base init |
| `devices[].obd.response_count` | `false` | Append `1` to single-PID mode 01 requests (`010C` becomes `010C1`) |
| `devices[].obd.mode01_timeout` | `300ms` | Reply timeout for single-PID mode 01 (minimum 20 ms). AT keeps 2 s. All other requests keep 5 s |
| `devices[].obd.mode01_retries` | `1` | Retries after a timeout, 0 to 3 |
| `devices[].sensors[].update_interval` | `60s` | Upstream key. Sub-second values such as `200ms` are valid |
| `ext.obd.metrics` | `true` | Publish throughput counters as diagnostic entities |
| `ext.obd.metrics_interval` | `10s` | Time between two publications. Minimum 10 s |
| `ext.trip.enabled` | `false` | Record trips. Off by default |
| `ext.trip.car_id` | `rapid` | Id of the car. Names the HA device and the entity `<car_id>_position` |
| `ext.trip.device` | none | Id of the OBD device that starts and stops the trip. None means any OBD device |
| `ext.trip.publish_position` | `true` | Send the live position to HA as a device tracker |
| `ext.trip.publish_interval` | `10s` | Time between two positions sent to HA. Minimum 1 s |
| `ext.trip.keep_files` | `50` | Number of newest trips that stay on the phone. Minimum 1 |
| `ext.trip.stop_grace` | `30s` | Time the OBD link may stay down before the trip ends |
| `ext.trip.obd_keys` | speed, rpm, throttle, load, map | Sensor key in the YAML for each OBD column of the CSV |
| `ext.sensors.enabled` | `false` | Record motion sensors and score road roughness. Runs only during a trip, so `ext.trip.enabled` must be on |
| `ext.sensors.rate_hz` | `50` | Sample rate of the motion sensors. Range 5 to 100 |
| `ext.sensors.segment_m` | `100` | Length of one road segment in metres |
| `ext.sensors.min_speed_kmh` | `15` | Segments slower than this are skipped |
| `ext.sensors.speed_exponent` | `1.0` | Score is `rms / speed^k` (speed in m/s) |

HA publishing has its own limit: the default `publish.min_interval` is 10 s. Set a lower value on the device to see fast sensors in HA.

## Diagnostic entities (per OBD device)

`<id>_obd_pid_rate` (PID/s), `<id>_obd_timeouts`, `<id>_obd_no_data`, `<id>_obd_buffer_full`,
and `<id>_obd_rate_<sensor key>` (PID/s). They use `entity_category: diagnostic`.
The live log gets one `obd throughput:` line at each interval in which polls ran.

## Trip log (P2)

- The trip starts when the OBD link comes up and ends `stop_grace` after it goes down.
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
