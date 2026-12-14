/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.feed.dsl;

import java.io.File;
import java.io.FileReader;
import java.time.Duration;
import java.util.Properties;

import com.rometools.rome.feed.synd.SyndEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.dsl.IntegrationFlow;
import org.springframework.integration.endpoint.SourcePollingChannelAdapter;
import org.springframework.integration.metadata.MetadataStore;
import org.springframework.integration.metadata.PropertiesPersistingMetadataStore;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.PollableChannel;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 * @since 5.0
 */
@SpringJUnitConfig
@DirtiesContext
public class FeedDslTests {

	@TempDir
	public static File tempFolder;

	@Autowired
	private PollableChannel entries;

	@Autowired
	private PropertiesPersistingMetadataStore metadataStore;

	@Autowired
	private SourcePollingChannelAdapter feedAdapter;

	@Test
	@SuppressWarnings("unchecked")
	public void testFeedEntryMessageSourceFlow() throws Exception {
		Message<SyndEntry> message1 = (Message<SyndEntry>) this.entries.receive(10000);
		Message<SyndEntry> message2 = (Message<SyndEntry>) this.entries.receive(10000);
		Message<SyndEntry> message3 = (Message<SyndEntry>) this.entries.receive(10000);
		assertThat(message1).isNotNull();
		assertThat(message2).isNotNull();
		assertThat(message3).isNotNull();
		long time1 = message1.getPayload().getPublishedDate().getTime();
		long time2 = message2.getPayload().getPublishedDate().getTime();
		long time3 = message3.getPayload().getPublishedDate().getTime();
		assertThat(time1 < time2).isTrue();
		assertThat(time2 < time3).isTrue();
		assertThat(this.entries.receive(10)).isNull();

		this.metadataStore.flush();

		FileReader metadataStoreFile =
				new FileReader(tempFolder.getAbsolutePath() + "/metadata-store.properties");
		Properties metadataStoreProperties = new Properties();
		metadataStoreProperties.load(metadataStoreFile);
		assertThat(metadataStoreProperties.isEmpty()).isFalse();
		assertThat(metadataStoreProperties.size()).isEqualTo(1);
		assertThat(metadataStoreProperties.containsKey("feedTest")).isTrue();

		metadataStoreFile.close();
	}

	@Test
	void futureDateToleranceIsPropagated() {
		assertThat(TestUtils.<Duration>getPropertyValue(this.feedAdapter, "source.futureDateTolerance"))
				.isEqualTo(Duration.ofHours(12));
	}

	@Configuration
	@EnableIntegration
	public static class ContextConfiguration {

		@Value("org/springframework/integration/feed/sample.rss")
		private Resource feedResource;

		@Bean
		public MetadataStore metadataStore() {
			PropertiesPersistingMetadataStore metadataStore = new PropertiesPersistingMetadataStore();
			metadataStore.setBaseDirectory(tempFolder.getAbsolutePath());
			return metadataStore;
		}

		@Bean
		public IntegrationFlow feedFlow() {
			return IntegrationFlow
					.from(Feed.inboundAdapter(this.feedResource, "feedTest")
									.metadataStore(metadataStore())
									.preserveWireFeed(true)
									.futureDateTolerance(Duration.ofHours(12)),
							e -> e.poller(p -> p.fixedDelay(100)))
					.channel(c -> c.queue("entries"))
					.get();
		}

	}

}
