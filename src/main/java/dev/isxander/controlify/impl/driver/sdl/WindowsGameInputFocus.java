/*
 * Copyright (C) 2026 isXander
 * This file is part of Controlify.
 *
 * SPDX-License-Identifier: LGPL-3.0-or-later
 */
package dev.isxander.controlify.impl.driver.sdl;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.*;

/**
 * Sets the process-wide GameInput focus policy that older SDL GameInput backends omit.
 * Uses the documented v0 ABI, including on newer runtimes where background input is opt-in.
 * @see <a href="https://learn.microsoft.com/en-us/gaming/gdk/docs/reference/input/gameinput-v0/enums/gameinputfocuspolicy-v0">GameInputFocusPolicy</a>
 */
public final class WindowsGameInputFocus {
	// GameInput v0 IGameInput: 11BE2A7E-4254-445A-9C09-FFC40F006918.
	private static final byte[] IID_GAME_INPUT = {
			0x7e, 0x2a, (byte) 0xbe, 0x11, 0x54, 0x42, 0x5a, 0x44,
			(byte) 0x9c, 0x09, (byte) 0xff, (byte) 0xc4, 0x0f, 0x00, 0x69, 0x18
	};
	// Explicit opt-in is required even through the v0 interface on newer runtimes.
	private static final int ENABLE_BACKGROUND_INPUT = 0x40;
	private static final int QUERY_INTERFACE = 0;
	private static final int RELEASE = 2;
	private static final int SET_FOCUS_POLICY = 21;

	private WindowsGameInputFocus() {
	}

	/** Call after SDL_Init, while SDL holds its reference to the GameInput singleton. */
	public static void enableBackgroundInput() throws Throwable {
		try (Arena arena = Arena.ofConfined()) {
			Linker linker = Linker.nativeLinker();
			SymbolLookup kernel = SymbolLookup.libraryLookup("kernel32.dll", arena);
			MethodHandle getModule = linker.downcallHandle(kernel.find("GetModuleHandleW").orElseThrow(),
					FunctionDescriptor.of(ADDRESS, ADDRESS));
			MethodHandle getProc = linker.downcallHandle(kernel.find("GetProcAddress").orElseThrow(),
					FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));

			// Prefer the already-loaded redistributable; do not load another GameInput copy.
			MemorySegment module = (MemorySegment) getModule.invokeExact(wideString(arena, "GameInputRedist.dll"));
			if (module.equals(MemorySegment.NULL)) {
				module = (MemorySegment) getModule.invokeExact(wideString(arena, "GameInput.dll"));
			}
			if (module.equals(MemorySegment.NULL)) {
				throw new IllegalStateException("SDL did not load a GameInput runtime");
			}
			MemorySegment factory = (MemorySegment) getProc.invokeExact(module, arena.allocateFrom("GameInputCreate"));
			if (factory.equals(MemorySegment.NULL)) {
				throw new IllegalStateException("Loaded GameInput runtime has no GameInputCreate export");
			}
			configureCreatedInstance(linker.downcallHandle(factory, FunctionDescriptor.of(JAVA_INT, ADDRESS)));
		}
	}

	// The factory seam also lets tests exercise the COM ABI and reference ownership without hardware.
	static void configureCreatedInstance(MethodHandle create) throws Throwable {
		try (Arena arena = Arena.ofConfined()) {
			MemorySegment output = arena.allocate(ADDRESS);
			int result = (int) create.invokeExact(output);
			checkResult(result, "GameInputCreate");
			MemorySegment instance = requirePointer(output.get(ADDRESS, 0), "GameInputCreate");
			try {
				// Query the documented v0 IID before using its vtable, even with a newer runtime.
				MemorySegment v0Output = arena.allocate(ADDRESS);
				MethodHandle query = method(instance, QUERY_INTERFACE, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
				result = (int) query.invokeExact(instance, arena.allocateFrom(JAVA_BYTE, IID_GAME_INPUT), v0Output);
				checkResult(result, "IGameInput::QueryInterface(v0)");
				MemorySegment v0 = requirePointer(v0Output.get(ADDRESS, 0), "IGameInput::QueryInterface(v0)");
				try {
					method(v0, SET_FOCUS_POLICY, FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT))
							.invokeExact(v0, ENABLE_BACKGROUND_INPUT);
				} finally {
					release(v0);
				}
			} finally {
				release(instance);
			}
		}
	}

	private static MethodHandle method(MemorySegment instance, int index, FunctionDescriptor descriptor) {
		MemorySegment table = instance.reinterpret(ADDRESS.byteSize()).get(ADDRESS, 0)
				.reinterpret((index + 1L) * ADDRESS.byteSize());
		MemorySegment address = requirePointer(table.getAtIndex(ADDRESS, index), "GameInput vtable slot " + index);
		return Linker.nativeLinker().downcallHandle(address, descriptor);
	}

	private static void release(MemorySegment instance) throws Throwable {
		int remaining = (int) method(instance, RELEASE, FunctionDescriptor.of(JAVA_INT, ADDRESS)).invokeExact(instance);
	}

	private static MemorySegment requirePointer(MemorySegment pointer, String operation) {
		if (pointer.equals(MemorySegment.NULL)) {
			throw new IllegalStateException(operation + " returned a null pointer");
		}
		return pointer;
	}

	private static void checkResult(int result, String operation) {
		if (result < 0) {
			throw new IllegalStateException(operation + " failed: HRESULT 0x" + Integer.toHexString(result));
		}
	}

	private static MemorySegment wideString(Arena arena, String value) {
		return arena.allocateFrom(JAVA_CHAR, (value + '\0').toCharArray());
	}
}
