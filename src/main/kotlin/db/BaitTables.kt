package db

import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.javatime.timestamp

object BaitRuleVersions : Table("bait_rule_versions") {
    val version = integer("rules_version")
    val digest = varchar("digest", 64)
    override val primaryKey = PrimaryKey(version)
}

object BaitProfiles : Table("bait_profiles") {
    val version = reference("rules_version", BaitRuleVersions.version)
    val lure = reference("lure_id", Lures)
    val family = varchar("family", 64)
    val rarities = varchar("rarities", 80)
    val nameRu = varchar("name_ru", 100)
    val nameEn = varchar("name_en", 100)
    val hintRu = text("hint_ru")
    val hintEn = text("hint_en")
    val guideRu = text("guide_ru")
    val guideEn = text("guide_en")
    override val primaryKey = PrimaryKey(version, lure)
}

object KeepnetCategories : Table("keepnet_categories") {
    val code = varchar("code", 48)
    val water = varchar("water", 8)
    val group = varchar("fish_group", 16)
    val size = varchar("fish_size", 8)
    val units = integer("units").check { it.between(1, 3) }
    override val primaryKey = PrimaryKey(code)
    init { uniqueIndex(water, group, size) }
}

object KeepnetInventory : Table("keepnet_inventory") {
    val user = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val category = reference("category", KeepnetCategories.code)
    // A large fish can be spent partially. Store the remaining units, not the number of fish.
    val units = long("units").check { it greaterEq 0L }
    override val primaryKey = PrimaryKey(user, category)
}

// Durable cast receipts expire. Keep a permanent credit per landed cast and catch.
object KeepnetCatchCredits : Table("keepnet_catch_credits") {
    val catchId = reference("catch_id", Catches, onDelete = ReferenceOption.CASCADE)
    val castId = uuid("cast_id").uniqueIndex()
    val user = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val version = reference("rules_version", BaitRuleVersions.version)
    val category = reference("category", KeepnetCategories.code)
    val units = integer("units").check { it.between(1, 3) }
    val createdAt = timestamp("created_at")
    override val primaryKey = PrimaryKey(catchId)
    init { index(false, user, createdAt) }
}

object FishDietProfiles : Table("fish_diet_profiles") {
    val version = reference("rules_version", BaitRuleVersions.version)
    val fish = reference("fish_id", Fish)
    val code = varchar("species_code", 100)
    val category = reference("category", KeepnetCategories.code)
    val diet = varchar("diet", 64)
    val dietRu = text("diet_ru")
    val dietEn = text("diet_en")
    override val primaryKey = PrimaryKey(version, fish)
    init { uniqueIndex(version, code) }
}

object FishBaitPreferences : Table("fish_bait_preferences") {
    val version = integer("rules_version")
    val fish = reference("fish_id", Fish)
    val lure = reference("lure_id", Lures)
    val role = varchar("preference_role", 16)
    val strength = double("strength").check { it.between(0.0, 1.0) }
    override val primaryKey = PrimaryKey(version, fish, lure)
    init {
        foreignKey(version, fish, target = FishDietProfiles.primaryKey)
        foreignKey(version, lure, target = BaitProfiles.primaryKey)
        index(false, version, lure, fish)
    }
}

object LocationBiomes : Table("location_biomes") {
    val version = reference("rules_version", BaitRuleVersions.version)
    val location = reference("location_id", Locations, onDelete = ReferenceOption.CASCADE)
    val tags = text("tags")
    val descriptionRu = text("description_ru")
    val descriptionEn = text("description_en")
    override val primaryKey = PrimaryKey(version, location)
}

object BaitRecipes : Table("bait_recipes") {
    val version = integer("rules_version")
    val output = reference("output_lure_id", Lures)
    val quantity = integer("quantity").check { it greater 0 }
    val coins = integer("coins").check { it greater 0 }
    val units = integer("units").check { it greater 0 }
    val minimum = integer("minimum_units").check { it greaterEq 0 }
    override val primaryKey = PrimaryKey(version, output)
    init {
        foreignKey(version, output, target = BaitProfiles.primaryKey)
        check { minimum lessEq units }
        check { units greater (quantity * 3) }
    }
}

// Every row is an eligible source of units. Only the marked subset satisfies the recipe minimum.
object BaitRecipeCategories : Table("bait_recipe_categories") {
    val version = integer("rules_version")
    val output = reference("output_lure_id", Lures)
    val category = reference("category", KeepnetCategories.code)
    val countsTowardMinimum = bool("counts_toward_minimum")
    override val primaryKey = PrimaryKey(version, output, category)
    init { foreignKey(version, output, target = BaitRecipes.primaryKey) }
}

object BaitCraftLog : LongIdTable("bait_craft_log") {
    val user = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val operation = uuid("operation_key")
    val version = integer("rules_version")
    val output = reference("output_lure_id", Lures)
    val batches = integer("batches").check { it greater 0 }
    val quantity = integer("quantity").check { it greater 0 }
    val coins = long("coins").check { it greater 0L }
    val createdAt = timestamp("created_at")
    init {
        foreignKey(version, output, target = BaitRecipes.primaryKey)
        uniqueIndex(user, operation)
        index(false, user, createdAt)
    }
}

object BaitCraftInputs : Table("bait_craft_inputs") {
    val craft = reference("craft_id", BaitCraftLog, onDelete = ReferenceOption.CASCADE)
    val category = reference("category", KeepnetCategories.code)
    val units = long("units").check { it greater 0L }
    override val primaryKey = PrimaryKey(craft, category)
}

// Server only. Old PendingCatches and durable request/response records stay intact.
object BaitActiveCasts : Table("bait_active_casts") {
    val castId = uuid("cast_id")
    val user = reference("user_id", Users, onDelete = ReferenceOption.CASCADE).uniqueIndex()
    val version = integer("rules_version")
    val lure = reference("lure_id", Lures)
    val location = reference("location_id", Locations)
    val startedAt = timestamp("started_at")
    val deadline = timestamp("deadline").index()
    val outcome = varchar("outcome", 12)
    val biteAt = timestamp("bite_at").nullable()
    val fish = reference("fish_id", Fish).nullable()
    val weight = double("weight").nullable()
    override val primaryKey = PrimaryKey(castId)
    init {
        foreignKey(version, lure, target = BaitProfiles.primaryKey)
        check { deadline greater startedAt }
        check {
            ((outcome eq "NO_BITE") and biteAt.isNull() and fish.isNull() and weight.isNull()) or
                ((outcome eq "BITE") and biteAt.isNotNull() and (biteAt greaterEq startedAt) and
                    (biteAt lessEq deadline) and fish.isNotNull() and weight.isNotNull() and (weight greater 0.0))
        }
    }
}
