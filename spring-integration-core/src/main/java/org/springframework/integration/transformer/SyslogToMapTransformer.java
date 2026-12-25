/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.transformer;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Month;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.TemporalAccessor;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * Transforms a packet in Syslog (RFC3164) format to a Map.
 * If the packet cannot be decoded, the entire packet
 * is returned as a String under the key {@code UNDECODED}. If the date field can be
 * parsed, it will be returned as a {@link Date} object; otherwise it is returned as a String.
 *
 * @author Gary Russell
 * @author Artem Bilan
 * @author Karol Dowbecki
 * @author Noé Guenego
 *
 * @since 2.2
 *
 */
public class SyslogToMapTransformer extends AbstractPayloadTransformer<Object, Map<String, ?>> {

	public static final String FACILITY = "FACILITY";

	public static final String SEVERITY = "SEVERITY";

	public static final String TIMESTAMP = "TIMESTAMP";

	public static final String HOST = "HOST";

	public static final String TAG = "TAG";

	public static final String MESSAGE = "MESSAGE";

	public static final String UNDECODED = "UNDECODED";

	/**
	 * The month is always in English, and a single-digit day is padded with a space, according to RFC 3164.
	 */
	private final DateTimeFormatter dateTimeFormatter =
			new DateTimeFormatterBuilder()
					.parseCaseInsensitive()
					.appendPattern("MMM ppd HH:mm:ss")
					.toFormatter(Locale.ENGLISH)
					.withResolverStyle(ResolverStyle.STRICT);

	private final Pattern pattern = Pattern.compile("<([^>]+)>(.{15}) ([^ ]+) ([a-zA-Z0-9]{0,32})(.*)", Pattern.DOTALL);

	@Override
	public String getComponentType() {
		return "syslog-payload-transformer";
	}

	@Override
	protected Map<String, ?> transformPayload(Object payload) {
		boolean isByteArray = payload instanceof byte[];
		boolean isString = payload instanceof String;
		Assert.isTrue(isByteArray || isString, "payload must be String or byte[]");
		if (isByteArray) {
			return transform((byte[]) payload);
		}
		else {
			return transform((String) payload);
		}
	}

	private Map<String, ?> transform(byte[] payloadBytes) {
		return transform(new String(payloadBytes, StandardCharsets.UTF_8));
	}

	private Map<String, ?> transform(String payload) {
		Map<String, Object> map = new LinkedHashMap<>();
		Matcher matcher = this.pattern.matcher(payload);
		if (matcher.matches()) {
			parseMatcherToMap(payload, matcher, map);
		}
		else {
			logger.debug(() -> "Could not decode: " + payload);
			map.put(UNDECODED, payload);
		}
		return map;
	}

	private void parseMatcherToMap(Object payload, Matcher matcher, Map<String, Object> map) {
		try {
			String facilityString = matcher.group(1); // NOSONAR
			int facility = Integer.parseInt(facilityString);
			int severity = facility & 0x7; // NOSONAR
			facility = facility >> 3; // NOSONAR
			map.put(FACILITY, facility);
			map.put(SEVERITY, severity);
			String timestamp = matcher.group(2); // NOSONAR
			parseTimestampToMap(timestamp, map);
			map.put(HOST, matcher.group(3)); // NOSONAR
			String tag = matcher.group(4); // NOSONAR
			if (StringUtils.hasLength(tag)) {
				map.put(TAG, tag);
			}
			map.put(MESSAGE, matcher.group(5)); // NOSONAR
		}
		catch (Exception ex) {
			logger.debug(ex, () -> "Could not decode: " + payload);
			map.clear();
			map.put(UNDECODED, payload);
		}
	}

	private void parseTimestampToMap(String timestamp, Map<String, Object> map) {
		try {
			ZoneId zone = ZoneId.systemDefault();
			LocalDateTime dateTime = parseTimestamp(timestamp, LocalDate.now(zone));
			map.put(TIMESTAMP, Date.from(dateTime.atZone(zone).toInstant()));
		}
		catch (@SuppressWarnings("unused") Exception e) {
			/*
			 * If we can't parse the timestamp, return it as an
			 * unmodified String. (Postel's law).
			 */
			map.put(TIMESTAMP, timestamp);
		}
	}

	LocalDateTime parseTimestamp(String timestamp, LocalDate today) {
		TemporalAccessor parsed = this.dateTimeFormatter.parse(timestamp);
		MonthDay monthDay = MonthDay.from(parsed);
		/*
		 * syslog date doesn't include a year, so we
		 * need to insert the current year - adjusted
		 * if necessary when close to midnight on Dec 31.
		 */
		int year = today.getYear();
		if (today.getMonth() == Month.DECEMBER && monthDay.getMonth() == Month.JANUARY) {
			year++;
		}
		else if (today.getMonth() == Month.JANUARY && monthDay.getMonth() == Month.DECEMBER) {
			year--;
		}
		return LocalDate.of(year, monthDay.getMonth(), monthDay.getDayOfMonth())
				.atTime(LocalTime.from(parsed));
	}

}
