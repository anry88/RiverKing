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
  [rebuild the game bundle](web-build.md) so the index loads the new version.
  Both `--check` commands work without an encoder and are run by CI.

## Fishing scenes

- Attach [Heron Island](../src/main/resources/webapp/assets/backgrounds/heron_island.png)
  and at least one early scene to every standard or event scene request.
  Heron sets the brushwork, broad ripples and separation of land and water.
  Use [Pond](../src/main/resources/webapp/assets/backgrounds/pond.png) for warm
  reflections, [Swamp](../src/main/resources/webapp/assets/backgrounds/swamp.png)
  for mist and muted greens, [Mountain River](../src/main/resources/webapp/assets/backgrounds/mountain_river.png)
  for rocks and layered ridges, and [Reservoir](../src/main/resources/webapp/assets/backgrounds/reservoir.png)
  for cool open water and distant structures. Preserve each place's light,
  palette and shoreline. Use real site images for geography. Simplify distant
  shapes, concentrate detail around landmarks and keep the water quiet.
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

The [RIV-74 inventory and repaint plan](riv-74.md) lists the approved style
references, the first 25 replacements and the remaining species by group.
Use [Cubera](../src/main/resources/webapp/assets/fish/kubera.png) as the line
weight reference. Apply a thin, continuous, locally tinted dark contour to
the body and fin edges. It should separate the silhouette from both pale and
dark water at 96 CSS pixels without a heavy black rim or a white halo. Keep
inner strokes lighter. Attach Cubera alongside the Heron and early references
when matching the new outline. Use the old artwork only for species shape and
markings. Check fine features such as paired barbels against the species
anatomy and ensure they remain distinct at phone size.

- Attach a Heron Island fish and an early fish to each fish request. Use the
  [moon wrasse](../src/main/resources/webapp/assets/fish/moon_wrasse.png) for
  a long silhouette and bright markings, the
  [porcupinefish](../src/main/resources/webapp/assets/fish/longspine_porcupinefish.png)
  for a rounded body and spines, the
  [red emperor](../src/main/resources/webapp/assets/fish/red_emperor_snapper.png)
  for scales and fins, and the
  [hammerhead](../src/main/resources/webapp/assets/fish/great_hammerhead.png)
  for shapes that need a slight turn to read clearly. See the
  [fish generation prompts](events/2027-01-heron-island/fish-prompts.txt).
- For the early reference, use [Pond perch](../src/main/resources/webapp/assets/fish/okun.png)
  for the eye and calm profile, [Swamp crucian carp](../src/main/resources/webapp/assets/fish/karas.png)
  for earthy hues, [Mountain River trout](../src/main/resources/webapp/assets/fish/forel_ruchevaya.png)
  for subtle markings or [Reservoir zander](../src/main/resources/webapp/assets/fish/sudak.png)
  for a predatory silhouette. When repainting, label the old sprite as a
  reference for anatomy and markings only.
- Keep the same natural expression for all rarities. Show a predator through
  its jaw shape, fins and proportions. Use a relaxed mouth, a small round eye
  and a single soft glint. Where a tooth identifies the species, show it
  discreetly. Reject a threatening grin, staring eyes, deep skin folds or a
  cartoon smile. Use two or three broad matte tones, a lighter belly and a
  few brushed scale accents. Avoid chrome highlights, a dark grid around every
  scale, flat neon fills and photo textures. Keep dark fish legible on dark
  water. Preserve the local colors of each species.
- For koi, let the pigment follow the curve of the body. Vary the size,
  height and edges of flank patches. Avoid stamped circles, regular waves,
  flame motifs and repeated diagonal brush marks. A Tancho crown is a
  deliberate round marking. Paint overlapping scales flush with the body,
  tapering towards the tail, with subtle relief across light and dark patches.
  On smooth Doitsu fish, keep the low dorsal row and brushed skin texture.
  Avoid raised plate-like scales and featureless gradients.
- Paint the full fish facing left on a transparent square canvas. Use a clean
  dark contour, soft painted shading and a few well-placed scale or fin
  details. Keep each species recognizable by its proportions, fins and
  markings. Exclude photographic textures, 3D rendering, scenery and cast
  shadows. Keep one illustration per species and preserve fish IDs and asset
  keys when repainting existing artwork.
- Center wide fish on a square transparent canvas by adding equal padding
  above and below. Preserve the proportions of the entire fish, including
  the tail and barbels. Save the square source and export a 1024 × 1024
  RGBA PNG. Check for clear margins on all four sides.
- Compare old and new art beside both references at 96 CSS pixels in the catalog
  and on a full catch card. At small size check species and silhouette. At full
  size check the eye, jaw, contour, fin rays and light on the flank. If the first
  thing that stands out is a grimace or a metallic surface, repaint before
  approval. Export a 1024 × 1024 RGBA gameplay PNG, keep the working
  original, and regenerate the web and Android WebP variants. Verify the same
  species appears in the Mini App, Android catalog and Telegram catch card.
