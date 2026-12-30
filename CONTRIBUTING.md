# Contributing to SAKIB GAMING BOOSTER VIP

1. **Fork** the repository and create a feature branch (`git checkout -b feat/my-improvement`).
2. **Follow Core Principles:**
   - Never add `AccessibilityService`, `QUERY_ALL_PACKAGES`, ads, telemetry, or paywalls.
   - Keep all native C++ libraries 16 KB ELF page-aligned (`-Wl,-z,max-page-size=16384`).
   - Any input-grabbing feature **must** include crash-safe release (`linkToDeath`, `ACTION_SCREEN_OFF`, emergency chord).
3. **Verify Locally:** Run `gradle testDebugUnitTest` and verify clean Release compilation before opening a PR.
