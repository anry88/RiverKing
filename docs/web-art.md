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
