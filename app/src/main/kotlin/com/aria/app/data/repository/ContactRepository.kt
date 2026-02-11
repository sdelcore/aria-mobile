package com.aria.app.data.repository

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import com.aria.app.data.model.Contact
import com.aria.app.data.model.ImportantDate
import com.aria.app.data.model.RelationshipType

class ContactRepository(private val contentResolver: ContentResolver) {

    /**
     * Returns a map of normalized phone numbers to contact display names.
     * Stores multiple key formats per contact for better matching.
     * Used for looking up contact names when syncing SMS.
     */
    fun getPhoneLookupMap(): Map<String, String> {
        val lookupMap = mutableMapOf<String, String>()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
        )

        contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            null
        )?.use { cursor ->
            val numberIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val nameIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)

            while (cursor.moveToNext()) {
                val number = cursor.getString(numberIndex) ?: continue
                val name = cursor.getString(nameIndex) ?: continue
                val digitsOnly = number.filter { it.isDigit() }

                if (digitsOnly.isNotEmpty()) {
                    // Store with full digits
                    lookupMap[digitsOnly] = name

                    // Also store normalized versions for flexible matching
                    if (digitsOnly.length >= 10) {
                        lookupMap[digitsOnly.takeLast(10)] = name
                    }
                    if (digitsOnly.length >= 7) {
                        lookupMap[digitsOnly.takeLast(7)] = name
                    }
                    // Store without US country code for matching
                    if (digitsOnly.length == 11 && digitsOnly.startsWith("1")) {
                        lookupMap[digitsOnly.drop(1)] = name
                    }
                }
            }
        }

        return lookupMap
    }

    fun getAllContacts(): List<Contact> {
        val contactsMap = mutableMapOf<Long, Pair<String, MutableList<String>>>()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val contactIdIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
            val displayNameIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)

            while (cursor.moveToNext()) {
                val contactId = cursor.getLong(contactIdIndex)
                val displayName = cursor.getString(displayNameIndex) ?: "Unknown"
                val phoneNumber = cursor.getString(numberIndex) ?: ""

                val existing = contactsMap[contactId]
                if (existing != null) {
                    if (phoneNumber.isNotBlank() && phoneNumber !in existing.second) {
                        existing.second.add(phoneNumber)
                    }
                } else {
                    contactsMap[contactId] = Pair(
                        displayName,
                        if (phoneNumber.isNotBlank()) mutableListOf(phoneNumber) else mutableListOf()
                    )
                }
            }
        }

        return contactsMap.map { (id, pair) ->
            Contact(id = id, displayName = pair.first, phoneNumbers = pair.second)
        }.sortedBy { it.displayName }
    }

    /**
     * Looks up a contact name using Android's PhoneLookup API.
     * This handles fuzzy matching of phone number formats automatically.
     */
    fun lookupContactNameDirect(phone: String): String? {
        if (phone.isBlank()) return null

        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(phone)
        )

        return try {
            contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)
                } else null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Gets the RawContact ID for a given aggregate Contact ID.
     * Required for writing to ContactsContract.Data.
     */
    fun getRawContactId(contactId: Long): Long? {
        return contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.CONTACT_ID}=?",
            arrayOf(contactId.toString()),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getLong(cursor.getColumnIndexOrThrow(ContactsContract.RawContacts._ID))
            } else null
        }
    }

    /**
     * Builds note content string with relationship prefix for storage/comparison.
     */
    private fun buildNoteContent(notes: String, relationshipType: RelationshipType): String {
        return buildString {
            if (relationshipType != RelationshipType.UNSET) {
                append("Relationship: ${relationshipType.displayName}")
                if (notes.isNotBlank()) {
                    append("\n\n")
                }
            }
            append(notes)
        }
    }

    /**
     * Reads current note content from ContactsContract for a raw contact.
     */
    private fun getCurrentNoteContent(rawContactId: Long): String? {
        return contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Note.NOTE),
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(
                rawContactId.toString(),
                ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE
            ),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(0)
            } else null
        }
    }

    /**
     * Updates contact notes with relationship type prefix.
     * Format: "Relationship: {type}\n\n{user notes}"
     * Skips write if content is unchanged to avoid triggering Google Contacts sync.
     */
    fun updateContactNotes(
        contactId: Long,
        notes: String,
        relationshipType: RelationshipType
    ): Result<Unit> {
        val rawContactId = getRawContactId(contactId)
            ?: return Result.failure(Exception("Could not find raw contact for ID $contactId"))

        return try {
            val intendedContent = buildNoteContent(notes, relationshipType)
            val currentContent = getCurrentNoteContent(rawContactId) ?: ""

            // Skip write if unchanged to avoid triggering Google Contacts sync
            if (intendedContent == currentContent) {
                return Result.success(Unit)
            }

            val ops = arrayListOf<ContentProviderOperation>()

            // Delete existing note
            ops.add(
                ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                    .withSelection(
                        "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                        arrayOf(
                            rawContactId.toString(),
                            ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE
                        )
                    )
                    .build()
            )

            // Insert new note if there's content
            if (intendedContent.isNotBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                        .withValue(
                            ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE
                        )
                        .withValue(ContactsContract.CommonDataKinds.Note.NOTE, intendedContent)
                        .build()
                )
            }

            contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Data class for email with type label.
     */
    data class EmailEntry(
        val address: String,
        val type: String  // "Personal", "Work", "Other"
    )

    /**
     * Data class for organization info.
     */
    data class OrganizationInfo(
        val company: String?,
        val title: String?
    )

    /**
     * Data class to hold enhanced contact details read from ContactsContract.
     */
    data class ContactDetails(
        val notes: String,
        val relationshipType: RelationshipType,
        val importantDates: List<ImportantDate>,
        val emails: List<EmailEntry> = emptyList(),
        val organization: OrganizationInfo? = null
    )

    /**
     * Reads enhanced contact data: notes (with relationship type), events, emails, and organization.
     */
    fun getContactWithDetails(contactId: Long): ContactDetails? {
        val rawContactId = getRawContactId(contactId) ?: return null

        var notes = ""
        var relationshipType = RelationshipType.UNSET
        val importantDates = mutableListOf<ImportantDate>()
        val emails = mutableListOf<EmailEntry>()
        var organization: OrganizationInfo? = null

        // Read notes
        contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Note.NOTE),
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(
                rawContactId.toString(),
                ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE
            ),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val noteContent = cursor.getString(0) ?: ""
                // Parse relationship type from notes
                val lines = noteContent.lines()
                if (lines.isNotEmpty() && lines[0].startsWith("Relationship:")) {
                    val typeStr = lines[0].substringAfter("Relationship:").trim()
                    relationshipType = RelationshipType.entries.find {
                        it.displayName.equals(typeStr, ignoreCase = true)
                    } ?: RelationshipType.UNSET
                    // Rest is user notes (skip relationship line and any blank line after it)
                    notes = lines.drop(1).dropWhile { it.isBlank() }.joinToString("\n")
                } else {
                    notes = noteContent
                }
            }
        }

        // Read events
        contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Event.START_DATE,
                ContactsContract.CommonDataKinds.Event.TYPE,
                ContactsContract.CommonDataKinds.Event.LABEL
            ),
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(
                rawContactId.toString(),
                ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE
            ),
            null
        )?.use { cursor ->
            val dateIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Event.START_DATE)
            val typeIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Event.TYPE)
            val labelIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Event.LABEL)

            while (cursor.moveToNext()) {
                val date = cursor.getString(dateIndex) ?: continue
                val type = cursor.getInt(typeIndex)
                val customLabel = cursor.getString(labelIndex)

                val label = when (type) {
                    ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY -> "Birthday"
                    ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY -> "Anniversary"
                    ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM -> customLabel ?: "Other"
                    else -> "Other"
                }

                importantDates.add(ImportantDate(
                    label = label,
                    date = date,
                    recurring = true
                ))
            }
        }

        // Read emails
        contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Email.ADDRESS,
                ContactsContract.CommonDataKinds.Email.TYPE,
                ContactsContract.CommonDataKinds.Email.LABEL
            ),
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(
                rawContactId.toString(),
                ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE
            ),
            null
        )?.use { cursor ->
            val addressIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS)
            val typeIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.TYPE)
            val labelIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.LABEL)

            while (cursor.moveToNext()) {
                val address = cursor.getString(addressIndex) ?: continue
                val type = cursor.getInt(typeIndex)
                val customLabel = cursor.getString(labelIndex)

                val typeLabel = when (type) {
                    ContactsContract.CommonDataKinds.Email.TYPE_HOME -> "Personal"
                    ContactsContract.CommonDataKinds.Email.TYPE_WORK -> "Work"
                    ContactsContract.CommonDataKinds.Email.TYPE_CUSTOM -> customLabel ?: "Other"
                    else -> "Other"
                }

                emails.add(EmailEntry(address = address, type = typeLabel))
            }
        }

        // Read organization
        contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Organization.COMPANY,
                ContactsContract.CommonDataKinds.Organization.TITLE
            ),
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(
                rawContactId.toString(),
                ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE
            ),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val companyIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Organization.COMPANY)
                val titleIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Organization.TITLE)
                val company = cursor.getString(companyIndex)
                val title = cursor.getString(titleIndex)

                if (!company.isNullOrBlank() || !title.isNullOrBlank()) {
                    organization = OrganizationInfo(company = company, title = title)
                }
            }
        }

        return ContactDetails(
            notes = notes,
            relationshipType = relationshipType,
            importantDates = importantDates,
            emails = emails,
            organization = organization
        )
    }

    /**
     * Reads current events from ContactsContract as a comparable set.
     * Returns Set of Triple(date, type, customLabel).
     */
    private fun getCurrentEvents(rawContactId: Long): Set<Triple<String, Int, String?>> {
        val events = mutableSetOf<Triple<String, Int, String?>>()

        contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Event.START_DATE,
                ContactsContract.CommonDataKinds.Event.TYPE,
                ContactsContract.CommonDataKinds.Event.LABEL
            ),
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(
                rawContactId.toString(),
                ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE
            ),
            null
        )?.use { cursor ->
            val dateIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Event.START_DATE)
            val typeIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Event.TYPE)
            val labelIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Event.LABEL)

            while (cursor.moveToNext()) {
                val date = cursor.getString(dateIndex) ?: continue
                val type = cursor.getInt(typeIndex)
                val label = cursor.getString(labelIndex)
                events.add(Triple(date, type, label))
            }
        }

        return events
    }

    /**
     * Converts ImportantDate list to a comparable set of Triple(date, type, customLabel).
     */
    private fun importantDatesToEventSet(dates: List<ImportantDate>): Set<Triple<String, Int, String?>> {
        return dates.map { importantDate ->
            val eventType = when {
                importantDate.label.equals("Birthday", ignoreCase = true) ->
                    ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY
                importantDate.label.equals("Anniversary", ignoreCase = true) ->
                    ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY
                else -> ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM
            }
            val customLabel = if (eventType == ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM) {
                importantDate.label
            } else null
            Triple(importantDate.date, eventType, customLabel)
        }.toSet()
    }

    /**
     * Updates contact events (birthdays, anniversaries).
     * Skips write if events are unchanged to avoid triggering Google Contacts sync.
     */
    fun updateContactEvents(contactId: Long, dates: List<ImportantDate>): Result<Unit> {
        val rawContactId = getRawContactId(contactId)
            ?: return Result.failure(Exception("Could not find raw contact for ID $contactId"))

        return try {
            val currentEvents = getCurrentEvents(rawContactId)
            val intendedEvents = importantDatesToEventSet(dates)

            // Skip write if unchanged to avoid triggering Google Contacts sync
            if (currentEvents == intendedEvents) {
                return Result.success(Unit)
            }

            val ops = arrayListOf<ContentProviderOperation>()

            // Delete existing events (birthday, anniversary, custom)
            ops.add(
                ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                    .withSelection(
                        "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                        arrayOf(
                            rawContactId.toString(),
                            ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE
                        )
                    )
                    .build()
            )

            // Insert new events
            dates.forEach { importantDate ->
                val eventType = when {
                    importantDate.label.equals("Birthday", ignoreCase = true) ->
                        ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY
                    importantDate.label.equals("Anniversary", ignoreCase = true) ->
                        ContactsContract.CommonDataKinds.Event.TYPE_ANNIVERSARY
                    else -> ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM
                }

                val builder = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE
                    )
                    .withValue(ContactsContract.CommonDataKinds.Event.START_DATE, importantDate.date)
                    .withValue(ContactsContract.CommonDataKinds.Event.TYPE, eventType)

                // Add custom label for non-standard event types
                if (eventType == ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM) {
                    builder.withValue(ContactsContract.CommonDataKinds.Event.LABEL, importantDate.label)
                }

                ops.add(builder.build())
            }

            contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        /**
         * Normalizes a phone number for comparison.
         * Handles various formats: country codes, local numbers, short codes.
         */
        fun normalizePhoneNumber(phone: String): String {
            var digitsOnly = phone.filter { it.isDigit() }

            // Strip leading country code "1" for US numbers (11 digits starting with 1)
            if (digitsOnly.length == 11 && digitsOnly.startsWith("1")) {
                digitsOnly = digitsOnly.drop(1)
            }

            return when {
                // Standard 10 digit numbers - use as-is
                digitsOnly.length == 10 -> digitsOnly
                // 11+ digits - take last 10 (handles other country codes)
                digitsOnly.length > 10 -> digitsOnly.takeLast(10)
                // 7-9 digit numbers - use as-is (local numbers)
                digitsOnly.length >= 7 -> digitsOnly
                // Short codes - use as-is
                else -> digitsOnly
            }
        }

        /**
         * Looks up a contact name from a phone number using a pre-built lookup map.
         * Tries multiple normalization strategies for better matching.
         */
        fun lookupContactName(phone: String, lookupMap: Map<String, String>): String? {
            if (phone.isBlank()) return null

            val digitsOnly = phone.filter { it.isDigit() }
            if (digitsOnly.isEmpty()) return null

            // Try full digits
            lookupMap[digitsOnly]?.let { return it }

            // Try stripping US country code if 11 digits starting with 1
            if (digitsOnly.length == 11 && digitsOnly.startsWith("1")) {
                lookupMap[digitsOnly.drop(1)]?.let { return it }
            }

            // Try last 10 digits (standard US number without country code)
            if (digitsOnly.length >= 10) {
                lookupMap[digitsOnly.takeLast(10)]?.let { return it }
            }

            // Try last 7 digits (local number)
            if (digitsOnly.length >= 7) {
                lookupMap[digitsOnly.takeLast(7)]?.let { return it }
            }

            return null
        }

        /**
         * Gets the device's own phone number using TelephonyManager.
         * Returns null if the number cannot be detected (permission denied, carrier limitation, etc.)
         */
        @Suppress("DEPRECATION")
        fun getDevicePhoneNumber(context: Context): String? {
            return try {
                val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                telephonyManager.line1Number?.takeIf { it.isNotBlank() }?.let { normalizePhoneNumber(it) }
            } catch (e: SecurityException) {
                null
            }
        }
    }
}
