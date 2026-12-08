/*
 * Copyright (C) 2026 isXander
 * This file is part of Controlify.
 *
 * SPDX-License-Identifier: LGPL-3.0-or-later
 */
package dev.isxander.controlify.impl.driver.sdl;

import org.junit.jupiter.api.Test;

import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static java.lang.foreign.ValueLayout.*;
import static org.junit.jupiter.api.Assertions.*;

class WindowsGameInputFocusTest {
	@Test
	void queriesV0SetsOnlyBackgroundFlagAndBalancesBothReferences() throws Throwable {
		try (FakeCom com = new FakeCom()) {
			WindowsGameInputFocus.configureCreatedInstance(com.factory());
			assertEquals(List.of("create", "query", "focus:64", "release", "release"), com.calls);
			assertEquals("7e2abe1154425a449c09ffc40f006918", com.queriedIid);
		}
	}

	@Test
	void failedFactoryDoesNotDereferenceItsOutput() throws Throwable {
		try (FakeCom com = new FakeCom()) {
			com.createResult = 0x80004005;
			assertThrows(IllegalStateException.class, () -> WindowsGameInputFocus.configureCreatedInstance(com.factory()));
			assertEquals(List.of("create"), com.calls);
		}
	}

	@Test
	void unsupportedV0InterfaceReleasesTheFactoryReference() throws Throwable {
		try (FakeCom com = new FakeCom()) {
			com.queryResult = 0x80004002;
			assertThrows(IllegalStateException.class, () -> WindowsGameInputFocus.configureCreatedInstance(com.factory()));
			assertEquals(List.of("create", "query", "release"), com.calls);
		}
	}

	@Test
	void missingFocusMethodReleasesBothReferences() throws Throwable {
		try (FakeCom com = new FakeCom()) {
			com.table.setAtIndex(ADDRESS, 21, MemorySegment.NULL);
			assertThrows(IllegalStateException.class, () -> WindowsGameInputFocus.configureCreatedInstance(com.factory()));
			assertEquals(List.of("create", "query", "release", "release"), com.calls);
		}
	}

	@Test
	void nullFactoryResultIsRejected() throws Throwable {
		try (FakeCom com = new FakeCom()) {
			com.nullFactory = true;
			assertThrows(IllegalStateException.class, () -> WindowsGameInputFocus.configureCreatedInstance(com.factory()));
			assertEquals(List.of("create"), com.calls);
		}
	}

	/** A real native vtable of FFM upcall stubs: verifies ABI calls and cleanup without a device. */
	private static class FakeCom implements AutoCloseable {
		final Arena arena = Arena.ofConfined();
		final MemorySegment table = arena.allocate(22 * ADDRESS.byteSize(), ADDRESS.byteAlignment());
		final MemorySegment instance = arena.allocate(ADDRESS);
		final List<String> calls = new ArrayList<>();
		int createResult;
		int queryResult;
		boolean nullFactory;
		String queriedIid;

		FakeCom() throws ReflectiveOperationException {
			instance.set(ADDRESS, 0, table);
			table.setAtIndex(ADDRESS, 0, stub("query", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS)));
			table.setAtIndex(ADDRESS, 2, stub("release", FunctionDescriptor.of(JAVA_INT, ADDRESS)));
			table.setAtIndex(ADDRESS, 21, stub("focus", FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT)));
		}

		MethodHandle factory() throws ReflectiveOperationException {
			return MethodHandles.lookup().findVirtual(FakeCom.class, "create", MethodType.methodType(int.class, MemorySegment.class)).bindTo(this);
		}

		MemorySegment stub(String name, FunctionDescriptor descriptor) throws ReflectiveOperationException {
			var target = MethodHandles.lookup().findVirtual(FakeCom.class, name, descriptor.toMethodType()).bindTo(this);
			return Linker.nativeLinker().upcallStub(target, descriptor, arena);
		}

		int create(MemorySegment output) {
			calls.add("create");
			output.set(ADDRESS, 0, nullFactory ? MemorySegment.NULL : instance);
			return createResult;
		}

		int query(MemorySegment self, MemorySegment iid, MemorySegment output) {
			calls.add("query");
			queriedIid = HexFormat.of().formatHex(iid.reinterpret(16).toArray(JAVA_BYTE));
			output.reinterpret(ADDRESS.byteSize()).set(ADDRESS, 0, instance);
			return queryResult;
		}

		int release(MemorySegment self) {
			calls.add("release");
			return 1;
		}

		void focus(MemorySegment self, int policy) {
			calls.add("focus:" + policy);
		}

		@Override
		public void close() {
			arena.close();
		}
	}
}
