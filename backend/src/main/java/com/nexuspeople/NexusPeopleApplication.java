package com.nexuspeople;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class NexusPeopleApplication {
    public static void main(String[] args) {
        SpringApplication.run(NexusPeopleApplication.class, args);
    }
}
