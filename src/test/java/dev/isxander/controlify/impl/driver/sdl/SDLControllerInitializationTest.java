/*
 * Copyright (C) 2026 isXander
 * This file is part of Controlify.
 *
 * SPDX-License-Identifier: LGPL-3.0-or-later
 */
package dev.isxander.controlify.impl.driver.sdl;

import dev.isxander.sdl.*;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.isxander.sdl.SdlHints.*;
import static dev.isxander.sdl.SdlInit.*;
import static org.junit.jupiter.api.Assertions.*;

class SDLControllerInitializationTest {
	@Test
	void gameInputKeepsStableIdentitiesAndOptsIntoBackgroundInputAfterInit() {
		FakeSdl fake = new FakeSdl();
		SDLNativesLoader.startControllerSubsystems(fake.sdl, true, () -> fake.calls.add("focus"));
		assertEquals(List.of("init", "focus"), fake.calls);
		assertEquals("1", fake.hints.get(SDL_HINT_JOYSTICK_GAMEINPUT));
		assertEquals("0", fake.hints.get(SDL_HINT_JOYSTICK_GAMEINPUT_RAW));
		assertEquals("1", fake.hints.get(SDL_HINT_JOYSTICK_ALLOW_BACKGROUND_EVENTS));
	}

	@Test
	void unavailableFocusPolicyRestartsWithoutGameInputAndKeepsEventsAlive() {
		FakeSdl fake = new FakeSdl();
		SDLNativesLoader.startControllerSubsystems(fake.sdl, true, () -> {
			fake.calls.add("focus");
			throw new UnsatisfiedLinkError("GameInput runtime unavailable");
		});
		assertEquals(List.of("init", "focus", "quit:" + (SDL_INIT_GAMEPAD | SDL_INIT_JOYSTICK), "fallback"), fake.calls);
		assertEquals("0", fake.hints.get(SDL_HINT_JOYSTICK_GAMEINPUT));
		assertEquals("0", fake.hints.get(SDL_HINT_JOYSTICK_GAMEINPUT_RAW));
	}

	@Test
	void otherPlatformsNeverCallWindowsNativeCode() {
		FakeSdl fake = new FakeSdl();
		SDLNativesLoader.startControllerSubsystems(fake.sdl, false, () -> fail("Windows API called on another platform"));
		assertEquals(List.of("init"), fake.calls);
	}

	@Test
	void initFailureDoesNotCallFocusOrRetryPartialInitialization() {
		FakeSdl fake = new FakeSdl();
		fake.initSuccess = false;
		assertThrows(RuntimeException.class, () -> SDLNativesLoader.startControllerSubsystems(fake.sdl, true,
				() -> fail("Focus called without SDL owning GameInput")));
		assertEquals(List.of("init"), fake.calls);
	}

	@Test
	void fallbackFailureIsReportedWithTheOriginalCause() {
		FakeSdl fake = new FakeSdl();
		fake.fallbackSuccess = false;
		var failure = new IllegalStateException("Cannot set focus policy");
		var result = assertThrows(IllegalStateException.class, () -> SDLNativesLoader.startControllerSubsystems(fake.sdl, true,
				() -> { throw failure; }));
		assertSame(failure, result.getCause());
	}

	private static class FakeSdl {
		final Map<String, String> hints = new HashMap<>();
		final List<String> calls = new ArrayList<>();
		boolean initSuccess = true;
		boolean fallbackSuccess = true;
		final Sdl sdl = proxy(Sdl.class, (_, method, _) -> switch (method.getName()) {
			case "hints" -> proxy(SdlHints.class, (_, hint, args) -> {
				assertEquals("SDL_SetHint", hint.getName());
				hints.put((String) args[0], (String) args[1]);
				return true;
			});
			case "error" -> proxy(SdlError.class, (_, _, _) -> "test SDL error");
			case "init" -> proxy(SdlInit.class, (_, init, args) -> switch (init.getName()) {
				case "SDL_Init" -> {
					assertEquals(SDL_INIT_JOYSTICK | SDL_INIT_GAMEPAD | SDL_INIT_EVENTS, args[0]);
					assertEquals("1", hints.get(SDL_HINT_JOYSTICK_GAMEINPUT));
					calls.add("init");
					yield initSuccess;
				}
				case "SDL_QuitSubSystem" -> {
					calls.add("quit:" + args[0]);
					yield null;
				}
				case "SDL_InitSubSystem" -> {
					assertEquals(SDL_INIT_GAMEPAD | SDL_INIT_JOYSTICK, args[0]);
					assertEquals("0", hints.get(SDL_HINT_JOYSTICK_GAMEINPUT));
					calls.add("fallback");
					yield fallbackSuccess;
				}
				default -> throw new AssertionError(init.getName());
			});
			default -> throw new AssertionError(method.getName());
		});
	}

	private static <T> T proxy(Class<T> type, InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
	}
}
