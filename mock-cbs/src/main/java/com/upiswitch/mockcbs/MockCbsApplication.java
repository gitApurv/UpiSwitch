package com.upiswitch.mockcbs;

import com.upiswitch.mockcbs.config.MockCbsProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(MockCbsProperties.class)
public class MockCbsApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockCbsApplication.class, args);
    }
}
