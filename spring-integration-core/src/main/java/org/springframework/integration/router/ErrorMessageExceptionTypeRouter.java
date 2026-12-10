/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.router;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import org.springframework.jmx.export.annotation.ManagedAttribute;
import org.springframework.jmx.export.annotation.ManagedOperation;
import org.springframework.messaging.Message;
import org.springframework.util.ClassUtils;

/**
 * A Message Router that resolves the target
 * {@link org.springframework.messaging.MessageChannel} for
 * messages whose payload is a {@link Throwable}.
 * The channel resolution is based upon the most specific cause
 * of the error for which a channel-mapping exists.
 * <p>
 * The channel-mapping can be specified for the super classes to avoid mapping duplication
 * for the particular exception implementation.
 *
 * @author Mark Fisher
 * @author Oleg Zhurakousky
 * @author Artem Bilan
 * @author Gary Russell
 * @author Pavan Solanki
 */
public class ErrorMessageExceptionTypeRouter extends AbstractMappingMessageRouter {

	private volatile Map<String, Class<?>> classNameMappings = new LinkedHashMap<>();

	private volatile boolean initialized;

	@Override
	@ManagedAttribute
	public void setChannelMappings(Map<String, String> channelMappings) {
		super.setChannelMappings(channelMappings);
		if (this.initialized) {
			populateClassNameMapping(channelMappings.keySet());
		}
	}

	private void populateClassNameMapping(Set<String> classNames) {
		Map<String, Class<?>> newClassNameMappings = new LinkedHashMap<>();
		for (String className : classNames) {
			newClassNameMappings.put(className, resolveClassFromName(className));
		}
		this.classNameMappings = newClassNameMappings;
	}

	private Class<?> resolveClassFromName(String className) {
		try {
			return ClassUtils.forName(className, getApplicationContext().getClassLoader());
		}
		catch (ClassNotFoundException e) {
			throw new IllegalStateException("Cannot load class for channel mapping.", e);
		}
	}

	@Override
	@ManagedOperation
	public void setChannelMapping(String key, String channelName) {
		super.setChannelMapping(key, channelName);
		if (this.initialized) {
			Map<String, Class<?>> newClassNameMappings = new LinkedHashMap<>(this.classNameMappings);
			newClassNameMappings.put(key, resolveClassFromName(key));
			this.classNameMappings = newClassNameMappings;
		}
	}

	@Override
	@ManagedOperation
	public void removeChannelMapping(String key) {
		super.removeChannelMapping(key);
		Map<String, Class<?>> newClassNameMappings = new LinkedHashMap<>(this.classNameMappings);
		newClassNameMappings.remove(key);
		this.classNameMappings = newClassNameMappings;
	}

	@Override
	@ManagedOperation
	public void replaceChannelMappings(Properties channelMappings) {
		super.replaceChannelMappings(channelMappings);
		populateClassNameMapping(getChannelMappings().keySet());
	}

	@Override
	protected void onInit() {
		super.onInit();
		populateClassNameMapping(getChannelMappings().keySet());
		this.initialized = true;
	}

	@Override
	protected @Nullable List<Object> getChannelKeys(Message<?> message) {
		String mostSpecificCause = null;
		Object payload = message.getPayload();
		if (payload instanceof Throwable cause) {
			Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>(4));
			while (cause != null && visited.add(cause)) {
				for (Map.Entry<String, Class<?>> entry : this.classNameMappings.entrySet()) {
					String channelKey = entry.getKey();
					Class<?> exceptionClass = entry.getValue();
					if (exceptionClass.isInstance(cause)) {
						mostSpecificCause = channelKey;
					}
				}
				cause = cause.getCause();
			}
		}
		return mostSpecificCause == null ? null : Collections.singletonList(mostSpecificCause);
	}

}
