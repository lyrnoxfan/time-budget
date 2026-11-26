# Interface regression checks

All test data below is disposable and isolated, never production use data.

- Android: `Android emulator smoke` workflow dispatch, choose API 35 or 29. Builds Debug, captures permission guidance, local controls, a rule created through the UI, binding/consent, usage grant, and a narrow large-text view. Original scenarios then reinstall on the same disposable emulator and exercise overlays, exemptions, offline/reboot recovery, permission revocation, quota and real Worker/D1 REST integration. Screenshots still require visual review; passing layout/interaction assertions is not a physical-device sign-off.
- Web: first run `pnpm check && pnpm build` in `web`. Generate a throwaway localhost TLS certificate into a temporary directory, then from `backend` run `node test/web-ui-server.mjs <certificate-directory>` (expects server.pem and server.key). This binds only 127.0.0.1:9444 and creates an in-memory Miniflare D1 with both migrations; no Cloudflare deployment credentials are used. From repository root run `uv run --no-project --with playwright==1.56.0 web/scripts/ui-regression.py`. Requires `/usr/bin/chromium`. Stop the test server afterward.
- Web regression performs UI registration and pair-code generation, fixture device pairing/catalog/usage through the real isolated API, rule save/reload, and command queue state. It captures desktop 1440px and mobile 390/320px screenshots, checks horizontal overflow and browser JS exceptions. Fixture usage is not evidence of real device statistics or delivery.

The UI branch must not trigger Signed Android release or production deployment. Build and verify is read-only apart from test artifacts; emulator workflow changes only the disposable test device.
