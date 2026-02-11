# AGENTS.md

Guidelines for AI coding agents working in this Android/Kotlin codebase.

## Environment Setup

**All commands must be run inside the Nix development shell.**

```bash
direnv allow          # Recommended: auto-activates on cd
# OR
nix develop           # Manual activation
```

The flake.nix provides: Android SDK, JDK17, Gradle, Kotlin, and emulator tools.

## Build Commands

```bash
./gradlew assembleDebug                    # Build debug APK
./gradlew assembleRelease                  # Build release APK
./gradlew clean assembleDebug              # Clean build
# Output: app/build/outputs/apk/debug/app-debug.apk
```

## Test Commands

```bash
./gradlew test                                                    # Run all tests
./gradlew test --tests "PendantCryptoTest"                        # Single class
./gradlew test --tests "PendantCryptoTest.methodName"             # Single method
./gradlew test --tests "com.aria.app.pendant.*"                   # Package
./gradlew test --info                                             # Verbose output
```

Test files mirror main source: `app/src/test/kotlin/com/aria/app/`

## Deployment

```bash
bash update-server/push-update.sh    # Build and deploy (increments version)
```

When deploying, update both `versionCode` (integer) and `versionName` (semver) in `app/build.gradle.kts`.

## Project Structure

```
app/src/main/kotlin/com/aria/app/
├── MainActivity.kt, AriaApplication.kt    # Entry points
├── viewmodel/MainViewModel.kt             # Central state orchestrator
├── data/
│   ├── model/                             # Data classes, sealed types
│   ├── preferences/                       # SharedPreferences wrapper
│   └── repository/                        # Data access layer
├── ui/{screens,components,theme}/         # Compose UI
├── sms/                                   # SMS/MMS broadcast receivers
├── pendant/                               # BLE pendant integration
├── recording/                             # Audio recording service
└── sync/                                  # Background sync service
```

## Code Style

### Imports
Order: Android SDK -> External libraries -> Project imports. Use explicit imports.
```kotlin
import android.content.Context
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.StateFlow
import com.aria.app.data.model.AppState
```

### Naming Conventions

| Element | Convention | Example |
|---------|------------|---------|
| Classes | PascalCase + suffix | `VaultRepository`, `MainViewModel`, `SmsReceiver` |
| Functions/Properties | camelCase | `syncContacts()`, `vaultUri` |
| Constants | SCREAMING_SNAKE | `PUBLIC_KEY_SIZE`, `MAX_FRAGMENT_SIZE` |
| Private backing fields | underscore prefix | `_state`, `_connectionState` |

### Types
```kotlin
// Sealed classes for polymorphic types
sealed class Message {
    abstract val id: Long
    data class Sms(...) : Message()
    data class Mms(...) : Message()
}
```
Use data classes for simple models with `val` properties.

### Error Handling
Use Kotlin's `Result<T>` for operations that can fail:
```kotlin
fun writeToVault(data: Data): Result<Int> {
    return try {
        Result.success(count)
    } catch (e: Exception) {
        Result.failure(e)
    }
}

// Consuming results
repository.writeToVault(data)
    .onSuccess { count -> addLog("Wrote $count items") }
    .onFailure { error -> addLog("Failed: ${error.message}") }
```
For Android logging: `Log.d(TAG, message)`, `Log.e(TAG, message, exception)`

### Coroutines
ViewModels use `viewModelScope` with explicit dispatchers:
```kotlin
viewModelScope.launch(Dispatchers.IO) {
    _state.update { it.copy(isLoading = true) }
}
```
Broadcast receivers use `SupervisorJob()`:
```kotlin
private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
```
State management uses `StateFlow`:
```kotlin
private val _state = MutableStateFlow(AppState())
val state: StateFlow<AppState> = _state.asStateFlow()
```

### Compose UI
- Screens in `ui/screens/`, components in `ui/components/`
- Use Material 3 components from `androidx.compose.material3`
- State hoisting: screens receive state and callbacks from ViewModel

## Testing

### Framework
JUnit 4 + MockK + kotlinx-coroutines-test

### Test Structure
```kotlin
class PendantCryptoTest {
    private lateinit var mockContext: Context
    @Before fun setup() { mockContext = mockk(relaxed = true) }
    @After fun teardown() { unmockkAll() }
    
    @Test
    fun `descriptive test name with backticks`() {
        // Given
        val input = ...
        // When
        val result = systemUnderTest.method(input)
        // Then
        assertEquals(expected, result)
    }
}
```

### Mocking Android APIs
Mock static Android methods that aren't available in unit tests:
```kotlin
mockkStatic(Log::class)
every { Log.d(any(), any()) } returns 0

mockkStatic(Base64::class)
every { Base64.encodeToString(any(), any()) } answers {
    java.util.Base64.getEncoder().encodeToString(firstArg())
}
```

## Android-Specific Notes

### MMS Timestamps
MMS timestamps from ContentProvider are in **seconds**, not milliseconds. Convert when reading:
```kotlin
val timestampMs = cursor.getLong(dateIndex) * 1000
```

### Storage Access Framework
Vault access uses `DocumentFile` API with persisted URI permissions:
```kotlin
val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
context.contentResolver.takePersistableUriPermission(uri, flags)
```

### Protobuf
Protocol buffers are in `app/src/main/proto/`. Generated Kotlin classes are in `com.aria.app.pendant.proto`.
