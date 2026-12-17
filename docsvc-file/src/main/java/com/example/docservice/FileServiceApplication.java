package com.example.docservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.web.servlet.support.SpringBootServletInitializer;

/**
 * file-service.war: document store + feedback and long-term storage workers.
 *
 * Lives in the root package so component, entity and repository scanning cover this module's
 * file/longtermstorage/worker/ops packages and the shared docsvc-common classes. The merge classes
 * are in a different WAR, so they are never on this classpath.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class FileServiceApplication extends SpringBootServletInitializer {

    @Override
    protected SpringApplicationBuilder configure(SpringApplicationBuilder builder) {
        return builder.sources(FileServiceApplication.class);
    }

    public static void main(String[] args) {
        SpringApplication.run(FileServiceApplication.class, args);
    }
}
