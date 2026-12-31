package app

import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt
import service.I18n
import java.util.Locale
import service.FishingService

private val FISH_IMAGE_PATHS = mapOf(
    "Рыбка золотая (Обыкновенная)" to "webapp/assets/fish/goldfish_common.png",
    "Рыбка золотая (Шубункин лондонский)" to "webapp/assets/fish/goldfish_london_shubunkin.png",
    "Рыбка золотая (Шубункин бристольский)" to "webapp/assets/fish/goldfish_bristol_shubunkin.png",
    "Рыбка золотая (Комета)" to "webapp/assets/fish/goldfish_comet.png",
    "Рыбка золотая (Дзикин)" to "webapp/assets/fish/goldfish_jikin.png",
    "Рыбка золотая (Вакин)" to "webapp/assets/fish/goldfish_wakin.png",
    "Рыбка золотая (Веерохвост)" to "webapp/assets/fish/goldfish_fantail.png",
    "Рыбка золотая (Жемчужинка)" to "webapp/assets/fish/goldfish_pearlscale.png",
    "Рыбка золотая (Рюкин)" to "webapp/assets/fish/goldfish_ryukin.png",
    "Рыбка золотая (Вуалехвост)" to "webapp/assets/fish/goldfish_veiltail.png",
    "Рыбка золотая (Телескоп чёрный)" to "webapp/assets/fish/goldfish_moor.png",
    "Рыбка золотая (Телескоп)" to "webapp/assets/fish/goldfish_globe_eye.png",
    "Рыбка золотая (Бабочка)" to "webapp/assets/fish/goldfish_butterfly.png",
    "Рыбка золотая (Оранда)" to "webapp/assets/fish/goldfish_oranda.png",
    "Рыбка золотая (Красная шапочка)" to "webapp/assets/fish/goldfish_redcap.png",
    "Рыбка золотая (Тосакин)" to "webapp/assets/fish/goldfish_tosakin.png",
    "Рыбка золотая (Львиноголовка)" to "webapp/assets/fish/goldfish_lionhead.png",
    "Рыбка золотая (Ранчу)" to "webapp/assets/fish/goldfish_ranchu.png",
    "Рыбка золотая (Водяные глазки)" to "webapp/assets/fish/goldfish_bubble_eye.png",
    "Рыбка золотая (Звездочёт)" to "webapp/assets/fish/goldfish_celestial.png",
    "Рыбка золотая (Помпон)" to "webapp/assets/fish/goldfish_pom_pon.png",
    "Плотва" to "webapp/assets/fish/plotva.png",
    "Окунь" to "webapp/assets/fish/okun.png",
    "Карась" to "webapp/assets/fish/karas.png",
    "Лещ" to "webapp/assets/fish/lesch.png",
    "Щука" to "webapp/assets/fish/schuka.png",
    "Карп" to "webapp/assets/fish/karp.png",
    "Сом европейский" to "webapp/assets/fish/som.png",
    "Осётр европейский" to "webapp/assets/fish/osetr.png",
    "Уклейка" to "webapp/assets/fish/ukleyka.png",
    "Линь" to "webapp/assets/fish/lin.png",
    "Ротан" to "webapp/assets/fish/rotan.png",
    "Судак" to "webapp/assets/fish/sudak.png",
    "Чехонь" to "webapp/assets/fish/chehon.png",
    "Хариус" to "webapp/assets/fish/harius.png",
    "Форель ручьевая" to "webapp/assets/fish/forel_ruchevaya.png",
    "Таймень" to "webapp/assets/fish/taymen.png",
    "Налим" to "webapp/assets/fish/nalim.png",
    "Сиг обыкновенный" to "webapp/assets/fish/sig.png",
    "Голавль" to "webapp/assets/fish/golavl.png",
    "Жерех" to "webapp/assets/fish/zhereh.png",
    "Толстолобик" to "webapp/assets/fish/tolstolobik.png",
    "Амур белый" to "webapp/assets/fish/beliy_amur.png",
    "Угорь европейский" to "webapp/assets/fish/ugor_evropeyskiy.png",
    "Стерлядь" to "webapp/assets/fish/sterlyad.png",
    "Кефаль-лобан" to "webapp/assets/fish/kefal.png",
    "Камбала морская" to "webapp/assets/fish/kambala.png",
    "Сельдь" to "webapp/assets/fish/seld.png",
    "Ставрида" to "webapp/assets/fish/stavrida.png",
    "Тихоокеанский клювач" to "webapp/assets/fish/klyuvach_pacificocean.png",
    "Треска" to "webapp/assets/fish/treska.png",
    "Сайда" to "webapp/assets/fish/sayda.png",
    "Мерланг" to "webapp/assets/fish/merlang.png",
    "Форель морская" to "webapp/assets/fish/morskaya_forel.png",
    "Палтус" to "webapp/assets/fish/paltus.png",
    "Корюшка" to "webapp/assets/fish/koryushka.png",
    "Лосось атлантический" to "webapp/assets/fish/losos_atlanticheskiy.png",
    "Лаврак" to "webapp/assets/fish/lavrak.png",
    "Скумбрия атлантическая" to "webapp/assets/fish/skumbriya_atlanticheskaya.png",
    "Горбуша" to "webapp/assets/fish/gorbusha.png",
    "Кета" to "webapp/assets/fish/keta.png",
    "Белуга" to "webapp/assets/fish/beluga.png",
    "Ёрш" to "webapp/assets/fish/yorsh.png",
    "Берш" to "webapp/assets/fish/bersh.png",
    "Пескарь" to "webapp/assets/fish/peskar.png",
    "Густера" to "webapp/assets/fish/gustera.png",
    "Краснопёрка" to "webapp/assets/fish/krasnopyorka.png",
    "Елец" to "webapp/assets/fish/elets.png",
    "Верхоплавка" to "webapp/assets/fish/verhoplavka.png",
    "Вьюн" to "webapp/assets/fish/vyun.png",
    "Вобла" to "webapp/assets/fish/vobla.png",
    "Гольян" to "webapp/assets/fish/golyan.png",
    "Язь" to "webapp/assets/fish/yaz.png",
    "Бычок-кругляк" to "webapp/assets/fish/bychyok.png",
    "Килька" to "webapp/assets/fish/kilka.png",
    "Мойва" to "webapp/assets/fish/mojva.png",
    "Тарань" to "webapp/assets/fish/taran.png",
    "Сардина" to "webapp/assets/fish/sardina.png",
    "Анчоус европейский" to "webapp/assets/fish/anchous.png",
    "Дорадо" to "webapp/assets/fish/dorado.png",
    "Ваху" to "webapp/assets/fish/vahu.png",
    "Парусник" to "webapp/assets/fish/parusnik.png",
    "Рыба-меч" to "webapp/assets/fish/ryba_mech.png",
    "Марлин синий" to "webapp/assets/fish/marlin_siniy.png",
    "Тунец синеперый" to "webapp/assets/fish/tunets_sineperiy.png",
    "Акула мако" to "webapp/assets/fish/akula_mako.png",
    "Катран обыкновенный" to "webapp/assets/fish/katran_simple.png",
    "Альбакор" to "webapp/assets/fish/albakor.png",
    "Голец арктический" to "webapp/assets/fish/golets_arkticheskiy.png",
    "Форель кумжа" to "webapp/assets/fish/forel_kumzha.png",
    "Пикша" to "webapp/assets/fish/piksha.png",
    "Тюрбо" to "webapp/assets/fish/tyurbo.png",
    "Сайра" to "webapp/assets/fish/sayra.png",
    "Летучая рыба" to "webapp/assets/fish/letuchaya_ryba.png",
    "Рыба-луна" to "webapp/assets/fish/ryba_luna.png",
    "Сельдяной король" to "webapp/assets/fish/seldyanoy_korol.png",
    "Паку бурый" to "webapp/assets/fish/tambaki.png",
    "Паку краснобрюхий" to "webapp/assets/fish/paku_krasnobryuhiy.png",
    "Паку чёрный" to "webapp/assets/fish/paku_cherniy.png",
    "Прохилодус красноштриховый" to "webapp/assets/fish/prohilodus.png",
    "Лепоринус полосатый" to "webapp/assets/fish/leporinus_polosatiy.png",
    "Метиннис серебристый" to "webapp/assets/fish/metinnis_serebristiy.png",
    "Пелядь" to "webapp/assets/fish/pelyad.png",
    "Омуль арктический" to "webapp/assets/fish/omul_arcticheskiy.png",
    "Муксун" to "webapp/assets/fish/muksun.png",
    "Анциструс обыкновенный" to "webapp/assets/fish/ancistrus.png",
    "Птеригоплихт парчовый" to "webapp/assets/fish/pterigopliht_parchoviy.png",
    "Отоцинклюс широкополосый" to "webapp/assets/fish/otocinklyus.png",
    "Карнегиелла мраморная" to "webapp/assets/fish/karnegiella_mramornaya.png",
    "Куримбата" to "webapp/assets/fish/curimbata.png",
    "Пирапутанга" to "webapp/assets/fish/piraputanga.png",
    "Пиавусу" to "webapp/assets/fish/piavucu.png",
    "Качара" to "webapp/assets/fish/cachara.png",
    "Скат Фалькнера" to "webapp/assets/fish/falkneri_stingray.png",
    "Дорадо золотой" to "webapp/assets/fish/golden_dorado.png",
    "Пинтадо" to "webapp/assets/fish/pintado.png",
    "Чёрный фантом" to "webapp/assets/fish/black_phantom_tetra.png",
    "Журупока" to "webapp/assets/fish/jurupoca.png",
    "Пальмито" to "webapp/assets/fish/palmito.png",
    "Барбадо" to "webapp/assets/fish/barbado.png",
    "Пати" to "webapp/assets/fish/pati.png",
    "Жау" to "webapp/assets/fish/jau.png",
    "Японская скумбрия" to "webapp/assets/fish/chub_mackerel.png",
    "Скумбрия японская" to "webapp/assets/fish/chub_mackerel.png",
    "Красный пагр" to "webapp/assets/fish/red_seabream.png",
    "Японская сабля-рыба" to "webapp/assets/fish/japanese_cutlassfish.png",
    "Полосатый ножезуб" to "webapp/assets/fish/barred_knifejaw.png",
    "Жёлтохвостая лакедра" to "webapp/assets/fish/japanese_amberjack.png",
    "Длиннозубый групер" to "webapp/assets/fish/longtooth_grouper.png",
    "Японский латес" to "webapp/assets/fish/japanese_lates.png",
    "Талассома лунная" to "webapp/assets/fish/moon_wrasse.png",
    "Рыба-носорог однорогая" to "webapp/assets/fish/bluespine_unicornfish.png",
    "Рыба-ёж длинноиглая" to "webapp/assets/fish/longspine_porcupinefish.png",
    "Летрин звёздчатый" to "webapp/assets/fish/spangled_emperor.png",
    "Луциан трёхполосый" to "webapp/assets/fish/red_emperor_snapper.png",
    "Групер гигантский" to "webapp/assets/fish/queensland_grouper.png",
    "Акула-молот гигантская" to "webapp/assets/fish/great_hammerhead.png",
    "Тетра неоновая" to "webapp/assets/fish/tetra_neonovaya.png",
    "Тернеция чёрная" to "webapp/assets/fish/tetra_chernaya.png",
    "Рыба-лист амазонская" to "webapp/assets/fish/ryba_list_amazonskaya.png",
    "Арапайма" to "webapp/assets/fish/arapayma.png",
    "Ленок" to "webapp/assets/fish/lenok.png",
    "Пиранья краснобрюхая" to "webapp/assets/fish/piranya_krasnopuzaya.png",
    "Бикуда" to "webapp/assets/fish/bikuda.png",
    "Угорь электрический" to "webapp/assets/fish/ugor_elektricheskiy.png",
    "Сом краснохвостый" to "webapp/assets/fish/krasnohvostiy_som.png",
    "Пимелодус пятнистый" to "webapp/assets/fish/pimelodus_pyatnistiy.png",
    "Сом веслоносый" to "webapp/assets/fish/som_veslonosiy.png",
    "Пираиба" to "webapp/assets/fish/piraiba.png",
    "Дискус обыкновенный" to "webapp/assets/fish/diskus.png",
    "Скалярия альтум" to "webapp/assets/fish/skalyaria_altum.png",
    "Скалярия обыкновенная" to "webapp/assets/fish/skalyaria_common.png",
    "Апистограмма Агассиза" to "webapp/assets/fish/apistogramma_agassiza.png",
    "Тетра кардинальная" to "webapp/assets/fish/tetra_kardinal.png",
    "Тетра лимонная" to "webapp/assets/fish/tetra_limonnaya.png",
    "Тетра огненная" to "webapp/assets/fish/tetra_ognennaya.png",
    "Тетра пингвин" to "webapp/assets/fish/tetra_pingvin.png",
    "Тетра родостомус" to "webapp/assets/fish/tetra_rodostomus.png",
    "Тетра чёрный неон" to "webapp/assets/fish/tetra_black_neon.png",
    "Коридорас панда" to "webapp/assets/fish/koridorus_panda.png",
    "Коридорас Штерба" to "webapp/assets/fish/koridoras_shterba.png",
    "Татия леопардовая" to "webapp/assets/fish/tatiya_leopardovaya.png",
    "Торакатум" to "webapp/assets/fish/torakatum.png",
    "Нанностомус трифасциатус" to "webapp/assets/fish/nannostomus.png",
    "Нанностомус маргинатус" to "webapp/assets/fish/nannostomus_marginatus.png",
    "Рамирези" to "webapp/assets/fish/ramirezi.png",
    "Аравана чёрная" to "webapp/assets/fish/aravana_chernaya.png",
    "Астронотус глазчатый" to "webapp/assets/fish/oskar.png",
    "Аймара" to "webapp/assets/fish/aymara.png",
    "Псевдоплатистома тигровая" to "webapp/assets/fish/surubin.png",
    "Брахиплатистома тигровая" to "webapp/assets/fish/brahiplatistoma_tigrovaya.png",
    "Пиранья чёрная" to "webapp/assets/fish/piranya_chernaya.png",
    "Паяра" to "webapp/assets/fish/payara.png",
    "Мечерот обыкновенный" to "webapp/assets/fish/mecherot_common.png",
    "Мечерот пятнистый" to "webapp/assets/fish/mecherot_pyatnistiy.png",
    "Гимнотус угревидный" to "webapp/assets/fish/gimnotus_ugrevidniy.png",
    "Нож-рыба чёрная" to "webapp/assets/fish/ryba_nozh_chernaya.png",
    "Щучья цихлида" to "webapp/assets/fish/schuchya_cihlida.png",
    "Павлиний окунь" to "webapp/assets/fish/pavliniy_okun.png",
    "Цихлазома мезонаута" to "webapp/assets/fish/cihlazoma_mezonauta.png",
    "Цихлазома северум" to "webapp/assets/fish/cihlazoma_severum.png",
    "Молочная рыба" to "webapp/assets/fish/molochnaya_ryba.png",
    "Кефаль пятнистая" to "webapp/assets/fish/kefal_pyatnistaya.png",
    "Тиляпия мозамбикская" to "webapp/assets/fish/tilyapiya_mozambikskaya.png",
    "Анчоус тропический" to "webapp/assets/fish/anchous_tropicheskiy.png",
    "Сардина индийская" to "webapp/assets/fish/sardina_indiyskaya.png",
    "Сиган золотистый" to "webapp/assets/fish/zolotistiy_shiponog.png",
    "Бычок-пчёлка" to "webapp/assets/fish/bychok_mangroviy.png",
    "Баррамунди" to "webapp/assets/fish/barramundi.png",
    "Снук" to "webapp/assets/fish/snuk.png",
    "Луциан мангровый" to "webapp/assets/fish/mangroviy_snapper.png",
    "Тарпон" to "webapp/assets/fish/tarpon.png",
    "Сом морской" to "webapp/assets/fish/morskoy_som.png",
    "Сарган морской" to "webapp/assets/fish/morskoy_sargan.png",
    "Каранкс голубой" to "webapp/assets/fish/goluboy_trevalli.png",
    "Рыба-попугай" to "webapp/assets/fish/ryba_popugay.png",
    "Ангел императорский" to "webapp/assets/fish/angel_imperatorskiy.png",
    "Хирург голубой" to "webapp/assets/fish/hirurg_goluboy.png",
    "Бабочка нитеносная" to "webapp/assets/fish/babochka_klinopolosaya.png",
    "Хризиптера синяя" to "webapp/assets/fish/damsel_siniy.png",
    "Фузилёр жёлтохвостый" to "webapp/assets/fish/fuziler_zheltohvostiy.png",
    "Барабулька тропическая" to "webapp/assets/fish/barabulka_tropicheskaya.png",
    "Барракуда большая" to "webapp/assets/fish/barrakuda_bolschaya.png",
    "Конгер" to "webapp/assets/fish/konger.png",
    "Каранкс гигантский" to "webapp/assets/fish/gigantskiy_karanks.png",
    "Пермит" to "webapp/assets/fish/permit.png",
    "Альбула" to "webapp/assets/fish/kostlyavaya_ryba.png",
    "Скумбрия испанская" to "webapp/assets/fish/ispanskaya_makrel.png",
    "Группер коралловый" to "webapp/assets/fish/koralloviy_grupper.png",
    "Спинорог-титан" to "webapp/assets/fish/spinorog_titan.png",
    "Карп кои (Кохаку)" to "webapp/assets/fish/koi_kohaku.png",
    "Карп кои (Тайсё Сансёку)" to "webapp/assets/fish/koi_taisho_sanke.png",
    "Карп кои (Сёва Сансёку)" to "webapp/assets/fish/koi_showa_sanshoku.png",
    "Карп кои (Уцуримоно)" to "webapp/assets/fish/koi_utsurimono.png",
    "Карп кои (Бэкко)" to "webapp/assets/fish/koi_bekko.png",
    "Карп кои (Тантё)" to "webapp/assets/fish/koi_tancho.png",
    "Карп кои (Асаги)" to "webapp/assets/fish/koi_asagi.png",
    "Карп кои (Сюсуй)" to "webapp/assets/fish/koi_shusui.png",
    "Карп кои (Коромо)" to "webapp/assets/fish/koi_koromo.png",
    "Карп кои (Кингинрин)" to "webapp/assets/fish/koi_kinginrin.png",
    "Карп кои (Каваримоно)" to "webapp/assets/fish/koi_kawarimono.png",
    "Карп кои (Огон)" to "webapp/assets/fish/koi_ogon.png",
    "Карп кои (Хикари-моёмоно)" to "webapp/assets/fish/koi_hikari_moyomono.png",
    "Карп кои (Госики)" to "webapp/assets/fish/koi_goshiki.png",
    "Карп кои (Кумонрю)" to "webapp/assets/fish/koi_kumonryu.png",
    "Карп кои (Дойцу-гои)" to "webapp/assets/fish/koi_doitsu.png",
    "Карп кои (Кудзяку)" to "webapp/assets/fish/koi_kujaku.png",
    "Карп кои (Отиба Сигурэ)" to "webapp/assets/fish/koi_ochiba_shigure.png",
    "Карп кои (Мидори-гои)" to "webapp/assets/fish/koi_midori_goi.png",
    "Карп кои (Сорагои)" to "webapp/assets/fish/koi_soragoi.png",
    "Карп кои (Карасигои)" to "webapp/assets/fish/koi_karashigoi.png",
    "Карп кои (Хадзиро)" to "webapp/assets/fish/koi_hajiro.png",
    "Карп кои (Ки Уцури)" to "webapp/assets/fish/koi_ki_utsuri.png",
    "Карп кои (Хи Уцури)" to "webapp/assets/fish/koi_hi_utsuri.png",
    "Карп кои (Платиновый Огон)" to "webapp/assets/fish/koi_platinum_ogon.png",
    "Карп кои (Бэни Кикокурю)" to "webapp/assets/fish/koi_beni_kikokuryu.png",
    "Карп кои (Кикусуй)" to "webapp/assets/fish/koi_kikusui.png",
    "Карп кои (Кин Ки Уцури)" to "webapp/assets/fish/koi_kin_ki_utsuri.png",
    "Карп кои (Ака Мацуба)" to "webapp/assets/fish/koi_aka_matsuba.png",
    "Карп кои (Хирэнага Харивакэ)" to "webapp/assets/fish/koi_hirenaga_hariwake.png",
    "Амур чёрный" to "webapp/assets/fish/cherniy_amur.png",
    "Жёлтый сомик" to "webapp/assets/fish/zheltyy_somik.png",
    "Амурский сом" to "webapp/assets/fish/amurskiy_som.png",
    "Ауха" to "webapp/assets/fish/auha.png",
    "Желтощёк" to "webapp/assets/fish/zheltoschek.png",
    "Китайский чукучан" to "webapp/assets/fish/kitayskiy_chukuchan.png",
    "Янцзынский осётр" to "webapp/assets/fish/yangtze_sturgeon.png",
    "Китайский осётр" to "webapp/assets/fish/chinese_sturgeon.png",
    "Китайский веслонос" to "webapp/assets/fish/chinese_paddlefish.png",
    "Змееголов северный" to "webapp/assets/fish/zmeegolov_severniy.png",
    "Щука амурская" to "webapp/assets/fish/amurskaya_schuka.png",
    "Кристивомер" to "webapp/assets/fish/kristivomer.png",
    "Лосось дунайский" to "webapp/assets/fish/dunaiskiy_losos.png",
    "Зунгаро" to "webapp/assets/fish/zungaro.png",
    "Скат моторо" to "webapp/assets/fish/skat_motoro.png",
    "Пеленгас" to "webapp/assets/fish/pelengas.png",
    "Вырезуб" to "webapp/assets/fish/vyrezub.png",
    "Кубера" to "webapp/assets/fish/kubera.png",
    "Мурена европейская" to "webapp/assets/fish/murena_european.png",
    "Мурена звёздчатая" to "webapp/assets/fish/murena_zvezdchataya.png",
    "Мурена гигантская" to "webapp/assets/fish/murena_gigantskaya.png",
    "Зубатка пятнистая" to "webapp/assets/fish/zubatka_pyatnistaya.png",
    "Тунец желтоперый" to "webapp/assets/fish/tunec_zeltoperiy.png",
    "Снук чёрный" to "webapp/assets/fish/chyorniy_snuk.png",
    "Рыба-наполеон" to "webapp/assets/fish/ryba_napoleon.png",
    "Рыба-клоун" to "webapp/assets/fish/ryba_kloun.png",
    "Кефаль мангровая" to "webapp/assets/fish/kefal_mangrovaya.png",
    "Сельдь тихоокеанская" to "webapp/assets/fish/seld_tihookeanskaya.png",
    "Хромис рифовый" to "webapp/assets/fish/hromis_rifoviy.png",
    "Дамсел жёлтохвостый" to "webapp/assets/fish/damsel_zheltohvostiy.png",
    "Морской конёк" to "webapp/assets/fish/morskoy_konek.png",
    "Идол мавританский" to "webapp/assets/fish/idol_mavritanskiy.png",
    "Рыба-бабочка полосатая" to "webapp/assets/fish/ryba_babochka_polosataya.png",
    "Гобиодон голубопятнистый" to "webapp/assets/fish/gobiodon_golubopyatnistiy.png",
    "Сиган коричневопятнистый" to "webapp/assets/fish/sigan_korichnevopyatnistiy.png",
    "Хирург полосатый" to "webapp/assets/fish/hirurg_polosatiy.png",
    "Луциан серебристо-пятнистый" to "webapp/assets/fish/lucian_serebristo-pyatnistiy.png",
    "Скорпена бородатая" to "webapp/assets/fish/skorpena_borodataya.png",
    "Барракуда полосатая" to "webapp/assets/fish/barrakuda_polosataya.png",
    "Каранкс шестиполосый" to "webapp/assets/fish/karanks_polosatiy.png",
    "Группер леопардовый коралловый" to "webapp/assets/fish/grupper_leopardoviy_koralloviy.png",
    "Иглорыл-агухон" to "webapp/assets/fish/igloryl-aguhon.png",
    "Акула рифовая чёрнопёрая" to "webapp/assets/fish/akula_rifovaya_chernoperaya.png",
    "Губан-чистильщик" to "webapp/assets/fish/guban-chistilschik.png",
    "Сержант-майор атлантический" to "webapp/assets/fish/sergant-major_atlanticheskiy.png",
    "Грамма королевская" to "webapp/assets/fish/gramma_korolevskaya.png",
    "Ангел королевский" to "webapp/assets/fish/angel_korolevskiy.png",
    "Мандариновая рыба" to "webapp/assets/fish/mandarinivaya_ryba.png",
    "Крылатка зебровая" to "webapp/assets/fish/krylaka_zebrovaya.png",
    "Рыба-флейта" to "webapp/assets/fish/ryba-fleita.png",
    "Колюшка трёхиглая" to "webapp/assets/fish/kolyushka_trehiglaya.png",
    "Камбала речная" to "webapp/assets/fish/kambala_rechnaya.png",
    "Финта" to "webapp/assets/fish/finta.png",
    "Минога речная" to "webapp/assets/fish/rechnaya_minoga.png",
    "Хоутинг" to "webapp/assets/fish/houting.png",
    "Минога морская" to "webapp/assets/fish/morskaya_minoga.png",
    "Алоза европейская" to "webapp/assets/fish/evropeiskaya_aloza.png",
    "Пикеминноу северный" to "webapp/assets/fish/pikeminnou_severniy.png",
    "Чизелмаут" to "webapp/assets/fish/chizelmaut.png",
    "Пимут" to "webapp/assets/fish/pimut.png",
    "Окунь малоротый" to "webapp/assets/fish/okun_malorotiy.png",
    "Сомик канальный" to "webapp/assets/fish/somik_kanalniy.png",
    "Судак светлопёрый" to "webapp/assets/fish/sudak_svetlopery.png",
    "Алоза американская" to "webapp/assets/fish/aloza_amerikanskaya.png",
    "Кижуч" to "webapp/assets/fish/kizhuch.png",
    "Нерка" to "webapp/assets/fish/nerka.png",
    "Форель стальноголовая" to "webapp/assets/fish/forel_stalnogolovaya.png",
    "Минога тихоокеанская" to "webapp/assets/fish/minoga_tihookeanskaya.png",
    "Чавыча" to "webapp/assets/fish/chavycha.png",
    "Осётр белый" to "webapp/assets/fish/osetr_beliy.png",
)

private val LOCATION_BACKGROUNDS = run {
    val base = mapOf(
        "Пруд" to "webapp/assets/backgrounds/pond.png",
        "Река" to "webapp/assets/backgrounds/river.png",
        "Озеро" to "webapp/assets/backgrounds/lake.png",
        "Болото" to "webapp/assets/backgrounds/swamp.png",
        "Горная река" to "webapp/assets/backgrounds/mountain_river.png",
        "Озеро лотосов" to "webapp/assets/backgrounds/lotus_lake.png",
        "Водохранилище" to "webapp/assets/backgrounds/reservoir.png",
        "Дельта реки" to "webapp/assets/backgrounds/river_delta.png",
        "Прибрежье моря" to "webapp/assets/backgrounds/sea_coast.png",
        "Фьорд" to "webapp/assets/backgrounds/fjord.png",
        "Открытый океан" to "webapp/assets/backgrounds/open_ocean.png",
        "Русло Амазонки" to "webapp/assets/backgrounds/amazon_riverbed.png",
        "Игапо, затопленный лес" to "webapp/assets/backgrounds/flooded_forest.png",
        "Мангровые заросли" to "webapp/assets/backgrounds/mangroves.png",
        "Коралловые отмели" to "webapp/assets/backgrounds/coral_flats.png",
        "Порту-Амолар" to "webapp/assets/backgrounds/porto_amolar.png",
        "Тасаки-Каннон" to "webapp/assets/backgrounds/tasaki_kannon.png",
        "Остров Херон" to "webapp/assets/backgrounds/heron_island.png",
        "Ущелье реки Колумбия" to "webapp/assets/backgrounds/columbia_river_gorge_bonneville_dam.png",
        "Columbia River Gorge" to "webapp/assets/backgrounds/columbia_river_gorge_bonneville_dam.png",
    )
    base + base.mapKeys { (name, _) -> I18n.location(name, "en") }
}

val RARITY_LABELS = mapOf(
    "ru" to mapOf(
        "common" to "Простая",
        "uncommon" to "Необычная",
        "rare" to "Редкая",
        "epic" to "Эпическая",
        "mythic" to "Мифическая",
        "legendary" to "Легендарная",
    ),
    "en" to mapOf(
        "common" to "Common",
        "uncommon" to "Uncommon",
        "rare" to "Rare",
        "epic" to "Epic",
        "mythic" to "Mythic",
        "legendary" to "Legendary",
    ),
)

private val RARITY_COLORS = mapOf(
    "common" to Color.WHITE,
    "uncommon" to Color(0x34, 0xD3, 0x99),
    "rare" to Color(0x60, 0xA5, 0xFA),
    "epic" to Color(0xC0, 0x84, 0xFC),
    "mythic" to Color(0xE6, 0x4B, 0x5C),
    "legendary" to Color(0xFA, 0xCC, 0x15),
)

private val DATE_FORMATTERS = mapOf(
    "ru" to DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"),
    "en" to DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
)

private fun formatCatchDate(instant: Instant, lang: String): String {
    val zone = ZoneId.systemDefault()
    val formatter = DATE_FORMATTERS[lang] ?: DATE_FORMATTERS.getValue("en")
    return instant.atZone(zone).format(formatter)
}

private data class PreparedInfoEntry(
    val text: String,
    val font: Font,
    val metrics: java.awt.FontMetrics,
)

fun buildCatchCaption(
    lang: String,
    fishName: String,
    rarity: String,
    weightKg: Double,
    locationName: String,
    extraLines: List<String> = emptyList(),
): String {
    val rarityText = RARITY_LABELS[lang]?.get(rarity) ?: rarity
    val weightText = "%.2f".format(Locale.US, weightKg)
    val unit = if (lang == "ru") "кг" else "kg"
    val locationLabel = if (lang == "ru") "Локация" else "Location"
    return buildString {
        append("🐟 ")
        append(fishName)
        append(" (")
        append(rarityText)
        append(") — ")
        append(weightText)
        append(' ')
        append(unit)
        append('\n')
        append(locationLabel)
        append(": ")
        append(locationName)
        extraLines.forEach { line ->
            if (line.isNotBlank()) append(line)
        }
    }
}

private fun toHashtagValue(value: String): String {
    val parts = Regex("[\\p{L}\\p{N}]+")
        .findAll(value)
        .map { it.value }
        .filter { it.isNotEmpty() }
        .toList()
    if (parts.isEmpty()) {
        return value.filter { it.isLetterOrDigit() }
    }
    return parts.joinToString(separator = "") { part ->
        if (part.length == 1) {
            part.uppercase()
        } else {
            buildString {
                append(part.first().uppercaseChar())
                append(part.substring(1))
            }
        }
    }
}

fun catchHashtags(catch: FishingService.CatchDTO): String {
    val rarityLabel = RARITY_LABELS["en"]?.get(catch.rarity) ?: catch.rarity
    val rarityValue = toHashtagValue(rarityLabel)
    val fishNameEn = toHashtagValue(I18n.fish(catch.fish, "en"))
    val fishNameRu = toHashtagValue(I18n.fishDisplayName(catch.fish, "ru"))
    return "#RiverKing #$rarityValue #$fishNameEn #$fishNameRu"
}

fun appendCatchTags(base: String, catch: FishingService.CatchDTO): String {
    val tags = catchHashtags(catch)
    return if (base.isBlank()) {
        tags
    } else {
        "$base\n\n$tags"
    }
}

private fun fitFont(g2d: java.awt.Graphics2D, text: String, baseFont: Font, maxWidth: Int): Font {
    var font = baseFont
    var metrics = g2d.getFontMetrics(font)
    while (metrics.stringWidth(text) > maxWidth && font.size > 24) {
        font = font.deriveFont((font.size - 2).toFloat())
        metrics = g2d.getFontMetrics(font)
    }
    return font
}

private fun drawCoverBackground(g2d: java.awt.Graphics2D, bgImage: BufferedImage, size: Int) {
    val scale = max(size.toDouble() / bgImage.width, size.toDouble() / bgImage.height)
    val newWidth = (bgImage.width * scale).roundToInt()
    val newHeight = (bgImage.height * scale).roundToInt()
    val offsetX = ((size - newWidth) / 2.0).roundToInt()
    val offsetY = ((size - newHeight) / 2.0).roundToInt()
    g2d.drawImage(
        bgImage,
        offsetX,
        offsetY,
        offsetX + newWidth,
        offsetY + newHeight,
        0,
        0,
        bgImage.width,
        bgImage.height,
        null,
    )
}

fun generateCatchImage(
    fishInternalName: String,
    locationInternalName: String,
    displayFishName: String,
    displayLocationName: String? = null,
    weightKg: Double,
    rarity: String?,
    lang: String,
    anglerName: String? = null,
    caughtAt: Instant? = null,
    locationBackgroundFile: File? = null,
    locationBackgroundResourcePath: String? = null,
): ByteArray? {
    val path = FISH_IMAGE_PATHS[fishInternalName] ?: return null
    val classLoader = Thread.currentThread().contextClassLoader
    val fishStream = classLoader.getResourceAsStream(path) ?: return null
    fishStream.use { stream ->
        val fishImage = ImageIO.read(stream) ?: return null
        val size = 1024
        val finalImage = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g2d = finalImage.createGraphics()
        g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g2d.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

        fun readResourceImage(resourcePath: String): BufferedImage? =
            runCatching {
                classLoader.getResourceAsStream(resourcePath)?.use { ImageIO.read(it) }
            }.getOrNull()

        val eventBackground = locationBackgroundFile
            ?.takeIf { it.isFile }
            ?.let { runCatching { ImageIO.read(it) }.getOrNull() }
            ?: locationBackgroundResourcePath?.let(::readResourceImage)
        if (eventBackground != null) {
            drawCoverBackground(g2d, eventBackground, size)
        } else {
            val backgroundPath = LOCATION_BACKGROUNDS[locationInternalName]
                ?: displayLocationName?.let { LOCATION_BACKGROUNDS[it] }
            backgroundPath?.let { bgPath ->
                classLoader.getResourceAsStream(bgPath)?.use { bgStream ->
                    val bgImage = ImageIO.read(bgStream)
                    if (bgImage != null) drawCoverBackground(g2d, bgImage, size)
                }
            }
        }

        val fishX = ((size - fishImage.width) / 2.0).roundToInt()
        val fishY = ((size - fishImage.height) / 2.0).roundToInt()
        g2d.drawImage(fishImage, fishX, fishY, null)

        val padding = (size * 0.06).roundToInt()
        val maxTextWidth = size - padding * 2
        val rarityColor = RARITY_COLORS[rarity?.lowercase(Locale.US)] ?: Color.WHITE

        val nameFont = fitFont(g2d, displayFishName, Font("SansSerif", Font.BOLD, (size * 0.09).roundToInt()), maxTextWidth)
        g2d.font = nameFont
        val nameMetrics = g2d.fontMetrics
        val topPadding = (padding * 0.6).roundToInt().coerceAtLeast(24)
        val nameY = topPadding + nameMetrics.ascent
        val topOverlayHeight = nameY + nameMetrics.descent + topPadding
        val topGradient = GradientPaint(0f, 0f, Color(0, 0, 0, 200), 0f, topOverlayHeight.toFloat(), Color(0, 0, 0, 0))
        g2d.paint = topGradient
        g2d.fillRect(0, 0, size, topOverlayHeight)
        g2d.color = rarityColor
        g2d.drawString(displayFishName, padding, nameY)

        val overlayHeight = (size * 0.32).roundToInt()
        val overlayY = size - overlayHeight
        val bottomGradient = GradientPaint(0f, overlayY.toFloat(), Color(0, 0, 0, 0), 0f, size.toFloat(), Color(0, 0, 0, 200))
        g2d.paint = bottomGradient
        g2d.fillRect(0, overlayY, size, overlayHeight)

        val unit = if (lang == "ru") "кг" else "kg"
        val infoItems = mutableListOf<String>()
        displayLocationName?.takeIf { it.isNotBlank() }?.let { infoItems += it }
        anglerName?.takeIf { it.isNotBlank() }?.let { infoItems += it }
        caughtAt?.let { infoItems += formatCatchDate(it, lang) }

        val infoEntries = infoItems.map { text ->
            var infoFont = Font("SansSerif", Font.PLAIN, (size * 0.045).roundToInt())
            var metrics = g2d.getFontMetrics(infoFont)
            while (metrics.stringWidth(text) > maxTextWidth && infoFont.size > 22) {
                infoFont = infoFont.deriveFont((infoFont.size - 2).toFloat())
                metrics = g2d.getFontMetrics(infoFont)
            }
            PreparedInfoEntry(text, infoFont, metrics)
        }

        val weightText = "%.2f %s".format(Locale.US, weightKg, unit)
        val weightFont = fitFont(g2d, weightText, Font("SansSerif", Font.PLAIN, (size * 0.07).roundToInt()), maxTextWidth)
        g2d.font = weightFont
        g2d.color = rarityColor
        val weightMetrics = g2d.getFontMetrics(weightFont)
        var weightBaseline = overlayY + overlayHeight - padding / 2
        val bottomMargin = (padding * 0.24).roundToInt().coerceAtLeast(12)
        val maxWeightBaseline = (size - bottomMargin).coerceAtLeast(weightBaseline)
        if (weightBaseline > maxWeightBaseline) {
            weightBaseline = maxWeightBaseline
        }

        val infoAnchor = overlayY
        val topSpacing = (padding * 0.35).roundToInt().coerceAtLeast(22)
        val minTopSpacing = (padding * 0.25).roundToInt().coerceAtLeast(16)
        var afterSpacing = (padding * 0.24).roundToInt()
        val minAfterSpacing = (padding * 0.14).roundToInt().coerceAtLeast(8)
        var betweenSpacing = if (infoEntries.size > 1) (padding * 0.16).roundToInt() else 0
        val minBetweenSpacing = if (infoEntries.size > 1) (padding * 0.08).roundToInt().coerceAtLeast(3) else 0
        val infoHeightSum = infoEntries.sumOf { it.metrics.ascent + it.metrics.descent }

        fun layoutInfoLines(): Triple<List<Int>, Int, Int> {
            if (infoEntries.isEmpty()) {
                val weightTop = weightBaseline - weightMetrics.ascent
                val reference = weightTop - afterSpacing
                return Triple(emptyList(), reference, reference)
            }
            val weightTop = weightBaseline - weightMetrics.ascent
            var currentTop = weightTop - afterSpacing
            val baselines = MutableList(infoEntries.size) { 0 }
            val spacingBetween = if (infoEntries.size > 1) betweenSpacing else 0
            for (i in infoEntries.indices.reversed()) {
                val entry = infoEntries[i]
                val baseline = currentTop - entry.metrics.descent
                baselines[i] = baseline
                val top = baseline - entry.metrics.ascent
                currentTop = top - spacingBetween
            }
            val firstEntry = infoEntries.first()
            val lastEntry = infoEntries.last()
            val infoTop = baselines.first() - firstEntry.metrics.ascent
            val infoBottom = baselines.last() + lastEntry.metrics.descent
            return Triple(baselines, infoTop, infoBottom)
        }

        var infoBlockHeight = if (infoEntries.isNotEmpty()) {
            infoHeightSum + betweenSpacing * (infoEntries.size - 1)
        } else {
            0
        }

        val maxIterations = 10
        var baselines: List<Int> = emptyList()
        var infoTop = 0
        var infoBottom = 0
        for (iteration in 0 until maxIterations) {
            val weightTop = weightBaseline - weightMetrics.ascent
            val desiredTop = infoAnchor + topSpacing
            val projectedTop = weightTop - afterSpacing - infoBlockHeight
            if (projectedTop < desiredTop) {
                val deficit = desiredTop - projectedTop
                val shift = (maxWeightBaseline - weightBaseline).coerceAtLeast(0)
                if (shift > 0 && deficit > 0) {
                    val appliedShift = deficit.coerceAtMost(shift)
                    weightBaseline += appliedShift
                    continue
                }
                if (betweenSpacing > minBetweenSpacing && infoEntries.size > 1) {
                    val perUnitGain = infoEntries.size - 1
                    val neededUnits = ((deficit + perUnitGain - 1) / perUnitGain).coerceAtLeast(1)
                    val reduce = neededUnits.coerceAtMost(betweenSpacing - minBetweenSpacing)
                    betweenSpacing -= reduce
                    infoBlockHeight = infoHeightSum + betweenSpacing * (infoEntries.size - 1)
                    continue
                }
                if (afterSpacing > minAfterSpacing) {
                    val reduce = deficit.coerceAtMost(afterSpacing - minAfterSpacing)
                    afterSpacing -= reduce
                    continue
                }
            }

            val layout = layoutInfoLines()
            baselines = layout.first
            infoTop = layout.second
            infoBottom = layout.third
            val desiredSpacingTop = infoAnchor + topSpacing
            if (infoTop < desiredSpacingTop) {
                val deficitTop = desiredSpacingTop - infoTop
                val availableShift = (maxWeightBaseline - weightBaseline).coerceAtLeast(0)
                if (availableShift > 0 && deficitTop > 0) {
                    val shift = deficitTop.coerceAtMost(availableShift)
                    weightBaseline += shift
                    continue
                }
            }

            val weightTopAfter = weightBaseline - weightMetrics.ascent
            val neededBottomSpacing = infoBottom + afterSpacing
            if (neededBottomSpacing > weightTopAfter) {
                val deficitBottom = neededBottomSpacing - weightTopAfter
                val availableShift = (maxWeightBaseline - weightBaseline).coerceAtLeast(0)
                if (availableShift > 0 && deficitBottom > 0) {
                    val shift = deficitBottom.coerceAtMost(availableShift)
                    weightBaseline += shift
                    continue
                }
                if (afterSpacing > minAfterSpacing && deficitBottom > 0) {
                    val reduce = deficitBottom.coerceAtMost(afterSpacing - minAfterSpacing)
                    afterSpacing -= reduce
                    continue
                }
                if (betweenSpacing > minBetweenSpacing && infoEntries.size > 1 && deficitBottom > 0) {
                    val perUnitGain = infoEntries.size - 1
                    val neededUnits = ((deficitBottom + perUnitGain - 1) / perUnitGain).coerceAtLeast(1)
                    val reduce = neededUnits.coerceAtMost(betweenSpacing - minBetweenSpacing)
                    betweenSpacing -= reduce
                    infoBlockHeight = infoHeightSum + betweenSpacing * (infoEntries.size - 1)
                    continue
                }
            }

            break
        }

        if (infoEntries.isNotEmpty() && baselines.isEmpty()) {
            val layout = layoutInfoLines()
            baselines = layout.first
            infoTop = layout.second
            infoBottom = layout.third
        }

        if (infoEntries.isNotEmpty()) {
            val desiredTop = infoAnchor + topSpacing
            val minimalTop = infoAnchor + minTopSpacing
            if (infoTop < desiredTop) {
                val availableShift = (maxWeightBaseline - weightBaseline).coerceAtLeast(0)
                val needed = desiredTop - infoTop
                val applied = needed.coerceAtMost(availableShift)
                if (applied > 0) {
                    weightBaseline += applied
                    baselines = baselines.map { it + applied }
                    infoTop += applied
                    infoBottom += applied
                }
            }
            if (infoTop < minimalTop) {
                val availableShift = (maxWeightBaseline - weightBaseline).coerceAtLeast(0)
                val needed = minimalTop - infoTop
                val applied = needed.coerceAtMost(availableShift)
                if (applied > 0) {
                    weightBaseline += applied
                    baselines = baselines.map { it + applied }
                    infoTop += applied
                    infoBottom += applied
                }
            }
            if (infoTop < minimalTop) {
                val offset = minimalTop - infoTop
                baselines = baselines.map { it + offset }
                weightBaseline += offset
                infoBottom += offset
                infoTop += offset
                if (weightBaseline > maxWeightBaseline) {
                    val overflow = weightBaseline - maxWeightBaseline
                    weightBaseline -= overflow
                    baselines = baselines.map { it - overflow }
                    infoTop -= overflow
                    infoBottom -= overflow
                }
            }
        }

        val textRightEdge = size - padding

        infoEntries.forEachIndexed { index, entry ->
            g2d.font = entry.font
            g2d.color = rarityColor
            val baseline = baselines.getOrNull(index)
                ?: (weightBaseline - weightMetrics.ascent - afterSpacing)
            val textWidth = entry.metrics.stringWidth(entry.text)
            val textX = textRightEdge - textWidth
            g2d.drawString(entry.text, textX, baseline)
        }

        g2d.font = weightFont
        g2d.color = rarityColor
        val weightWidth = weightMetrics.stringWidth(weightText)
        val weightX = textRightEdge - weightWidth
        g2d.drawString(weightText, weightX, weightBaseline)

        g2d.dispose()
        val baos = ByteArrayOutputStream()
        ImageIO.write(finalImage, "png", baos)
        return baos.toByteArray()
    }
}
