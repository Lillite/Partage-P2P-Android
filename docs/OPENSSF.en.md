# OpenSSF: Scorecard and Best Practices

*Version française : [OPENSSF.md](OPENSSF.md).*

Two public assessments by the Open Source Security Foundation (OpenSSF) tell a visitor whether the
repository follows good security practices. Requirement DOC-28 of the documentation cahier (batch 5).

## Scorecard (automatic)

The `scorecard.yml` robot ([ROBOTS.en.md](ROBOTS.en.md)) scores the repository at every merge into
`main` and every Monday: protection of `main`, PR review, pinned actions, robot permissions, release
signatures, Dependabot, fuzzing, static analysis… The results are published
(`publish_results: true`) and shown by the badge of the [README](../README.en.md); details are on
[scorecard.dev](https://scorecard.dev/viewer/?uri=github.com/Lillite/Partage-P2P-Android) and in
Security › Code scanning. Nothing more to do.

## Best Practices (self-assessment, maintainer)

The [OpenSSF Best Practices](https://www.bestpractices.dev/) badge is a self-assessment: the
maintainer signs in with a GitHub account, adds the repository and answers each criterion with
evidence. The table below prepares every answer of the "passing" level, criterion by criterion
(official list:
[criteria.yml](https://github.com/coreinfrastructure/best-practices-badge/blob/main/criteria/criteria.yml)).
Once the project is created, its number gives the badge to add to the README:
`[![OpenSSF Best Practices](https://www.bestpractices.dev/projects/<number>/badge)](https://www.bestpractices.dev/projects/<number>)`.

"To be confirmed by the maintainer": criteria about a person (knowledge, answers to reports);
nobody else can answer them. "Unmet": to be fixed before asking for the badge, with its lead in
[PROBLEMES-OUVERTS.en.md](PROBLEMES-OUVERTS.en.md).

| Criterion | Level | Status | Evidence |
|---|---|---|---|
| `description_good` | MUST | met | [README.en.md](../README.en.md), first sentence |
| `interact` | MUST | met | README, "Taking part"; issues, Discussions |
| `contribution` | MUST | met | [CONTRIBUER.en.md](CONTRIBUER.en.md), [.github/CONTRIBUTING.md](../.github/CONTRIBUTING.md) |
| `contribution_requirements` | SHOULD | met | rules of [CONTRIBUER.en.md](CONTRIBUER.en.md) and [PR template](../.github/pull_request_template.md) |
| `floss_license` | MUST | met | GPL-3.0-or-later ([LICENSE](../LICENSE)) |
| `floss_license_osi` | SUGGESTED | met | GPL-3.0 is OSI-approved |
| `license_location` | MUST | met | `LICENSE` at the root |
| `documentation_basics` | MUST | met | [DEMARRER.en.md](DEMARRER.en.md), [documentation index](README.en.md) |
| `documentation_interface` | MUST | met | [FONCTIONS.en.md](FONCTIONS.en.md), [REGLAGES.md](REGLAGES.md), [specs/](specs/README.en.md), [PROTOCOLES.en.md](PROTOCOLES.en.md) |
| `sites_https` | MUST | met | GitHub repository and GitHub Pages site over HTTPS |
| `discussion` | MUST | met | GitHub issues (searchable, one address per issue); Discussions once enabled |
| `english` | SHOULD | met | English documentation (`.en.md`), issues in English accepted |
| `maintained` | MUST | met | regular commits and releases |
| `repo_public` | MUST | met | public GitHub repository |
| `repo_track` | MUST | met | git |
| `repo_interim` | MUST | met | every PR and every `main` commit are public |
| `repo_distributed` | SUGGESTED | met | git |
| `version_unique` | MUST | met | unique tag per release (`v1.0.0-alpha1-build.NNNNN`, [versions/](versions/README.md)) |
| `version_semver` | SUGGESTED | met | SemVer with pre-release |
| `version_tags` | SUGGESTED | met | `v*` git tags |
| `release_notes` | MUST | met | full notes for every release, in French and English ([versions/](versions/README.md)) |
| `release_notes_vulns` | MUST | N/A so far | no public vulnerability (CVE) fixed in the app so far; a future fix will be cited in the notes |
| `report_process` | MUST | met | [issue forms](../.github/ISSUE_TEMPLATE/) |
| `report_tracker` | SHOULD | met | GitHub issues |
| `report_responses` | MUST | to be confirmed by the maintainer | answer to most reports of the last 2 to 12 months |
| `enhancement_responses` | SHOULD | to be confirmed by the maintainer | ideas: "Idée" issue and Discussions |
| `report_archive` | MUST | met | issues and Discussions kept and searchable |
| `vulnerability_report_process` | MUST | met | [SECURITY.md](../SECURITY.md) |
| `vulnerability_report_private` | MUST | met | GitHub private reporting (Security › Report a vulnerability) |
| `vulnerability_report_response` | MUST | to be confirmed by the maintainer | commitment to a first answer within 14 days at the latest ([SECURITY.md](../SECURITY.md)); about the actual delays |
| `build` | MUST | met | Gradle (`./gradlew :app:assembleDebug`), [ROBOTS.en.md](ROBOTS.en.md) |
| `build_common_tools` | SUGGESTED | met | Gradle, CMake, b2 (Boost) |
| `build_floss_tools` | SHOULD | met | free tools only ([PROJETS.md](PROJETS.md), section 5) |
| `test` | MUST | met | `./gradlew test`, Android tests, interoperability |
| `test_invocation` | SHOULD | met | standard Gradle command |
| `test_most` | SUGGESTED | met | coverage measured by Kover (`qualite.yml`, report per module in the robot's log); to be put in figures in the answer |
| `test_continuous_integration` | SUGGESTED | met | GitHub Actions on every PR and on `main` after every merge ([ROBOTS.en.md](ROBOTS.en.md)) |
| `test_policy` | MUST | met | rule 3 of [CONTRIBUER.en.md](CONTRIBUER.en.md): one real test per behaviour |
| `tests_are_added` | MUST | met | "line / test / result" table of every PR |
| `tests_documented_added` | SUGGESTED | met | [PR template](../.github/pull_request_template.md) |
| `warnings` | MUST | met | Android Lint, Detekt (ktlint rules), Kotlin compiler warnings |
| `warnings_fixed` | MUST | met | Detekt blocks every new issue; older ones are in a baseline kept by the maintainer's choice |
| `warnings_strict` | SUGGESTED | partial | compiler warnings not treated as errors |
| `know_secure_design` | MUST | to be confirmed by the maintainer | design described in [SECURITE.en.md](SECURITE.en.md) |
| `know_common_errors` | MUST | to be confirmed by the maintainer | CodeQL, fuzzing, security review of every outside PR |
| `crypto_published` | MUST | met | AES-GCM, PBKDF2, TLS, SHA-256; no home-made algorithm |
| `crypto_call` | SHOULD | met | Android Keystore, JCA, OpenSSL |
| `crypto_floss` | MUST | met | OpenSSL, free Java and Android libraries |
| `crypto_keylength` | MUST | met (protocol exception) | AES-256, EC P-256 for our own secrets; the only short key is eMule's secure identification (RSA 384 bits, required by the protocol, `SecureIdent.kt`), which can be turned off (`secureIdent` setting) |
| `crypto_working` | MUST | met (protocol exception) | SHA-1, MD4, MD5 and RC4 only where the protocol requires them (BitTorrent v1 infohash, eD2k hashes, BitTorrent MSE encryption and eD2k obfuscation, RSA-384/SHA-1 signatures of eMule identification); never for our own secrets; CodeQL alerts explained in [SECURITE.en.md](SECURITE.en.md) |
| `crypto_weaknesses` | SHOULD | met (protocol exception) | same remark; BitTorrent v2 (SHA-256) supported; obfuscation and MSE encryption hide the traffic without claiming to protect it |
| `crypto_pfs` | SHOULD | met | platform and OpenSSL TLS (ephemeral key exchange suites) |
| `crypto_password_storage` | MUST | met | web interface passwords kept only as a salted PBKDF2-HMAC-SHA512 hash, 100,000 rounds ([SECURITE.en.md](SECURITE.en.md)) |
| `crypto_random` | MUST | met | `SecureRandom` and Android Keystore keys |
| `delivery_mitm` | MUST | met | GitHub releases over HTTPS; built-in update checks the signature ([ADR 0011](adr/0011-mise-a-jour-integree-par-les-releases-github-signature-verifiee.en.md)) |
| `delivery_unsigned` | MUST | met | fingerprint and signed attestation checked, never a checksum fetched over HTTP |
| `vulnerabilities_fixed_60_days` | MUST | met | daily Dependabot, alerts handled ([ROBOTS.en.md](ROBOTS.en.md)) |
| `vulnerabilities_critical_fixed` | SHOULD | met | security fixes merged with no cooling-off delay |
| `no_leaked_credentials` | MUST | met | Gitleaks (`securite-ci.yml`) and GitHub secret scanning (repository setting); no token in the APK |
| `static_analysis` | MUST | met | CodeQL, Detekt, Android Lint, MobSF, zizmor |
| `static_analysis_common_vulnerabilities` | SUGGESTED | met | CodeQL (security queries), MobSF |
| `static_analysis_fixed` | MUST | met | alerts fixed or explained ([SECURITE.en.md](SECURITE.en.md)) |
| `static_analysis_often` | SUGGESTED | met | on every PR and every week |
| `dynamic_analysis` | SUGGESTED | met | Jazzer fuzzing (`fuzzing.yml`), monkey on emulators |
| `dynamic_analysis_unsafe` | SUGGESTED | partial | native code (libtorrent, i2pd) is tested, without AddressSanitizer in CI |
| `dynamic_analysis_enable_assertions` | SUGGESTED | met | tests and fuzzing with assertions on |
| `dynamic_analysis_fixed` | MUST | met | crashes found are fixed with a test; failing monkey seeds replayed (`graines-singe.txt`) |

The first criterion of the official list (`description_good`) and the 66 others of the "passing" level are all in this table; `verifier-communaute.py` checks that none is missing.
