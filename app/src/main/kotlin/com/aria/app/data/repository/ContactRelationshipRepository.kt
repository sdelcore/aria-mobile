package com.aria.app.data.repository

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.aria.app.data.model.Contact
import com.aria.app.data.model.ContactRelationship
import com.aria.app.data.model.EmailEntry
import com.aria.app.data.model.ImportantDate
import com.aria.app.data.model.InteractionStats
import com.aria.app.data.model.Message
import com.aria.app.data.model.OrganizationInfo
import com.aria.app.data.model.RelationshipType
import com.aria.app.data.preferences.PreferencesManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ContactRelationshipRepository(private val context: Context) {

    private val prefsManager = PreferencesManager(context)
    private val contactRepository = ContactRepository(context.contentResolver)
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    /**
     * Builds a ContactRelationship from a Contact, reading enhanced data from Google Contacts.
     * Google Contacts is the source of truth for notes, relationship type, and important dates.
     */
    fun getRelationship(
        contact: Contact,
        vaultUri: Uri?,
        messages: List<Message> = emptyList(),
        calls: List<CallLogEntry> = emptyList()
    ): ContactRelationship {
        val normalizedPhone = contact.phoneNumbers.firstOrNull()?.let {
            ContactRepository.normalizePhoneNumber(it)
        } ?: ""

        // Read enhanced data from Google Contacts (source of truth)
        val contactDetails = contactRepository.getContactWithDetails(contact.id)

        // Calculate interaction stats from messages and calls
        val stats = if (messages.isNotEmpty() || calls.isNotEmpty()) {
            calculateInteractionStats(messages, calls)
        } else {
            prefsManager.getInteractionStats(normalizedPhone)
        }

        // Convert ContactRepository email/org types to model types
        val emails = contactDetails?.emails?.map { e ->
            EmailEntry(address = e.address, type = e.type)
        } ?: emptyList()

        val organization = contactDetails?.organization?.let { o ->
            OrganizationInfo(company = o.company, title = o.title)
        }

        return ContactRelationship(
            contactId = contact.id,
            normalizedPhone = normalizedPhone,
            displayName = contact.displayName,
            phoneNumbers = contact.phoneNumbers,
            relationshipType = contactDetails?.relationshipType ?: RelationshipType.UNSET,
            notes = contactDetails?.notes ?: "",
            importantDates = contactDetails?.importantDates ?: emptyList(),
            interactionStats = stats,
            emails = emails,
            organization = organization
        )
    }

    /**
     * Saves a ContactRelationship to Google Contacts (source of truth), then syncs to vault.
     */
    fun saveRelationship(
        vaultUri: Uri,
        relationship: ContactRelationship
    ): Result<Unit> {
        return try {
            // Step 1: Write to Google Contacts (source of truth)
            contactRepository.updateContactNotes(
                relationship.contactId,
                relationship.notes,
                relationship.relationshipType
            ).onFailure { error ->
                // Log but continue - vault sync can still work even if contacts write fails
                android.util.Log.w("ContactRelationshipRepo", "Failed to write notes to contacts: ${error.message}")
            }

            contactRepository.updateContactEvents(
                relationship.contactId,
                relationship.importantDates
            ).onFailure { error ->
                android.util.Log.w("ContactRelationshipRepo", "Failed to write events to contacts: ${error.message}")
            }

            // Step 2: Sync to vault (one-way from contacts)
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri)
                ?: return Result.failure(Exception("Cannot access vault directory"))

            val ariaDir = vaultDir.findFile("ARIA")
                ?: vaultDir.createDirectory("ARIA")
                ?: return Result.failure(Exception("Cannot create ARIA directory"))

            val contactsDir = ariaDir.findFile("Contacts")
                ?: ariaDir.createDirectory("Contacts")
                ?: return Result.failure(Exception("Cannot create Contacts directory"))

            val sanitizedName = relationship.displayName
                .replace(Regex("[^a-zA-Z0-9\\s]"), "")
                .replace("\\s+".toRegex(), "_")
                .take(50)
                .ifBlank { "Unknown_${relationship.contactId}" }

            val fileName = "$sanitizedName.md"
            val content = buildVaultContactMarkdown(relationship)

            // Delete existing file if present
            contactsDir.findFile(fileName)?.delete()

            val targetFile = contactsDir.createFile("text/markdown", fileName)
                ?: return Result.failure(Exception("Cannot create file $fileName"))

            context.contentResolver.openOutputStream(targetFile.uri, "wt")?.use { output ->
                output.write(content.toByteArray(Charsets.UTF_8))
            }

            // Save interaction stats to preferences
            relationship.interactionStats?.let { stats ->
                prefsManager.saveInteractionStats(relationship.normalizedPhone, stats)
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Calculates interaction statistics from messages and calls.
     */
    fun calculateInteractionStats(
        messages: List<Message>,
        calls: List<CallLogEntry> = emptyList()
    ): InteractionStats {
        // Message stats
        val lastMessageTimestamp = if (messages.isNotEmpty()) {
            messages.maxOf { it.timestamp }
        } else 0L

        val totalMessageCount = messages.size
        val msgInboundCount = messages.count { !it.isOutgoing }
        val msgOutboundCount = messages.count { it.isOutgoing }

        val avgPerWeek = if (messages.size >= 2) {
            val sortedMessages = messages.sortedBy { it.timestamp }
            val timeSpanMs = sortedMessages.last().timestamp - sortedMessages.first().timestamp
            val weeks = (timeSpanMs / (7 * 24 * 60 * 60 * 1000.0)).coerceAtLeast(1.0)
            (messages.size / weeks).toFloat()
        } else {
            messages.size.toFloat()
        }

        // Call stats
        val callCount = calls.size
        val incomingCallCount = calls.count { it.type == CallType.INCOMING }
        val outgoingCallCount = calls.count { it.type == CallType.OUTGOING }
        val missedCallCount = calls.count { it.type == CallType.MISSED }
        val totalCallDurationSeconds = calls.sumOf { it.duration }
        val lastCallTimestamp = if (calls.isNotEmpty()) {
            calls.maxOf { it.timestamp }
        } else 0L

        // Combined last interaction
        val lastInteractionTimestamp = maxOf(lastMessageTimestamp, lastCallTimestamp)

        return InteractionStats(
            lastMessageTimestamp = lastMessageTimestamp,
            totalMessageCount = totalMessageCount,
            inboundCount = msgInboundCount,
            outboundCount = msgOutboundCount,
            averageMessagesPerWeek = avgPerWeek,
            callCount = callCount,
            incomingCallCount = incomingCallCount,
            outgoingCallCount = outgoingCallCount,
            missedCallCount = missedCallCount,
            totalCallDurationSeconds = totalCallDurationSeconds,
            lastCallTimestamp = lastCallTimestamp,
            lastInteractionTimestamp = lastInteractionTimestamp
        )
    }

    /**
     * Loads relationship data from vault markdown file.
     */
    private fun loadFromVault(vaultUri: Uri, displayName: String): ContactRelationship? {
        return try {
            val vaultDir = DocumentFile.fromTreeUri(context, vaultUri) ?: return null
            val ariaDir = vaultDir.findFile("ARIA") ?: return null
            val contactsDir = ariaDir.findFile("Contacts") ?: return null

            val sanitizedName = displayName
                .replace(Regex("[^a-zA-Z0-9\\s]"), "")
                .replace("\\s+".toRegex(), "_")
                .take(50)

            val fileName = "$sanitizedName.md"
            val file = contactsDir.findFile(fileName) ?: return null

            val content = context.contentResolver.openInputStream(file.uri)
                ?.bufferedReader()
                ?.use { it.readText() } ?: return null

            parseVaultContactFile(content)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Parses vault contact markdown into relationship data.
     */
    fun parseVaultContactFile(content: String): ContactRelationship? {
        return try {
            var relationshipType = RelationshipType.UNSET
            var birthday: String? = null
            var notes = ""
            val importantDates = mutableListOf<ImportantDate>()

            // Parse YAML frontmatter
            val frontmatterMatch = Regex("^---\\s*\\n([\\s\\S]*?)\\n---", RegexOption.MULTILINE).find(content)
            if (frontmatterMatch != null) {
                val frontmatter = frontmatterMatch.groupValues[1]

                // Extract relationship type
                Regex("relationship:\\s*(.+)").find(frontmatter)?.let { match ->
                    val typeStr = match.groupValues[1].trim()
                    relationshipType = RelationshipType.entries.find {
                        it.name.equals(typeStr, ignoreCase = true) ||
                        it.displayName.equals(typeStr, ignoreCase = true)
                    } ?: RelationshipType.UNSET
                }

                // Extract birthday
                Regex("birthday:\\s*(.+)").find(frontmatter)?.let { match ->
                    birthday = match.groupValues[1].trim()
                }
            }

            // Add birthday to important dates if found
            if (birthday != null) {
                importantDates.add(ImportantDate(
                    label = "Birthday",
                    date = birthday!!,
                    recurring = true
                ))
            }

            // Parse notes section
            val notesMatch = Regex("## Notes\\s*\\n([\\s\\S]*?)(?=\\n##|\\n---|\$)").find(content)
            if (notesMatch != null) {
                notes = notesMatch.groupValues[1].trim()
            }

            // Parse important dates section
            val datesMatch = Regex("## Important Dates\\s*\\n([\\s\\S]*?)(?=\\n##|\\n---|\$)").find(content)
            if (datesMatch != null) {
                val datesSection = datesMatch.groupValues[1]
                Regex("-\\s*(.+?):\\s*(.+)").findAll(datesSection).forEach { match ->
                    val label = match.groupValues[1].trim()
                    val date = match.groupValues[2].trim()
                    // Don't duplicate birthday
                    if (!importantDates.any { it.label.equals(label, ignoreCase = true) }) {
                        importantDates.add(ImportantDate(
                            label = label,
                            date = date,
                            recurring = true
                        ))
                    }
                }
            }

            // We return a partial relationship (will be merged with contact data)
            ContactRelationship(
                contactId = 0,
                normalizedPhone = "",
                displayName = "",
                phoneNumbers = emptyList(),
                relationshipType = relationshipType,
                notes = notes,
                importantDates = importantDates,
                interactionStats = null
            )
        } catch (e: Exception) {
            null
        }
    }

    private val shortDateFormat = SimpleDateFormat("MMM d", Locale.US)
    private val timeFormat = SimpleDateFormat("h:mm a", Locale.US)

    /**
     * Builds markdown content for a contact file.
     */
    fun buildVaultContactMarkdown(
        relationship: ContactRelationship,
        recentCalls: List<CallLogEntry> = emptyList()
    ): String {
        return buildString {
            // YAML frontmatter
            append("---\n")
            if (relationship.relationshipType != RelationshipType.UNSET) {
                append("relationship: ${relationship.relationshipType.displayName}\n")
            }
            // Add birthday to frontmatter if present
            relationship.importantDates.find { it.label.equals("birthday", ignoreCase = true) }?.let {
                append("birthday: ${it.date}\n")
            }
            append("---\n\n")

            // Header
            append("# ${relationship.displayName}\n\n")

            // Contact Info section
            append("## Contact Info\n\n")

            // Phone numbers
            append("**Phone**\n")
            if (relationship.phoneNumbers.isEmpty()) {
                append("- (none)\n")
            } else {
                relationship.phoneNumbers.forEach { number ->
                    append("- $number\n")
                }
            }
            append("\n")

            // Emails
            if (relationship.emails.isNotEmpty()) {
                append("**Email**\n")
                relationship.emails.forEach { email ->
                    append("- ${email.address} (${email.type})\n")
                }
                append("\n")
            }

            // Organization
            relationship.organization?.let { org ->
                val orgParts = mutableListOf<String>()
                org.title?.let { if (it.isNotBlank()) orgParts.add(it) }
                org.company?.let { if (it.isNotBlank()) orgParts.add("at $it") }
                if (orgParts.isNotEmpty()) {
                    append("**Organization**\n")
                    append("- ${orgParts.joinToString(" ")}\n\n")
                }
            }

            // Notes
            if (relationship.notes.isNotBlank()) {
                append("## Notes\n\n")
                append("${relationship.notes}\n\n")
            }

            // Important dates (excluding birthday which is in frontmatter)
            val otherDates = relationship.importantDates.filter {
                !it.label.equals("birthday", ignoreCase = true)
            }
            if (otherDates.isNotEmpty()) {
                append("## Important Dates\n\n")
                otherDates.forEach { date ->
                    append("- ${date.label}: ${date.date}\n")
                }
                append("\n")
            }

            // Interaction Summary table
            append("---\n\n")
            append("## Interaction Summary\n\n")

            relationship.interactionStats?.let { stats ->
                append("| Type | Count | Last |\n")
                append("|------|-------|------|\n")

                // Messages row
                if (stats.totalMessageCount > 0) {
                    val lastMsgDate = if (stats.lastMessageTimestamp > 0)
                        shortDateFormat.format(Date(stats.lastMessageTimestamp))
                    else "-"
                    append("| Messages | ${stats.totalMessageCount} (${stats.inboundCount}↓ / ${stats.outboundCount}↑) | $lastMsgDate |\n")
                }

                // Calls row
                if (stats.callCount > 0) {
                    val lastCallDate = if (stats.lastCallTimestamp > 0)
                        shortDateFormat.format(Date(stats.lastCallTimestamp))
                    else "-"
                    append("| Calls | ${stats.callCount} (${stats.incomingCallCount}↓ / ${stats.outgoingCallCount}↑ / ${stats.missedCallCount}✗) | $lastCallDate |\n")
                }

                append("\n")

                // Frequency summary
                val freqParts = mutableListOf<String>()
                if (stats.averageMessagesPerWeek > 0) {
                    freqParts.add("~${String.format("%.1f", stats.averageMessagesPerWeek)} msgs/week")
                }
                if (stats.callCount > 0 && stats.lastCallTimestamp > 0) {
                    // Calculate calls per week
                    val firstCallTime = recentCalls.minOfOrNull { it.timestamp } ?: stats.lastCallTimestamp
                    val callTimeSpan = (stats.lastCallTimestamp - firstCallTime).coerceAtLeast(7 * 24 * 60 * 60 * 1000L)
                    val weeksOfCalls = callTimeSpan / (7.0 * 24 * 60 * 60 * 1000)
                    val callsPerWeek = stats.callCount / weeksOfCalls.coerceAtLeast(1.0)
                    freqParts.add("~${String.format("%.1f", callsPerWeek)} calls/week")
                }
                if (freqParts.isNotEmpty()) {
                    append("*${freqParts.joinToString(" · ")}*\n\n")
                }
            }

            // Recent Calls section (last 10)
            if (recentCalls.isNotEmpty()) {
                append("## Recent Calls\n\n")
                append("| Date | Time | Type | Duration |\n")
                append("|------|------|------|----------|\n")

                recentCalls.sortedByDescending { it.timestamp }.take(10).forEach { call ->
                    val date = shortDateFormat.format(Date(call.timestamp))
                    val time = timeFormat.format(Date(call.timestamp))
                    val typeSymbol = when (call.type) {
                        CallType.INCOMING -> "↓ Incoming"
                        CallType.OUTGOING -> "↑ Outgoing"
                        CallType.MISSED -> "✗ Missed"
                    }
                    val duration = if (call.duration > 0) {
                        val mins = call.duration / 60
                        val secs = call.duration % 60
                        if (mins > 0) "${mins}m ${secs}s" else "${secs}s"
                    } else "-"

                    append("| $date | $time | $typeSymbol | $duration |\n")
                }
                append("\n")
            }

            append("*Synced from ARIA*\n")
        }
    }
}
