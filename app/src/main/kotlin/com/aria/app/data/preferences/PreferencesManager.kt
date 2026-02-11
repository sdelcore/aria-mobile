package com.aria.app.data.preferences

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import com.aria.app.data.model.ContactRelationship
import com.aria.app.data.model.EmailEntry
import com.aria.app.data.model.ImportantDate
import com.aria.app.data.model.InteractionStats
import com.aria.app.data.model.OrganizationInfo
import com.aria.app.data.model.RelationshipType
import org.json.JSONArray
import org.json.JSONObject

class PreferencesManager(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var vaultUri: Uri?
        get() = prefs.getString(KEY_VAULT_URI, null)?.let { Uri.parse(it) }
        set(value) = prefs.edit { putString(KEY_VAULT_URI, value?.toString()) }

    var lastSyncTimestamp: Long
        get() = prefs.getLong(KEY_LAST_SYNC, 0L)
        set(value) = prefs.edit { putLong(KEY_LAST_SYNC, value) }

    var updateServerUrl: String
        get() = prefs.getString(KEY_UPDATE_URL, DEFAULT_UPDATE_URL) ?: DEFAULT_UPDATE_URL
        set(value) = prefs.edit { putString(KEY_UPDATE_URL, value) }

    var readMessageIds: Set<String>
        get() = prefs.getStringSet(KEY_READ_MESSAGE_IDS, emptySet()) ?: emptySet()
        set(value) = prefs.edit { putStringSet(KEY_READ_MESSAGE_IDS, value) }

    fun addReadMessageId(messageId: Long) {
        readMessageIds = readMessageIds + messageId.toString()
    }

    fun isMessageRead(messageId: Long): Boolean {
        return readMessageIds.contains(messageId.toString())
    }

    // Per-contact sync timestamp methods for incremental sync caching
    /**
     * Gets the last synced message timestamp for a specific contact.
     * @param normalizedPhone Phone number normalized to last 10 digits
     * @return Timestamp in milliseconds, or 0 if never synced
     */
    fun getContactSyncTimestamp(normalizedPhone: String): Long {
        val timestampsJson = prefs.getString(KEY_SYNC_TIMESTAMPS, "{}") ?: "{}"
        return try {
            JSONObject(timestampsJson).optLong(normalizedPhone, 0L)
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * Sets the last synced message timestamp for a specific contact.
     * @param normalizedPhone Phone number normalized to last 10 digits
     * @param timestamp Timestamp in milliseconds
     */
    fun setContactSyncTimestamp(normalizedPhone: String, timestamp: Long) {
        val timestampsJson = prefs.getString(KEY_SYNC_TIMESTAMPS, "{}") ?: "{}"
        try {
            val json = JSONObject(timestampsJson)
            json.put(normalizedPhone, timestamp)
            prefs.edit { putString(KEY_SYNC_TIMESTAMPS, json.toString()) }
        } catch (e: Exception) {
            android.util.Log.e("PreferencesManager", "Failed to save sync timestamp: ${e.message}")
        }
    }

    /**
     * Gets all per-contact sync timestamps.
     * @return Map of normalized phone number to last sync timestamp
     */
    fun getAllContactSyncTimestamps(): Map<String, Long> {
        val timestampsJson = prefs.getString(KEY_SYNC_TIMESTAMPS, "{}") ?: "{}"
        return try {
            val json = JSONObject(timestampsJson)
            json.keys().asSequence().associateWith { json.getLong(it) }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /**
     * Clears all per-contact sync timestamps (useful for full resync).
     */
    fun clearAllContactSyncTimestamps() {
        prefs.edit { remove(KEY_SYNC_TIMESTAMPS) }
    }

    /**
     * Clears all sync state to force full re-sync.
     */
    fun clearAllSyncState() {
        prefs.edit {
            putLong(KEY_LAST_SYNC, 0L)
            remove(KEY_SYNC_TIMESTAMPS)
        }
    }

    /**
     * Gets interaction stats for a contact.
     */
    fun getInteractionStats(normalizedPhone: String): InteractionStats? {
        val key = "${KEY_INTERACTION_STATS_PREFIX}$normalizedPhone"
        val json = prefs.getString(key, null) ?: return null
        return try {
            val obj = JSONObject(json)
            InteractionStats(
                lastMessageTimestamp = obj.optLong("lastMessageTimestamp", 0L),
                totalMessageCount = obj.optInt("totalMessageCount", 0),
                inboundCount = obj.optInt("inboundCount", 0),
                outboundCount = obj.optInt("outboundCount", 0),
                averageMessagesPerWeek = obj.optDouble("averageMessagesPerWeek", 0.0).toFloat()
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Saves interaction stats for a contact.
     */
    fun saveInteractionStats(normalizedPhone: String, stats: InteractionStats) {
        val key = "${KEY_INTERACTION_STATS_PREFIX}$normalizedPhone"
        val json = JSONObject().apply {
            put("lastMessageTimestamp", stats.lastMessageTimestamp)
            put("totalMessageCount", stats.totalMessageCount)
            put("inboundCount", stats.inboundCount)
            put("outboundCount", stats.outboundCount)
            put("averageMessagesPerWeek", stats.averageMessagesPerWeek)
        }.toString()
        prefs.edit { putString(key, json) }
    }

    // ==================== CONTACT CACHING ====================

    /**
     * Saves contact relationships to cache for instant loading on app restart.
     */
    fun saveCachedContacts(contacts: List<ContactRelationship>) {
        try {
            val jsonArray = JSONArray()
            for (contact in contacts) {
                val obj = JSONObject().apply {
                    put("contactId", contact.contactId)
                    put("normalizedPhone", contact.normalizedPhone)
                    put("displayName", contact.displayName)
                    put("phoneNumbers", JSONArray(contact.phoneNumbers))
                    put("relationshipType", contact.relationshipType.name)
                    put("notes", contact.notes)

                    // Important dates
                    val datesArray = JSONArray()
                    for (date in contact.importantDates) {
                        datesArray.put(JSONObject().apply {
                            put("label", date.label)
                            put("date", date.date)
                            put("recurring", date.recurring)
                        })
                    }
                    put("importantDates", datesArray)

                    // Interaction stats
                    contact.interactionStats?.let { stats ->
                        put("interactionStats", JSONObject().apply {
                            put("lastMessageTimestamp", stats.lastMessageTimestamp)
                            put("totalMessageCount", stats.totalMessageCount)
                            put("inboundCount", stats.inboundCount)
                            put("outboundCount", stats.outboundCount)
                            put("averageMessagesPerWeek", stats.averageMessagesPerWeek)
                            put("callCount", stats.callCount)
                            put("incomingCallCount", stats.incomingCallCount)
                            put("outgoingCallCount", stats.outgoingCallCount)
                            put("missedCallCount", stats.missedCallCount)
                            put("totalCallDurationSeconds", stats.totalCallDurationSeconds)
                            put("lastCallTimestamp", stats.lastCallTimestamp)
                            put("lastInteractionTimestamp", stats.lastInteractionTimestamp)
                        })
                    }

                    // Emails
                    val emailsArray = JSONArray()
                    for (email in contact.emails) {
                        emailsArray.put(JSONObject().apply {
                            put("address", email.address)
                            put("type", email.type)
                        })
                    }
                    put("emails", emailsArray)

                    // Organization
                    contact.organization?.let { org ->
                        put("organization", JSONObject().apply {
                            put("company", org.company)
                            put("title", org.title)
                        })
                    }
                }
                jsonArray.put(obj)
            }
            prefs.edit { putString(KEY_CACHED_CONTACTS, jsonArray.toString()) }
        } catch (e: Exception) {
            android.util.Log.e("PreferencesManager", "Failed to save cached contacts: ${e.message}")
        }
    }

    /**
     * Loads cached contact relationships for instant display.
     */
    fun getCachedContacts(): List<ContactRelationship>? {
        val json = prefs.getString(KEY_CACHED_CONTACTS, null) ?: return null
        return try {
            val jsonArray = JSONArray(json)
            val contacts = mutableListOf<ContactRelationship>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)

                // Parse phone numbers
                val phoneNumbers = mutableListOf<String>()
                val phonesArray = obj.getJSONArray("phoneNumbers")
                for (j in 0 until phonesArray.length()) {
                    phoneNumbers.add(phonesArray.getString(j))
                }

                // Parse important dates
                val importantDates = mutableListOf<ImportantDate>()
                val datesArray = obj.optJSONArray("importantDates")
                if (datesArray != null) {
                    for (j in 0 until datesArray.length()) {
                        val dateObj = datesArray.getJSONObject(j)
                        importantDates.add(ImportantDate(
                            label = dateObj.getString("label"),
                            date = dateObj.getString("date"),
                            recurring = dateObj.optBoolean("recurring", true)
                        ))
                    }
                }

                // Parse interaction stats
                val statsObj = obj.optJSONObject("interactionStats")
                val interactionStats = statsObj?.let {
                    InteractionStats(
                        lastMessageTimestamp = it.optLong("lastMessageTimestamp", 0L),
                        totalMessageCount = it.optInt("totalMessageCount", 0),
                        inboundCount = it.optInt("inboundCount", 0),
                        outboundCount = it.optInt("outboundCount", 0),
                        averageMessagesPerWeek = it.optDouble("averageMessagesPerWeek", 0.0).toFloat(),
                        callCount = it.optInt("callCount", 0),
                        incomingCallCount = it.optInt("incomingCallCount", 0),
                        outgoingCallCount = it.optInt("outgoingCallCount", 0),
                        missedCallCount = it.optInt("missedCallCount", 0),
                        totalCallDurationSeconds = it.optLong("totalCallDurationSeconds", 0L),
                        lastCallTimestamp = it.optLong("lastCallTimestamp", 0L),
                        lastInteractionTimestamp = it.optLong("lastInteractionTimestamp", 0L)
                    )
                }

                // Parse emails
                val emails = mutableListOf<EmailEntry>()
                val emailsArray = obj.optJSONArray("emails")
                if (emailsArray != null) {
                    for (j in 0 until emailsArray.length()) {
                        val emailObj = emailsArray.getJSONObject(j)
                        emails.add(EmailEntry(
                            address = emailObj.getString("address"),
                            type = emailObj.getString("type")
                        ))
                    }
                }

                // Parse organization
                val orgObj = obj.optJSONObject("organization")
                val organization = orgObj?.let {
                    OrganizationInfo(
                        company = it.optString("company", null),
                        title = it.optString("title", null)
                    )
                }

                contacts.add(ContactRelationship(
                    contactId = obj.getLong("contactId"),
                    normalizedPhone = obj.getString("normalizedPhone"),
                    displayName = obj.getString("displayName"),
                    phoneNumbers = phoneNumbers,
                    relationshipType = try {
                        RelationshipType.valueOf(obj.getString("relationshipType"))
                    } catch (e: Exception) {
                        RelationshipType.UNSET
                    },
                    notes = obj.optString("notes", ""),
                    importantDates = importantDates,
                    interactionStats = interactionStats,
                    emails = emails,
                    organization = organization
                ))
            }
            contacts
        } catch (e: Exception) {
            android.util.Log.e("PreferencesManager", "Failed to load cached contacts: ${e.message}")
            null
        }
    }

    // Message check timestamp for differential sync
    fun getLastMessageCheckTimestamp(): Long {
        return prefs.getLong(KEY_LAST_MESSAGE_CHECK, 0L)
    }

    fun setLastMessageCheckTimestamp(timestamp: Long) {
        prefs.edit { putLong(KEY_LAST_MESSAGE_CHECK, timestamp) }
    }

    // ==================== PENDANT ====================

    /**
     * Last connected Pendant device address for auto-reconnect.
     */
    var lastPendantAddress: String?
        get() = prefs.getString(KEY_PENDANT_ADDRESS, null)
        set(value) = prefs.edit { putString(KEY_PENDANT_ADDRESS, value) }

    /**
     * Last known Pendant device name.
     */
    var lastPendantName: String?
        get() = prefs.getString(KEY_PENDANT_NAME, null)
        set(value) = prefs.edit { putString(KEY_PENDANT_NAME, value) }

    /**
     * Last successful Pendant sync timestamp.
     */
    var lastPendantSyncTimestamp: Long
        get() = prefs.getLong(KEY_PENDANT_LAST_SYNC, 0L)
        set(value) = prefs.edit { putLong(KEY_PENDANT_LAST_SYNC, value) }

    /**
     * Persisted log messages (survives app restart).
     */
    var persistedLogs: List<String>
        get() = prefs.getStringSet(KEY_PERSISTED_LOGS, emptySet())?.toList() ?: emptyList()
        set(value) = prefs.edit { putStringSet(KEY_PERSISTED_LOGS, value.takeLast(100).toSet()) }

    /**
     * Clear all Pendant-related preferences.
     */
    fun clearPendantData() {
        prefs.edit {
            remove(KEY_PENDANT_ADDRESS)
            remove(KEY_PENDANT_NAME)
            remove(KEY_PENDANT_LAST_SYNC)
        }
    }

    companion object {
        private const val PREFS_NAME = "aria_prefs"
        private const val KEY_VAULT_URI = "vault_uri"
        private const val KEY_LAST_SYNC = "last_sync_timestamp"
        private const val KEY_UPDATE_URL = "update_server_url"
        private const val KEY_READ_MESSAGE_IDS = "read_message_ids"
        private const val KEY_SYNC_TIMESTAMPS = "sync_timestamps_per_contact"
        private const val KEY_INTERACTION_STATS_PREFIX = "interaction_stats_"
        private const val KEY_CACHED_CONTACTS = "cached_contacts"
        private const val KEY_LAST_MESSAGE_CHECK = "last_message_check_timestamp"
        private const val KEY_PENDANT_ADDRESS = "pendant_address"
        private const val KEY_PENDANT_NAME = "pendant_name"
        private const val KEY_PENDANT_LAST_SYNC = "pendant_last_sync"
        private const val KEY_PERSISTED_LOGS = "persisted_logs"
        private val DEFAULT_UPDATE_URL = com.aria.app.BuildConfig.DEFAULT_UPDATE_URL
    }
}
