package app

import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatchPresentationTest {
    @Test
    fun `fish display labels preserve catalog and catch card lookups`() {
        val storedName = "Японская скумбрия"
        val label = service.I18n.fishDisplayName(storedName, "ru")
        assertEquals("Скумбрия японская", label)
        assertEquals("Chub Mackerel", service.I18n.fishDisplayName(storedName, "en"))
        assertEquals("Chub Mackerel", service.I18n.fishDisplayName(label, "en"))
        assertEquals(storedName, service.I18n.fish(storedName, "ru"))
        assertEquals("Лосось атлантический", service.I18n.fishDisplayName("Атлантический лосось", "ru"))
        assertEquals("Лосось атлантический", service.I18n.fishDisplayName("Лосось атлантический", "ru"))
        assertEquals("Морской конёк", service.I18n.fishDisplayName("Морской конёк", "ru"))
        assertEquals("Тетра чёрный неон", service.I18n.fishDisplayName("Тетра чёрный неон", "ru"))
        assertNotNull(generateCatchImage(storedName, "Тасаки-Каннон", label, weightKg = 1.0, rarity = "common", lang = "ru"))
    }

    @Test
    fun `webp event backgrounds are readable by imageio`() {
        assertTrue(
            ImageIO.getImageReadersByFormatName("webp").hasNext(),
            "WebP event location backgrounds must be readable for catch cards",
        )
    }

    @Test
    fun `packaged event fish sprites have transparent corners`() {
        listOf(
            "webapp/assets/fish/morskaya_minoga.png",
            "webapp/assets/fish/evropeiskaya_aloza.png",
            "webapp/assets/fish/pikeminnou_severniy.png",
            "webapp/assets/fish/chizelmaut.png",
            "webapp/assets/fish/pimut.png",
            "webapp/assets/fish/okun_malorotiy.png",
            "webapp/assets/fish/somik_kanalniy.png",
            "webapp/assets/fish/sudak_svetlopery.png",
            "webapp/assets/fish/aloza_amerikanskaya.png",
            "webapp/assets/fish/kizhuch.png",
            "webapp/assets/fish/nerka.png",
            "webapp/assets/fish/forel_stalnogolovaya.png",
            "webapp/assets/fish/minoga_tihookeanskaya.png",
            "webapp/assets/fish/chavycha.png",
            "webapp/assets/fish/osetr_beliy.png",
            "webapp/assets/fish/curimbata.png",
            "webapp/assets/fish/piraputanga.png",
            "webapp/assets/fish/piavucu.png",
            "webapp/assets/fish/cachara.png",
            "webapp/assets/fish/falkneri_stingray.png",
            "webapp/assets/fish/golden_dorado.png",
            "webapp/assets/fish/pintado.png",
            "webapp/assets/fish/black_phantom_tetra.png",
            "webapp/assets/fish/jurupoca.png",
            "webapp/assets/fish/palmito.png",
            "webapp/assets/fish/barbado.png",
            "webapp/assets/fish/pati.png",
            "webapp/assets/fish/jau.png",
            "webapp/assets/fish/chub_mackerel.png",
            "webapp/assets/fish/red_seabream.png",
            "webapp/assets/fish/japanese_cutlassfish.png",
            "webapp/assets/fish/barred_knifejaw.png",
            "webapp/assets/fish/japanese_amberjack.png",
            "webapp/assets/fish/longtooth_grouper.png",
            "webapp/assets/fish/japanese_lates.png",
        ).forEach { path ->
            val image = javaClass.classLoader.getResourceAsStream(path)?.use(ImageIO::read)
            assertNotNull(image, "Missing gameplay sprite: $path")
            assertEquals(1024, image.width, "Gameplay sprite width must be square: $path")
            assertEquals(1024, image.height, "Gameplay sprite height must be square: $path")

            val corners = listOf(
                image.getRGB(0, 0),
                image.getRGB(image.width - 1, 0),
                image.getRGB(0, image.height - 1),
                image.getRGB(image.width - 1, image.height - 1),
            )
            assertTrue(
                // Generated transparent PNGs can retain one alpha quantization level.
                corners.all { pixel -> (pixel ushr 24) <= 1 },
                "Gameplay sprite must have transparent corners: $path",
            )
        }
    }

    @Test
    fun `regular catch cards use packaged fish and background without originals`() {
        val classLoader = javaClass.classLoader
        assertNull(classLoader.getResource("webapp/assets/originals/fish/karas.png"))
        assertNull(classLoader.getResource("webapp/assets/originals/backgrounds/pond.png"))

        listOf("Карась", "Щука", "Сиган золотистый", "Сиган коричневопятнистый").forEach { name ->
            val bytes = generateCatchImage(
                fishInternalName = name,
                locationInternalName = "Пруд",
                displayFishName = name,
                displayLocationName = "Пруд",
                weightKg = 1.0,
                rarity = "common",
                lang = "ru",
            )
            assertNotNull(bytes, "Missing catch card for $name")
            val card = bytes.inputStream().use(ImageIO::read)
            assertEquals(1024, card.width)
            assertEquals(1024, card.height)
            assertEquals(255, card.getRGB(0, 0) ushr 24, "Missing pond background for $name")
        }
    }

    @Test
    fun `porto amolar event fish render localized catch cards`() {
        assertEquals("Porto Amolar", service.I18n.location("Порту-Амолар", "en"))
        listOf("Куримбата", "Пирапутанга", "Пиавусу", "Качара", "Скат Фалькнера", "Дорадо золотой", "Пинтадо",
            "Чёрный фантом", "Журупока", "Пальмито", "Барбадо", "Пати", "Жау")
            .forEach { name ->
                val english = service.I18n.fish(name, "en")
                assertTrue(english != name, "Missing English fish name: $name")
                val bytes = generateCatchImage(
                    fishInternalName = name,
                    locationInternalName = "Порту-Амолар",
                    displayFishName = english,
                    displayLocationName = "Porto Amolar",
                    weightKg = 2.0,
                    rarity = "legendary",
                    lang = "en",
                )
                assertNotNull(bytes, "Missing share card for $name")
                val card = bytes.inputStream().use(ImageIO::read)
                assertEquals(1024, card.width)
                assertEquals(1024, card.height)
            }
    }

    @Test
    fun `tasaki kannon event fish render localized catch cards`() {
        assertEquals("Tasaki Kannon", service.I18n.location("Тасаки-Каннон", "en"))
        listOf("Японская скумбрия", "Красный пагр", "Японская сабля-рыба", "Полосатый ножезуб",
            "Жёлтохвостая лакедра", "Длиннозубый групер", "Японский латес")
            .forEach { name ->
                val english = service.I18n.fish(name, "en")
                assertTrue(english != name, "Missing English fish name: $name")
                val bytes = generateCatchImage(
                    fishInternalName = name,
                    locationInternalName = "Тасаки-Каннон",
                    displayFishName = english,
                    displayLocationName = "Tasaki Kannon",
                    weightKg = 2.0,
                    rarity = "legendary",
                    lang = "en",
                )
                assertNotNull(bytes, "Missing share card for $name")
                val card = bytes.inputStream().use(ImageIO::read)
                assertEquals(1024, card.width)
                assertEquals(1024, card.height)
            }
    }
}
