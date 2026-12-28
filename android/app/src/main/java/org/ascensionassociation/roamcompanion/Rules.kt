package org.ascensionassociation.roamcompanion

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

/** Why rules, or a link code, can't be used, in words for a person. */
class Refused(message: String) : Exception(message)

/** Rules as they come: the bytes the appliance signed, and its signature, both in base64. */
data class SignedRules(val payload: String, val signature: String) {
    fun toJson() = JSONObject().put("payload", payload).put("signature", signature)

    companion object {
        fun from(json: JSONObject) = SignedRules(json.getString("payload"), json.getString("signature"))
    }
}

/**
 * What a parent decided for this phone's person, as the FLTR appliance signed
 * it (FLTR-appliance docs/API.md, "Linked phones").
 */
data class Rules(
    val phone: String,
    val version: Long,
    val issued: Instant,
    val release: Boolean,
    val user: String,
    val zone: ZoneId,
    val dayStart: Instant,
    val dayEnd: Instant,
    val allowance: Duration,
    /** The weekdays with an allowance of their own. */
    val allowanceDays: Map<DayOfWeek, Duration>,
    val extra: Duration,
    val used: Duration,
    val paused: Boolean,
    val bedtime: String?,
    val homePaused: Boolean,
    val homePauseUntil: Instant?,
    val allow: List<String>,
) {
    /** [user] as people write it, as the FLTR app does. */
    val person get() = user.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /**
     * Time left at [now]. The numbers are for one day: after it, a phone that
     * hasn't heard from the appliance starts over with that day's allowance.
     */
    fun left(now: Instant): Duration {
        if (now < dayEnd) return if (paused) Duration.ZERO else (allowance + extra - used).coerceAtLeast(Duration.ZERO)
        return allowanceDays[dayAt(now).dayOfWeek] ?: allowance
    }

    /** When the day at [now] started. */
    fun dayStartAt(now: Instant): Instant = if (now < dayEnd) dayStart else dayAt(now).toInstant()

    /** The start of the day at [now], which is after [dayEnd]. */
    private fun dayAt(now: Instant): ZonedDateTime {
        var day = dayEnd.atZone(zone)
        while (day.plusDays(1).toInstant() <= now) day = day.plusDays(1)
        return day
    }

    fun isHomePaused(now: Instant) = homePaused && (homePauseUntil == null || now < homePauseUntil)

    companion object {
        private const val PURPOSE = "fltr-companion-rules-v1\n"
        private val DAYS = DayOfWeek.entries.associateBy { it.name.take(3).lowercase() }

        /**
         * The rules in [signed], if this phone may follow them: signed with
         * the family's key, for this phone, and no older than [have].
         */
        fun accept(signed: SignedRules, familyKey: String, phone: String, have: Rules?): Rules {
            val rules = read(signed, familyKey)
            if (rules.phone != phone) throw Refused("These rules are for another phone.")
            if (have != null && (rules.version < have.version || rules.version == have.version && rules.issued < have.issued)) {
                throw Refused("These rules are older than the ones this phone has.")
            }
            return rules
        }

        /** The rules in [signed], checking only that the family's key signed them. */
        fun read(signed: SignedRules, familyKey: String): Rules {
            val payload = try {
                val bytes = Base64.getDecoder().decode(signed.payload)
                val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(familyKey)))
                val good = Signature.getInstance("SHA384withECDSA").run {
                    initVerify(key)
                    update(PURPOSE.toByteArray())
                    update(bytes)
                    verify(Base64.getDecoder().decode(signed.signature))
                }
                if (!good) throw Refused("These rules aren't signed by your family's FLTR appliance.")
                bytes
            } catch (_: GeneralSecurityException) {
                throw Refused("These rules aren't signed by your family's FLTR appliance.")
            } catch (_: IllegalArgumentException) {
                throw Refused("These rules are damaged.")
            }
            return try {
                parse(JSONObject(String(payload)))
            } catch (e: JSONException) {
                throw Refused("This version of Roam Companion can't read these rules: ${e.message}")
            } catch (e: java.time.DateTimeException) {
                throw Refused("This version of Roam Companion can't read these rules: ${e.message}")
            }
        }

        private fun parse(o: JSONObject): Rules {
            val release = o.optBoolean("release")
            val pause = o.optJSONObject("home_pause")
            val days = o.optJSONObject("allowance_days")
            val allow = o.optJSONArray("allow")
            return Rules(
                phone = o.getString("phone"),
                version = o.getLong("version"),
                issued = Instant.parse(o.getString("issued")),
                release = release,
                user = o.getString("user"),
                zone = ZoneId.of(o.getString("timezone")),
                dayStart = Instant.parse(o.getString("day_start")),
                dayEnd = Instant.parse(o.getString("day_end")),
                allowance = Duration.ofSeconds(o.getLong("allowance_seconds")),
                allowanceDays = days?.keys()?.asSequence()?.mapNotNull { d ->
                    DAYS[d]?.let { it to Duration.ofSeconds(days.getLong(d)) }
                }?.toMap().orEmpty(),
                extra = Duration.ofSeconds(o.getLong("extra_seconds")),
                used = Duration.ofSeconds(o.getLong("used_seconds")),
                paused = o.getBoolean("paused"),
                bedtime = o.optJSONObject("bedtime")?.let {
                    "${it.getString("from")} to ${it.getString("to")}" + if (it.has("days")) ", some nights differ" else ""
                },
                homePaused = pause != null,
                homePauseUntil = pause?.optString("until")?.takeIf { it.isNotEmpty() }?.let(Instant::parse),
                allow = allow?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
            )
        }
    }
}
