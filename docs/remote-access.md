# Cloudflare Access and Android mTLS

Yoga has a Grafana HTTPS hostname protected by Cloudflare mTLS. The installed phone certificate worked against `/api/health` in Brave after QUIC was disabled. Yoga Monitor uses OkHttp over TCP with HTTPS and has no QUIC setting. The app-side work requires no changes to the tunnel or Home Assistant.

## Test on the phone

1. Install the debug APK on the phone that has the client certificate in Android's credential store.
2. Open **Settings**, enter the protected Grafana HTTPS base URL, enter the Grafana Viewer service-account token and tap **Save settings**.
3. Tap **Select certificate** and choose the same installed credential in Android's KeyChain picker. Android grants the app access separately from Brave.
4. Tap **Test saved connection**. A successful check shows **Client certificate and Grafana API access verified**. Close and reopen the app and repeat the check to verify that the selection persists.
5. Return to the dashboard, select **15 min** and set refresh to **15 sec** if the app already has a saved interval. Check that the latest utilisation responds to a brief CPU spike and the five-minute average changes more slowly. Check the sample age, then switch to a longer range to see the labeled peak buckets.
6. Compare the RAM percentage with Grafana Explore. Check the total, available and effective used readings in GiB, then change the range and confirm the RAM chart follows it.

The app checks `GET /api/org/` so a successful connection includes an authenticated Grafana API response. A successful health check in a browser only verifies access to the health endpoint. [Grafana Organization API](https://grafana.com/docs/grafana/latest/developer-resources/api-reference/http-api/api-legacy/org/)

## Certificate handling

The app retains the alias for the exact saved Grafana base URL. On each test it resolves the private-key handle and certificate chain off the main thread and checks the chain's validity dates. The TLS provider uses the private key through the handle. The app persists no private-key material or certificate file. A separate TLS context and connection pool isolate the client identity for the check. Android's default trust manager and OkHttp's hostname verification still validate the server. When a certificate is selected, the app sends the bearer token only after the TLS session reports local certificate use. Redirects are disabled. [Android KeyChain](https://developer.android.com/reference/android/security/KeyChain)

Canceling the picker retains the previous selection. Use **Change certificate** after renewal or if Android revokes access to the saved alias. **Clear selection** clears the alias from the app and leaves the Android credential installed. A LAN server that uses ordinary HTTPS can use a saved URL and token with no selected certificate.

If the app reports that TLS did not use the selected certificate, confirm the saved hostname and that the Cloudflare edge requests a certificate compatible with the selected key and issuer. If access is denied after TLS, check the Cloudflare policy and the Grafana token. The app reports rejection without displaying provider exceptions, TLS material or response bodies. [Cloudflare Access mTLS](https://developers.cloudflare.com/cloudflare-one/access-controls/service-credentials/mutual-tls-authentication/)

## Verification limits

The v0.1.0 native connection check and CPU display were verified on the phone. The v0.2.0 RAM panel was checked against Grafana on a physical Android phone, and the CPU panel was smoke-tested after the refactor. For v0.3.0, compare the **Root filesystem (/)** percentage and capacities with Grafana and check that the disk chart follows the selected range. Disk readings were compared with Grafana on a physical Android phone; disk history range-switching was also verified on the device.
