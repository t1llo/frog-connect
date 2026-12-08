# Frog Connect for Mac. Every target runs from this folder (mac/).
#
#   make test              pure logic, coordinator and loopback tests (swift test)
#   make app-test          the app's hosted tests (xcodebuild test)
#   make build             Debug build, ad-hoc signed unless Config/Local.xcconfig sets an identity
#   make run               build and open the app
#   make demo SCENARIO=x   build and open with made-up data: connected, bluetooth, waiting, empty,
#                          pairing, paired, attention
#   make screenshots       render every demo scenario, light and dark, into ../docs/screenshots
#   make release           Release build (Developer ID signing needs Config/Local.xcconfig), then release-check
#   make release-check     fails if the Release app carries the get-task-allow debugging entitlement
#   make check           project sanity and the public-repository gate

PROJECT  := FrogConnect.xcodeproj
SCHEME   := Frog Connect
DERIVED  ?= ../build/DerivedData
APP       = $(DERIVED)/Build/Products/$(1)/Frog Connect.app
SCENARIO ?= connected
XCODEBUILD = xcodebuild -project $(PROJECT) -scheme "$(SCHEME)" -derivedDataPath "$(DERIVED)"

.PHONY: test app-test build run demo screenshots release release-check check

test:
	swift test

app-test:
	$(XCODEBUILD) -configuration Debug test

build:
	$(XCODEBUILD) -configuration Debug build

run: build
	open "$(call APP,Debug)"

demo: build
	open -n "$(call APP,Debug)" --args -FrogConnectDemo $(SCENARIO)

screenshots:
	DERIVED_DATA="$(DERIVED)" Scripts/screenshots.sh

release:
	$(XCODEBUILD) -configuration Release build
	$(MAKE) release-check

# The Release app must not carry the debugging entitlement: notarization refuses it.
release-check:
	@entitlements="$$(codesign -d --entitlements - --xml "$(call APP,Release)" 2>/dev/null)"; \
	if [ -z "$$entitlements" ]; then echo "error: no signed Release app; run make release" >&2; exit 1; fi; \
	if printf '%s' "$$entitlements" | grep -q get-task-allow; then \
		echo "error: the Release app carries com.apple.security.get-task-allow" >&2; exit 1; fi; \
	echo "Release entitlements: ok"

check:
	plutil -lint $(PROJECT)/project.pbxproj Config/Info.plist Config/FrogConnect.entitlements
	xcodebuild -list -project $(PROJECT) > /dev/null
	../scripts/check-public.sh
