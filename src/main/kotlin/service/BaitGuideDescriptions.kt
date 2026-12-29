package service

// Display text can change independently of the immutable v1 balance catalogue.
internal fun baitGuideDescription(code: String, en: Boolean): String {
    fun text(ru: String, english: String) = if (en) english else ru
    return when (code) {
        "sweet_corn" -> text(
            "Яркое сладкое зерно хорошо заметно на тёмном дне. Привлекает мирную рыбу, которая ищет растительный корм.",
            "A bright, sweet kernel stands out against a dark bottom. It attracts non-predatory fish that feed on plants.",
        )
        "earthworm" -> text(
            "Мягкий червь извивается на крючке. На него клюют и мирные донные рыбы, и небольшие хищники.",
            "A soft worm wriggles on the hook. It attracts both bottom-feeding non-predators and smaller predators.",
        )
        "mussel_meat" -> text(
            "Мягкая мякоть с запахом моря. Её подбирают у дна мирные рыбы и хищники, питающиеся моллюсками.",
            "Soft flesh with a briny scent. Both non-predators and predators that feed on shellfish pick it up near the bottom.",
        )
        "cut_fish" -> text(
            "Сочная полоска мякоти оставляет в воде запах. На него идут пресноводные и морские хищники.",
            "A juicy strip of flesh leaves a scent trail that draws freshwater and saltwater predators.",
        )
        "fish_boilies" -> text(
            "Плотные шарики из рыбной муки долго держат форму. Особенно интересны крупной мирной рыбе, которая кормится у дна.",
            "Firm fishmeal balls hold their shape underwater. They appeal to large non-predatory bottom feeders.",
        )
        "krill_boilies" -> text(
            "Шарики с крошкой рачков пахнут даже в холодной воде. Привлекают мирную рыбу, ищущую корм у дна.",
            "These balls of crushed crustaceans release their scent even in cold water. They attract non-predatory bottom feeders.",
        )
        "fishmeal_dough" -> text(
            "Мягкое тесто понемногу осыпается с крючка. Частицы подбирают мирные рыбы, питающиеся у дна и в толще воды.",
            "Soft dough sheds tiny crumbs that attract non-predatory fish near the bottom and in midwater.",
        )
        "spirulina_pellets" -> text(
            "Зелёные гранулы размокают и пахнут водорослями. Их охотно берёт мирная рыба, которая объедает подводную растительность.",
            "Green pellets soften and release the scent of algae. They appeal to non-predatory fish that graze on aquatic plants.",
        )
        "halibut_pellets" -> text(
            "Тяжёлые гранулы постепенно выделяют рыбий жир. На них клюют мирные донные рыбы и хищники.",
            "Heavy pellets slowly release fish oil. Both non-predatory bottom feeders and predators take them.",
        )
        "fermented_fish_bait" -> text(
            "Густая паста с сильным запахом заметна даже в мутной воде. Особенно привлекает хищников, ищущих добычу по запаху.",
            "A thick paste with a strong scent that carries through murky water. It appeals to predators that hunt by smell.",
        )
        "maggot" -> text(
            "Светлая подвижная личинка выделяется на тёмном грунте. Её берут мирные рыбы и хищники, питающиеся насекомыми.",
            "A pale, wriggling larva stands out on dark sediment. It attracts non-predators and insect-eating predators.",
        )
        "caddisfly_larva" -> text(
            "Нежная личинка похожа на естественный корм среди камней. Её подбирают мирные рыбы и охотящиеся у дна хищники.",
            "A tender larva resembles the food found between stones. It attracts non-predators and predators that hunt near the bottom.",
        )
        "leech" -> text(
            "Гибкое тельце изгибается в воде. Движение привлекает пресноводных хищников и всеядную рыбу.",
            "A flexible body twists in the water. The movement attracts freshwater predators and omnivorous fish.",
        )
        "amphipod" -> text(
            "Мелкий рачок с тонким панцирем. Им интересуются мирные рыбы и хищники, выискивающие мелкую добычу у дна.",
            "A tiny crustacean with a thin shell. It attracts non-predators and predators searching the bottom for small prey.",
        )
        "crayfish" -> text(
            "Плотное мясо под панцирем пахнет свежей добычей. На него идут прежде всего пресноводные хищники.",
            "Firm meat beneath the shell gives off the scent of fresh prey. It mainly attracts freshwater predators.",
        )
        "live_minnow" -> text(
            "Живая рыбка на крючке движется рывками. За ней бросаются хищники, которые охотятся из засады или преследуют добычу.",
            "A small live baitfish darts on the hook. It attracts both ambush predators and active hunters.",
        )
        "marine_shrimp" -> text(
            "Сочная мякоть и тонкий панцирь. На эту приманку клюют морские хищники и мирная рыба, питающаяся рачками.",
            "Juicy flesh in a thin shell. It attracts marine predators and non-predatory fish that eat crustaceans.",
        )
        "krill" -> text(
            "Мелкие рачки образуют в воде ароматное облачко. Их берут мирные рыбы и хищники, питающиеся мелкой добычей.",
            "Tiny crustaceans release a cloud of scent. They appeal to non-predators and predators that feed on small prey.",
        )
        "ragworm" -> text(
            "Длинный червь шевелится у дна. Привлекает мирных рыб и хищников, которые ищут корм в песке и иле.",
            "A long worm moves along the bottom. It attracts non-predators and predators that probe sand and silt for food.",
        )
        "crab_meat" -> text(
            "Волокнистое мясо хорошо держится на крючке. Особенно привлекает морских хищников, питающихся ракообразными.",
            "Fibrous meat stays on the hook. It especially attracts marine predators that feed on crustaceans.",
        )
        "scallop_meat" -> text(
            "Нежная светлая мякоть заметна на дне. Её берут мирные рыбы и хищники, которые кормятся моллюсками.",
            "Pale, tender flesh stands out on the bottom. It attracts both non-predators and predators that eat shellfish.",
        )
        "squid_strips" -> text(
            "Упругая полоска колышется на течении. На её движение реагируют прежде всего морские хищники.",
            "A springy strip flutters in the current. Marine predators are especially drawn to its movement.",
        )
        "sardine" -> text(
            "Серебристая рыбка с жирной мякотью. Её блеск и запах привлекают хищников, охотящихся на стайную рыбу.",
            "A silvery baitfish with oily flesh. Its flash and scent attract predators that hunt schooling fish.",
        )
        "herring_chunks" -> text(
            "Кусочки жирной мякоти оставляют маслянистый след. Он привлекает морских и пресноводных хищников.",
            "Chunks of fatty flesh leave an oily trail that attracts saltwater and freshwater predators.",
        )
        "mackerel_chunks" -> text(
            "Плотные кусочки с ярким рыбным запахом. На них клюют хищники, которые разыскивают добычу по запаху.",
            "Firm chunks carry a strong fish scent. They attract predators that track prey by smell.",
        )
        "eel_strips" -> text(
            "Длинные полоски с прочной кожей изгибаются на течении. Интересуют крупных хищников в пресной и морской воде.",
            "Long, tough-skinned strips twist in the current. They appeal to large freshwater and saltwater predators.",
        )
        "ballyhoo" -> text(
            "Вытянутая рыбка с серебристыми боками. Её силуэт привлекает морских хищников, преследующих добычу в открытой воде.",
            "A slender baitfish with silvery flanks. Its silhouette attracts marine predators that chase prey in open water.",
        )
        "octopus_tentacles" -> text(
            "Упругие щупальца шевелятся даже на слабом течении. Привлекают морских хищников, которые охотятся на моллюсков.",
            "Firm tentacles sway even in a gentle current. They attract marine predators that hunt molluscs.",
        )
        else -> ""
    }
}
