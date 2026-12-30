/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.support.converter;

import java.util.Collection;
import java.util.LinkedList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.integration.support.utils.IntegrationUtils;
import org.springframework.messaging.converter.ByteArrayMessageConverter;
import org.springframework.messaging.converter.CompositeMessageConverter;
import org.springframework.messaging.converter.GenericMessageConverter;
import org.springframework.messaging.converter.MessageConverter;

import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.util.ClassUtils;

/**
 * A {@link CompositeMessageConverter} extension with some default {@link MessageConverter}s
 * which can be overridden with the given converters
 * or added in the end of target {@code converters} collection.
 * <p>
 * The default converts are (declared exactly in this order):
 * <ul>
 *  <li> JSON message converter if an implementation is available in the classpath;
 *  <li> {@link ByteArrayMessageConverter}
 *  <li> {@link ObjectStringMessageConverter}
 *  <li> {@link GenericMessageConverter}
 * </ul>
 *
 * @author Artem Bilan
 * @author Jooyoung Pyoung
 *
 * @since 5.0
 */
public class ConfigurableCompositeMessageConverter extends CompositeMessageConverter
		implements BeanFactoryAware, InitializingBean {

	private final boolean registerDefaults;

	@SuppressWarnings("NullAway.Init")
	private BeanFactory beanFactory;

	/**
	 * Create an instance with the default converters.
	 */
	public ConfigurableCompositeMessageConverter() {
		super(initDefaults());
		this.registerDefaults = true;
	}

	/**
	 * Create an instance with the given converters and without defaults.
	 * @param converters the converters to use
	 */
	public ConfigurableCompositeMessageConverter(Collection<MessageConverter> converters) {
		this(converters, false);
	}

	/**
	 * Create an instance with the given converters and with defaults in the end.
	 * @param converters the converters to use
	 * @param registerDefaults register or not default converts
	 */
	public ConfigurableCompositeMessageConverter(Collection<MessageConverter> converters, boolean registerDefaults) {
		super(registerDefaults ?
				Stream.concat(converters.stream(), initDefaults().stream()).collect(Collectors.toList())
				: converters);
		this.registerDefaults = registerDefaults;
	}

	@Override
	public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
		this.beanFactory = beanFactory;
	}

	@Override
	public void afterPropertiesSet() {
		if (this.registerDefaults) {
			ConversionService conversionService = IntegrationUtils.getConversionService(this.beanFactory);
			if (conversionService == null) {
				conversionService = DefaultConversionService.getSharedInstance();
			}
			getConverters().add(new GenericMessageConverter(conversionService));
		}
	}

	@SuppressWarnings("removal")
	private static Collection<MessageConverter> initDefaults() {
		List<MessageConverter> converters = new LinkedList<>();

		SpringFactoriesLoader.loadFactories(IntegrationMessageConverterFactory.class,
						ClassUtils.getDefaultClassLoader())
				.forEach(factory -> converters.addAll(factory.createMessageConverters()));

		converters.add(new ByteArrayMessageConverter());
		converters.add(new ObjectStringMessageConverter());

		// TODO do we port it together with MessageConverterUtils ?
		// converters.add(new JavaSerializationMessageConverter());

		return converters;
	}

}
