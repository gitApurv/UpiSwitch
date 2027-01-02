package com.upiswitch.core.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI switchOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("UPI Switch API")
                        .version("v1")
                        .description("Synchronous P2P Pay UPI switch prototype. "
                                + "Transport security, auth, and IP allowlisting are handled by infrastructure."));
    }
}
