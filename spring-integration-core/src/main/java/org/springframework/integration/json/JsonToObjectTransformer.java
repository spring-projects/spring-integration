/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.factory.BeanClassLoaderAware;
import org.springframework.core.ResolvableType;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.integration.expression.ExpressionUtils;
import org.springframework.integration.expression.FunctionExpression;
import org.springframework.integration.mapping.support.JsonHeaders;
import org.springframework.integration.support.json.JsonObjectMapper;
import org.springframework.integration.support.json.JsonObjectMapperProvider;
import org.springframework.integration.transformer.AbstractTransformer;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.util.Assert;

import org.springframework.integration.support.json.JsonObjectMapperProvider;

/**
 * Transformer implementation that converts a JSON string payload into an instance of the
 * provided target Class. By default this transformer uses
 * {@linkplain org.springframework.integration.support.json.JsonObjectMapperProvider}
 * factory to get an instance of Jackson JSON-processor
 * if jackson-databind lib is present on the classpath. Any other {@linkplain JsonObjectMapper}
 * implementation can be provided.
 * <p> Since version 3.0, you can omit the target class and the target type can be
 * determined by the {@link JsonHeaders} type entries - including the contents of a
 * one-level container or map type.
 * <p> The type headers can be classes or fully-qualified class names.
 * <p> Since version 5.2.6, a SpEL expression option is provided to let to build a target
 *{@link ResolvableType} somehow externally.
 *
 * @author Mark Fisher
 * @author Artem Bilan
 * @author Uwez Khan
 * @author Glenn Renfro
 *
 * @since 2.0
 *
 * @see JsonObjectMapper
 * @see org.springframework.integration.support.json.JsonObjectMapperProvider
 * @see ResolvableType
 */
public class JsonToObjectTransformer extends AbstractTransformer implements BeanClassLoaderAware {

	/**
	 * The types which are never trusted, even if their package or {@code *} is trusted.
	 * The {@code java.lang.Class} loads any class by its name,
	 * and the {@code java.util.Timer} starts a new thread when created.
	 */
	private static final List<String> NEVER_TRUSTED_TYPES = Arrays.asList("java.lang.Class", "java.util.Timer");

	private final ResolvableType targetType;

	private final JsonObjectMapper<?, ?> jsonObjectMapper;

	private final Set<String> trustedPackages = new LinkedHashSet<>(JsonObjectMapperProvider.DEFAULT_TRUSTED_PACKAGES);
	@SuppressWarnings("NullAway.Init")
	private ClassLoader classLoader;

	@SuppressWarnings("NullAway") // Does not see Nullability on generics
	private Expression valueTypeExpression =
			new FunctionExpression<Message<?>>((message) ->
					obtainResolvableTypeFromHeadersIfAny(message.getHeaders(), this.classLoader));

	private boolean usingDefaultValueTypeExpression = true;

	@SuppressWarnings("NullAway.Init")
	private EvaluationContext evaluationContext;

	public JsonToObjectTransformer() {
		this((Class<?>) null);
	}

	public JsonToObjectTransformer(@Nullable Class<?> targetClass) {
		this(ResolvableType.forClass(targetClass));
	}

	/**
	 * Construct an instance based on the provided {@link ResolvableType}.
	 * @param targetType the {@link ResolvableType} to use.
	 * @since 5.2
	 */
	public JsonToObjectTransformer(ResolvableType targetType) {
		this(targetType, null);
	}

	public JsonToObjectTransformer(@Nullable JsonObjectMapper<?, ?> jsonObjectMapper) {
		this((Class<?>) null, jsonObjectMapper);
	}

	public JsonToObjectTransformer(@Nullable Class<?> targetClass, @Nullable JsonObjectMapper<?, ?> jsonObjectMapper) {
		this(ResolvableType.forClass(targetClass), jsonObjectMapper);
	}

	/**
	 * Construct an instance based on the provided {@link ResolvableType} and {@link JsonObjectMapper}.
	 * @param targetType the {@link ResolvableType} to use.
	 * @param jsonObjectMapper  the {@link JsonObjectMapper} to use.
	 * @since 5.2
	 */
	public JsonToObjectTransformer(ResolvableType targetType, @Nullable JsonObjectMapper<?, ?> jsonObjectMapper) {
		Assert.notNull(targetType, "'targetType' must not be null");
		this.targetType = targetType;
		this.jsonObjectMapper = (jsonObjectMapper != null) ? jsonObjectMapper : JsonObjectMapperProvider.newInstance();
	}

	@Override
	public void setBeanClassLoader(ClassLoader classLoader) {
		this.classLoader = classLoader;
		if (this.jsonObjectMapper instanceof BeanClassLoaderAware beanClassLoaderAware) {
			beanClassLoaderAware.setBeanClassLoader(classLoader);
		}
	}

	/**
	 * Configure a SpEL expression to evaluate a {@link ResolvableType}
	 * to instantiate the payload from the incoming JSON.
	 * By default, this transformer consults {@link JsonHeaders} in the request message.
	 * If this expression returns {@code null} or {@link ResolvableType} building throws a
	 * {@link ClassNotFoundException}, this transformer falls back to the provided {@link #targetType}.
	 * This logic is present as an expression because {@link JsonHeaders} may not have real class values,
	 * but rather some type ids that have to be mapped to target classes according some external registry.
	 * @param valueTypeExpressionString the SpEL expression to use.
	 * @since 5.2.6
	 */
	public void setValueTypeExpressionString(String valueTypeExpressionString) {
		setValueTypeExpression(EXPRESSION_PARSER.parseExpression(valueTypeExpressionString));
	}

	/**
	 * Configure a SpEL {@link Expression} to evaluate a {@link ResolvableType}
	 * to instantiate the payload from the incoming JSON.
	 * By default, this transformer consults {@link JsonHeaders} in the request message.
	 * If this expression returns {@code null} or {@link ResolvableType} building throws a
	 * {@link ClassNotFoundException}, this transformer falls back to the provided {@link #targetType}.
	 * This logic is present as an expression because {@link JsonHeaders} may not have real class values,
	 * but rather some type ids that have to be mapped to target classes according some external registry.
	 * @param valueTypeExpression the SpEL {@link Expression} to use.
	 * @since 5.2.6
	 */
	public void setValueTypeExpression(Expression valueTypeExpression) {
		this.valueTypeExpression = valueTypeExpression;
		this.usingDefaultValueTypeExpression = false;
	}

	/**
	 * Specify the packages to trust when a target type is resolved from the request
	 * message {@link JsonHeaders} type id headers. By default, only the Spring messaging
	 * and integration packages (plus {@code java.lang} and {@code java.util}) are trusted
	 * (see {@link JsonObjectMapperProvider#DEFAULT_TRUSTED_PACKAGES}), so a type resolved from
	 * an untrusted package is rejected to prevent deserialization of arbitrary, potentially
	 * dangerous classes supplied by an untrusted source. Add your own application packages
	 * here to allow them, or use {@code "*"} to trust all packages (not recommended when the
	 * type id headers may come from an untrusted source). A package is matched exactly:
	 * its subpackages must be listed explicitly to be trusted. The element type of an array
	 * is checked the same way. The {@code java.lang.Class} and {@code java.util.Timer} types
	 * are never trusted, even if their package or {@code *} is trusted. This restriction does not
	 * apply to a type configured explicitly via the constructor or {@link #setValueTypeExpression}.
	 * @param trustedPackages the trusted Java packages for deserialization.
	 * @since 5.5.22
	 * @see org.springframework.integration.selector.AllowListMessageHeaderSelector
	 */
	public void setTrustedPackages(String... trustedPackages) {
		for (String trustedPackage : trustedPackages) {
			if ("*".equals(trustedPackage)) {
				this.trustedPackages.clear();
				break;
			}
			else {
				this.trustedPackages.add(trustedPackage);
			}
		}
	}

	@Override
	public String getComponentType() {
		return "json-to-object-transformer";
	}

	@Override
	protected void onInit() {
		super.onInit();
		this.evaluationContext = ExpressionUtils.createStandardEvaluationContext(getBeanFactory());
	}

	@Override
	protected Object doTransform(Message<?> message) {
		ResolvableType valueType = obtainResolvableType(message);

		boolean removeHeaders = false;
		if (valueType != null) {
			if (this.usingDefaultValueTypeExpression) {
				// The target type was resolved from the (potentially untrusted) JsonHeaders
				// type id headers, so it must be restricted to the trusted packages.
				assertTrustedPackages(valueType);
			}
			removeHeaders = true;
		}
		else {
			valueType = this.targetType;
		}

		Object result;
		try {
			result = this.jsonObjectMapper.fromJson(message.getPayload(), valueType);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		Assert.state(result != null, "Payload result must not be null");
		if (removeHeaders) {
			return getMessageBuilderFactory()
					.withPayload(result)
					.copyHeaders(message.getHeaders())
					.removeHeaders(JsonHeaders.HEADERS.toArray(new String[0]))
					.build();
		}
		else {
			return result;
		}
	}

	private @Nullable ResolvableType obtainResolvableType(Message<?> message) {
		try {
			return this.valueTypeExpression.getValue(this.evaluationContext, message, ResolvableType.class);
		}
		catch (Exception ex) {
			if (ex.getCause() instanceof ClassNotFoundException) {
				logger.debug(ex, () -> "Cannot build a ResolvableType from the request message '" + message +
						"' evaluating expression '" + this.valueTypeExpression.getExpressionString() + "'");
				return null;
			}
			else {
				throw ex;
			}
		}
	}

	private void assertTrustedPackages(ResolvableType valueType) {
		Class<?> rawClass = valueType.getRawClass();
		while (rawClass != null && rawClass.isArray()) {
			rawClass = rawClass.getComponentType();
		}
		if (rawClass != null && !rawClass.isPrimitive()) {
			if (NEVER_TRUSTED_TYPES.contains(rawClass.getName())) {
				throw new IllegalArgumentException("The class '" + rawClass.getName() +
						"' is never trusted for deserialization.");
			}
			Package typePackage = rawClass.getPackage();
			String packageName = (typePackage != null) ? typePackage.getName() : "";
			if (!isTrustedPackage(packageName)) {
				throw new IllegalArgumentException("The class '" + rawClass.getName() +
						"' is not in the trusted packages: " + this.trustedPackages + ". " +
						"If you believe this class is safe to deserialize, add its package via " +
						"'setTrustedPackages()', or use '*' to trust all packages " +
						"(not recommended when the type id headers may come from an untrusted source).");
			}
		}
		for (ResolvableType generic : valueType.getGenerics()) {
			assertTrustedPackages(generic);
		}
	}

	private boolean isTrustedPackage(String packageName) {
		return this.trustedPackages.isEmpty() || this.trustedPackages.contains(packageName);
	}

	private static @Nullable ResolvableType obtainResolvableTypeFromHeadersIfAny(MessageHeaders headers,
			ClassLoader classLoader) {

		Object valueType = headers.get(JsonHeaders.RESOLVABLE_TYPE);
		Object typeIdHeader = headers.get(JsonHeaders.TYPE_ID);
		if (!(valueType instanceof ResolvableType) && typeIdHeader != null) {
			valueType =
					JsonHeaders.buildResolvableType(classLoader, typeIdHeader,
							headers.get(JsonHeaders.CONTENT_TYPE_ID), headers.get(JsonHeaders.KEY_TYPE_ID));
		}
		return valueType instanceof ResolvableType resolvableType
				? resolvableType
				: null;
	}

}
