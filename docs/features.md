# Features

This document describes the features available in the ARIA Android app.

## SMS/MMS Sync

Automatically syncs incoming and outgoing SMS/MMS messages to your sync folder.

### How It Works

1. **Background Receivers** - `SmsReceiver` and `MmsReceiver` listen for incoming messages
2. **ContentProvider Queries** - Messages are read from `content://sms` and `content://mms`
3. **Vault Writing** - Messages are appended to markdown files organized by contact

### MMS Handling

- MMS uses exponential backoff polling (1s, 2s, 4s, 8s, 16s) because MMS downloads aren't instant
- Timestamps are in seconds (not milliseconds) and are converted automatically
- Group MMS messages are supported with multiple recipients

### Attachments

MMS attachments are downloaded to `ARIA/Attachments/` and linked in the message file:

```markdown
**10:32 - John Smith**
Check out this photo

![[ARIA/Attachments/1703345400_123.jpg]]
```

## Contact Management

Manage contact relationships with enriched metadata stored in the vault.

### Relationship Types

- Family
- Friend
- Work
- Acquaintance
- Service/Business
- Other

### Stored Information

- **Notes** - Free-form notes about the contact
- **Important Dates** - Birthdays, anniversaries, custom dates
- **Interaction Stats** - Message counts, call history, last interaction
- **Organization** - Company, title, department

### Data Sources

- **Google Contacts** - Source of truth for contact data
- **Call Log** - Call history and duration statistics
- **Message History** - Message counts and frequency
- **Vault** - Additional notes and relationship type

## Audio Recording

Record audio from the device microphone and save to the vault.

### Recording Features

- Foreground service with notification
- WAV format output
- Duration tracking
- Automatic vault sync

### Usage

1. Grant microphone permission
2. Tap the record button on the Recording tab
3. Recording saves to `ARIA/Recordings/`

## Limitless Pendant Integration

Connect to the Limitless Pendant via Bluetooth LE for audio capture.

### Features

- BLE scanning and connection
- Device info display (firmware, battery, storage)
- Audio download and decryption
- Recording state monitoring
- LED and VAD threshold configuration

### Connection Flow

1. Grant Bluetooth permissions
2. Scan for devices
3. Select and pair device
4. Device connects automatically on future launches

See [Pendant Integration](pendant-integration.md) for technical details.

## Background Sync

Periodic sync via `SyncService` running as a foreground service.

### Schedule

- **Interval**: Every 15 minutes
- **Startup**: Deferred (does not block app launch)
- **Service type**: Foreground service with persistent notification

### Sync Strategy

- **Incremental messages**: Uses timestamp tracking to only sync new messages since last check
- **First sync**: Full rewrite of messages from the last 30 days
- **Subsequent syncs**: Append-only using `appendMessagesToVault()`
- **Contact sync**: Incremental with timestamp tracking
- **Contact caching**: Contacts cached in SharedPreferences for instant startup

### Sync Operations

- New message detection and vault append
- Contact relationship updates
- Interaction stats calculation

## Pendant WiFi Configuration

Configure the pendant's WiFi connection from the app:

- Add WiFi credentials (SSID + password)
- Connect/disconnect pendant WiFi
- View current WiFi status and connected network

## Self-Update

Download and install app updates from a hosted server.

### Update Flow

1. App checks `manifest.json` for new version
2. Compares `versionCode` with installed version
3. Downloads APK with progress tracking
4. SHA256 verification
5. Install prompt via PackageInstaller

### Configuration

Default update server: `http://apk.aria.tap/manifest.json`

Can be configured in Settings.

## SMS Gateway

External apps can send SMS via broadcast intent.

### Intent Format

```
Action: com.aria.app.SEND_SMS
Extras:
  - phone_number: String (destination number)
  - message: String (message body)
```

### Example (ADB)

```bash
adb shell am broadcast \
  -a com.aria.app.SEND_SMS \
  --es phone_number "+15551234567" \
  --es message "Hello from ARIA"
```

### Use Cases

- Home Assistant automations
- Aria.tap agent SMS responses
- Scheduled messages
