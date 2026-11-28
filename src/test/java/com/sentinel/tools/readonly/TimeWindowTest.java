package com.sentinel.tools.readonly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class TimeWindowTest {

    @Test
    void parsesEachUnit() {
        assertThat(TimeWindow.parse("30s")).isEqualTo(Duration.ofSeconds(30));
        assertThat(TimeWindow.parse("15m")).isEqualTo(Duration.ofMinutes(15));
        assertThat(TimeWindow.parse(" 2h ")).isEqualTo(Duration.ofHours(2));
        assertThat(TimeWindow.parse("1d")).isEqualTo(Duration.ofDays(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "15", "m", "0m", "25h", "2d", "-5m", "1w", "15 minutes", "1h; DROP TABLE"})
    void rejectsMalformedOrUnboundedWindows(String window) {
        assertThatThrownBy(() -> TimeWindow.parse(window)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNull() {
        assertThatThrownBy(() -> TimeWindow.parse(null)).isInstanceOf(IllegalArgumentException.class);
    }
}
