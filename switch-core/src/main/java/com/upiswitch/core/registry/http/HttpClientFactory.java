package com.upiswitch.core.registry.http;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

import java.net.http.HttpClient;
import java.time.Duration;

@Component
public class HttpClientFactory {

        public <T> T createClient(Class<T> apiType, String baseUrl, int connectTimeoutMs, int readTimeoutMs) {
                HttpClient jdkClient = HttpClient.newBuilder()
                                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                                .build();

                JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(jdkClient);
                requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));

                RestClient restClient = RestClient.builder()
                                .baseUrl(baseUrl)
                                .requestFactory(requestFactory)
                                .build();

                HttpServiceProxyFactory factory = HttpServiceProxyFactory.builderFor(
                                RestClientAdapter.create(restClient)).build();

                return factory.createClient(apiType);
        }
}
