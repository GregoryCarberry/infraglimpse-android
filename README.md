# InfraGlimpse Android

A native Android companion for a personal home-lab Grafana OSS instance and portfolio demonstration. InfraGlimpse version 0.9.0 provides a compact dashboard for CPU, RAM, root filesystem, Ethernet traffic, Docker containers and optional Pi-hole operational readings, with dedicated detail screens and historical charts. It is designed for this monitoring setup rather than as a general-purpose Grafana client. The application ID remains `dev.yogamonitor` for upgrade and stored-settings continuity. The source repository is [GregoryCarberry/infraglimpse-android](https://github.com/GregoryCarberry/infraglimpse-android).

<img src="docs/infraglimpse-logo.png" alt="InfraGlimpse logo" width="420">

Choose a history range from 15 minutes to 24 hours. The default automatic refresh interval is 15 seconds. Settings preserves the saved interval and offers a **Manual** option. The dashboard refreshes on entry, resume and range changes. While the dashboard is visible and the activity is resumed, a monotonic clock schedules automatic refreshes from the previous start time. Slow requests skip elapsed slots, so the interval is a target. Tapping **Refresh** while idle starts a refresh and resets the automatic schedule. Taps during an active refresh are absorbed by that refresh.

## Build and test

Use a full JDK 17 or 21, Android SDK Platform 36, and Android SDK Build Tools 35.0.0. Install Platform Tools for ADB. The app targets API 36 and runs on Android 8.0 (API 26) and later. The Gradle wrapper downloads Gradle 8.13 on first use. Dependency resolution needs Google Maven, Maven Central and the Gradle Plugin Portal. [Android Gradle Plugin compatibility](https://developer.android.com/build/releases/agp-8-13-0-release-notes)

For WSL builds, use a Linux JDK and SDK, with `JAVA_HOME`, `ANDROID_HOME` and optionally `GRADLE_USER_HOME` set in the current shell or a user-local environment script. Do not commit machine-specific paths or edit shell startup files. Windows Android Studio uses its Windows JDK and SDK. A Windows-hosted emulator can be controlled from WSL through Windows ADB with an explicit emulator serial.

```sh
sdkmanager "platforms;android-36" "build-tools;35.0.0" "platform-tools"
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Compose instrumentation tests run locally on a compatible emulator. GitHub Actions runs JVM tests, lint and a debug build; it does not provision an emulator. The debug APK is locally debug-signed, not a production distribution artifact. Keep SDK paths, signing files and credentials outside version control.

## Continuous integration

[Android CI](.github/workflows/android-ci.yml) runs on pull requests targeting `main` and pushes to `main`. It uses Ubuntu 24.04, Temurin JDK 17, Android SDK Platform 36 and Build Tools 35.0.0. It validates the Gradle wrapper and runs `testDebugUnitTest lintDebug assembleDebug`. Pull requests can read the Gradle cache, and pushes to `main` can update it.

Unit tests use local fixtures and require no Grafana connection or credentials. Emulator testing remains local, and CI does not publish the debug APK. The workflow syntax and SDK command have been validated locally. GitHub Actions validates JVM tests, lint and a debug build for pull requests and pushes to `main`; emulator testing remains local.

## Connect to Grafana

In Settings, enter the HTTPS base URL and a token for a dedicated Grafana Viewer service account. A base path such as `https://grafana.example.com/grafana` is supported. For LAN use, the phone must be able to resolve and reach the host, and the HTTPS certificate must match that hostname and chain to a CA trusted by Android's default app trust store. A LAN reverse proxy can provide HTTPS if the Grafana service currently serves plain HTTP. [Grafana HTTP API authentication](https://grafana.com/docs/grafana/latest/developer-resources/api-reference/http-api/authentication/)

Save settings. For an mTLS-protected server, tap **Select certificate** and choose the installed client certificate in Android's picker. Then tap **Test saved connection**. The app presents the certificate during TLS and sends the Viewer bearer token with `GET /api/org/`. Success requires Grafana organization details and, when a certificate is selected, a TLS session that used it. [Grafana Organization API](https://grafana.com/docs/grafana/latest/developer-resources/api-reference/http-api/api-legacy/org/)

Android Keystore protects the AES-GCM key used to encrypt the saved token. The app stores the certificate alias in app-private settings and uses the private-key handle from KeyChain for TLS signing. Saving a different base URL clears the certificate selection and clears the old token unless a replacement is supplied. The connection check refuses redirects. Settings and credentials are excluded from backups and device transfer.

## Configure the Node Exporter target

The dashboard CPU, RAM, root-disk, network and Docker panels use one explicitly selected Node Exporter target. Enter the exact Prometheus **job** and **instance** values from your authorised Grafana or Prometheus interface under **Node Exporter monitoring** in Settings, then save both fields together. The pair is validated and stored in app-private settings; selectors are configuration identifiers and must not be committed to Git or copied into support reports.

An existing installation upgraded from an earlier release may have no Node Exporter pair saved because older versions used a built-in target. Enter the pair after the upgrade before refreshing the dashboard. An incomplete or invalid pair is rejected without replacing the previous valid pair, and clearing both fields disables the Node Exporter dependent panels until a new pair is saved. No dashboard or Docker query is sent while the pair is missing. Tests use synthetic values such as `node_exporter` and `fixture:9100`; those are examples only.

## Live CPU

The app batches CPU, RAM, disk and network queries through `POST /api/ds/query` using the saved credentials and mTLS client. **Latest CPU utilisation** uses `irate(...[1m])`, which calculates the idle rate from the latest two samples per core before averaging across cores. **5-minute average** uses `rate(...[5m])` and stays separate. Both use the selected Prometheus data source and Node Exporter target. [Grafana Data Source API](https://grafana.com/docs/grafana/latest/developer-resources/api-reference/http-api/api-legacy/data_source/) · [Prometheus query functions](https://prometheus.io/docs/prometheus/latest/querying/functions/)

| History | Requested minimum step | Plotted value |
| --- | --- | --- |
| 15 minutes | 15 seconds | Latest utilisation at each evaluation |
| 1 hour | 15 seconds | Latest utilisation at each evaluation |
| 6 hours | 1 minute | Highest 15-second evaluation in each 1-minute bucket |
| 24 hours | 5 minutes | Highest 15-second evaluation in each 5-minute bucket |

History is capped at 512 points. Bucket timestamps mark the end of the bucket, so they do not identify the exact time of a peak. The chart may omit incomplete edge buckets, and spikes shorter than the scrape interval may still be missed. Missing values appear as gaps.

Sample age comes from the newest raw Prometheus sample among the cores contributing to the reading, when its timestamp can be matched to the same evaluation. The panel flags readings as stale at 45 seconds and shows unavailable readings explicitly. A failed refresh labels retained measurements as previous data. An empty result for the latest reading leaves it unavailable, even if the average or history is available.

## Live RAM

**Latest RAM utilisation** uses Yoga's verified `100 * (1 - MemAvailable / MemTotal)` Prometheus expression. **Total**, **Available** and **Effective used** are reported in GiB (1 GiB = 2³⁰ bytes). Effective used is defined here as `MemTotal - MemAvailable`. The Linux `free` command's `used` column may differ.

The RAM chart follows the dashboard range and the requested steps in the table above. It plots RAM utilisation at each evaluation, including on the longer ranges. Missing points appear as gaps. Effective used requires compatible total and available readings at the same evaluation time. A sample age is available when the two raw metrics have a matching scrape timestamp. The panel uses the same 45-second stale threshold, last-successful-update timestamp and previous-data labels as CPU.

## Live disk

**Root filesystem (/)** monitors Yoga's ext4 filesystem on `/dev/sda1`. Node Exporter provides filesystem size, free and available bytes. The panel shows **Total**, **Used** (`Size − Free`) and **Available** (`Avail`) in GiB (1 GiB = 2³⁰ bytes). Utilisation is `100 × Used / (Used + Available)`, displayed as a decimal percentage. ext4 reserved blocks account for the difference between total capacity and the sum of used and available space. [GNU Coreutils on reserved filesystem blocks](https://www.gnu.org/software/coreutils/faq/coreutils-faq.html)

The disk chart follows the dashboard range and the requested steps in the CPU table. It uses the same calculation at each evaluation. The app validates filesystem labels and combines values only at matching evaluation times. Missing or incompatible chart inputs leave gaps. When all three gauges share a raw scrape timestamp, the panel can show its age and flag it as stale at 45 seconds. A partial disk query error leaves valid CPU and RAM results available.

## Live network

**Incoming (RX)** and **Outgoing (TX)** measure all traffic crossing Yoga's physical Ethernet interface `enp3s0`, including LAN activity. Each reading is a two-minute average from the respective cumulative byte counter. Prometheus `rate()` handles counter resets, and the app requests decimal megabits per second using `rate(counter[2m]) × 8 ÷ 1,000,000`. [Prometheus query functions](https://prometheus.io/docs/prometheus/latest/querying/functions/)

Both directions use the selected dashboard range and the requested steps in the CPU table. The chart uses a shared Mb/s scale based on the plotted data and leaves gaps for missing points. Each current reading shows its source counter sample age and is flagged stale at 45 seconds when the timestamp is valid. A reading with a missing or invalid timestamp is labeled **Source freshness unverified**, including after a successful refresh. A per-direction query error leaves the other direction's valid data available. A failed transport refresh retains the previous data with its previous-data label.

JUnit covers query construction, data-frame parsing, precision, missing values, partial failures and the shared mTLS transport. Run `promtool test rules app/src/test/resources/promql/*.yml` for synthetic CPU, network and Docker checks. The v0.3.0 disk readings were verified against Grafana on a physical Android phone. The v0.4.0 network panel was verified on a physical Android phone. RX/TX activity closely followed Grafana during a qBittorrent download and NAS transfer. History-range switching and CPU/RAM/disk regression checks passed. No exact numerical accuracy comparison was recorded. See [Cloudflare Access and Android mTLS](docs/remote-access.md) for the phone checklist.

## Live Docker

The Docker card follows Network and lists containers alphabetically. It shows the known total and displayed count, with running and stopped totals when the complete fresh inventory is displayed. These are container lifecycle states. Stopped containers remain visible with unavailable resource readings. The card shows the last successful inventory update when available. Docker uses the dashboard refresh controls and displays a current snapshot across all history ranges.

CPU shows the two-minute rate of cAdvisor's `cpu="total"` counter as a percentage of one logical CPU core. A container using the equivalent of two full cores can report 200%. Memory shows the working set in MiB (1 MiB = 1,048,576 bytes).

The app requests inventory and exporter status first, then resources for selected running containers by full ID. The display is capped at 32 containers and identifies truncated lists. Each response is capped at 256 KiB and each query part at 128 frames.

Inventory is stale at 180 seconds after the source's last successful inventory update. Resource readings are stale at 90 seconds after their source samples, and cAdvisor availability is unverified once its source sample reaches 90 seconds. The card updates these labels while the dashboard is resumed and identifies unverified source timestamps. Missing readings use an em dash. Empty, unavailable and incomplete inventories have distinct labels.

The dashboard keeps the last successful Docker snapshot in one place. On failure or timeout, it labels retained observations as previous data when available. If only one resource query fails, the other can still show current readings. The two Docker requests share an 11-second budget, and the other panels update independently of Docker errors. The shared refresh sequence stays serialized.

## Optional Pi-hole monitoring

Pi-hole monitoring is disabled until both a Prometheus job and instance selector are configured. Obtain the exact values from your own authorised Grafana or Prometheus interface, then enter them together in Settings under **Pi-hole monitoring**. The application validates the pair and saves it atomically; clearing both fields disables the feature. For example, tests may use synthetic values such as `fixture_pihole` and `fixture:9100`—do not copy those into a real installation.

Selectors are stored in app-private settings and must not be committed to Git or included in support reports. Existing Grafana Viewer authentication and optional mTLS continue to protect the requests. No Pi-hole query is sent while the pair is missing or invalid.

The card reports Pi-hole's exporter-reported enabled state, daily DNS queries, daily blocking percentage and exporter scrape availability separately. A successful exporter scrape does not prove that Pi-hole is resolving DNS or that client DNS is working. Source timestamps are used for freshness; the initial maximum source age is 45 seconds, designed around a verified 15-second scrape interval. Stale and retained previous readings are labelled explicitly. This feature provides no notifications or alerting, per-client DNS activity or upstream details.


## Dashboard and navigation

The compact dashboard summarizes CPU, RAM, root-disk and network readings and Docker inventory. Metric cards open dedicated detail screens with historical charts; history durations span 15 minutes to 24 hours. Docker inventory opens container details. Back navigation returns to the originating screen with dashboard and inventory state retained. Layouts adapt to narrow screens and larger text.

Manual refresh is available on monitoring screens. The default automatic interval is 15 seconds; Settings offers supported intervals and Manual mode. Refresh work is serialized and follows dashboard visibility and activity lifecycle. Entry, resume and range changes trigger refresh; slow requests skip elapsed schedule slots and manual requests during an active refresh are coalesced. Status distinguishes current, stale, partial, previous, unavailable and unverified data.

Compose semantics label actionable controls, history selection, grouped measurement summaries and saved-token removal. Automated semantics tests do not establish spoken TalkBack behavior. TalkBack speech, chart announcements, refresh-announcement coordination and Docker accessibility-focus restoration remain unverified or deferred. No accessibility certification or production-readiness claim is made.
