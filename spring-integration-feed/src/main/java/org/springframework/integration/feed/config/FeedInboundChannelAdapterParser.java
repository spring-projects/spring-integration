/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.feed.config;

import java.time.Duration;

import org.w3c.dom.Element;

import org.springframework.beans.BeanMetadataElement;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.xml.ParserContext;
import org.springframework.core.io.Resource;
import org.springframework.integration.config.xml.AbstractPollingInboundChannelAdapterParser;
import org.springframework.integration.config.xml.IntegrationNamespaceUtils;
import org.springframework.integration.feed.inbound.FeedEntryMessageSource;
import org.springframework.util.StringUtils;

/**
 * Handles parsing the configuration for the feed inbound-channel-adapter.
 *
 * @author Josh Long
 * @author Oleg Zhurakousky
 * @author Mark Fisher
 * @author Gunnar Hillert
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 * @since 2.0
 */
public class FeedInboundChannelAdapterParser extends AbstractPollingInboundChannelAdapterParser {

	@Override
	protected BeanMetadataElement parseSource(final Element element, final ParserContext parserContext) {
		BeanDefinitionBuilder sourceBuilder = BeanDefinitionBuilder.genericBeanDefinition(FeedEntryMessageSource.class);

		String url = element.getAttribute("url");
		boolean hasUrl = StringUtils.hasText(url);

		String resource = element.getAttribute("resource");
		boolean hasResource = StringUtils.hasText(resource);

		if (hasUrl == hasResource) {
			parserContext.getReaderContext().error("Exactly one of the 'url' or 'resource' is required.", element);
		}

		if (hasUrl) {
			sourceBuilder.addConstructorArgValue(url);
		}
		else {
			sourceBuilder.getBeanDefinition()
					.getConstructorArgumentValues()
					.addIndexedArgumentValue(0, resource, Resource.class.getName());
		}

		sourceBuilder.getBeanDefinition()
				.getConstructorArgumentValues()
				.addIndexedArgumentValue(1, element.getAttribute(ID_ATTRIBUTE));

		IntegrationNamespaceUtils.setReferenceIfAttributeDefined(sourceBuilder, element, "metadata-store");
		IntegrationNamespaceUtils.setReferenceIfAttributeDefined(sourceBuilder, element, "feed-input", "syndFeedInput");

		IntegrationNamespaceUtils.setValueIfAttributeDefined(sourceBuilder, element, "preserve-wire-feed");

		String futureDateTolerance = element.getAttribute("future-date-tolerance");
		if (StringUtils.hasText(futureDateTolerance)) {
			sourceBuilder.addPropertyValue("futureDateTolerance",
					BeanDefinitionBuilder.genericBeanDefinition(Duration.class)
							.setFactoryMethod("parse")
							.addConstructorArgValue(futureDateTolerance)
							.getBeanDefinition());
		}

		return sourceBuilder.getBeanDefinition();
	}

}
