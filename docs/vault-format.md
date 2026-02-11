# Vault Format

This document describes the file structure and formats used in the sync folder.

## Directory Structure

```
[Sync Folder]/ARIA/
├── Messages/              # SMS/MMS conversation files
│   ├── John_Smith.md
│   └── Jane_Doe.md
├── Contacts/              # Contact relationship files
│   └── John_Smith.md
├── Attachments/           # MMS media files
│   ├── 1703345400_123.jpg
│   └── 1703345500_124.png
└── Recordings/
    ├── 2024-12-23_10-30-00.wav       # Device microphone recordings
    └── Pendant/                       # Limitless Pendant audio
        └── pendant_1703345400.opus
```

## Message Files

### Location

`ARIA/Messages/{ContactName}.md`

Contact names are sanitized for filesystem compatibility (spaces replaced with underscores).

### Format

```markdown
# John Smith
+15551234567

---

## 2024-12-23

**10:32 - John Smith**
Hey, how's it going?

**10:35 - Me**
Good! Working on ARIA today.

**10:40 - John Smith**
Nice! Check out this photo

![[ARIA/Attachments/1703345400_123.jpg]]

---

## 2024-12-24

**09:15 - Me**
Morning!

**09:20 - John Smith**
Good morning!
```

### Structure

1. **Header** - Contact name as H1, phone number on next line
2. **Separator** - Horizontal rule (`---`)
3. **Date Headers** - H2 with date in `YYYY-MM-DD` format
4. **Messages** - Bold timestamp and sender, message body below
5. **Attachments** - Wiki-link format for embedded media

### Group MMS

Group conversations include all participants:

```markdown
# Group: John, Jane, Mike
+15551234567, +15559876543, +15551112222

---

## 2024-12-23

**10:32 - John**
Hey everyone!
```

## Contact Files

### Location

`ARIA/Contacts/{ContactName}.md`

### Format

```markdown
---
name: John Smith
phone: +15551234567
relationship: friend
emails:
  - john@example.com
organization: Acme Corp
title: Software Engineer
---

# John Smith

## Notes

Met at the tech meetup in 2023. Works on mobile development.

## Important Dates

- **Birthday**: December 15
- **Anniversary**: June 20

## Interaction Stats

- **Last Message**: 2024-12-23
- **Total Messages**: 156
- **Inbound**: 78
- **Outbound**: 78
- **Calls**: 12
- **Last Call**: 2024-12-20

## Recent Calls

| Date | Type | Duration |
|------|------|----------|
| 2024-12-20 | Outgoing | 5:32 |
| 2024-12-18 | Incoming | 2:15 |
```

### Front Matter Fields

| Field | Type | Description |
|-------|------|-------------|
| `name` | String | Display name |
| `phone` | String | Primary phone number |
| `relationship` | Enum | family, friend, work, acquaintance, service, other |
| `emails` | List | Email addresses |
| `organization` | String | Company name |
| `title` | String | Job title |

## Attachment Naming

### Format

`{timestamp}_{id}.{extension}`

- **timestamp** - Unix timestamp in seconds
- **id** - MMS part ID
- **extension** - File extension based on MIME type

### MIME Type Mapping

| MIME Type | Extension |
|-----------|-----------|
| `image/jpeg` | `.jpg` |
| `image/png` | `.png` |
| `image/gif` | `.gif` |
| `video/mp4` | `.mp4` |
| `video/3gpp` | `.3gp` |
| `audio/amr` | `.amr` |
| `audio/mpeg` | `.mp3` |
| `text/plain` | `.txt` |
| `application/pdf` | `.pdf` |

## Recording Files

### Device Recordings

- Location: `ARIA/Recordings/`
- Format: WAV (PCM 16-bit, 44.1kHz)
- Naming: `YYYY-MM-DD_HH-mm-ss.wav`

### Pendant Audio

- Location: `ARIA/Recordings/Pendant/`
- Format: Opus (16kHz mono, decrypted)
- Naming: `pendant_{timestamp}.opus`

## Phone Number Normalization

Phone numbers are normalized for consistent file lookup:

1. Strip all non-digit characters
2. Remove country code (if present)
3. Keep last 10 digits (US format)

Examples:
- `+1 (555) 123-4567` → `5551234567`
- `555-123-4567` → `5551234567`
- `+44 20 7946 0958` → `2079460958`

## Markdown Compatibility

The file formats are standard markdown and work with any markdown editor. Some features use extended syntax that tools like Obsidian support natively.

### Wiki-Links

Attachments use wiki-link syntax for embedding:

```markdown
![[ARIA/Attachments/image.jpg]]
```

### Callouts

The format supports callout syntax for rich display:

```markdown
> [!note] Contact Info
> Phone: +15551234567
> Email: john@example.com
```

### Properties

Contact front matter uses standard YAML front matter:

```yaml
---
name: John Smith
relationship: friend
---
```
