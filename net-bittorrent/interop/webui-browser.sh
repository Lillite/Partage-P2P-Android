#!/bin/bash
# Installs the tools of WebUiBrowserTest (LE-28..LE-34: the web page in a real browser): Playwright
# and axe-core at the versions of net-bittorrent/webui-tests/package-lock.json, and Playwright's
# Chromium with the system libraries it needs. Without them the test is skipped. Nothing of it goes
# in the APK.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
cd "$root/net-bittorrent/webui-tests"
npm ci --no-audit --no-fund
# Without --with-deps first: apt-get update fails when a third-party repository of the runner image
# cannot be reached (seen on the site robot, 16 Dec.); the ubuntu-24.04 image already carries
# Chrome's libraries. The system libraries only when the browser does not start.
npx --no-install playwright install chromium
node -e "require('playwright').chromium.launch().then(b => b.close())" \
  || npx --no-install playwright install-deps chromium
node -e "console.log('playwright', require('playwright/package.json').version, '· axe-core', require('axe-core/package.json').version)"
