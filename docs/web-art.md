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

- Use [Heron Island](../src/main/resources/webapp/assets/backgrounds/heron_island.png)
  as the style reference for every standard and event location. Attach that
  image to every generation request. Match its hand-painted 2D finish, broad
  ripples, soft light, simplified distant shapes and detail concentrated around
  recognizable landmarks. Use images of the actual location to establish its
  geography, vegetation and landmarks. For local light and color, also refer
  to [Pond](../src/main/resources/webapp/assets/backgrounds/pond.png),
  [River](../src/main/resources/webapp/assets/backgrounds/river.png) or
  [Fjord](../src/main/resources/webapp/assets/backgrounds/fjord.png).
- In generation prompts, exclude photorealism, photographic textures, harsh
  HDR light and 3D rendering. Give the waterline and casting zone clear space
  in the landscape and the phone crop. Compare the candidate with Heron Island
  at phone size before approval. Check that the brushwork and contrast match,
  the landmarks remain recognizable and the full cast zone lies on open water.
  See the [Heron Island generation prompt](events/2027-01-heron-island/background-prompt.txt).
- Use the [red and ivory bobber](../src/main/resources/webapp/assets/menu/bobber.png)
  as the reference. Its dark contour and light belly help it read on pale and dark
  water. Check the sprite at 32 CSS pixels in the Mini App and when clipped at
  the waterline. Keep the square transparent canvas and center of the sprite so
  it aligns with the line and rig.
- Match rod materials to that same painted finish. Use
  [Spark](../src/main/resources/webapp/assets/rods/yellow_rod.png) as the
  reference for broad cork texture, muted metal and a readable shaft accent.
  For a repaint, retain the 1536 × 1024 canvas and the existing alpha
  silhouette. The reel spool, guide openings, tip and butt align with the
  shared rod coordinates in the web and Android scenes. Export the painted
  PNG to `assets/rods/`, record its source under `assets/originals/rods/`,
  and confirm that the line passes through the guides in the scene.
- Save working images in `assets/originals/backgrounds/` or
  `assets/originals/menu/`. Export an opaque RGB PNG with the location's
  existing aspect ratio to `assets/backgrounds/` and a 1024 × 1024 RGBA PNG
  to `assets/menu/bobber.png`. Regenerate both web bundles and the Android
  WebP files in `mobile/android-app/app/src/main/assets/`. Check event
  locations with their configured images because an uploaded event image
  takes precedence over the bundled background.

## Fish illustrations

- Use the Heron Island fish set as the style reference for the whole catalog.
  Attach one or more references to each generation request. Use the
  [moon wrasse](../src/main/resources/webapp/assets/fish/moon_wrasse.png) for
  a long silhouette and bright markings, the
  [porcupinefish](../src/main/resources/webapp/assets/fish/longspine_porcupinefish.png)
  for a rounded body and spines, the
  [red emperor](../src/main/resources/webapp/assets/fish/red_emperor_snapper.png)
  for scales and fins, and the
  [hammerhead](../src/main/resources/webapp/assets/fish/great_hammerhead.png)
  for shapes that need a slight turn to read clearly. See the
  [fish generation prompts](events/2027-01-heron-island/fish-prompts.txt).
- Paint the full fish facing left on a transparent square canvas. Use a clean
  dark contour, soft painted shading and a few well-placed scale or fin
  details. Keep each species recognizable by its proportions, fins and
  markings. Exclude photographic textures, 3D rendering, scenery and cast
  shadows. Keep one illustration per species and preserve fish IDs and asset
  keys when repainting existing artwork.
- Compare each repaint with the reference at catalog thumbnail size and on a
  full catch card. Export a 1024 × 1024 RGBA gameplay PNG, keep the working
  original, and regenerate the web and Android WebP variants. Verify the same
  species appears in the Mini App, Android catalog and Telegram catch card.
