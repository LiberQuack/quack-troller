#!/bin/bash
# Builds the desktop app and installs it for the current user, with a launcher entry
set -e
cd "$(dirname "$0")/.."

./gradlew -q :controller:syncWebClient
cargo build --release --manifest-path desktop-server/Cargo.toml

BIN="$HOME/.local/bin/quack-troller"
SHARE="$HOME/.local/share/quack-troller"
mkdir -p "$HOME/.local/bin" "$SHARE" "$HOME/.local/share/applications"
install -m 755 desktop-server/target/release/quack-troller-server "$BIN"
rm -rf "$SHARE/web"
cp -r desktop-server/web "$SHARE/web"

cat > "$HOME/.local/share/applications/quack-troller.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Quack-Troller
GenericName=Phone Gamepad
Comment=Use your phone as a wireless gamepad
Exec=$BIN --web-dir $SHARE/web
Icon=input-gaming
Terminal=false
Categories=Game;
Keywords=gamepad;controller;joystick;phone;hotspot;
EOF
update-desktop-database "$HOME/.local/share/applications" 2>/dev/null || true

echo "Installed $BIN; find “Quack-Troller” in the launcher"
