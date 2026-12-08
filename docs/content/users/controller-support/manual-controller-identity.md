# Manual controller identity on Windows

For multiple identical wireless controllers, Controlify uses the native GameInput device ID when a GameInput controller does not provide a serial number. Turning controllers off and on in a different order then preserves their UIDs. An absent manually selected controller stays unselected until that device returns.

After upgrading from order-based UIDs, reconnect the controllers and select the intended device again in global settings (and in any profile with a controller binding). Old device settings and profile overrides remain in the configuration, but are not automatically assigned to the new UIDs: the old records cannot tell which physical device they belonged to. Reapply any device-specific settings to the newly identified devices as needed.

Keep receivers in their existing USB ports. Microsoft's GameInput contract guarantees the application-local device ID across application runs and system reboots for the same device and USB port. Moving ports or changing application identity may require selecting the device again. A receiver that exposes different physical handsets as a single logical device cannot distinguish those handsets this way.

Controlify also reapplies SDL's native GameInput-over-XInput preference after connection changes. This handles an XInput alias enumerated before its GameInput device arrives. Both physical GameInput controllers remain available; XInput-only models are kept. XInput slot names such as XInput#0 do not identify physical devices. Controllers without a serial number or a usable GameInput identity retain the legacy UID behavior and are not covered by this guarantee.

On Windows, Controlify explicitly enables background input on the GameInput runtime after SDL initializes it. Newer runtimes require this opt-in even when SDL uses the older GameInput v0 interface; SDL's own background-events hint does not set that native policy. Controlify still applies its **Out of focus input** setting when deciding whether to use received input. This keeps GameInput identities available without relying on the runtime's default focus behavior.

If the loaded runtime cannot be configured, Controlify logs a warning and restarts controller discovery with GameInput disabled. Existing `gameinput-…` selections then remain unavailable instead of being assigned to another controller. A manually selected XInput fallback can provide input, but cannot guarantee stable identities for identical devices without serial numbers.

## Evidence and scope

With two 413d:2104 receivers left plugged in, labelled button presses before and after reversing the power-on order showed unchanged GameInput paths and new SDL instance IDs. The additional XInput slot changed from physical controller A to B. This was captured in a separate SDL 3.4.12 probe; it does not establish the exact SDL library loaded by a running Minecraft instance.

A later labelled-button check using the bundled SDL `fda4ece2775c` (3.5.0) identified two physical 413d:2104 controllers and one 045e:02fd controller independently in both XInput and GameInput. Each controller produced three button presses on exactly one entry per backend. The two identical models had distinct GameInput paths. An extra 045e:028e entry did not respond during those checks; it was not classified as a duplicate or removed. The native focus-policy call and error fallback are checked separately; these checks do not establish behavior across every runtime version or multi-window focus transition.

- [Microsoft GameInputDeviceInfo: deviceId persistence](https://learn.microsoft.com/en-us/gaming/gdk/docs/reference/input/gameinput/structs/gameinputdeviceinfo#remarks)
- [SDL GameInput path generation and device precedence](https://github.com/libsdl-org/SDL/blob/release-3.4.12/src/joystick/gdk/SDL_gameinputjoystick.cpp)
- [SDL XInput addition and slot-based paths](https://github.com/libsdl-org/SDL/blob/release-3.4.12/src/joystick/windows/SDL_xinputjoystick.c)
- [GameInput focus policy, including the v0 background-input opt-in](https://learn.microsoft.com/en-us/gaming/gdk/docs/reference/input/gameinput/deprecated/enums/gameinputfocuspolicy)
- [Bundled SDL GameInput initialization](https://github.com/libsdl-org/SDL/blob/fda4ece2775c/src/joystick/gdk/SDL_gameinputjoystick.cpp)
