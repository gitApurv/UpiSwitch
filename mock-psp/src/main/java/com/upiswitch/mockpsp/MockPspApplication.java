package com.upiswitch.mockpsp;

import com.upiswitch.mockpsp.config.MockPspProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(MockPspProperties.class)
public class MockPspApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockPspApplication.class, args);
    }
}
