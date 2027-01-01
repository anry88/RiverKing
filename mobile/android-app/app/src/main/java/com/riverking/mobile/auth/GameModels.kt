package com.riverking.mobile.auth

import kotlinx.serialization.Serializable

@Serializable
data class ApiErrorDto(
    val error: String? = null,
    val message: String? = null,
)

@Serializable
data class DailyRewardItemDto(
    val name: String,
    val qty: Int,
)

@Serializable
data class LocationDto(
    val id: Long,
    val name: String,
    val unlockKg: Double,
    val unlocked: Boolean,
    val eventId: Long? = null,
    val imageUrl: String? = null,
    val castZone: CastZoneDto? = null,
    val isEvent: Boolean = false,
    val lockedReason: String? = null,
)

@Serializable
data class CastZonePointDto(
    val x: Double,
    val y: Double,
)

@Serializable
data class CastZoneDto(
    val points: List<CastZonePointDto> = emptyList(),
)

@Serializable
data class RodDto(
    val id: Long,
    val code: String,
    val name: String,
    val unlockKg: Double,
    val unlocked: Boolean,
    val bonusWater: String? = null,
    val bonusPredator: Boolean? = null,
    val priceStars: Int? = null,
    val packId: String? = null,
)

@Serializable
data class RecentDto(
    val id: Long,
    val fish: String,
    val weight: Double,
    val location: String,
    val rarity: String,
    val at: String,
)

@Serializable
data class LureDto(
    val id: Long,
    val name: String,
    val qty: Int,
    val predator: Boolean,
    val water: String,
    val rarityBonus: Double,
    val displayName: String = name,
    val description: String = "",
    val code: String? = null,
)

@Serializable
data class StartCastResultDto(
    val currentLureId: Long? = null,
    val lureChanged: Boolean = false,
    val newLureName: String? = null,
    val recommendedRodId: Long? = null,
    val recommendedRodCode: String? = null,
    val recommendedRodName: String? = null,
    val recommendedRodUnlocked: Boolean? = null,
    val recommendedRodPriceStars: Int? = null,
    val recommendedRodPackId: String? = null,
    val hasBite: Boolean? = null,
    val waitSeconds: Int? = null,
    val remainingMillis: Long? = null,
)

@Serializable
internal data class DurableStartRequestDto(val operationId: String, val issuedAtMs: Long)

@Serializable
internal data class DurableStartResultDto(val castId: String, val result: StartCastResultDto)

@Serializable
data class HookRequestDto(
    val wait: Int,
    val reaction: Double,
)

@Serializable
data class HookResultDto(
    val success: Boolean,
    val autoFish: Boolean,
    val hookedFish: HookedFishDto? = null,
    val challenge: HookChallengeDto? = null,
    val outcome: String? = null,
)

@Serializable
data class HookedFishDto(
    val fishId: Long,
    val fish: String,
    val weight: Double,
    val location: String,
    val rarity: String,
)

@Serializable
data class HookChallengeDto(
    val tapGoal: Int,
    val durationMs: Int,
    val struggleIntensity: Double,
)

@Serializable
data class CastRequestDto(
    val wait: Int,
    val reaction: Double,
    val success: Boolean,
)

@Serializable
internal data class DurableFishingStateDto(
    val castId: String,
    val phase: String,
    val result: CastResultDto? = null,
    val hook: HookResultDto? = null,
    val plan: StartCastResultDto? = null,
)

@Serializable
internal data class PendingFishingFinish(
    val ownerId: Long,
    val castId: String,
    val command: CastRequestDto,
    val savedAt: Long,
)

@Serializable
data class CatchDto(
    val id: Long,
    val fish: String,
    val weight: Double,
    val location: String,
    val rarity: String,
    val userId: Long? = null,
    val fishId: Long? = null,
    val user: String? = null,
    val at: String? = null,
    val rank: Int? = null,
    val prizeCoins: Int? = null,
    val locationImageUrl: String? = null,
)

@Serializable
data class QuestUpdateDto(
    val code: String,
    val period: String,
    val rewardCoins: Int,
    val name: String = "",
)

@Serializable
data class AchievementUnlockDto(
    val code: String,
    val newLevelIndex: Int,
)

@Serializable
data class CastResultDto(
    val caught: Boolean,
    val catch: CatchDto? = null,
    val autoFish: Boolean = false,
    val unlockedLocations: List<String> = emptyList(),
    val unlockedRods: List<String> = emptyList(),
    val coins: Int = 0,
    val totalCoins: Long? = null,
    val todayCoins: Long? = null,
    val achievements: List<AchievementUnlockDto> = emptyList(),
    val questUpdates: List<QuestUpdateDto> = emptyList(),
    val questProgressChanged: Boolean = false,
    val outcome: String? = null,
)

@Serializable
data class DailyClaimResponseDto(
    val lures: List<LureDto> = emptyList(),
    val currentLureId: Long? = null,
    val dailyStreak: Int = 0,
)

@Serializable
data class PrizeSpecDto(
    val packageId: String,
    val qty: Int,
    val coins: Int? = null,
)

@Serializable
data class LeaderboardEntryDto(
    val rank: Int,
    val userId: Long? = null,
    val user: String? = null,
    val value: Double,
    val catchId: Long? = null,
    val fish: String? = null,
    val fishId: Long? = null,
    val location: String? = null,
    val at: Long? = null,
    val prize: PrizeSpecDto? = null,
)

@Serializable
data class TournamentDto(
    val id: Long,
    val name: String,
    val startTime: Long,
    val endTime: Long,
    val fish: String? = null,
    val fishRarity: String? = null,
    val location: String? = null,
    val metric: String,
    val prizePlaces: Int,
)

@Serializable
data class CurrentTournamentDto(
    val tournament: TournamentDto,
    val leaderboard: List<LeaderboardEntryDto>,
    val mine: LeaderboardEntryDto? = null,
)

@Serializable
data class SpecialEventDto(
    val id: Long,
    val name: String,
    val startTime: Long,
    val endTime: Long,
    val imageUrl: String? = null,
    val castZone: CastZoneDto? = null,
)

@Serializable
data class SpecialEventClubEntryDto(
    val rank: Int,
    val clubId: Long,
    val club: String,
    val value: Double,
    val prize: PrizeSpecDto? = null,
)

@Serializable
data class SpecialEventPersonalEntryDto(
    val rank: Int,
    val userId: Long,
    val user: String? = null,
    val value: Double,
    val catchId: Long? = null,
    val fish: String,
    val fishId: Long,
    val rarity: String,
    val weight: Double,
    val at: Long,
    val prize: PrizeSpecDto? = null,
)

@Serializable
data class SpecialEventClubMemberEntryDto(
    val rank: Int,
    val userId: Long,
    val user: String? = null,
    val role: String = "",
    val value: Double = 0.0,
    val catchId: Long? = null,
    val fish: String? = null,
    val fishId: Long? = null,
    val rarity: String? = null,
    val weight: Double? = null,
    val at: Long? = null,
)

@Serializable
data class SpecialEventClubMemberLeaderboardsDto(
    val totalWeight: List<SpecialEventClubMemberEntryDto> = emptyList(),
    val totalCount: List<SpecialEventClubMemberEntryDto> = emptyList(),
    val topFish: List<SpecialEventClubMemberEntryDto> = emptyList(),
)

@Serializable
data class SpecialEventLeaderboardsDto(
    val totalWeight: List<SpecialEventClubEntryDto> = emptyList(),
    val totalCount: List<SpecialEventClubEntryDto> = emptyList(),
    val personalFish: List<SpecialEventPersonalEntryDto> = emptyList(),
    val mineTotalWeight: SpecialEventClubEntryDto? = null,
    val mineTotalCount: SpecialEventClubEntryDto? = null,
    val minePersonalFish: SpecialEventPersonalEntryDto? = null,
)

@Serializable
data class SpecialEventResponseDto(
    val event: SpecialEventDto,
    val leaderboards: SpecialEventLeaderboardsDto,
    val clubMembers: SpecialEventClubMemberLeaderboardsDto? = null,
)

@Serializable
data class PrizeDto(
    val id: Long,
    val packageId: String,
    val qty: Int,
    val rank: Int,
    val coins: Int? = null,
    val source: String = "tournament",
    val sourceLabel: String? = null,
    val displayName: String? = null,
)

@Serializable
data class FishBriefDto(
    val name: String,
    val rarity: String,
)

@Serializable
data class GuideLocationDto(
    val id: Long,
    val name: String,
    val fish: List<FishBriefDto>,
    val lures: List<String>,
    val imageUrl: String? = null,
    val isEvent: Boolean = false,
    val startTime: Long? = null,
    val endTime: Long? = null,
    val isPastEvent: Boolean? = null,
)

@Serializable
data class GuideLocationsPageDto(
    val locations: List<GuideLocationDto> = emptyList(),
    val nextOffset: Long? = null,
    val hasMore: Boolean = false,
)

@Serializable
data class GuideFishDto(
    val id: Long,
    val name: String,
    val rarity: String,
    val locationIds: List<Long>,
    val locations: List<String>,
    val lures: List<String>,
)

@Serializable
data class GuideLureDto(
    val name: String,
    val fish: List<FishBriefDto>,
    val locations: List<String>,
)

@Serializable
data class GuideRodDto(
    val code: String,
    val name: String,
    val unlockKg: Double,
    val bonusWater: String? = null,
    val bonusPredator: Boolean? = null,
)

@Serializable
data class GuideDto(
    val locations: List<GuideLocationDto>,
    val fish: List<GuideFishDto>,
    val lures: List<GuideLureDto>,
    val rods: List<GuideRodDto>,
)

@Serializable
data class AchievementDto(
    val code: String,
    val name: String,
    val description: String,
    val level: String,
    val levelIndex: Int,
    val progress: Double,
    val target: Int,
    val progressLabel: String,
    val targetLabel: String,
    val claimable: Boolean,
)

@Serializable
data class QuestDto(
    val code: String,
    val period: String,
    val name: String,
    val description: String,
    val progress: Int,
    val target: Int,
    val rewardCoins: Int,
    val completed: Boolean,
)

@Serializable
data class ClubQuestSectionDto(
    val available: Boolean = false,
    val message: String? = null,
    val quests: List<QuestDto> = emptyList(),
)

@Serializable
data class QuestListDto(
    val daily: List<QuestDto>,
    val weekly: List<QuestDto>,
    val club: ClubQuestSectionDto = ClubQuestSectionDto(),
)

@Serializable
data class AchievementRewardDto(
    val pack: String = "",
    val qty: Int = 1,
    val coins: Int? = null,
    val displayName: String? = null,
)

@Serializable
data class AchievementClaimDto(
    val code: String,
    val rewards: List<AchievementRewardDto> = emptyList(),
)

@Serializable
data class ShopPackageItemDto(
    val name: String,
    val qty: Int,
)

@Serializable
data class ShopPackageDto(
    val id: String,
    val name: String,
    val desc: String,
    val price: Int,
    val until: String? = null,
    val originalPrice: Int? = null,
    val discountStart: String? = null,
    val discountEnd: String? = null,
    val coinPrice: Int? = null,
    val rodCode: String? = null,
    val items: List<ShopPackageItemDto> = emptyList(),
)

@Serializable
data class ShopCategoryDto(
    val id: String,
    val name: String,
    val packs: List<ShopPackageDto> = emptyList(),
)

@Serializable
data class ShopPurchaseResultDto(
    val lures: List<LureDto> = emptyList(),
    val currentLureId: Long? = null,
)

@Serializable
data class ReferralInfoDto(
    val token: String,
    val invited: List<String> = emptyList(),
    val link: String,
    val telegramLink: String = link,
    val androidShareText: String = "",
    val webFallbackLink: String = link,
)

@Serializable
data class ReferralLinkDto(
    val token: String,
    val link: String,
    val telegramLink: String = link,
    val androidShareText: String = "",
    val webFallbackLink: String = link,
)

@Serializable
data class ReferralRewardDto(
    val packageId: String,
    val qty: Int,
    val name: String,
)

@Serializable
data class ClubMemberDto(
    val userId: Long,
    val name: String? = null,
    val role: String,
    val coins: Int,
)

@Serializable
data class ClubWeekDto(
    val weekStart: String,
    val totalCoins: Int,
    val members: List<ClubMemberDto> = emptyList(),
)

@Serializable
data class ClubQuestMemberDto(
    val userId: Long = 0,
    val name: String? = null,
    val role: String = "",
    val progress: Int = 0,
)

@Serializable
data class ClubQuestDto(
    val code: String = "",
    val name: String = "",
    val description: String = "",
    val progress: Int = 0,
    val target: Int = 0,
    val rewardCoins: Int = 0,
    val completed: Boolean = false,
    val members: List<ClubQuestMemberDto> = emptyList(),
)

@Serializable
data class ClubQuestWeekDto(
    val weekStart: String = "",
    val quests: List<ClubQuestDto> = emptyList(),
)

@Serializable
data class ClubDetailsDto(
    val id: Long,
    val name: String,
    val role: String,
    val memberCount: Int,
    val capacity: Int,
    val info: String,
    val minJoinWeightKg: Double,
    val recruitingOpen: Boolean,
    val currentWeek: ClubWeekDto,
    val previousWeek: ClubWeekDto,
    val currentQuestWeek: ClubQuestWeekDto = ClubQuestWeekDto(),
    val previousQuestWeek: ClubQuestWeekDto = ClubQuestWeekDto(),
)

@Serializable
data class ClubChatMessageDto(
    val id: Long,
    val message: String,
    val createdAt: String,
)

@Serializable
data class ClubChatSendRequestDto(
    val text: String,
)

@Serializable
data class ClubSummaryDto(
    val id: Long,
    val name: String,
    val memberCount: Int,
    val capacity: Int,
    val info: String,
    val minJoinWeightKg: Double,
    val recruitingOpen: Boolean,
)

@Serializable
data class ClubCreateRequestDto(
    val name: String,
)

@Serializable
data class ClubInfoRequestDto(
    val info: String,
)

@Serializable
data class ClubSettingsRequestDto(
    val minJoinWeightKg: Double,
    val recruitingOpen: Boolean,
)

@Serializable
data class PlayPurchaseCompleteRequestDto(
    val purchaseToken: String,
    val orderId: String? = null,
    val purchaseTimeMillis: Long? = null,
)

@Serializable
data class RarityStatDto(
    val rarity: String,
    val count: Long,
    val weight: Double,
)

@Serializable
data class CatchStatsDto(
    val totalWeight: Double,
    val totalCount: Long,
    val byRarity: List<RarityStatDto> = emptyList(),
)
