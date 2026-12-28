# AidLink Matching Engine Specification (Phase 3)

`GreedyMatchingEngine` (`com.bitchat.android.aidlink.domain.matching`) is pure Kotlin with zero Android dependencies and implements `ExchangeMatcher` (allowing a future min-cost-flow or Hungarian solver behind the same interface).

## 1. Eligibility Filters
- Only `ItemStatus.OPEN` items with `quantity > 0` are considered (`MATCHED`, `FULFILLED`, `RETRACTED` are excluded).
- Expired items (`expiresAt != null && expiresAt <= nowMs`) are excluded.
- Self-matching (`shortage.campId == surplus.campId`) is excluded.
- Camps older than `hardStaleCutoffMs` (if configured) are excluded; camps older than `softStaleAgeMs` (default `12h`) receive an `agePenalty`.
- Camps with missing coordinates (`(0.0, 0.0)` or missing `Camp` record) use `missingCoordDistanceKm = 50.0` km instead of crashing.

## 2. Category & Unit Normalization Table
Items of different `ItemCategory` values **never** match. Within the same category, compatible units convert to a canonical unit:

| Category | Canonical Unit | Supported Conversions |
|---|---|---|
| `WATER` | `LITRE` | `LITRE = 1.0`, `BOTTLE = 1.0`, `CAN = 0.5` |
| `FOOD` | `KG` | `KG = 1.0`, `PACKET = 0.5`, `BOX = 5.0` |
| `FUEL` | `LITRE` | `LITRE = 1.0`, `CAN = 20.0` |
| `MEDICAL`, `SHELTER`, `BLANKET`, `OTHER` | `UNIT` | `UNIT = 1.0`, `PIECE = 1.0`, `KIT = 1.0` |

Any unit not in the category's conversion table only matches the **exact same** `UnitType` (`1.0:1.0`).

## 3. Scoring Formula & Defaults
For each eligible `(shortage, surplus)` pair:
```
score = wUrgency * urgency.weight
      + wDistance * (1.0 / (1.0 + distanceKm))
      + wFillRatio * min(1.0, availableSurplusCanonical / remainingShortageCanonical)
      - wAgePenalty * ageHoursOverSoftLimit
```
Default `MatchingConfig`:
- `wUrgency = 2.0` (`CRITICAL=4`, `HIGH=3`, `MEDIUM=2`, `LOW=1`)
- `wDistance = 1.5` (Haversine distance in km)
- `wFillRatio = 1.0`
- `wAgePenalty = 0.5` (`0.05` penalty per hour past `softStaleAgeMs = 12h`, capped at `5.0`)
- `missingCoordDistanceKm = 50.0`

## 4. Determinism & Mesh Interaction
- Shortages are processed in descending `urgency.weight`, then `campId` ASC, then `itemId` ASC.
- Candidate surpluses are ranked by descending `score`, then `campId` ASC, then `itemId` ASC.
- `exchangeId` is the first 16 hex chars of `SHA-256("$fromCampId|$toCampId|${category.name}|$itemName|$fromVersion|$toVersion")`.
- **Mesh Interaction**: Locally computed `SUGGESTED` exchanges are **never** broadcast automatically. Only an organizer-signed `EXCHANGE_PROPOSAL` or `EXCHANGE_ACK` received over the mesh marks an exchange `isOfficial = true` (or `ACCEPTED`/`IN_TRANSIT`/`DONE`) and overrides the local `SUGGESTED` entry. If a source shortage or surplus is later `FULFILLED` or `RETRACTED`, `ObserveMatchingSuggestionsUseCase` removes the stale `SUGGESTED` entry on the next Flow emission.
