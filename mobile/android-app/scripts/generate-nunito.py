"""Regenerate Android's static weights from the shared web font with fonttools."""
from pathlib import Path

from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

project = Path(__file__).resolve().parents[1]
source = project.parents[1] / "src/main/resources/webapp/assets/fonts/nunito.ttf"
target = project / "app/src/main/res/font"
target.mkdir(exist_ok=True)
for weight in (500, 650, 750, 850, 900):
    font = TTFont(source, recalcTimestamp=False)
    instantiateVariableFont(font, {"wght": weight}, inplace=True)
    # Give each instance a unique name even in caches keyed by PostScript name.
    for record in font["name"].names:
        value = {2: f"Weight {weight}", 4: f"Nunito {weight}", 6: f"Nunito-{weight}",
                 17: f"Weight {weight}"}.get(record.nameID)
        if value:
            record.string = value.encode(record.getEncoding())
    font.save(target / f"nunito_{weight}.ttf")
