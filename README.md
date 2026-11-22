# Yoga Monitor Android

A native Android companion for a self-hosted Grafana OSS instance on Yoga. Version 0.2.0 shows live CPU and RAM utilisation. Root filesystem, network and Docker panels are labeled **Sample data** and work offline.

Choose a history range from 15 minutes to 24 hours. The default refresh interval is 15 seconds. Existing saved intervals are kept and can be changed in Settings. The dashboard loads on entry and when the range changes. Automatic refresh waits for the current request to finish before starting the interval and runs only while the dashboard is visible and the activity is resumed.

## Build and install

Use a full JDK 17 or 21, Android SDK Platform 36, and Android SDK Build Tools 35.0.0. Install Platform Tools for ADB. The app targets API 36 and runs on Android 8.0 (API 26) and later. The Gradle wrapper downloads Gradle 8.13 on first use. Dependency resolution needs Google Maven, Maven Central and the Gradle Plugin Portal. [Android Gradle Plugin compatibility](https://developer.android.com/build/releases/agp-8-13-0-release-notes)

Open the repository root in Android Studio and select a Gradle JDK, or set `JAVA_HOME` and `ANDROID_HOME` in your shell. Use `gradlew.bat` on Windows. Use a Linux SDK for builds run inside WSL and a Windows SDK for builds run from Windows Android Studio.

```sh
sdkmanager "platforms;android-36" "build-tools;35.0.0" "platform-tools"
./gradlew testDebugUnitTest lintDebug assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug APK is signed automatically for local installation. A distributable release needs a separately managed signing key. Keep SDK paths, signing files and credentials outside version control.

## Connect to Grafana

In Settings, enter the HTTPS base URL and a token for a dedicated Grafana Viewer service account. A base path such as `https://grafana.example.com/grafana` is supported. For LAN use, the phone must be able to resolve and reach the host, and the HTTPS certificate must match that hostname and chain to a CA trusted by Android's default app trust store. A LAN reverse proxy can provide HTTPS if the Grafana service currently serves plain HTTP. [Grafana HTTP API authentication](https://grafana.com/docs/grafana/latest/developer-resources/api-reference/http-api/authentication/)

Save settings. For an mTLS-protected server, tap **Select certificate** and choose the installed client certificate in Android's picker. Then tap **Test saved connection**. The app presents the certificate during TLS and sends the Viewer bearer token with `GET /api/org/`. Success requires Grafana organization details and, when a certificate is selected, a TLS session that used it. [Grafana Organization API](https://grafana.com/docs/grafana/latest/developer-resources/api-reference/http-api/api-legacy/org/)

Android Keystore protects the AES-GCM key used to encrypt the saved token. The app stores the certificate alias in app-private settings and uses the private-key handle from KeyChain for TLS signing. Saving a different base URL clears the certificate selection and clears the old token unless a replacement is supplied. The connection check refuses redirects. Settings and credentials are excluded from backups and device transfer.

## Live CPU

The app batches CPU and RAM queries through `POST /api/ds/query` using the saved credentials and mTLS client. **Latest CPU utilisation** uses `irate(...[1m])`, which calculates the idle rate from the latest two samples per core before averaging across cores. **5-minute average** uses `rate(...[5m])` and stays separate. Both use Yoga's fixed Prometheus data source and Node Exporter filters. [Grafana Data Source API](https://grafana.com/docs/grafana/latest/developer-resources/api-reference/http-api/api-legacy/data_source/) · [Prometheus query functions](https://prometheus.io/docs/prometheus/latest/querying/functions/)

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

JUnit covers query construction, data-frame parsing, byte conversion, missing values, partial failures and the shared mTLS transport. To verify CPU expressions with synthetic scrapes, run `promtool test rules app/src/test/resources/promql/yoga-cpu.yml`. The v0.2.0 RAM panel was verified against Grafana on a physical Android phone. The CPU panel was also smoke-tested after the refactor. See [Cloudflare Access and Android mTLS](docs/remote-access.md) for the phone checklist.
