/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.http.management;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.format.support.FormattingConversionService;
import org.springframework.integration.context.IntegrationContextUtils;
import org.springframework.integration.support.management.ControlBusCommandRegistry;
import org.springframework.util.Assert;
import org.springframework.util.ClassUtils;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The REST Controller to provide the management API for Control Bus pattern.
 *
 * @author Artem Bilan
 *
 * @since 6.4
 */
@RestController
@RequestMapping("/control-bus")
public class ControlBusController implements BeanFactoryAware, InitializingBean {

	private final ControlBusCommandRegistry controlBusCommandRegistry;

	private final FormattingConversionService conversionService;

	@SuppressWarnings("NullAway.Init")
	private BeanFactory beanFactory;

	@SuppressWarnings("NullAway.Init")
	private EvaluationContext evaluationContext;

	public ControlBusController(ControlBusCommandRegistry controlBusCommandRegistry,
			FormattingConversionService conversionService) {

		this.controlBusCommandRegistry = controlBusCommandRegistry;
		this.conversionService = conversionService;
	}

	@Override
	public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
		this.beanFactory = beanFactory;
	}

	@Override
	public void afterPropertiesSet() throws Exception {
		this.evaluationContext = IntegrationContextUtils.getEvaluationContext(this.beanFactory);
	}

	@GetMapping(name = "getCommands")
	public List<ControlBusBean> getCommands() {
		return this.controlBusCommandRegistry.getCommands()
				.entrySet()
				.stream()
				.map((beanEntry) -> createControlBusBean(beanEntry.getKey(), beanEntry.getValue()))
				.toList();
	}

	@PostMapping(name = "invokeCommand", path = "/{command}")
	public @Nullable Object invokeCommand(@PathVariable String command,
			@RequestBody(required = false) List<CommandArgument> arguments) {

		Class<?>[] parameterTypes = {};
		if (!CollectionUtils.isEmpty(arguments)) {
			parameterTypes = arguments.stream()
					.map(CommandArgument::parameterType)
					.map(ControlBusController::resolveParameterType)
					.toArray(Class<?>[]::new);
		}

		Expression commandExpression = this.controlBusCommandRegistry.getExpressionForCommand(command, parameterTypes);
		assertExactParameterTypes(command, commandExpression, parameterTypes);

		@Nullable Object[] parameterValues = null;

		if (!CollectionUtils.isEmpty(arguments)) {
			parameterValues = new Object[arguments.size()];
			for (int i = 0; i < parameterValues.length; i++) {
				parameterValues[i] = this.conversionService.convert(arguments.get(i).value(), parameterTypes[i]);
			}
		}

		return commandExpression.getValue(this.evaluationContext, parameterValues);
	}

	/**
	 * Load the class for the requested parameter type without its initialization,
	 * so no static initializers are executed before the type is verified against the command method.
	 */
	private static Class<?> resolveParameterType(String parameterType) {
		try {
			return ClassUtils.forName(parameterType, ClassUtils.getDefaultClassLoader());
		}
		catch (ClassNotFoundException | LinkageError ex) {
			throw new IllegalArgumentException("Cannot resolve parameter type: " + parameterType, ex);
		}
	}

	/**
	 * The REST request provides parameter types to convert argument values to.
	 * Only exactly declared method parameter types are allowed for conversion,
	 * otherwise an arbitrary class could be instantiated for an {@link Object} method parameter.
	 */
	private void assertExactParameterTypes(String command, Expression commandExpression, Class<?>[] parameterTypes) {
		String expressionString = commandExpression.getExpressionString();
		boolean exactMatch =
				this.controlBusCommandRegistry.getCommands()
						.values()
						.stream()
						.flatMap((commandsForBean) -> commandsForBean.entrySet().stream())
						.filter((commandEntry) -> expressionString.equals(commandEntry.getValue()))
						.anyMatch((commandEntry) ->
								areParameterTypesEqual(commandEntry.getKey().getParameterTypes(), parameterTypes));

		Assert.isTrue(exactMatch,
				() -> "The parameter types '%s' do not match the declared parameter types for the command '%s'"
						.formatted(Arrays.toString(parameterTypes), command));
	}

	private static boolean areParameterTypesEqual(Class<?>[] lhsTypes, Class<?>[] rhsTypes) {
		if (lhsTypes.length != rhsTypes.length) {
			return false;
		}
		for (int i = 0; i < lhsTypes.length; i++) {
			if (!ClassUtils.resolvePrimitiveIfNecessary(lhsTypes[i])
					.equals(ClassUtils.resolvePrimitiveIfNecessary(rhsTypes[i]))) {
				return false;
			}
		}
		return true;
	}

	private static ControlBusBean createControlBusBean(String beanName,
			Map<ControlBusCommandRegistry.CommandMethod, String> commandsForBean) {

		List<ControlBusCommand> commands =
				commandsForBean.keySet()
						.stream()
						.map(ControlBusController::converControlBusCommand)
						.toList();

		return new ControlBusBean(beanName, commands);
	}

	private static ControlBusCommand converControlBusCommand(ControlBusCommandRegistry.CommandMethod commandMethod) {
		return new ControlBusCommand(commandMethod.getBeanName() + '.' + commandMethod.getMethodName(),
				commandMethod.getDescription(),
				Arrays.asList(commandMethod.getParameterTypes()));
	}

	public record ControlBusBean(String beanName, List<ControlBusCommand> commands) {

	}

	public record ControlBusCommand(String command, String description, List<Class<?>> parameterTypes) {

	}

	public record CommandArgument(String value, String parameterType) {

	}

}
