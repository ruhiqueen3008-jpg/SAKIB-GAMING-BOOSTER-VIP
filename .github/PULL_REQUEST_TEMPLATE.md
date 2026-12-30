## Summary
<!-- Describe what this PR changes and why -->

## Verification Checklist
- [ ] `gradle testDebugUnitTest` passes with zero failures
- [ ] No `AccessibilityService` or `QUERY_ALL_PACKAGES` permissions introduced
- [ ] Native C++ changes maintain 16 KB ELF alignment (`-Wl,-z,max-page-size=16384`)
- [ ] No signing keystores, passwords, or local secrets committed
