# RiverKing web artwork

The ordinary browser and Telegram Mini App use the same web assets. Original PNGs
and existing URLs remain available to older clients; Android, bot artwork and
operator-provided event images are separate.

- Use `scripts/generate-web-startup-art.py` for first-screen artwork. These WebP
  files keep the startup path small and preserve the full rod sprite canvas.
- Use `scripts/generate-web-content-art.py` for thumbnails and fish detail
  images. It emits a content-versioned directory: do not edit files in place
  under an existing version. Thumbnail lists defer authenticated requests
  until items approach the viewport. Hook/catch detail uses its own size.
- Both generators require `cwebp` to regenerate. After changing a source PNG,
  commit the generated variants, updated manifest and shared script together;
  bump the shared script URL in `index.html` when shipping a changed manifest.
  Both `--check` commands work without an encoder and are run by CI.

## Fishing scenes

- Use [Pond](../src/main/resources/webapp/assets/backgrounds/pond.png) for warm
  light, [River](../src/main/resources/webapp/assets/backgrounds/river.png) for
  neutral greens, and [Fjord](../src/main/resources/webapp/assets/backgrounds/fjord.png)
  for cool shadows. Paint broad ripples and soften distant detail. Keep the
  geography, waterline and open water in the existing cast zone recognizable
  in landscape and in the center crop on phones.
- Use the [red and ivory bobber](../src/main/resources/webapp/assets/menu/bobber.png)
  as the reference. Its dark contour and light belly help it read on pale and dark
  water. Check the sprite at 32 CSS pixels in the Mini App and when clipped at
  the waterline. Keep the square transparent canvas and center of the sprite so
  it aligns with the line and rig.
- Save working images in `assets/originals/backgrounds/` or
  `assets/originals/menu/`. Export an opaque RGB PNG with the location's
  existing aspect ratio to `assets/backgrounds/` and a 1024 × 1024 RGBA PNG
  to `assets/menu/bobber.png`. Regenerate both web bundles and the Android
  WebP files in `mobile/android-app/app/src/main/assets/`. Check event
  locations with their configured images because an uploaded event image
  takes precedence over the bundled background.
