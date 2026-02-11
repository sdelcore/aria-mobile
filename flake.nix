{
  description = "Android development environment";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    flake-utils.url = "github:numtide/flake-utils";
  };

  outputs = { self, nixpkgs, flake-utils }:
    flake-utils.lib.eachDefaultSystem (system:
      let
        pkgs = import nixpkgs {
          inherit system;
          config = {
            allowUnfree = true;
            android_sdk.accept_license = true;
          };
        };

        buildToolsVersion = "35.0.0";

        androidComposition = pkgs.androidenv.composeAndroidPackages {
          cmdLineToolsVersion = "11.0";
          toolsVersion = "26.1.1";
          platformToolsVersion = "35.0.2";
          buildToolsVersions = [ buildToolsVersion "34.0.0" ];
          platformVersions = [ "35" "34" "33" ];
          abiVersions = [ "x86_64" ];
          includeEmulator = true;
          emulatorVersion = "35.3.12";
          includeSystemImages = true;
          systemImageTypes = [ "google_apis" ];
          includeNDK = false;
          includeSources = false;
          extraLicenses = [
            "android-googletv-license"
            "android-sdk-arm-dbt-license"
            "android-sdk-preview-license"
            "google-gdk-license"
            "intel-android-extra-license"
            "intel-android-sysimage-license"
            "mips-android-sysimage-license"
          ];
        };

        androidSdk = androidComposition.androidsdk;

      in {
        devShells.default = pkgs.mkShell {
          buildInputs = with pkgs; [
            # Android SDK
            androidSdk

            # Android Studio
            android-studio

            # JDK
            jdk17

            # Additional tools
            gradle
            kotlin
          ];

          shellHook = ''
            export ANDROID_HOME="${androidSdk}/libexec/android-sdk"
            export ANDROID_SDK_ROOT="$ANDROID_HOME"
            export ANDROID_AVD_HOME="$HOME/.android/avd"
            export JAVA_HOME="${pkgs.jdk17}"

            # Override aapt2 for Gradle compatibility
            export GRADLE_OPTS="-Dorg.gradle.project.android.aapt2FromMavenOverride=$ANDROID_HOME/build-tools/${buildToolsVersion}/aapt2"

            # Add emulator and platform-tools to PATH
            export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"

            # Qt platform settings for emulator
            export QT_QPA_PLATFORM=xcb
            export QT_PLUGIN_PATH="$ANDROID_HOME/emulator/lib64/qt/plugins"

            echo "Android development environment"
            echo "ANDROID_HOME: $ANDROID_HOME"
            echo "JAVA_HOME: $JAVA_HOME"
            echo ""
            echo "Commands:"
            echo "  android-studio  - Launch Android Studio"
            echo "  emulator -list-avds  - List available virtual devices"
            echo "  adb devices  - List connected devices"
          '';
        };
      });
}
