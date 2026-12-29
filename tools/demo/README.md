# Demo Jenkins for the README images

Made-up jobs only (payments-service, checkout-e2e, inventory-api, web-frontend, deploy-staging), on 127.0.0.1.

1. Copy `demo-jobs.groovy` to `work/init.groovy.d/` and `io.jenkins.plugins.majordome.MajorDomeConfiguration.xml`
   to `work/`. The script creates the user `alice` (password `demo-only-password`, local demo only) and builds
   the jobs once.
2. `bash tools/demo/demo-up.sh`: llama-server (router presets in `~/llama-build/router`, port 11437) and
   `mvn hpi:run` on 127.0.0.1:8080.
3. In the venv (Playwright with chromium): `cd tools/demo && python shots.py shots`. Writes the PNGs and a
   webm video in `shots/`; `shot_proposal.py` retakes only the quarantine proposal and the health page.
4. `bash tools/demo/gif.sh`: the video sped up 3×, as `shots/diagnose.gif`. Then copy into `docs/images/`.
