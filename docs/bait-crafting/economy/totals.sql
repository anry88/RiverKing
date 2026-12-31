-- Only group totals. No profile rows or identifiers are returned.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout='10s';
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
 SELECT user_id,
   sum(qty) FILTER(WHERE water='fresh' AND NOT predator AND rarity_bonus=0) corn,
   sum(qty) FILTER(WHERE water='fresh' AND predator AND rarity_bonus=0) worm,
   sum(qty) FILTER(WHERE water='salt' AND NOT predator AND rarity_bonus=0) mussel,
   sum(qty) FILTER(WHERE water='salt' AND predator AND rarity_bonus=0) cut,
   sum(qty) FILTER(WHERE water='fresh' AND NOT predator AND rarity_bonus>0) boilies,
   sum(qty) FILTER(WHERE water='fresh' AND predator AND rarity_bonus>0) live,
   sum(qty) FILTER(WHERE water='salt' AND NOT predator AND rarity_bonus>0) scallop,
   sum(qty) FILTER(WHERE water='salt' AND predator AND rarity_bonus>0) squid
 FROM inventorylures JOIN lures ON lure_id=lures.id GROUP BY user_id
), activity AS (
 SELECT c.user_id,count(*) AS n,count(distinct c.created_at::date) AS days,
        count(*) FILTER (WHERE l.special_event_id IS NULL AND l.unlock_kg>=650
                          AND l.unlock_kg NOT IN (900,1100)) AS sea
 FROM catches c JOIN locations l ON l.id=c.location_id
 WHERE c.created_at>=current_date-28 AND c.created_at<current_date GROUP BY c.user_id
)
SELECT current_date-28 AS since, current_date AS until,
 CASE WHEN u.registration_source='bot' THEN CASE WHEN a.n>=3500 THEN 'bot-heavy' ELSE 'bot' END
      WHEN u.created_at>=current_date-28 THEN 'new' WHEN a.n>=3000 THEN 'veteran-active'
      WHEN a.n>=100 THEN 'active' ELSE 'light' END AS cohort,
 count(*) AS profiles, sum(a.n) AS landed, sum(days) AS active_days, sum(sea) AS sea,
 count(*) FILTER(WHERE u.total_caught_kg>=450) AS delta_open,
 count(*) FILTER(WHERE u.total_caught_kg>=5000) AS ocean_open,
 sum(greatest(0,least(28,coalesce(ceil(extract(epoch FROM (auto_fish_until-now()))/86400)::int,0)))) AS auto_days,
 sum(u.coins) AS wallets, sum(i.gross) AS gross, sum(i.fish) AS fish,
 sum(coalesce(i.rating,0)+coalesce(i.club,0)) AS ranking,
 sum(coalesce(i.clubquests,0)+coalesce(i.quests,0)) AS quests,
 sum(coalesce(i.tourney,0)+coalesce(i.event,0)) AS contests,
 sum(coalesce(corn,0)) AS corn,sum(coalesce(worm,0)) AS worm,
 sum(coalesce(mussel,0)) AS mussel,sum(coalesce(cut,0)) AS cut,
 sum(coalesce(boilies,0)) AS boilies,sum(coalesce(live,0)) AS live,
 sum(coalesce(scallop,0)) AS scallop,sum(coalesce(squid,0)) AS squid
 FROM users u LEFT JOIN activity a ON u.id=a.user_id
 LEFT JOIN stock s ON s.user_id=u.id LEFT JOIN income i ON i.user_id=u.id
 WHERE a.n>0 OR registration_source='bot'
 GROUP BY 3 HAVING count(*) >= 4 ORDER BY 3;
ROLLBACK;
