# Русские названия рыб

В русском каталоге ставьте название рыбы первым, а описательное прилагательное
после него. Примеры: «Скумбрия японская», «Лосось атлантический», «Сиган
золотистый», «Акула-молот гигантская». Используйте этот порядок в новой записи
каталога, манифесте и подписи карточки улова.

Сохраняйте устойчивые названия и имена собственные, например «Морской конёк»,
«Скат Фалькнера», «Тетра чёрный неон» и «Карп кои (Кохаку)».
Составное название рыбы пишите целиком перед определением.

[Общий словарь](../shared/fish-catalog/fish-names-ru.json) связывает прежние
варианты с утверждёнными подписями. Бот, веб-клиент и Android используют его при
показе подписей. При правке существующей подписи сохраните ID
рыбы, ключ каталога и путь к её изображению. Эти значения связывают рыбу с
историей уловов, коллекциями, заданиями и таблицами результатов.

## Кои

Для обычных и событийных кои используйте [каталог Японской ассоциации
производителей нисикигои (JNPA)](https://jnpa.info/en/nishikigoi/varieties/).

1. До добавления рыбы найдите подходящую разновидность по описанию и фотографии.
   Откройте раздел и сверьте заголовок конкретной разновидности. Проверьте по таблице,
   есть ли такой кои в игре. Если совпадения в каталоге нет, выберите другую
   разновидность из каталога.
2. В английской подписи сохраните регистр, слитное написание и дефисы заголовка
   JNPA. В русской передайте то же название кириллицей с теми же дефисами.
   Например, `Koi (Hariwake-ogon)` и `Карп кои (Харивакэ-огон)`. Длинные плавники
   этой рыбы видны на рисунке. Слово Hirenaga в заголовок JNPA не входит.
3. Добавьте в таблицу обе подписи, ссылку на раздел JNPA и ключ рисунка.
   Для переименований сохраняйте исходные ключи базы и файлов. Обновите общий
   словарь, английскую подпись бота, Mini App и привязки Android.

В таблице указана часть подписи внутри скобок. Русская транскрипция принята в RiverKing.

| Название JNPA | По-русски | Ключ рисунка |
|---|---|---|
| [Kohaku](https://jnpa.info/en/nishikigoi/varieties/type/kohaku/) | Кохаку | `koi_kohaku` |
| [Taisho-sanshoku](https://jnpa.info/en/nishikigoi/varieties/type/taisho-sanshoku/) | Тайсё-сансёку | `koi_taisho_sanke` |
| [Showa-sanshoku](https://jnpa.info/en/nishikigoi/varieties/type/showa-sanshoku/) | Сёва-сансёку | `koi_showa_sanshoku` |
| [Shiroutsuri](https://jnpa.info/en/nishikigoi/varieties/type/shiroutsuri/) | Сироуцури | `koi_utsurimono` |
| [Shiro-bekko](https://jnpa.info/en/nishikigoi/varieties/type/bekko/) | Сиро-бэкко | `koi_bekko` |
| [Tancho](https://jnpa.info/en/nishikigoi/varieties/type/tancho/) | Тантё | `koi_tancho` |
| [Asagi](https://jnpa.info/en/nishikigoi/varieties/type/asagi/) | Асаги | `koi_asagi` |
| [Shusui](https://jnpa.info/en/nishikigoi/varieties/type/shusui/) | Сюсуй | `koi_shusui` |
| [Budo-goromo](https://jnpa.info/en/nishikigoi/varieties/type/koromo/) | Будо-горомо | `koi_koromo` |
| [Ginrin-kohaku](https://jnpa.info/en/nishikigoi/varieties/type/a-ginrin/) | Гинрин-кохаку | `koi_kinginrin` |
| [Chagoi](https://jnpa.info/en/nishikigoi/varieties/type/muji/) | Тягои | `koi_kawarimono` |
| [Yamabuki-ogon](https://jnpa.info/en/nishikigoi/varieties/type/hikari-muji/) | Ямабуки-огон | `koi_ogon` |
| [Yamatonishiki](https://jnpa.info/en/nishikigoi/varieties/type/hikari-moyo/) | Яматонисики | `koi_hikari_moyomono` |
| [Goshiki](https://jnpa.info/en/nishikigoi/varieties/type/goshiki/) | Госики | `koi_goshiki` |
| [Kumonryu](https://jnpa.info/en/nishikigoi/varieties/type/kumonryu/) | Кумонрю | `koi_kumonryu` |
| [Doitsu-kohaku](https://jnpa.info/en/nishikigoi/varieties/type/doitsugoi/) | Дойцу-кохаку | `koi_doitsu` |
| [Kujaku](https://jnpa.info/en/nishikigoi/varieties/type/kujaku/) | Кудзяку | `koi_kujaku` |
| [Ochiba-shigure](https://jnpa.info/en/nishikigoi/varieties/type/kawarigoi/) | Отиба-сигурэ | `koi_ochiba_shigure` |
| [Midori-goi](https://jnpa.info/en/nishikigoi/varieties/type/kawarigoi/) | Мидори-гои | `koi_midori_goi` |
| [Soragoi](https://jnpa.info/en/nishikigoi/varieties/type/muji/) | Сорагои | `koi_soragoi` |
| [Karashigoi](https://jnpa.info/en/nishikigoi/varieties/type/muji/) | Карасигои | `koi_karashigoi` |
| [Hajiro](https://jnpa.info/en/nishikigoi/varieties/type/kawarigoi/) | Хадзиро | `koi_hajiro` |
| [Kiutsuri](https://jnpa.info/en/nishikigoi/varieties/type/hiutsuri-and-kiutsuri/) | Киуцури | `koi_ki_utsuri` |
| [Hiutsuri](https://jnpa.info/en/nishikigoi/varieties/type/hiutsuri-and-kiutsuri/) | Хиуцури | `koi_hi_utsuri` |
| [Platinum-ogon](https://jnpa.info/en/nishikigoi/varieties/type/hikari-muji/) | Платинум-огон | `koi_platinum_ogon` |
| [Beni-kikokuryu](https://jnpa.info/en/nishikigoi/varieties/type/kawarigoi/) | Бэни-кикокурю | `koi_beni_kikokuryu` |
| [Kikusui](https://jnpa.info/en/nishikigoi/varieties/type/hikari-moyo/) | Кикусуй | `koi_kikusui` |
| [Kin-kiutsuri](https://jnpa.info/en/nishikigoi/varieties/type/hikari-utsuri/) | Кин-киуцури | `koi_kin_ki_utsuri` |
| [Aka-matsuba](https://jnpa.info/en/nishikigoi/varieties/type/muji/) | Ака-мацуба | `koi_aka_matsuba` |
| [Hariwake-ogon](https://jnpa.info/en/nishikigoi/varieties/type/hikari-moyo/) | Харивакэ-огон | `koi_hirenaga_hariwake` |
