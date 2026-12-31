BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout='12s';
SET LOCAL lock_timeout='1s';
SET LOCAL TIME ZONE 'UTC';
WITH period AS (SELECT current_date-28 AS since, current_date AS until),
flows AS (
 SELECT user_id,created_at t,'fish' k,coins v FROM catches,period WHERE created_at>=since
 UNION ALL SELECT user_id,created_at,'rating',coins FROM ratingprizes WHERE claimed
 UNION ALL SELECT user_id,completed_at,'quest-'||period,reward_coins FROM questprogress
 UNION ALL SELECT user_id,created_at,'clubquest',reward_coins FROM clubquestrewardrecipients
 UNION ALL SELECT user_id,created_at,'club',coins FROM clubweeklyrewards WHERE claimed
 UNION ALL SELECT user_id,end_time,'tourney',qty FROM userprizes JOIN tournaments ON tournaments.id=tournament_id WHERE package_id='coins' AND claimed
 UNION ALL SELECT user_id,created_at,'event',qty FROM specialeventprizes WHERE package_id='coins' AND claimed
), income AS (
 SELECT user_id,count(*) FILTER(WHERE k='fish') n,sum(v) gross,
 sum(v) FILTER(WHERE k='fish') fish,
 sum(v) FILTER(WHERE k='rating') rating,
 sum(v) FILTER(WHERE k='club') club,
 sum(v) FILTER(WHERE k='clubquest') clubquests,
 sum(v) FILTER(WHERE k LIKE 'quest-%') quests,
 sum(v) FILTER(WHERE k='tourney') tourney,
 sum(v) FILTER(WHERE k='event') event
 FROM flows,period WHERE t>=since AND t<until GROUP BY user_id
), stock AS (
 SELECT user_id,sum(qty) qty,sum(qty) FILTER(WHERE rarity_bonus>0) plus
 FROM inventorylures JOIN lures ON lure_id=lures.id GROUP BY user_id
), profiles AS (
 SELECT CASE WHEN registration_source='bot' THEN CASE WHEN n>=3500 THEN 'bot-heavy' ELSE 'bot' END
 WHEN created_at>=since THEN 'new' WHEN n>=3000 THEN 'veteran-active'
 WHEN n>=100 THEN 'active' ELSE 'light' END cohort,
 coins,coalesce(qty,0) qty,coalesce(plus,0) plus,auto_fish_until>now() auto,
 n,gross,fish,rating,club,clubquests,quests,tourney,event
 FROM users u LEFT JOIN income i ON u.id=i.user_id LEFT JOIN stock s ON u.id=s.user_id CROSS JOIN period
 WHERE n>0 OR registration_source='bot'
)
SELECT current_date-28 start_utc,current_date end_utc_exclusive,cohort,count(*) profiles,
 count(*) FILTER(WHERE auto) auto_now,sum(n) landed,sum(gross) gross,sum(fish) fish,
 coalesce(sum(rating),0) rating,coalesce(sum(club),0) club,coalesce(sum(clubquests),0) clubquests,
 coalesce(sum(quests),0) quests,coalesce(sum(tourney),0) tourney,coalesce(sum(event),0) event,
 percentile_disc(.5) WITHIN GROUP(ORDER BY coins) median_coins,
 percentile_disc(.5) WITHIN GROUP(ORDER BY qty) median_baits,sum(plus) plus_stock,
 sum(qty) stock,sum(coins) wallets
 FROM profiles GROUP BY cohort ORDER BY cohort;
ROLLBACK;
