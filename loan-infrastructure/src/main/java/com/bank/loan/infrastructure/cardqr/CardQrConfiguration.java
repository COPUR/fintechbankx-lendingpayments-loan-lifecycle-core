package com.bank.loan.infrastructure.cardqr;

import com.bank.loan.application.cardqr.CardQrIdempotencyStore;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Clock;
import java.util.List;

@Configuration
public class CardQrConfiguration implements WebMvcConfigurer {

    @Bean
    @ConditionalOnMissingBean(Clock.class)
    public Clock utcClock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConditionalOnMissingBean(CardQrIdempotencyStore.class)
    public CardQrIdempotencyStore cardQrIdempotencyStore(Clock clock) {
        return new CardQrIdempotencyStore(clock);
    }

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        for (HttpMessageConverter<?> converter : converters) {
            if (converter instanceof MappingJackson2HttpMessageConverter jacksonConverter) {
                ObjectMapper mapper = jacksonConverter.getObjectMapper().copy();
                mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
                jacksonConverter.setObjectMapper(mapper);
            }
        }
    }
}
