# NewX Daily Post Quota & Porn-Trigger Filter (Morphe patches)

Two opt-in Morphe patches for X/Twitter (`com.twitter.android` 12.41.0-prod.01) built on top of
the [Piko `x-lite`](https://github.com/crimera/piko/tree/x-lite) patch set (the basis of the
[crimera/piko-newx](https://github.com/crimera/piko-newx) v3.75.0 bundle):

- **NewX: Daily post quota** — limits how many unique posts Home (For You and Following share one
  counter) and Search (its own counter) show per local day. `0` disables a surface.
- **NewX: Porn-trigger filter** — hides posts with porn triggers behind X's native
  blurred-media interstitial, classified by `gemini-decision-1` (Google AI Studio) with
  `@cf/cloudflare/clef` as fallback; videos/GIFs go to `@cf/cloudflare/clef-omni`.

All behavioral logic lives in the extension (`app.morphe.extension.newx.timeline` /
`...pornfilter`); the patches are thin hooks plus patch-time-resolved model bridges, following
the repository's AGENTS.md methodology.

## What the patches do

### Daily post quota

- Counts each unique post once, when it is committed to the rendered list (after all
  keyword/verified-type/AI-source filtering, so filter-hidden posts never count, and
  porn-filter-hidden posts are skipped too).
- The surface is derived from the timeline type model's **enum constant name**
  (`java.lang.Enum.name()`, which is final and cannot be shadowed by an app-side `toString()`
  override): `FOR_YOU` / `FOLLOWING` / `RANKED_FOLLOWING` map to the home counter, `SEARCH_*`
  to the search counter; profiles, lists, bookmarks and everything else are left untouched.
- Counters and seen post IDs persist with their **local date**; the date is compared on every
  read, so counters reset after local midnight without timers.
- At the quota the gate drops all remaining items **including pagination cursors** (refresh
  cannot bypass it; the count persists) and shows an end card:
  - **Home**: animated checkmark plus animated "You've reached the end" the first time each day
    (the played date is persisted), the static message afterwards.
  - **Search**: a text-only "You've reached the end" card (no animation, checkmark, or
    suggestions).
- Truncation returns a **contiguous `subList` prefix** of X's kotlinx immutable list, so the
  stored field keeps its runtime type (plain `java.util` wrappers are not assignable to it).

### Porn-trigger filter

Before display, every post's text, its quoted/reposted post's text, and media (image URLs;
GIF/video MP4 variants, including reposted/quoted media) are queued for asynchronous scanning
as items load, with a small concurrency cap (2), ~8 s network timeouts, and bounded retry
backoff.

Each scan answers **four focused yes/no questions** and takes the **maximum** probability, so
any one dimension fires while unrelated content stays at its baseline:

1. `explicit` — explicit sexual activity, including drawn/animated/AI-generated forms;
2. `nudity` — nudity or partial nudity;
3. `suggestive` — sexual posing, sexualized lingerie, sexual innuendo or explicit language,
   fetish material (ordinary swimwear, fitness, sports, medical, or educational contexts
   explicitly excluded);
4. `promo` — promoting or linking adult content (OnlyFans/Fansly, adult sites, escorting,
   selling or requesting explicit media).

- Text/images go to `gemini-decision-1` via the Gemini Decisions API
  (`POST /v1beta/decisions`); on error/timeout/429/5xx (and for video/GIF scanning) the
  request falls back to `@cf/cloudflare/clef` / `@cf/cloudflare/clef-omni` via the Workers AI
  REST endpoint with the same question schema. Live calibration against clef: unrelated
  content answers ≤ ~0.09 on every question; explicit, suggestive, and promotional content
  answer well above 0.2 — which is why the default threshold is 0.10 and the strictest
  offered threshold is 0.05.
- **Deterministic offline pre-filter**: unambiguous triggers (adult-site links, explicit
  solicitation slang, `#nsfw`-style markers, sexual emoji signaling like 🍆+💦) are matched
  locally with word boundaries and hidden instantly, without any network call. Words that
  merely contain a trigger as a substring ("Essex", "xxxHolic", "sextet") never match.
- The **raw max-question P(yes)** is cached persistently per post id and per media URL
  (cache blob `blob_v2`), so threshold changes never trigger rescans. Verdicts from the old
  single-question v1 cache are discarded automatically.
- A post is hidden when its cached P(yes) is at/above the threshold, when it hits the local
  pre-filter, while unscanned, or while a scan keeps failing (fail closed) — by setting X's
  own blurred-media interstitial on the post's model (no preview, no autoplay). X's native
  "View" action on the interstitial reveals the post for the current surface. Only
  interstitials this filter set are ever cleared: a clean verdict unblurs the post on the
  next timeline pass, while X's own sensitive-media gating is left untouched.

## Settings

Both patches are opt-in and off by default. Settings live under *Piko Settings* inside the app:

- **Timeline → Daily home post quota / Daily search post quota** — whole numbers `0`–`2000`
  (`0` = off), validated in-app.
- **Content → Porn-trigger filter** — enable toggle, hide threshold (0.05 … 0.20, default
  0.10), and a credentials screen.
- **Content → Porn filter credentials** — Google AI Studio API key, Cloudflare API token and
  Cloudflare account ID. These are stored **encrypted** (AES-256-GCM under an Android Keystore
  key; only ciphertext touches disk), never logged, and never built into the APK/.mpp.
- The credentials screen states the disclosure: **scanned post text and media are sent to
  Google (Gemini API) and/or Cloudflare (Workers AI) for classification.**

## Build

Requires JDK 21, the Android SDK (platform 35/36), and Gradle (wrapper included). Morphe
registry dependencies resolve from GitHub Packages (set `GITHUB_ACTOR`/`GITHUB_TOKEN`) — see
`settings.gradle.kts`.

```bash
GITHUB_ACTOR=<user> GITHUB_TOKEN=<token> ANDROID_HOME=<sdk> ./gradlew :patches:buildAndroid
# -> patches/build/libs/patches-<version>.mpp
```

Validate before building a release bundle: `./gradlew :patches:test :patches:lintNewxResolvers
:patches:checkExtensionDescriptors :patches:checkStringResources`.

## CI builds (patched APK, ready to install)

The `build-apk.yml` workflow (runs on pull requests against `main`/`dev` and via manual
dispatch) builds the `.mpp`, fetches the stock 12.41.0-prod.01 APKM from APKMirror
(pinned by size + sha256), patches it with the Morphe CLI (unsigned) and signs it with a
fresh CI keystore, installs and launches it on an x86_64 emulator to confirm the extension
initializes, and attaches everything to a prerelease (`build-*` tags):

- `twitter-patched.apk` — install-ready, ARM (arm64-v8a) build. **Uninstall any previous
  build first** (the CI keystore differs from earlier builds), then sign in and enable
  *Piko Settings → Timeline → Daily post quota* and *Content → Porn-trigger filter*.
- `patches-*.mpp` — the patch bundle for use with the Morphe desktop CLI.
- `patching-result.json`, `patch-log.txt`, `emulator-report.txt`, `emulator-screen.png` —
  verification evidence (applied patches, install/launch/extension-init logcat).

The emulator check is install/launch/extension-init only: X ships ARM-only native
libraries, so its UI cannot render on x86_64 — the same is true of the stock app. Full
timeline verification (quota end cards, porn-filter blurring, surface classification) needs
a real ARM device with an X login.

## Verification status

- `:patches:test`, `:patches:lintNewxResolvers`, `:patches:checkExtensionDescriptors`,
  `:patches:checkStringResources` run in CI before every bundle build.
- Host-side logic tests of the deterministic pre-filter pass 38/38 cases, including
  false-positive probes ("Essex", "xxxHolic", "sextet", eggplant-parm recipes, "only fans of
  jazz" phrasing) and true-positive probes (OnlyFans/Fansly promotion, adult-site links,
  solicitation slang, sexual emoji combinations).
- The multi-question decision request/answer parsing was exercised live through the real
  `PornFilterHttp` code path against `@cf/cloudflare/clef` (text) and
  `@cf/cloudflare/clef-omni` (typed image blocks): unrelated content 0.03–0.05, explicit
  content 0.97, suggestive text with quoted-post context 0.91.
- The Gemini Decisions API is blocked from the sandbox's region, so the multi-question
  request against `gemini-decision-1` could not be re-verified from here; it uses exactly
  the request/answer shape that was live-verified for the single-question variant
  (`questions` map → `answers.<id>.noul`), and any rejection falls back to clef per design.
- Patch-time resolution of the new bridges is exercised by the CI patch run against the
  stock APKM: the interstitial read bridge uses the already-required field; the
  canonical-post text bridge is resolved leniently (quoted-text scanning silently stays off
  if the label is absent) so it can never break the required media/interstitial paths.
- Timeline-level runtime behavior (quota counting, end cards, blur/unblur, surface
  classification) still needs on-device verification with an X login; the gate logs the
  observed timeline type names once each (`NewXTimelineGates` tag) to make mismatches
  diagnosable from logcat.

## License

GPL-3.0, matching upstream Piko.
