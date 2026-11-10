/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.json;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Jackson-independent support for the trusted types checks
 * of the {@link JacksonMessagingUtils} and {@link JacksonJsonUtils} type id resolvers.
 *
 * @author Glenn Renfro
 *
 * @since 5.5.24
 */
final class TrustedTypesUtils {

	/**
	 * The types which are never trusted, even if their package or {@code *} is trusted.
	 * The {@code java.lang.Class} loads any class by its name,
	 * and the {@code java.util.Timer} starts a new thread when created.
	 */
	private static final Set<String> NEVER_TRUSTED_TYPES =
			Collections.unmodifiableSet(new HashSet<>(Arrays.asList("java.lang.Class", "java.util.Timer")));

	private TrustedTypesUtils() {
	}

	/**
	 * Return the element class of the provided type: the type itself if it is not an array,
	 * otherwise the component type of the innermost array dimension.
	 * @param type the type to resolve the element class for.
	 * @return the element class.
	 */
	static Class<?> elementClass(Class<?> type) {
		Class<?> elementClass = type;
		while (elementClass.isArray()) {
			elementClass = elementClass.getComponentType();
		}
		return elementClass;
	}

	/**
	 * Assert that the provided element class is not one of the never trusted types.
	 * @param id the type id the element class has been resolved from.
	 * @param elementClass the element class to check.
	 * @throws IllegalArgumentException if the element class is never trusted.
	 */
	static void assertNotNeverTrusted(String id, Class<?> elementClass) {
		if (NEVER_TRUSTED_TYPES.contains(elementClass.getName())) {
			throw new IllegalArgumentException("The class with " + id + " and name of " +
					elementClass.getName() + " is never trusted for deserialization.");
		}
	}

}
