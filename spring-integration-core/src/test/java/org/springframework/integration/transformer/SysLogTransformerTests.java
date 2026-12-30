/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.transformer;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.Map;
import java.util.Map.Entry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junitpioneer.jupiter.DefaultLocale;

import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author Gary Russell
 * @author Artem Bilan
 * @author Karol Dowbecki
 * @author Noé Guenego
 * @since 2.2
 */
public class SysLogTransformerTests {

	private final SyslogToMapTransformer sut = new SyslogToMapTransformer();

	@Test
	public void testMap() throws Exception {
		String syslog = "<158>JUL 26 22:08:35 WEBERN TESTING[70729]: TEST SYSLOG MESSAGE";
		Map<String, ?> transformed = sut.transformPayload(syslog.getBytes());
		assertThat(transformed.size()).isEqualTo(6);
		assertThat(transformed.get(SyslogToMapTransformer.FACILITY)).isEqualTo(19);
		assertThat(transformed.get(SyslogToMapTransformer.SEVERITY)).isEqualTo(6);
		Object date = transformed.get(SyslogToMapTransformer.TIMESTAMP);
		assertThat(date).isInstanceOf(Date.class);
		assertThat(transformed.get(SyslogToMapTransformer.HOST)).isEqualTo("WEBERN");
		assertThat(transformed.get(SyslogToMapTransformer.TAG)).isEqualTo("TESTING");
		assertThat(transformed.get(SyslogToMapTransformer.MESSAGE)).isEqualTo("[70729]: TEST SYSLOG MESSAGE");

		String[] fields = {SyslogToMapTransformer.FACILITY, SyslogToMapTransformer.SEVERITY,
				SyslogToMapTransformer.TIMESTAMP, SyslogToMapTransformer.HOST,
				SyslogToMapTransformer.TAG, SyslogToMapTransformer.MESSAGE};
		Object[] values = {19, 6, date, "WEBERN", "TESTING", "[70729]: TEST SYSLOG MESSAGE"};
		assertIterationOrder(fields, values, transformed);
	}

	@Test
	public void testBadPattern() throws Exception {
		String syslog = "&158>JUL 26 22:08:35 WEBERN TESTING[70729]: TEST SYSLOG MESSAGE";
		Map<String, ?> transformed = sut.transformPayload(syslog.getBytes());
		assertThat(transformed.size()).isEqualTo(1);
		assertThat(transformed.get(SyslogToMapTransformer.UNDECODED)).isEqualTo(syslog);
	}

	@Test
	public void testBadFacilitySeverity() throws Exception {
		String syslog = "<X58>JUL 26 22:08:35 WEBERN TESTING[70729]: TEST SYSLOG MESSAGE";
		Map<String, ?> transformed = sut.transformPayload(syslog.getBytes());
		assertThat(transformed.size()).isEqualTo(1);
		assertThat(transformed.get(SyslogToMapTransformer.UNDECODED)).isEqualTo(syslog);
	}

	@Test
	public void testWithoutTag() throws Exception {
		String syslog = "<158>JUL 26 22:08:35 WEBERN [70729]: TEST SYSLOG MESSAGE";
		Map<String, ?> transformed = sut.transformPayload(syslog.getBytes());
		assertThat(transformed.size()).isEqualTo(5);
		assertThat(transformed.get(SyslogToMapTransformer.FACILITY)).isEqualTo(19);
		assertThat(transformed.get(SyslogToMapTransformer.SEVERITY)).isEqualTo(6);
		Object date = transformed.get(SyslogToMapTransformer.TIMESTAMP);
		assertThat(date).isInstanceOf(Date.class);
		assertThat(transformed.get(SyslogToMapTransformer.HOST)).isEqualTo("WEBERN");
		assertThat(transformed.containsKey(SyslogToMapTransformer.TAG)).isFalse();
		assertThat(transformed.get(SyslogToMapTransformer.MESSAGE)).isEqualTo("[70729]: TEST SYSLOG MESSAGE");

		String[] fields = {SyslogToMapTransformer.FACILITY, SyslogToMapTransformer.SEVERITY,
				SyslogToMapTransformer.TIMESTAMP, SyslogToMapTransformer.HOST,
				SyslogToMapTransformer.MESSAGE};
		Object[] values = {19, 6, date, "WEBERN", "[70729]: TEST SYSLOG MESSAGE"};
		assertIterationOrder(fields, values, transformed);
	}

	@Test
	public void testTagMaxLength() throws Exception {
		String syslog = "<158>JUL 26 22:08:35 WEBERN ABCDE1234567890ABCDE1234567890UVXYZ TEST SYSLOG MESSAGE";
		Map<String, ?> transformed = sut.transformPayload(syslog.getBytes());
		assertThat(transformed.size()).isEqualTo(6);
		assertThat(transformed.get(SyslogToMapTransformer.FACILITY)).isEqualTo(19);
		assertThat(transformed.get(SyslogToMapTransformer.SEVERITY)).isEqualTo(6);
		Object date = transformed.get(SyslogToMapTransformer.TIMESTAMP);
		assertThat(date).isInstanceOf(Date.class);
		assertThat(transformed.get(SyslogToMapTransformer.HOST)).isEqualTo("WEBERN");
		assertThat(transformed.get(SyslogToMapTransformer.TAG)).isEqualTo("ABCDE1234567890ABCDE1234567890UV");
		assertThat(transformed.get(SyslogToMapTransformer.MESSAGE)).isEqualTo("XYZ TEST SYSLOG MESSAGE");

		String[] fields = {SyslogToMapTransformer.FACILITY, SyslogToMapTransformer.SEVERITY,
				SyslogToMapTransformer.TIMESTAMP, SyslogToMapTransformer.HOST,
				SyslogToMapTransformer.TAG, SyslogToMapTransformer.MESSAGE};
		Object[] values = {19, 6, date, "WEBERN", "ABCDE1234567890ABCDE1234567890UV", "XYZ TEST SYSLOG MESSAGE"};
		assertIterationOrder(fields, values, transformed);
	}

	@Test
	void timestampIsConvertedToDateInDefaultTimeZone() {
		Map<String, ?> transformed =
				this.sut.transformPayload("<158>Jul 26 22:08:35 WEBERN TESTING[70729]: TEST SYSLOG MESSAGE");

		Date timestamp = (Date) transformed.get(SyslogToMapTransformer.TIMESTAMP);
		LocalDateTime dateTime = LocalDateTime.ofInstant(timestamp.toInstant(), ZoneId.systemDefault());
		assertThat(dateTime.withYear(2026)).isEqualTo("2026-07-26T22:08:35");
	}

	@Test
	@DefaultLocale("fr-FR")
	void timestampDoesNotDependOnDefaultLocale() {
		Map<String, ?> transformed =
				new SyslogToMapTransformer()
						.transformPayload("<158>Jul 26 22:08:35 WEBERN TESTING[70729]: TEST SYSLOG MESSAGE");
		assertThat(transformed.get(SyslogToMapTransformer.TIMESTAMP)).isInstanceOf(Date.class);
	}

	@ParameterizedTest
	@ValueSource(strings = {"Jul 32 22:08:35", "Apr 31 22:08:35", "Jul 26 24:00:00"})
	void invalidTimestampIsReturnedAsString(String timestamp) {
		Map<String, ?> transformed =
				this.sut.transformPayload("<158>" + timestamp + " WEBERN TESTING[70729]: TEST SYSLOG MESSAGE");
		assertThat(transformed.get(SyslogToMapTransformer.TIMESTAMP)).isEqualTo(timestamp);
	}

	@ParameterizedTest
	@CsvSource({
			"Oct  1 22:14:15, 2026-10-12, 2026-10-01T22:14:15",
			"Oct 01 22:14:15, 2026-10-12, 2026-10-01T22:14:15",
			"Dec 31 23:59:59, 2027-01-01, 2026-12-31T23:59:59",
			"Jan  1 00:00:01, 2026-12-31, 2027-01-01T00:00:01",
			"Feb  1 10:00:00, 2027-01-31, 2027-02-01T10:00:00",
			"Feb 29 10:00:00, 2028-02-29, 2028-02-29T10:00:00"
	})
	void yearIsDerivedFromCurrentDate(String timestamp, LocalDate today, LocalDateTime expected) {
		assertThat(transformAt(timestamp, today)).isEqualTo(Date.from(expected.toInstant(ZoneOffset.UTC)));
	}

	@Test
	void leapDayIsRejectedInNonLeapYear() {
		assertThat(transformAt("Feb 29 10:00:00", LocalDate.of(2027, 3, 1))).isEqualTo("Feb 29 10:00:00");
	}

	private static Object transformAt(String timestamp, LocalDate today) {
		SyslogToMapTransformer transformer = new SyslogToMapTransformer();
		ReflectionTestUtils.setField(transformer, "clock",
				Clock.fixed(today.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC));
		return transformer.transformPayload("<158>" + timestamp + " WEBERN TESTING[70729]: TEST SYSLOG MESSAGE")
				.get(SyslogToMapTransformer.TIMESTAMP);
	}

	private static void assertIterationOrder(String[] expectedFields, Object[] expectedValues,
			Map<String, ?> actualTransformed) {
		int n = 0;
		for (Entry<String, ?> entry : actualTransformed.entrySet()) {
			assertThat(entry.getKey()).isEqualTo(expectedFields[n++]);
		}
		n = 0;
		for (String key : actualTransformed.keySet()) {
			assertThat(key).isEqualTo(expectedFields[n++]);
		}
		n = 0;
		for (Object value : actualTransformed.values()) {
			assertThat(value).isEqualTo(expectedValues[n++]);
		}
	}

}
