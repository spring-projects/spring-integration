
/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.json.aot;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.integration.json.JsonPathUtils;
import org.springframework.util.ClassUtils;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Runtime hints for JSON support.
 *
 * @author Artem Bilan
 */
@NullMarked
public class JsonRuntimeHints implements RuntimeHintsRegistrar {

	@Override
	public void registerHints(RuntimeHints hints, @Nullable ClassLoader classLoader) {
		var reflectionHints = hints.reflection();

		if (ClassUtils.isPresent("com.jayway.jsonpath.JsonPath", classLoader)) {
			reflectionHints.registerType(JsonPathUtils.class, MemberCategory.INVOKE_PUBLIC_METHODS);
		}

		// Jackson 3
		reflectionHints.registerType(
				TypeReference.of("org.springframework.integration.json.JacksonPropertyAccessor$ComparableJsonNode"),
				MemberCategory.INVOKE_PUBLIC_METHODS);

		reflectionHints.registerType(
				TypeReference.of("org.springframework.integration.json.JacksonPropertyAccessor$ArrayNodeAsList"),
				MemberCategory.INVOKE_PUBLIC_METHODS);

		// Jackson 2
		reflectionHints.registerType(
				TypeReference.of("org.springframework.integration.json.JsonPropertyAccessor$ComparableJsonNode"),
				MemberCategory.INVOKE_PUBLIC_METHODS);

		reflectionHints.registerType(
				TypeReference.of("org.springframework.integration.json.JsonPropertyAccessor$ArrayNodeAsList"),
				MemberCategory.INVOKE_PUBLIC_METHODS);
	}

}
