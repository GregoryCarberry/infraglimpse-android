# InfraGlimpse Android

The current product and repository are InfraGlimpse Android, maintained at `GregoryCarberry/infraglimpse-android`. The application ID and Kotlin package remain `dev.yogamonitor` for upgrade compatibility. References to Yoga Monitor in historical release notes or to the Yoga home-lab server are intentional.

The CPU, RAM, root-disk, network and Docker panels require a valid Prometheus Node Exporter job and instance pair saved together in Settings. Upgraded installations may need this pair entered again because earlier releases used a built-in target. Keep real selectors private and out of source, tests, logs and documentation; use synthetic selectors in fixtures.

- Build a native Kotlin app with Jetpack Compose and Material 3. Keep the UI independent of Grafana response formats and avoid WebViews.
- Verify Grafana versions, data source UIDs, and exporter labels before wiring up live metrics. Label sample panels and preserve clear loading, empty and error states for live panels.
- Keep the app in one Gradle module. Put Compose and screen state in `ui`, the metrics contract and sample implementation in `metrics`, and persistence and Grafana transport in `data`.
- Use HTTPS with platform certificate and hostname validation. Bind Grafana bearer credentials to the configured base URL, keep them out of logs, and encrypt them with Android Keystore. Use a dedicated Grafana Viewer service account.
- For mTLS, keep the client private key in Android KeyChain. Store only the alias for the saved Grafana URL. Use a separate TLS context and connection pool for checks that present the certificate.
- Keep connection URLs, tokens, private keys, client certificates, signing files and machine-specific settings out of Git. Use reserved example domains in documentation. A verified Yoga data source UID and Prometheus label filters may be part of the query.
- Keep polling scoped to the visible dashboard and make refresh and time range user-selectable. Preserve missing data as missing when adding real series.
- Leave the Home Assistant tunnel, ingress and security policies untouched. Remote access changes require a separate, explicit task.
- Test URL validation, sample metrics and each data source integration with local fixtures. Run `./gradlew testDebugUnitTest lintDebug assembleDebug` before reporting build verification.
