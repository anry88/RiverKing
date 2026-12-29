# RIV-36 · Иконки приманок и садка

![Игровые иконки](inventory.png)

## Файлы и подключение

Серверная сборка включает доступные Telegram-боту ресурсы `webapp/assets/baits/<code>.png` и `webapp/assets/keepnet/<category>.png`. Это прозрачные PNG 1024 × 1024. Исходные PNG лежат в тех же подкаталогах внутри `assets/originals/` и исключены из серверной сборки. Для приманки ключом служит `code` из каталога, для категории садка — `category` из ответа `GET /api/keepnet/inventory`. Название и язык игрока на выбор изображения не влияют.

- Mini App и браузер получают WebP 144 × 144 через `getLureIcon(lure)`, `getKeepnetIcon(category)` и общий загрузчик. При отсутствии кода приманки остаётся прежний поиск по названию.
- Android использует файлы `baits/<code>.webp` и `keepnet/<category>.webp` из `mobile/android-app/app/src/main/assets/`, 1024 × 1024, качество 80. Текущая приманка в сцене ловли использует поле `code`, когда оно доступно.
- Новые экраны садка и мастерской, а также представление в командах бота относятся к RIV-37. Рыбы в иконках обозначают категории целиком. Камыш и зелёная рябь означают пресную воду, синяя волна — море. Размер и группу следует подписывать в интерфейсе.

При замене исходника экспортируйте квадратный прозрачный PNG с палитрой до 256 цветов, пересоберите WebP через `mobile/android-app/convert_assets.py` и [обновите веб-ресурсы](../web-art.md). Команда `python3 scripts/generate-web-content-art.py --check` сверяет наличие изображений с серверным каталогом и проверяет веб-манифест.

## Генерация

Использован встроенный ImageGen с прозрачным фоном, один запрос на каждый код. Ниже приведены шаблоны с подстановкой `{subject}` из таблиц. Референсы из `src/main/resources/webapp/assets/` в порядке прикрепления — `baits/royal_shrimp.png`, `fish/moon_wrasse.png` (Heron Island), `fish/okun.png` (Пруд), `fish/kubera.png` (контур).

## Приманки

Make ONE square 1024x1024 fully transparent PNG inventory sprite, a new RiverKing game illustration of ONLY this subject: {subject}. Match the FIRST reference (legacy prawn bait) for the icon style, bold warm dark locally colored outline, big clear forms, simplified matte hand painted shading with 2-3 broad tones, cream directional highlights from upper left. Other references Heron moon wrasse, Pond perch, Cubera are only for brushwork and natural anatomy if relevant. Do not depict the reference subjects. Centered compact silhouette fills 84% of square, entirely visible with breathing room. Must read beautifully at 48px against dark navy and pale parchment UI. No scenery, background, drop shadow, ground plane, stars, sparkles, frame, badge, hooks, faces, writing, letters, numerals or watermark. No 3D or photorealism. No white sticker border. True alpha.

| Код | {subject} |
| --- | --- |
| `sweet_corn` | Кукуруза — Три золотистых зерна с белыми кончиками |
| `earthworm` | Дождевой червь — Розово-бурая петля с заметным светлым пояском |
| `mussel_meat` | Мясо мидии — Оранжевая складчатая мякоть на синей створке |
| `cut_fish` | Рыбная нарезка — Три коротких треугольника розового филе с серебристым краем |
| `fish_boilies` | Рыбные бойлы — Два охристых шарика и один в разрезе с крупинками |
| `krill_boilies` | Крилевые бойлы — Коралловые шарики с тёмно-красной крошкой |
| `fishmeal_dough` | Тесто с рыбной мукой — Светлый комочек с оборванным краем и россыпью крошек |
| `spirulina_pellets` | Гранулы со спирулиной — Короткие матовые тёмно-зелёные цилиндры |
| `halibut_pellets` | Палтусовый пеллетс — Толстые коричневые цилиндры с осевым отверстием |
| `fermented_fish_bait` | Ферментированная рыбная паста — Приплюснутый комок тёмно-рыжей пасты с вмятиной от пальца и золотистыми крупинками |
| `maggot` | Опарыш — Три короткие кремовые личинки с узкими концами |
| `caddisfly_larva` | Личинка ручейника — Зеленоватая личинка с бурой головой у домика из песчинок |
| `leech` | Пиявка — Плоская оливковая лента с округлыми концами и присоской |
| `amphipod` | Мормыш — Два полупрозрачных серо-зелёных рачка, согнутых запятой |
| `crayfish` | Речной рак — Буро-зелёный рак с двумя клешнями и веером хвоста |
| `live_minnow` | Живец — Целая серебряная рыбка с выгнутой спиной в капле воды |
| `marine_shrimp` | Морская креветка — Изогнутая светлая креветка с длинными усиками |
| `krill` | Криль — Россыпь крошечных розовых рачков с чёрными глазками |
| `ragworm` | Морской червь (нереис) — Красно-зелёный сегментированный червь с бахромой щетинок |
| `crab_meat` | Мясо краба — Белые волокна у надломленной оранжевой клешни |
| `scallop_meat` | Мясо гребешка — Белый медальон в ребристой веерной раковине |
| `squid_strips` | Полоски кальмара — Две молочно-белые ленты с лиловыми крапинками |
| `sardine` | Сардина — Короткая серебристая рыбка с синим верхом и рядом точек |
| `herring_chunks` | Кусочки сельди — Серебристые ломтики с бледно-розовой серединой |
| `mackerel_chunks` | Кусочки скумбрии — Толстые срезы с волнистыми сине-зелёными полосами на коже |
| `eel_strips` | Полоски угря — Одна длинная дуга, тёмная снаружи и кремовая изнутри |
| `ballyhoo` | Полурыл — Серебристая узкая рыбка с выступающей красноватой нижней челюстью |
| `octopus_tentacles` | Щупальца осьминога — Завиток лилового щупальца с двумя рядами светлых присосок |

## Категории садка

Make ONE square 1024x1024 fully transparent PNG inventory sprite, a new RiverKing game illustration of ONLY this subject: {subject}. Match the line and matte painting in the Heron Island wrasse, Pond perch and Cubera reference fish. First image is the outline legibility example only. Calm left-facing profile fish, simple small round eye with one glint, relaxed closed mouth. No individual scale grid. Centered compact silhouette fills 84% of square, entirely visible with breathing room. Must read beautifully at 48px against dark navy and pale parchment UI. No scenery, background, drop shadow, ground plane, stars, sparkles, frame, badge, hooks, faces, writing, letters, numerals or watermark. No 3D or photorealism. No white sticker border. True alpha.

| Код | {subject} |
| --- | --- |
| `fresh_peaceful_small` | Keepnet category emblem. One small slender silver roach with red-orange fins and green back above a short curved jade-green ripple with two green reed blades behind the tail. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `fresh_peaceful_medium` | Keepnet category emblem. One medium round bronze crucian carp with a high domed back above a short curved jade-green ripple with two green reed blades behind the tail. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `fresh_peaceful_large` | Keepnet category emblem. One large plump golden common carp with two tiny barbels and thick lips above a short curved jade-green ripple with two green reed blades behind the tail. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `fresh_predator_small` | Keepnet category emblem. One small striped olive perch with an erect spiny dorsal and orange fins above a short curved jade-green ripple with two green reed blades behind the tail. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `fresh_predator_medium` | Keepnet category emblem. One medium brown trout with dark and red spots and a warm amber flank above a short curved jade-green ripple with two green reed blades behind the tail. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `fresh_predator_large` | Keepnet category emblem. One large long olive northern pike with cream spots, long flat duckbill jaw and far rear dorsal above a short curved jade-green ripple with two green reed blades behind the tail. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `salt_peaceful_small` | Keepnet category emblem. One small orange and white banded clownfish with rounded black-edged fins above a short curling ocean blue breaking wave with white foam tips under its belly. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `salt_peaceful_medium` | Keepnet category emblem. One medium silver flying fish with large outstretched winglike blue pectoral fin above a short curling ocean blue breaking wave with white foam tips under its belly. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `salt_peaceful_large` | Keepnet category emblem. One large turquoise parrotfish with coral and yellow accents and a blunt beak above a short curling ocean blue breaking wave with white foam tips under its belly. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `salt_predator_small` | Keepnet category emblem. One small short ochre mottled goby with wide head and two dorsal fins above a short curling ocean blue breaking wave with white foam tips under its belly. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `salt_predator_medium` | Keepnet category emblem. One medium streamlined Atlantic mackerel with wavy dark bars on a teal back and forked tail above a short curling ocean blue breaking wave with white foam tips under its belly. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |
| `salt_predator_large` | Keepnet category emblem. One large powerful blacktip reef shark with triangular black-tipped fins and clean ivory belly above a short curling ocean blue breaking wave with white foam tips under its belly. Keep the little water motif tucked close below the fish as a bold simple accent, transparent elsewhere. Fish is the hero; angle its nose slightly upwards. |

## RIV-100 · Паста на крючке

Для `fermented_fish_bait` использован отдельный запрос в ImageGen. Первым референсом служила прежняя иконка из коммита `7d743d0`, остальные четыре перечислены выше.

Edit the first reference icon for the RiverKing fishing game. Completely remove the jar and everything but its reddish orange contents. Create ONE single, hook-sized, compact hand-pinched nugget of thick rust-orange fermented fish paste alone floating centrally on transparent alpha. A slightly irregular squat oval lump, solid enough to stay on a fishing hook, rounded uneven ends, with a shallow curved thumb press on its upper surface and a short soft pulled edge. A few tiny golden fishmeal flecks embedded in a thick terracotta paste surface. No spiral or swirl, no peak, no drips, no separate crumbs. No packaging, jar, glass, lid, dish, utensils, hook, hands, text, characters, fish, glow, ground, shadows or scenery. Match the palette of the paste inside the first reference and the light direction, painted matte two or three broad tones, warm highlights and strong dark brown contour of the second (shrimp bait) icon. Heron wrasse, Pond perch and Cubera are RiverKing brushwork references only. Keep a chunky, clearly readable silhouette at 32px. Square 1024x1024 image, subject centered filling about 78% of width. Transparent background, no white sticker border.
