/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.config;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.util.ClassUtils;

/**
 * Registers the {@code #jsonPath} SpEL function.
 *
 * @author Artem Bilan
 */
public class JsonPathInitializer implements IntegrationConfigurationInitializer {

	private static final String JSON_PATH_CLASS = "com.jayway.jsonpath.JsonPath";

	@Override
	public void initialize(ConfigurableListableBeanFactory beanFactory) throws BeansException {
		ClassLoader classLoader = beanFactory.getBeanClassLoader();

		if (ClassUtils.isPresent(JSON_PATH_CLASS, classLoader) && !beanFactory.containsBean("jsonPath")) {
			BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory;
			IntegrationConfigUtils.registerSpelFunctionBean(registry, "jsonPath",
					org.springframework.integration.json.JsonPathUtils.class, "evaluate");
		}
	}

}
