# Pendant Integration

This document describes the Bluetooth LE integration with the Limitless Pendant.

## Overview

The Limitless Pendant is a wearable audio capture device that records conversations. ARIA connects via BLE to download and decrypt recorded audio.

## Architecture

```
User App ←→ PendantManager ←→ BLE (Kable) ←→ Pendant Device
                ↓
        PendantProtocol (Protobuf encoding/decoding)
                ↓
        PendantCrypto (X25519 + ChaCha20-Poly1305)
```

### Components

| Component | File | Purpose |
|-----------|------|---------|
| `PendantManager` | `pendant/PendantManager.kt` | BLE connection management via Kable |
| `PendantRepository` | `pendant/PendantRepository.kt` | High-level pendant operations |
| `PendantProtocol` | `pendant/PendantProtocol.kt` | Protobuf message encoding/decoding |
| `PendantCrypto` | `pendant/PendantCrypto.kt` | X25519 key exchange, ChaCha20 decryption |
| `PendantService` | `pendant/PendantService.kt` | Foreground service for BLE connection |
| `PendantConstants` | `pendant/PendantConstants.kt` | UUIDs and configuration constants |

## BLE Protocol

### Service UUIDs

| Service | UUID |
|---------|------|
| Audio Service | `632de001-604c-446b-a80f-7963e950f3fb` |
| Battery Service | `0000180F-0000-1000-8000-00805F9B34FB` |

### Characteristics

| Characteristic | UUID | Purpose |
|----------------|------|---------|
| Control | `632de002-604c-446b-a80f-7963e950f3fb` | Write commands |
| Audio Data | `632de003-604c-446b-a80f-7963e950f3fb` | Receive notifications |
| Battery Level | `00002A19-0000-1000-8000-00805F9B34FB` | Read battery percentage |

### Configuration

| Parameter | Value |
|-----------|-------|
| Target MTU | 498 bytes |
| Max Fragment Size | 256 bytes |
| Audio Sync Interval | 60 minutes |
| Status Refresh Interval | 5 minutes |
| Audio Format | Opus 16kHz mono |

## Connection Flow

1. **Bluetooth Check** - Verify Bluetooth is enabled
2. **Permission Check** - Ensure `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT` granted
3. **Scanning** - Scan for devices advertising Audio Service UUID
4. **Connection** - Connect to selected peripheral
5. **Service Discovery** - Discover GATT services
6. **MTU Negotiation** - Request 498-byte MTU
7. **Notification Setup** - Subscribe to Audio Data characteristic
8. **Bonding** - Create secure bond if not already bonded

### Connection States

```kotlin
enum class PendantConnectionState {
    DISCONNECTED,
    SCANNING,
    CONNECTING,
    BONDING,
    DISCOVERING_SERVICES,
    CONNECTED,
    SYNCING,
    CONNECTION_FAILED,
    BLUETOOTH_DISABLED,
    PERMISSION_DENIED
}
```

### Auto-Reconnect

The app automatically attempts to reconnect to the last known pendant on launch via `autoConnectToPendant()` in the ViewModel. This uses the saved device address from SharedPreferences.

## WiFi Configuration

The pendant supports WiFi connectivity that can be configured from the app.

### Available Commands

| Method | Purpose |
|--------|---------|
| `addPendantWifiCredentials(ssid, password)` | Store WiFi credentials on pendant |
| `connectPendantToWifi(ssid)` | Connect to a stored WiFi network |
| `disconnectPendantWifi()` | Disconnect from current WiFi |

### WiFi State

WiFi status is reported in `PendantState`:
- `wifiConnected` - Whether WiFi is currently connected
- `wifiSsid` - Name of the connected network

## Protobuf Protocol

### Message Fragmentation

Large messages are fragmented for BLE transmission:

```
BLEMessageFromNativeToPendant {
    index: u32           // Message ID
    bleFragmentSeq: u32  // Fragment sequence (0-based)
    numFragments: u32    // Total fragments
    payload: bytes       // Fragment data (max 256 bytes)
}
```

### Reassembly

```kotlin
class PendantProtocol {
    fun createBleMessages(payload: ByteArray): List<ByteArray>
    fun parseBleMessage(data: ByteArray): ByteArray?  // Returns null until complete
    fun parseResponse(payload: ByteArray): PendantResponse
}
```

### Timestamp Validation

Pendant timestamps before 2020 are device uptime, not wall-clock time:

```kotlin
const val MIN_VALID_TIMESTAMP_MS = 1577836800000L  // Jan 1, 2020
```

## Encryption

### Key Exchange

- Algorithm: X25519 (Curve25519 ECDH)
- Key size: 32 bytes
- Storage: SharedPreferences (base64 encoded)

### Audio Encryption

- Algorithm: ChaCha20-Poly1305 (or XSalsa20-Poly1305)
- AEAD with authentication tag
- Per-recording key derived from shared secret

### Key Generation

```kotlin
class PendantCrypto {
    fun generateKeypair(): Result<Unit>
    fun ensureKeypairExists(): Result<Unit>
    fun decryptSealedBox(
        ciphertext: ByteArray,
        devicePublicKey: ByteArray
    ): Result<ByteArray>
}
```

## Audio Download

### Download Flow

1. Query storage status from pendant
2. Request audio pages
3. Receive encrypted audio chunks via notifications
4. Decrypt each chunk with session key
5. Write decrypted Opus to vault

### Audio Format

- Codec: Opus
- Sample rate: 16,000 Hz
- Channels: Mono
- Raw Opus packets (not in container)

Standard audio players cannot play these files directly. Use the `pendant decode` CLI or convert with ffmpeg.

## Device Information

### Available Fields

| Field | Description |
|-------|-------------|
| `firmwareVersion` | Device firmware version |
| `hardwareVersion` | Hardware revision |
| `serialNumber` | Unique device identifier |
| `deviceName` | User-assigned name |
| `batteryLevel` | Battery percentage (0-100) |
| `isCharging` | Charging status |
| `recordingState` | IDLE, RECORDING, LISTENING |
| `storageUsedPercent` | Storage usage percentage |
| `storedPages` | Number of audio pages stored |
| `wifiConnected` | WiFi connection status |
| `wifiSsid` | Connected network name |
| `ledBrightness` | LED brightness (0-100) |
| `vadThreshold` | Voice activity detection threshold |

## Troubleshooting

### Connection Issues

**Bluetooth Disabled**
- Check system Bluetooth settings
- App prompts to enable Bluetooth

**Permission Denied**
- Grant `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT` in Settings
- On Android 12+, location permission may also be required

**Device Not Found**
- Ensure pendant is powered on
- Check pendant is not connected to another device
- Move closer to the pendant

**Bonding Failed**
- Remove device from Android Bluetooth settings
- Re-pair from the app

### Audio Issues

**Decryption Failed**
- Key exchange may have failed
- Try re-pairing the device

**Missing Audio**
- Check pendant storage status
- Verify download completed
- Check vault permissions

### Performance

**Slow Downloads**
- BLE bandwidth is limited (~2 KB/s typical)
- Large recordings take time
- Keep phone near pendant during sync
