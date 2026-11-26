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
- Counters and seen post IDs persist with their **local date**; the date is compared on every
  read, so counters reset after local midnight without timers.
- At the quota the gate drops all remaining items **including pagination cursors** (refresh
  cannot bypass it; the count persists) and shows an end card:
  - **Home**: animated checkmark plus animated "You've reached the end" the first time each day
    (the played date is persisted), the static message afterwards, while X's native
    "Who to follow" modules stay visible below the truncation point.
  - **Search**: a text-only "You've reached the end" card (no animation, checkmark, or
    suggestions).

### Porn-trigger filter

- Before display, every post's text and media (image URLs; GIF/video MP4 variants, including
  reposted/quoted media) is queued for asynchronous scanning as items load, with a small
  concurrency cap (2), ~8 s network timeouts, and bounded retry backoff.
- Each model answers the decision question
  *"Could this be a porn trigger (explicit, nude or sexually suggestive)?"*:
  - `gemini-decision-1` via the Gemini Decisions API (`POST /v1beta/decisions`), reading the
    native probability from `answers.porn.noul`.
  - Fallback on error/timeout/429/5xx, and video/GIF scanning:
    `@cf/cloudflare/clef` / `@cf/cloudflare/clef-omni` via the Workers AI REST endpoint
    (`/accounts/{id}/ai/run/@cf/...`) with the same question schema.
- The **raw P(yes)** is cached persistently per post id and per media URL, so threshold changes
  never trigger rescans.
- A post is hidden when its cached P(yes) is at/above the threshold, while unscanned, or while a
  scan keeps failing (fail closed) — by setting X's own blurred-media interstitial on the post's
  model (no preview, no autoplay). X's native "View" action on the interstitial reveals the post
  for the current surface.

## Settings

Both patches are opt-in and off by default. Settings live under *Piko Settings* inside the app:

- **Timeline → Daily home post quota / Daily search post quota** — whole numbers `0`–`2000`
  (`0` = off), validated in-app.
- **Content → Porn-trigger filter** — enable toggle, hide threshold (0.05 … 0.50, default
  0.10), and a credentials screen.
- **Content → Porn filter credentials** — Google AI Studio API key, Cloudflare API token and
  Cloudflare account ID. These are stored **encrypted** (AES-256-GCM under an Android Keystore
  key; only ciphertext touches disk), never logged, and never built into the APK/.mpp.
- The credentials screen states the disclosure: **scanned post text and media are sent to Google
  (Gemini API) and/or Cloudflare (Workers AI) for classification.**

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

## Patch an APK and install

With the [Morphe desktop CLI](https://github.com/MorpheApp/morphe-desktop):

```bash
java -jar morphe-desktop.jar patch \
  -p patches/build/libs/patches-<version>.mpp \
  --keystore Morphe.keystore \
  --exclusive \
  -e "NewX: Remove ads" -e "NewX: Unlock downloads" ... \
  -e "NewX: Daily post quota" \
  -e "NewX: Porn-trigger filter" \
  --striplibs=arm64-v8a --force \
  -o twitter-patched.apk \
  -- twitter-12.41.0.apkm
```

(If the CLI's internal signer rejects your keystore, pass `--unsigned` and sign with
`zipalign` + `apksigner`.) Install the signed APK on a device (ARM: the X APKM ships
`arm64-v8a`/`armeabi-v7a` only) or through [Morphe Manager](https://github.com/MorpheApp).

A prebuilt bundle and a fully patched, signed APK built from the 12.41.0-prod.01 APKM are
attached to this repository's release. The APKM's splits contain no x86/x86_64 native
libraries, so neither the patched nor the stock app can run on x86 emulators.

## Verification status

- `:patches:test`, `:patches:lintNewxResolvers`, `:patches:checkExtensionDescriptors`,
  `:patches:checkStringResources` all pass with the new patches.
- Patching a clean 12.41.0-prod.01 APKM with the built `.mpp` reports all 52 selected NewX
  patches **Applied**, including both new ones, with zero failures.
- On a Run.Cloud Android (x86_64) emulator the patched app installs and its extension
  initializes (the NewX crash handler posted its `piko_newx_crash` notification), but the app
  cannot render because X's ARM-only Yoga native libraries are absent on x86 — the same is true
  of the unpatched APK (verified from the split contents). Timeline-level runtime verification
  additionally requires an X account login, which this environment does not have.

See the release notes for the full pass/fail/not-tested table, assumptions, and limitations.

## License

GPL-3.0, matching upstream Piko.
